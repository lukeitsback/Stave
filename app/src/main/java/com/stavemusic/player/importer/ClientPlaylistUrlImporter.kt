package com.stavemusic.player.importer

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.stavemusic.player.network.DeezerApiService
import com.stavemusic.player.network.PlaylistImportTrackDto
import com.stavemusic.player.network.PlaylistImportUrlResponse
import com.stavemusic.player.network.StaveHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Direct on-device playlist URL importer supporting Deezer, Spotify, Apple Music, and YouTube.
 * Eliminates the need for the backend `/api/playlist/import_url` endpoint or `yt-dlp`.
 */
object ClientPlaylistUrlImporter {

    private const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private const val SPOTIFY_PATHFINDER_SHA256 =
        "a65e12194ed5fc443a1cdebed5fabe33ca5b07b987185d63c72483867ad13cb4"
    private const val YOUTUBE_BROWSE_URL = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        StaveHttpClient.externalClientBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val DEEZER_PLAYLIST_ID_REGEX = Regex("""playlist/(\d+)""", RegexOption.IGNORE_CASE)
    private val SPOTIFY_PLAYLIST_ID_REGEX = Regex("""playlist[/:]+([a-zA-Z0-9]+)""", RegexOption.IGNORE_CASE)
    private val NEXT_DATA_REGEX = Regex("""<script\s+id="__NEXT_DATA__"\s+type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
    private val APPLE_SERVER_DATA_REGEX = Regex("""<script[^>]*id=["']serialized-server-data["'][^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
    private val LD_JSON_REGEX = Regex("""<script[^>]*type=["']application/ld\+json["'][^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
    private val ISO_DURATION_REGEX = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""", RegexOption.IGNORE_CASE)
    private val YT_TITLE_TAG_REGEX = Regex(
        """\s*(\(|\[)(official\s*(music\s*)?(video|audio|lyric\s*video|visualizer)|lyrics?|4k|hd|remastered|video)(\)|\])\s*""",
        RegexOption.IGNORE_CASE
    )

    suspend fun importFromUrl(rawUrl: String): PlaylistImportUrlResponse = withContext(Dispatchers.IO) {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotBlank()) { "URL mancante" }

        val finalUrl = unshortenUrl(trimmed)
        val lower = finalUrl.lowercase()

        when {
            "deezer.com" in lower -> importDeezerPlaylist(finalUrl)
            "spotify.com" in lower || "spotify:" in lower -> importSpotifyPlaylist(finalUrl)
            "music.apple.com" in lower || "itunes.apple.com" in lower -> importAppleMusicPlaylist(finalUrl)
            "youtube.com" in lower || "youtu.be" in lower -> importYouTubePlaylist(finalUrl)
            else -> throw IllegalArgumentException(
                "Piattaforma non supportata. Incolla un link da Spotify, Apple Music, Deezer o YouTube."
            )
        }
    }

    private fun unshortenUrl(rawUrl: String): String {
        val normalized = if (rawUrl.startsWith("http://", ignoreCase = true) ||
            rawUrl.startsWith("https://", ignoreCase = true) ||
            rawUrl.startsWith("spotify:", ignoreCase = true)
        ) {
            rawUrl
        } else {
            "https://$rawUrl"
        }
        if (normalized.startsWith("spotify:", ignoreCase = true)) return normalized
        val httpUrl = normalized.toHttpUrlOrNull() ?: return normalized
        val host = httpUrl.host.lowercase()
        val isShortener = host.contains("spotify.link") ||
            host.contains("spoti.fi") ||
            host.contains("dzr.page.link") ||
            host.contains("deezer.page.link") ||
            host == "youtu.be"
        if (!isShortener) return normalized

        return runCatching {
            val req = Request.Builder()
                .url(normalized)
                .header("User-Agent", BROWSER_USER_AGENT)
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                resp.request.url.toString()
            }
        }.getOrDefault(normalized)
    }

    // ==================== DEEZER ====================

    private suspend fun importDeezerPlaylist(url: String): PlaylistImportUrlResponse {
        val id = DEEZER_PLAYLIST_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            ?: throw IllegalArgumentException("ID playlist Deezer non valido")
        val playlist = DeezerApiService.getPlaylistDetails(id)
            ?: throw IllegalStateException("Impossibile recuperare la playlist Deezer (verifica che sia pubblica)")
        val tracks = playlist.tracks.map { t ->
            PlaylistImportTrackDto(
                id = t.id,
                title = t.title,
                artist = t.artist,
                album = t.album.takeIf { it.isNotBlank() } ?: playlist.title,
                durationSeconds = t.durationSeconds,
                coverUrl = t.coverUrl.takeIf { it.isNotBlank() } ?: playlist.coverUrl
            )
        }
        return PlaylistImportUrlResponse(
            title = playlist.title,
            coverUrl = playlist.coverUrl.takeIf { it.isNotBlank() },
            trackCount = tracks.size,
            tracks = tracks
        )
    }

    // ==================== SPOTIFY ====================

    internal data class SpotifyEmbedParsed(
        val title: String,
        val coverUrl: String,
        val accessToken: String?,
        val fallbackTracks: List<PlaylistImportTrackDto>,
    )

    internal fun parseSpotifyEmbedHtml(html: String): SpotifyEmbedParsed? {
        val match = NEXT_DATA_REGEX.find(html) ?: return null
        val root = runCatching { JsonParser.parseString(match.groupValues[1]).asJsonObject }.getOrNull() ?: return null
        val state = root.getAsJsonObject("props")
            ?.getAsJsonObject("pageProps")
            ?.getAsJsonObject("state")
            ?: return null

        val entity = state.getAsJsonObject("data")?.getAsJsonObject("entity") ?: return null
        val title = decodeHtmlEntities(
            entity.get("name")?.takeIf { !it.isJsonNull }?.asString
                ?: entity.get("title")?.takeIf { !it.isJsonNull }?.asString
                ?: "Playlist Spotify"
        )
        val coverUrl = entity.getAsJsonObject("coverArt")
            ?.getAsJsonArray("sources")
            ?.firstOrNull()
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?.get("url")
            ?.takeIf { !it.isJsonNull }
            ?.asString
            .orEmpty()
        val token = state.getAsJsonObject("settings")
            ?.getAsJsonObject("session")
            ?.get("accessToken")
            ?.takeIf { !it.isJsonNull }
            ?.asString

        val fallbackTracks = mutableListOf<PlaylistImportTrackDto>()
        val trackList = entity.getAsJsonArray("trackList")
        if (trackList != null) {
            for (i in 0 until minOf(trackList.size(), 5000)) {
                val item = trackList.get(i).takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val uri = item.get("uri")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                val trackId = uri.substringAfterLast(':', "sp_$i")
                val tTitle = decodeHtmlEntities(item.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty())
                    .ifBlank { "Sconosciuto" }
                val tArtist = decodeHtmlEntities(item.get("subtitle")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty())
                    .ifBlank { "Artista sconosciuto" }
                val durMs = item.get("duration")?.takeIf { !it.isJsonNull }?.runCatching { asLong }?.getOrDefault(0L) ?: 0L
                fallbackTracks.add(
                    PlaylistImportTrackDto(
                        id = "sp_$trackId",
                        title = tTitle,
                        artist = tArtist,
                        album = title,
                        durationSeconds = if (durMs > 0L) (durMs / 1000L).toInt() else 0,
                        coverUrl = coverUrl.takeIf { it.isNotBlank() }
                    )
                )
            }
        }
        return SpotifyEmbedParsed(title, coverUrl, token, fallbackTracks)
    }

    private suspend fun importSpotifyPlaylist(url: String): PlaylistImportUrlResponse {
        val spotifyId = SPOTIFY_PLAYLIST_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            ?: throw IllegalArgumentException("ID playlist Spotify non valido")
        val embedReq = Request.Builder()
            .url("https://open.spotify.com/embed/playlist/$spotifyId")
            .header("User-Agent", BROWSER_USER_AGENT)
            .build()
        val html = httpClient.newCall(embedReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Impossibile recuperare la playlist Spotify (HTTP ${resp.code})")
            }
            resp.body?.string().orEmpty()
        }
        val parsed = parseSpotifyEmbedHtml(html)
            ?: throw IllegalStateException("Dati playlist Spotify non trovati o privati")

        val tracks = mutableListOf<PlaylistImportTrackDto>()
        if (!parsed.accessToken.isNullOrBlank()) {
            tracks.addAll(fetchSpotifyPathfinderTracks(spotifyId, parsed.accessToken, parsed.title, parsed.coverUrl))
        }

        if (tracks.isEmpty()) {
            tracks.addAll(parsed.fallbackTracks)
            // Enrich up to 30 fallback tracks with cover/album from Deezer in parallel
            val enrichedHead = coroutineScope {
                tracks.take(30).map { dto ->
                    async(Dispatchers.IO) {
                        val hit = runCatching {
                            DeezerApiService.searchTracks("${dto.artist} ${dto.title}", limit = 1).firstOrNull()
                        }.getOrNull()
                        if (hit != null) {
                            dto.copy(
                                album = hit.album.takeIf { it.isNotBlank() } ?: dto.album,
                                coverUrl = hit.coverUrl.takeIf { it.isNotBlank() } ?: dto.coverUrl
                            )
                        } else dto
                    }
                }.awaitAll()
            }
            for (i in enrichedHead.indices) {
                tracks[i] = enrichedHead[i]
            }
        }

        if (tracks.isEmpty()) {
            throw IllegalStateException("Nessun brano trovato nella playlist Spotify")
        }

        return PlaylistImportUrlResponse(
            title = parsed.title,
            coverUrl = parsed.coverUrl.takeIf { it.isNotBlank() } ?: tracks.firstOrNull()?.coverUrl,
            trackCount = tracks.size,
            tracks = tracks
        )
    }

    private fun fetchSpotifyPathfinderTracks(
        spotifyId: String,
        token: String,
        playlistTitle: String,
        fallbackCover: String,
    ): List<PlaylistImportTrackDto> {
        val result = mutableListOf<PlaylistImportTrackDto>()
        var offset = 0
        var totalCount: Int? = null
        val maxLimit = 2000

        while (offset < maxLimit) {
            if (totalCount != null && offset >= totalCount) break
            val variables = """{"uri":"spotify:playlist:$spotifyId","offset":$offset,"limit":100,"enableWatchFeedEntrypoint":false}"""
            val extensions = """{"persistedQuery":{"version":1,"sha256Hash":"$SPOTIFY_PATHFINDER_SHA256"}}"""
            val qUrl = "https://api-partner.spotify.com/pathfinder/v1/query" +
                "?operationName=fetchPlaylist" +
                "&variables=${URLEncoder.encode(variables, "UTF-8")}" +
                "&extensions=${URLEncoder.encode(extensions, "UTF-8")}"

            val req = Request.Builder()
                .url(qUrl)
                .header("Authorization", "Bearer $token")
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept", "application/json")
                .header("app-platform", "WebPlayer")
                .build()

            val body = runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                }
            }.getOrNull() ?: break

            val content = runCatching {
                JsonParser.parseString(body).asJsonObject
                    .getAsJsonObject("data")
                    ?.getAsJsonObject("playlistV2")
                    ?.getAsJsonObject("content")
            }.getOrNull() ?: break

            if (totalCount == null) {
                totalCount = content.get("totalCount")?.takeIf { !it.isJsonNull }?.runCatching { asInt }?.getOrNull()
            }
            val items = content.getAsJsonArray("items") ?: break
            if (items.size() == 0) break

            for (elem in items) {
                val it = elem.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val tData = it.getAsJsonObject("itemV2")?.getAsJsonObject("data")
                    ?: it.getAsJsonObject("itemV2")
                    ?: it
                val rawName = tData.get("name")?.takeIf { !it.isJsonNull }?.asString
                    ?: tData.get("title")?.takeIf { !it.isJsonNull }?.asString
                    ?: continue
                val tName = decodeHtmlEntities(rawName.trim())
                val artistsArray = tData.getAsJsonObject("artists")?.getAsJsonArray("items")
                val artistNames = buildList {
                    artistsArray?.forEach { aElem ->
                        val aObj = aElem.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                        val name = aObj.getAsJsonObject("profile")?.get("name")?.takeIf { !it.isJsonNull }?.asString
                            ?: aObj.get("name")?.takeIf { !it.isJsonNull }?.asString
                        if (!name.isNullOrBlank()) add(decodeHtmlEntities(name.trim()))
                    }
                }
                val tArtist = artistNames.joinToString(", ")
                    .ifBlank { tData.get("subtitle")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty() }
                    .ifBlank { "Artista sconosciuto" }
                val alb = tData.getAsJsonObject("albumOfTrack")
                val tAlbum = decodeHtmlEntities(alb?.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty())
                    .ifBlank { playlistTitle }
                val durMs = tData.getAsJsonObject("trackDuration")
                    ?.get("totalMilliseconds")
                    ?.takeIf { !it.isJsonNull }
                    ?.runCatching { asLong }
                    ?.getOrDefault(0L) ?: 0L
                val uri = tData.get("uri")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                val spTrackId = uri.substringAfterLast(':', "sp_${result.size}")
                val tCover = alb?.getAsJsonObject("coverArt")
                    ?.getAsJsonArray("sources")
                    ?.firstOrNull()
                    ?.takeIf { it.isJsonObject }
                    ?.asJsonObject
                    ?.get("url")
                    ?.takeIf { !it.isJsonNull }
                    ?.asString
                    ?: fallbackCover

                result.add(
                    PlaylistImportTrackDto(
                        id = "sp_$spTrackId",
                        title = tName,
                        artist = tArtist,
                        album = tAlbum,
                        durationSeconds = if (durMs > 0L) (durMs / 1000L).toInt() else 0,
                        coverUrl = tCover.takeIf { it.isNotBlank() }
                    )
                )
            }
            offset += items.size()
        }
        return result
    }

    // ==================== APPLE MUSIC ====================

    internal fun parseIsoDuration(iso: String?): Int {
        if (iso.isNullOrBlank()) return 0
        val match = ISO_DURATION_REGEX.find(iso.trim()) ?: return 0
        val h = match.groupValues[1].toIntOrNull() ?: 0
        val m = match.groupValues[2].toIntOrNull() ?: 0
        val s = match.groupValues[3].toIntOrNull() ?: 0
        return h * 3600 + m * 60 + s
    }

    internal fun parseAppleMusicHtml(html: String): PlaylistImportUrlResponse? {
        var title = "Playlist Apple Music"
        var coverUrl = ""
        val tracks = mutableListOf<PlaylistImportTrackDto>()

        // Strategy A: serialized-server-data JSON
        APPLE_SERVER_DATA_REGEX.find(html)?.let { match ->
            runCatching {
                val root = JsonParser.parseString(match.groupValues[1]).asJsonObject
                val sections = root.getAsJsonArray("data")
                    ?.firstOrNull()
                    ?.asJsonObject
                    ?.getAsJsonObject("data")
                    ?.getAsJsonArray("sections")
                    ?: return@runCatching

                var headerItem: JsonObject? = null
                var trackItems: JsonArray? = null
                for (secElem in sections) {
                    val sec = secElem.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val kind = sec.get("itemKind")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    val items = sec.getAsJsonArray("items") ?: continue
                    if (kind == "containerDetailHeaderLockup" && headerItem == null && items.size() > 0) {
                        headerItem = items.get(0).takeIf { it.isJsonObject }?.asJsonObject
                    }
                    if (trackItems == null && (kind == "trackLockup" || items.any { it.isJsonObject && it.asJsonObject.has("artistName") })) {
                        trackItems = items
                    }
                }

                headerItem?.let { h ->
                    h.get("title")?.takeIf { !it.isJsonNull }?.asString?.let { title = decodeHtmlEntities(it) }
                    val rawArt = h.getAsJsonObject("artwork")
                        ?.getAsJsonObject("dictionary")
                        ?.get("url")
                        ?.takeIf { !it.isJsonNull }
                        ?.asString
                    if (!rawArt.isNullOrBlank()) {
                        coverUrl = rawArt.replace("{w}", "600").replace("{h}", "600").replace("{f}", "jpg")
                    }
                }

                trackItems?.let { items ->
                    for (idx in 0 until minOf(items.size(), 5000)) {
                        val item = items.get(idx).takeIf { it.isJsonObject }?.asJsonObject ?: continue
                        val tId = item.get("id")?.takeIf { !it.isJsonNull }?.asString ?: "am_$idx"
                        val tTitle = decodeHtmlEntities(item.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty())
                            .ifBlank { "Sconosciuto" }
                        val tArtist = decodeHtmlEntities(
                            item.get("artistName")?.takeIf { !it.isJsonNull }?.asString
                                ?: item.get("subtitle")?.takeIf { !it.isJsonNull }?.asString
                                ?: "Artista sconosciuto"
                        ).trim().ifBlank { "Artista sconosciuto" }
                        val tAlbum = item.getAsJsonArray("tertiaryLinks")
                            ?.firstOrNull()
                            ?.takeIf { it.isJsonObject }
                            ?.asJsonObject
                            ?.get("title")
                            ?.takeIf { !it.isJsonNull }
                            ?.asString
                            ?.let(::decodeHtmlEntities)
                            ?.ifBlank { title }
                            ?: title
                        val durMs = item.get("duration")?.takeIf { !it.isJsonNull }?.runCatching { asLong }?.getOrDefault(0L) ?: 0L
                        val rawTrackArt = item.getAsJsonObject("artwork")
                            ?.getAsJsonObject("dictionary")
                            ?.get("url")
                            ?.takeIf { !it.isJsonNull }
                            ?.asString
                        val tCover = rawTrackArt
                            ?.replace("{w}", "600")
                            ?.replace("{h}", "600")
                            ?.replace("{f}", "jpg")
                            ?: coverUrl
                        tracks.add(
                            PlaylistImportTrackDto(
                                id = "am_$tId",
                                title = tTitle,
                                artist = tArtist,
                                album = tAlbum,
                                durationSeconds = if (durMs > 0L) (durMs / 1000L).toInt() else 0,
                                coverUrl = tCover.takeIf { it.isNotBlank() }
                            )
                        )
                    }
                }
            }
        }

        // Strategy B: application/ld+json fallback
        if (tracks.isEmpty()) {
            LD_JSON_REGEX.find(html)?.let { match ->
                runCatching {
                    val ld = JsonParser.parseString(match.groupValues[1]).asJsonObject
                    ld.get("name")?.takeIf { !it.isJsonNull }?.asString?.let { title = decodeHtmlEntities(it) }
                    val rawTracks = ld.getAsJsonArray("track") ?: return@runCatching
                    for (idx in 0 until minOf(rawTracks.size(), 5000)) {
                        val t = rawTracks.get(idx).takeIf { it.isJsonObject }?.asJsonObject ?: continue
                        val tTitle = decodeHtmlEntities(t.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty())
                            .ifBlank { "Sconosciuto" }
                        val durSec = parseIsoDuration(t.get("duration")?.takeIf { !it.isJsonNull }?.asString)
                        val tCover = t.getAsJsonObject("audio")?.get("thumbnailUrl")?.takeIf { !it.isJsonNull }?.asString ?: coverUrl
                        val tArtist = (t.getAsJsonObject("byArtist")?.get("name")
                            ?: t.getAsJsonObject("author")?.get("name"))
                            ?.takeIf { !it.isJsonNull }
                            ?.asString
                            ?.let(::decodeHtmlEntities)
                            ?.ifBlank { "Artista sconosciuto" }
                            ?: "Artista sconosciuto"
                        tracks.add(
                            PlaylistImportTrackDto(
                                id = "am_$idx",
                                title = tTitle,
                                artist = tArtist,
                                album = title,
                                durationSeconds = durSec,
                                coverUrl = tCover.takeIf { it.isNotBlank() }
                            )
                        )
                    }
                }
            }
        }

        if (tracks.isEmpty()) return null
        return PlaylistImportUrlResponse(
            title = title,
            coverUrl = coverUrl.takeIf { it.isNotBlank() } ?: tracks.firstOrNull()?.coverUrl,
            trackCount = tracks.size,
            tracks = tracks
        )
    }

    private fun importAppleMusicPlaylist(url: String): PlaylistImportUrlResponse {
        val canonicalUrl = url.replace("embed.music.apple.com", "music.apple.com", ignoreCase = true)
        val req = Request.Builder()
            .url(canonicalUrl)
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("Accept-Language", "it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7")
            .build()
        val html = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Impossibile recuperare la pagina Apple Music (HTTP ${resp.code})")
            }
            resp.body?.string().orEmpty()
        }
        return parseAppleMusicHtml(html)
            ?: throw IllegalStateException("Nessun brano trovato nella playlist Apple Music specificata")
    }

    // ==================== YOUTUBE INNER-TUBE ====================

    internal data class YouTubeBrowsePage(
        val playlistTitle: String?,
        val playlistCoverUrl: String?,
        val tracks: List<PlaylistImportTrackDto>,
        val continuationToken: String?,
    )

    internal fun parseYouTubeBrowseJson(json: String, fallbackPlaylistTitle: String = "Playlist YouTube"): YouTubeBrowsePage {
        val root = JsonParser.parseString(json).asJsonObject
        var playlistTitle: String? = null
        var playlistCoverUrl: String? = null
        val tracks = mutableListOf<PlaylistImportTrackDto>()
        val seenIds = mutableSetOf<String>()
        var continuationToken: String? = null

        // Header metadata
        val metadataHeader = root.getAsJsonObject("metadata")
            ?.getAsJsonObject("playlistMetadataRenderer")
        metadataHeader?.get("title")?.takeIf { !it.isJsonNull }?.asString?.let {
            playlistTitle = decodeHtmlEntities(it.trim())
        }

        val effectiveTitle = playlistTitle ?: fallbackPlaylistTitle

        fun walk(element: JsonElement) {
            if (element.isJsonObject) {
                val obj = element.asJsonObject
                if (obj.has("playlistVideoRenderer")) {
                    val renderer = obj.getAsJsonObject("playlistVideoRenderer")
                    val vid = renderer.get("videoId")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    if (vid.isNotBlank() && seenIds.add(vid)) {
                        val rawTitle = extractRunsText(renderer.getAsJsonObject("title")).trim()
                        val uploader = extractRunsText(renderer.getAsJsonObject("shortBylineText")).trim()
                        val lengthSec = renderer.get("lengthSeconds")?.takeIf { !it.isJsonNull }?.runCatching { asInt }?.getOrDefault(0) ?: 0
                        if (rawTitle.isNotBlank() && rawTitle != "[Deleted video]" && rawTitle != "[Private video]") {
                            val (artist, title) = splitYouTubeArtistTitle(rawTitle, uploader)
                            val cover = "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
                            if (playlistCoverUrl.isNullOrBlank()) playlistCoverUrl = cover
                            tracks.add(
                                PlaylistImportTrackDto(
                                    id = "yt_$vid",
                                    title = title,
                                    artist = artist,
                                    album = effectiveTitle,
                                    durationSeconds = lengthSec,
                                    coverUrl = cover
                                )
                            )
                        }
                    }
                    return
                }
                if (obj.has("continuationItemRenderer") && continuationToken == null) {
                    val token = obj.getAsJsonObject("continuationItemRenderer")
                        ?.getAsJsonObject("continuationEndpoint")
                        ?.getAsJsonObject("continuationCommand")
                        ?.get("token")
                        ?.takeIf { !it.isJsonNull }
                        ?.asString
                    if (!token.isNullOrBlank()) {
                        continuationToken = token
                    }
                }
                for ((_, child) in obj.entrySet()) {
                    walk(child)
                }
            } else if (element.isJsonArray) {
                for (child in element.asJsonArray) {
                    walk(child)
                }
            }
        }

        walk(root)
        return YouTubeBrowsePage(playlistTitle, playlistCoverUrl, tracks, continuationToken)
    }

    internal fun splitYouTubeArtistTitle(rawTitle: String, uploader: String): Pair<String, String> {
        val (artistRaw, titleRaw) = if (" - " in rawTitle) {
            val parts = rawTitle.split(" - ", limit = 2)
            parts[0].trim() to parts[1].trim()
        } else {
            uploader.trim().ifBlank { "YouTube" } to rawTitle.trim()
        }
        val cleanedTitle = YT_TITLE_TAG_REGEX.replace(titleRaw, "").trim().ifBlank { titleRaw }
        return decodeHtmlEntities(artistRaw) to decodeHtmlEntities(cleanedTitle)
    }

    private fun extractRunsText(textObj: JsonObject?): String {
        if (textObj == null) return ""
        textObj.get("simpleText")?.takeIf { !it.isJsonNull }?.asString?.let { return it }
        val runs = textObj.getAsJsonArray("runs") ?: return ""
        return buildString {
            for (elem in runs) {
                val t = elem.takeIf { it.isJsonObject }?.asJsonObject?.get("text")?.takeIf { !it.isJsonNull }?.asString
                if (t != null) append(t)
            }
        }
    }

    private fun importYouTubePlaylist(url: String): PlaylistImportUrlResponse {
        val listId = url.toHttpUrlOrNull()?.queryParameter("list")
            ?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Parametro list= mancante nel link playlist YouTube")

        val allTracks = mutableListOf<PlaylistImportTrackDto>()
        val seenIds = mutableSetOf<String>()
        var playlistTitle = "Playlist YouTube"
        var playlistCover: String? = null
        var continuation: String? = null

        for (page in 0 until 10) {
            val payload = JsonObject().apply {
                add(
                    "context",
                    JsonObject().apply {
                        add(
                            "client",
                            JsonObject().apply {
                                addProperty("clientName", "WEB")
                                addProperty("clientVersion", "2.20240501.00.00")
                                addProperty("hl", "it")
                                addProperty("gl", "IT")
                            }
                        )
                    }
                )
                if (continuation == null) {
                    addProperty("browseId", "VL$listId")
                } else {
                    addProperty("continuation", continuation)
                }
            }
            val req = Request.Builder()
                .url(YOUTUBE_BROWSE_URL)
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Origin", "https://www.youtube.com")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            val body = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (page == 0) throw IllegalStateException("Impossibile recuperare la playlist YouTube (HTTP ${resp.code})")
                    return@use null
                }
                resp.body?.string()
            } ?: break

            val parsed = parseYouTubeBrowseJson(body, playlistTitle)
            if (!parsed.playlistTitle.isNullOrBlank()) playlistTitle = parsed.playlistTitle
            if (playlistCover.isNullOrBlank() && !parsed.playlistCoverUrl.isNullOrBlank()) {
                playlistCover = parsed.playlistCoverUrl
            }
            for (track in parsed.tracks) {
                val id = track.id.orEmpty()
                if (id.isBlank() || seenIds.add(id)) {
                    allTracks.add(track.copy(album = playlistTitle))
                }
            }
            if (parsed.continuationToken.isNullOrBlank() || allTracks.size >= 1000) break
            continuation = parsed.continuationToken
        }

        if (allTracks.isEmpty()) {
            throw IllegalStateException("Nessun brano trovato nella playlist YouTube (verifica che sia pubblica)")
        }

        return PlaylistImportUrlResponse(
            title = playlistTitle,
            coverUrl = playlistCover ?: allTracks.firstOrNull()?.coverUrl,
            trackCount = allTracks.size,
            tracks = allTracks.take(1000)
        )
    }

    private fun decodeHtmlEntities(input: String): String =
        input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&nbsp;", " ")
}
