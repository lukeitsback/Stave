package com.stavemusic.player.network

import android.util.Log
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.CuratedPlaylist
import com.stavemusic.player.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Service to interact directly with the free & public Deezer REST API.
 * Provides live search, HD cover art, and 30s MP3 audio streams for ExoPlayer.
 */
object DeezerApiService {

    private const val TAG = "DeezerApiService"
    private const val BASE_URL = "https://api.deezer.com"

    private val httpClient = StaveHttpClient.externalClientBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /**
     * Search Deezer for playlists matching a genre, mood, or query.
     */
    suspend fun searchPlaylists(query: String, limit: Int = 25): List<CuratedPlaylist> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val encodedQuery = runCatching { URLEncoder.encode(query, "UTF-8") }.getOrDefault(query)
        val url = "$BASE_URL/search/playlist?q=$encodedQuery&limit=$limit"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StaveApp/2.0")
            .build()

        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string() ?: return@use emptyList()
                if (!response.isSuccessful) return@use emptyList()
                val json = JSONObject(bodyString)
                val dataArray = json.optJSONArray("data") ?: return@use emptyList()
                val playlists = mutableListOf<CuratedPlaylist>()

                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val plId = item.optLong("id", 0L)
                    if (plId == 0L) continue
                    val title = item.optString("title", "Playlist")
                    val nbTracks = item.optInt("nb_tracks", 0)
                    val creatorObj = item.optJSONObject("user")
                    val creatorName = creatorObj?.optString("name", "Deezer Curated") ?: "Deezer Curated"
                    val coverUrl = item.optString("picture_xl", "")
                        .ifBlank { item.optString("picture_big", "") }
                        .ifBlank { item.optString("picture_medium", "") }

                    playlists.add(
                        CuratedPlaylist(
                            id = "dz_playlist_$plId",
                            title = title,
                            description = "Curata da $creatorName • $nbTracks brani",
                            coverUrl = coverUrl,
                            category = query,
                            trackCount = nbTracks,
                            source = "deezer_playlist_$plId"
                        )
                    )
                }
                playlists
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error searching playlists for $query: ${e.localizedMessage}")
            emptyList()
        }
    }

    /**
     * Search Deezer for tracks matching the query.
     */
    suspend fun searchTracks(query: String, limit: Int = 30): List<Track> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val encodedQuery = runCatching { URLEncoder.encode(query, "UTF-8") }.getOrDefault(query)
        val url = "$BASE_URL/search?q=$encodedQuery&limit=$limit"

        return@withContext fetchTracksFromUrl(url)
    }

    /**
     * Search Deezer for albums matching the query.
     */
    suspend fun searchAlbums(query: String, limit: Int = 15): List<Album> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val encodedQuery = runCatching { URLEncoder.encode(query, "UTF-8") }.getOrDefault(query)
        val url = "$BASE_URL/search/album?q=$encodedQuery&limit=$limit"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StaveApp/2.0")
            .build()

        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                val bodyString = response.body?.string() ?: return@use emptyList()
                val json = JSONObject(bodyString)
                val dataArray = json.optJSONArray("data") ?: return@use emptyList()
                val albums = mutableListOf<Album>()

                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val albumId = item.optLong("id", 0L)
                    if (albumId <= 0L) continue
                    val title = item.optString("title", "Album")
                    val coverUrl = item.optString("cover_xl", "")
                        .ifBlank { item.optString("cover_big", "") }
                    val recordType = item.optString("record_type", "album").lowercase()
                    val artistObj = item.optJSONObject("artist")
                    val artistName = artistObj?.optString("name", "") ?: ""

                    albums.add(
                        Album(
                            id = albumId.toString(),
                            title = title,
                            artist = artistName,
                            coverUrl = coverUrl,
                            releaseYear = "",
                            recordType = recordType,
                        )
                    )
                }
                albums
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error searching albums for $query: ${e.localizedMessage}")
            emptyList()
        }
    }

    /**
     * Fetch top chart tracks from Deezer for a specific chart ID (0 = Global).
     *
     * Note: Deezer chart 75 is Brazilian Bossa Nova, not Italy.
     * The official Italian Top Chart is Deezer editorial playlist "1116187241"
     * (use [getPlaylistDetails] with ID "1116187241").
     */
    suspend fun getTopChartTracks(chartId: Int = 0, limit: Int = 50): List<Track> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/chart/$chartId/tracks?limit=$limit"
        val tracks = fetchTracksFromUrl(url)
        if (tracks.isEmpty() && chartId != 0) {
            // Fallback to global chart
            return@withContext fetchTracksFromUrl("$BASE_URL/chart/0/tracks?limit=$limit")
        }
        return@withContext tracks
    }

    /**
     * Fetch artist profile info (exact name, HD photo, fan count) directly from Deezer (/artist/{id}).
     */
    suspend fun getArtistDetails(artistId: Long): Result<DeezerArtistSummary> = withContext(Dispatchers.IO) {
        if (artistId <= 0L) return@withContext Result.failure(Exception("Invalid artistId"))
        val url = "$BASE_URL/artist/$artistId"
        val request = Request.Builder().url(url).header("User-Agent", "StaveApp/2.0").build()
        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@use Result.failure(Exception("Deezer API error HTTP ${response.code}"))
                }
                val bodyString = response.body?.string() ?: return@use Result.failure(Exception("Empty body"))
                val json = JSONObject(bodyString)
                if (json.has("error")) {
                    val errObj = json.optJSONObject("error")
                    val errMsg = errObj?.optString("message") ?: "Deezer error"
                    return@use Result.failure(Exception(errMsg))
                }
                Result.success(DeezerArtistSummary.fromJson(json))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching artist details for $artistId: ${e.localizedMessage}")
            Result.failure(e)
        }
    }

    /**
     * Fetch top tracks for a given artist from Deezer (/artist/{id}/top).
     */
    suspend fun getArtistTopTracks(artistId: Long, limit: Int = 25): Result<List<Track>> = withContext(Dispatchers.IO) {
        if (artistId <= 0L) return@withContext Result.success(emptyList())
        val url = "$BASE_URL/artist/$artistId/top?limit=$limit"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StaveApp/2.0")
            .build()

        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@use Result.failure(Exception("Deezer API error HTTP ${response.code}"))
                }
                val bodyString = response.body?.string() ?: return@use Result.success(emptyList())
                val json = JSONObject(bodyString)
                if (json.has("error")) {
                    val errObj = json.optJSONObject("error")
                    val errMsg = errObj?.optString("message") ?: "Deezer error"
                    return@use Result.failure(Exception(errMsg))
                }
                val dataArray = json.optJSONArray("data") ?: return@use Result.success(emptyList())
                val tracks = mutableListOf<Track>()
                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val dto = DeezerTrackDto.fromJson(item)
                    if (dto.id != 0L) {
                        tracks.add(dto.toDomainTrack())
                    }
                }
                Result.success(tracks)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching top tracks for artist $artistId: ${e.localizedMessage}")
            Result.failure(e)
        }
    }

    /**
     * Fetch all albums for a given artist from Deezer (/artist/{id}/albums).
     */
    suspend fun getArtistAlbums(artistId: Long, limit: Int = 50): Result<List<com.stavemusic.player.model.Album>> = withContext(Dispatchers.IO) {
        if (artistId <= 0L) return@withContext Result.success(emptyList())
        val url = "$BASE_URL/artist/$artistId/albums?limit=$limit"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StaveApp/2.0")
            .build()

        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@use Result.failure(Exception("Deezer API error HTTP ${response.code}"))
                }
                val bodyString = response.body?.string() ?: return@use Result.success(emptyList())
                val json = JSONObject(bodyString)
                if (json.has("error")) {
                    val errObj = json.optJSONObject("error")
                    val errMsg = errObj?.optString("message") ?: "Deezer error"
                    return@use Result.failure(Exception(errMsg))
                }
                val dataArray = json.optJSONArray("data") ?: return@use Result.success(emptyList())
                val albums = mutableListOf<com.stavemusic.player.model.Album>()
                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val albumId = item.optLong("id", 0L)
                    if (albumId <= 0L) continue

                    val recordType = item.optString("record_type", "album").lowercase()
                    // 1. Esclude compilation generiche (es. Hit Mania, Sanremo, raccolte varie)
                    if (recordType == "compile" || recordType == "compilation") continue

                    // 2. Verifica la titolarità dell'album se l'oggetto artist è presente
                    val albumArtistObj = item.optJSONObject("artist")
                    val albumArtistId = albumArtistObj?.optLong("id", 0L) ?: 0L
                    if (albumArtistId > 0L && albumArtistId != artistId) {
                        // L'album appartiene primariamente a un altro artista dove l'artista corrente è solo ospite
                        continue
                    }

                    val title = item.optString("title", "Album")
                    val coverUrl = item.optString("cover_xl", "")
                        .ifBlank { item.optString("cover_big", "") }
                    val releaseDate = item.optString("release_date", "")
                    albums.add(
                        com.stavemusic.player.model.Album(
                            id = albumId.toString(),
                            title = title,
                            artist = albumArtistObj?.optString("name", "").orEmpty(),
                            coverUrl = coverUrl,
                            releaseYear = releaseDate.take(4),
                            recordType = recordType,
                        )
                    )
                }
                Result.success(albums)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching albums for artist $artistId: ${e.localizedMessage}")
            Result.failure(e)
        }
    }

    /**
     * Fetch related artists for a given artist from Deezer (/artist/{id}/related).
     */
    suspend fun getRelatedArtists(artistId: Long, limit: Int = 10): Result<List<DeezerArtistSummary>> = withContext(Dispatchers.IO) {
        if (artistId <= 0L) return@withContext Result.success(emptyList())
        val url = "$BASE_URL/artist/$artistId/related?limit=$limit"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StaveApp/2.0")
            .build()

        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@use Result.failure(Exception("Deezer API error HTTP ${response.code}"))
                }
                val bodyString = response.body?.string() ?: return@use Result.success(emptyList())
                val json = JSONObject(bodyString)
                if (json.has("error")) {
                    val errObj = json.optJSONObject("error")
                    val errMsg = errObj?.optString("message") ?: "Deezer error"
                    return@use Result.failure(Exception(errMsg))
                }
                val dataArray = json.optJSONArray("data") ?: return@use Result.success(emptyList())
                val artists = mutableListOf<DeezerArtistSummary>()
                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val summary = DeezerArtistSummary.fromJson(item)
                    if (summary.id != 0L) {
                        artists.add(summary)
                    }
                }
                Result.success(artists)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching related artists for artist $artistId: ${e.localizedMessage}")
            Result.failure(e)
        }
    }

    /**
     * Estrae il nome dell'artista principale ripulendo collaborazioni, featuring e crediti di produzione.
     * Es: "Kid Yugi feat. Tedua" -> "Kid Yugi", "Kid Yugi, Sfera Ebbasta" -> "Kid Yugi",
     * "Kid Yugi (Prod. Junior K)" -> "Kid Yugi", "Kid Yugi (feat. Shiva)" -> "Kid Yugi".
     */
    fun cleanArtistName(rawName: String): String {
        if (rawName.isBlank()) return rawName
        // 1. Rimuove blocchi tra parentesi tonde o quadre contenenti annotazioni di feat/with/prod
        var cleaned = rawName
            .replace(Regex("(?i)\\s*\\((?:feat\\.?|ft\\.?|featuring|with|prod\\.?)[^)]*\\)"), "")
            .replace(Regex("(?i)\\s*\\[(?:feat\\.?|ft\\.?|featuring|with|prod\\.?)[^\\]]*\\]"), "")

        // 2. Divide sui delimitatori di collaborazione tipici: feat, ft, with, prod, virgole, barre e e/& con spazi
        val splitRegex = Regex("(?i)\\s*(?:\\bfeat\\.?\\b|\\bft\\.?\\b|\\bfeaturing\\b|\\bwith\\b|\\bprod\\.?\\b|\\bx\\b|,)\\s*|\\s+[/&e]\\s+")
        val parts = cleaned.split(splitRegex).filter { it.isNotBlank() }
        cleaned = parts.firstOrNull() ?: cleaned

        // 3. Rimuove eventuali parentesi residue a fine stringa e suffissi "- Single" o "- EP"
        cleaned = cleaned
            .replace(Regex("\\s*\\([^)]*\\)$"), "")
            .replace(Regex("(?i)\\s*-\\s*(?:single|ep)$"), "")
            .trim()

        return cleaned.ifBlank { rawName.trim() }
    }

    /**
     * Normalizza il nome artista per confronti stringenti:
     * rimuove accenti/diacritici, converte in minuscolo, rimuove punteggiatura superflua e compatta gli spazi.
     */
    fun normalizeArtistName(input: String): String {
        val nfd = java.text.Normalizer.normalize(input.trim().lowercase(), java.text.Normalizer.Form.NFD)
        val noAccents = nfd.replace(Regex("\\p{M}"), "")
        return noAccents.replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Cerca su Deezer l'ID numerico dell'artista partendo dal nome.
     *
     * Applica:
     * 1. Pulizia delle collaborazioni (estrazione artista principale).
     * 2. Confronto normalizzato esatto prioritario (senza accenti né maiuscole).
     * 3. Protezione nomi corti (<= 5 caratteri): nessun match fuzzy per evitare collisioni (es. Shiva, Lazza).
     * 4. Soglia Levenshtein rigorosa (>= 88% di similarità / <= 12% edit distance) per nomi più lunghi.
     */
    suspend fun searchArtistId(name: String): Long? = withContext(Dispatchers.IO) {
        val cleanedName = cleanArtistName(name)
        if (cleanedName.isBlank()) return@withContext null
        val encoded = runCatching { URLEncoder.encode(cleanedName, "UTF-8") }.getOrDefault(cleanedName)
        val url = "$BASE_URL/search/artist?q=$encoded&limit=30"
        val request = Request.Builder().url(url).header("User-Agent", "StaveApp/2.0").build()
        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string() ?: return@use null
                val json = JSONObject(body)
                val data = json.optJSONArray("data") ?: return@use null
                if (data.length() == 0) return@use null

                val normQuery = normalizeArtistName(cleanedName)

                // 1. Match esatto normalizzato: tra tutti i candidati con nome esatto, vince quello con più fan!
                var bestExactId: Long? = null
                var maxExactFans = -1
                for (i in 0 until data.length()) {
                    val item = data.optJSONObject(i) ?: continue
                    val candidateRaw = item.optString("name", "")
                    val normCandidate = normalizeArtistName(candidateRaw)
                    val candidateId = item.optLong("id", 0L)
                    val candidateFans = item.optInt("nb_fan", 0)
                    if (normCandidate == normQuery && candidateId > 0L) {
                        if (candidateFans > maxExactFans || bestExactId == null) {
                            maxExactFans = candidateFans
                            bestExactId = candidateId
                        }
                    }
                }
                if (bestExactId != null) {
                    return@use bestExactId
                }

                // 2. Protezione anti-collisione per nomi corti: sotto o pari a 5 caratteri
                // (es. "Shiva", "Lazza", "Tedua", "Gue") non si ammette fuzzy match.
                if (normQuery.length <= 5) {
                    return@use null
                }

                // 3. Fallback fuzzy con soglia stringente (>= 88% somiglianza), ponderato per popolarità
                var bestId: Long? = null
                var bestScore = Double.MAX_VALUE
                var bestFuzzyFans = -1
                for (i in 0 until data.length()) {
                    val item = data.optJSONObject(i) ?: continue
                    val candidateRaw = item.optString("name", "")
                    val normCandidate = normalizeArtistName(candidateRaw)
                    val candidateId = item.optLong("id", 0L)
                    val candidateFans = item.optInt("nb_fan", 0)
                    if (candidateId <= 0L) continue
                    val dist = levenshtein(normQuery, normCandidate).toDouble()
                    val score = dist / maxOf(normQuery.length, normCandidate.length, 1)
                    if (score <= 0.12) {
                        if (score < bestScore || (score == bestScore && candidateFans > bestFuzzyFans)) {
                            bestScore = score
                            bestId = candidateId
                            bestFuzzyFans = candidateFans
                        }
                    }
                }
                bestId
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error searching artist ID for $name: ${e.localizedMessage}")
            null
        }
    }

    /** Iterative Levenshtein distance between two strings. */
    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                dp[j] = if (a[i - 1] == b[j - 1]) prev
                         else 1 + minOf(prev, dp[j], dp[j - 1])
                prev = temp
            }
        }
        return dp[b.length]
    }

    /**
     * Fetch full playlist details (title, cover, track list) directly from Deezer.
     */
    suspend fun getPlaylistDetails(playlistId: String): com.stavemusic.player.model.Playlist? = withContext(Dispatchers.IO) {
        val numericId = playlistId.filter { it.isDigit() }
        if (numericId.isBlank()) return@withContext null
        val url = "$BASE_URL/playlist/$numericId"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StaveApp/2.0")
            .build()

        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string() ?: return@use null
                if (!response.isSuccessful) return@use null
                val json = JSONObject(bodyString)
                val title = json.optString("title", "Playlist")
                val description = json.optString("description", "Curata da Stave")
                val coverUrl = json.optString("picture_xl", "").ifBlank { json.optString("picture_big", "") }
                val tracksJson = json.optJSONObject("tracks")
                val dataArray = tracksJson?.optJSONArray("data") ?: json.optJSONArray("data") ?: return@use null
                val tracks = mutableListOf<Track>()

                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val trackId = item.optLong("id", 0L)
                    val tTitle = item.optString("title", "").ifBlank { "Brano sconosciuto" }
                    val durationSec = item.optInt("duration", 0)
                    val previewUrl = item.optString("preview", "")

                    val artistObj = item.optJSONObject("artist")
                    val artistName = artistObj?.optString("name", "Artista sconosciuto") ?: "Artista sconosciuto"
                    val artistPicture = artistObj?.optString("picture_big", "") ?: ""
                    val artistId = artistObj?.optLong("id", 0L)?.takeIf { it > 0 }?.toString()

                    val albumObj = item.optJSONObject("album")
                    val albumTitle = albumObj?.optString("title", "Album") ?: "Album"
                    val albumId = albumObj?.optLong("id", 0L)?.takeIf { it > 0 }?.toString()
                    val tCover = albumObj?.optString("cover_xl", "")
                        ?.ifBlank { albumObj.optString("cover_big", "") }
                        ?: coverUrl

                    if (trackId != 0L) {
                        tracks.add(
                            Track(
                                id = "dz_$trackId",
                                title = tTitle,
                                artist = artistName,
                                album = albumTitle,
                                coverUrl = tCover.ifBlank { artistPicture },
                                durationSeconds = durationSec,
                                streamUrl = previewUrl.ifBlank { null },
                                albumId = albumId,
                                artistId = artistId
                            )
                        )
                    }
                }

                com.stavemusic.player.model.Playlist(
                    id = playlistId,
                    title = title,
                    description = description,
                    coverUrl = coverUrl,
                    trackCount = tracks.size,
                    tracks = tracks
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching Deezer playlist $playlistId: ${e.localizedMessage}")
            null
        }
    }

    /**
     * Wraps [getPlaylistDetails] and also exposes the raw Deezer `checksum` field,
     * allowing the caller to skip a full fetch when the playlist hasn't changed.
     */
    data class PlaylistDetailsResult(
        val playlist: com.stavemusic.player.model.Playlist,
        val checksum: String
    )

    suspend fun getPlaylistDetailsWithChecksum(playlistId: String): PlaylistDetailsResult? = withContext(Dispatchers.IO) {
        val numericId = playlistId.filter { it.isDigit() }
        if (numericId.isBlank()) return@withContext null
        val url = "$BASE_URL/playlist/$numericId"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StaveApp/2.0")
            .build()

        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string() ?: return@use null
                if (!response.isSuccessful) return@use null
                val json = JSONObject(bodyString)
                val checksum = json.optString("checksum", "")
                val title = json.optString("title", "Playlist")
                val description = json.optString("description", "Curata da Stave")
                val coverUrl = json.optString("picture_xl", "").ifBlank { json.optString("picture_big", "") }
                val tracksJson = json.optJSONObject("tracks")
                val dataArray = tracksJson?.optJSONArray("data") ?: json.optJSONArray("data") ?: return@use null
                val tracks = mutableListOf<com.stavemusic.player.model.Track>()

                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val trackId = item.optLong("id", 0L)
                    val tTitle = item.optString("title", "").ifBlank { "Brano sconosciuto" }
                    val durationSec = item.optInt("duration", 0)
                    val previewUrl = item.optString("preview", "")
                    val artistObj = item.optJSONObject("artist")
                    val artistName = artistObj?.optString("name", "Artista sconosciuto") ?: "Artista sconosciuto"
                    val artistPicture = artistObj?.optString("picture_big", "") ?: ""
                    val artistId = artistObj?.optLong("id", 0L)?.takeIf { it > 0 }?.toString()
                    val albumObj = item.optJSONObject("album")
                    val albumTitle = albumObj?.optString("title", "Album") ?: "Album"
                    val albumId = albumObj?.optLong("id", 0L)?.takeIf { it > 0 }?.toString()
                    val tCover = albumObj?.optString("cover_xl", "")
                        ?.ifBlank { albumObj.optString("cover_big", "") }
                        ?: coverUrl

                    if (trackId != 0L) {
                        tracks.add(
                            com.stavemusic.player.model.Track(
                                id = "dz_$trackId",
                                title = tTitle,
                                artist = artistName,
                                album = albumTitle,
                                coverUrl = tCover.ifBlank { artistPicture },
                                durationSeconds = durationSec,
                                streamUrl = previewUrl.ifBlank { null },
                                albumId = albumId,
                                artistId = artistId
                            )
                        )
                    }
                }

                val playlist = com.stavemusic.player.model.Playlist(
                    id = playlistId,
                    title = title,
                    description = description,
                    coverUrl = coverUrl,
                    trackCount = tracks.size,
                    tracks = tracks
                )
                PlaylistDetailsResult(playlist = playlist, checksum = checksum)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching Deezer playlist with checksum $playlistId: ${e.localizedMessage}")
            null
        }
    }

    /**
     * Fetch top chart playlists from Deezer (/chart/0/playlists).
     * Returns a list of [CuratedPlaylist] suitable for ExploreCoordinator sections.
     */
    suspend fun getChartPlaylists(limit: Int = 10): List<CuratedPlaylist> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/chart/0/playlists?limit=$limit"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StaveApp/2.0")
            .build()

        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string() ?: return@use emptyList()
                if (!response.isSuccessful) return@use emptyList()
                val json = JSONObject(bodyString)
                val dataArray = json.optJSONArray("data") ?: return@use emptyList()
                val playlists = mutableListOf<CuratedPlaylist>()

                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val plId = item.optLong("id", 0L)
                    if (plId == 0L) continue
                    val title = item.optString("title", "Playlist")
                    val nbTracks = item.optInt("nb_tracks", 0)
                    val creatorObj = item.optJSONObject("user")
                    val creatorName = creatorObj?.optString("name", "Deezer") ?: "Deezer"
                    val coverUrl = item.optString("picture_xl", "")
                        .ifBlank { item.optString("picture_big", "") }
                        .ifBlank { item.optString("picture_medium", "") }

                    playlists.add(
                        CuratedPlaylist(
                            id = "dz_chart_pl_$plId",
                            title = title,
                            description = "Curata da $creatorName • $nbTracks brani",
                            coverUrl = coverUrl,
                            category = "Classifiche",
                            trackCount = nbTracks,
                            source = "deezer_playlist_$plId"
                        )
                    )
                }
                playlists
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching Deezer chart playlists: ${e.localizedMessage}")
            emptyList()
        }
    }

    /**
     * Fetch editorial selection from Deezer (/editorial/{id}/selection).
     * Default editorial ID 0 returns the global Deezer editorial picks.
     */
    suspend fun getEditorialSelection(editorialId: Long = 0L, limit: Int = 10): List<CuratedPlaylist> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/editorial/$editorialId/selection?limit=$limit"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StaveApp/2.0")
            .build()

        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string() ?: return@use emptyList()
                if (!response.isSuccessful) return@use emptyList()
                val json = JSONObject(bodyString)
                val dataArray = json.optJSONArray("data") ?: return@use emptyList()
                val playlists = mutableListOf<CuratedPlaylist>()

                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val plId = item.optLong("id", 0L)
                    if (plId == 0L) continue
                    val title = item.optString("title", "Selezione Editoriale")
                    val nbTracks = item.optInt("nb_tracks", 0)
                    val coverUrl = item.optString("picture_xl", "")
                        .ifBlank { item.optString("picture_big", "") }
                        .ifBlank { item.optString("picture_medium", "") }

                    playlists.add(
                        CuratedPlaylist(
                            id = "dz_editorial_$plId",
                            title = title,
                            description = "Selezione Editoriale Deezer • $nbTracks brani",
                            coverUrl = coverUrl,
                            category = "Editoriali",
                            trackCount = nbTracks,
                            source = "deezer_playlist_$plId"
                        )
                    )
                }
                playlists
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching Deezer editorial selection: ${e.localizedMessage}")
            emptyList()
        }
    }


    private fun fetchTracksFromUrl(url: String): List<Track> {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StaveApp/2.0")
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string() ?: return emptyList()

                if (!response.isSuccessful) {
                    Log.e(TAG, "Deezer API request failed with HTTP ${response.code}")
                    return emptyList()
                }

            val json = JSONObject(bodyString)
            val dataArray = json.optJSONArray("data") ?: return emptyList()
            val tracks = mutableListOf<Track>()

            for (i in 0 until dataArray.length()) {
                val item = dataArray.optJSONObject(i) ?: continue
                val trackId = item.optLong("id", 0L)
                val title = item.optString("title", "").ifBlank { "Brano sconosciuto" }
                val durationSec = item.optInt("duration", 0)
                val previewUrl = item.optString("preview", "")

                val artistObj = item.optJSONObject("artist")
                val artistName = artistObj?.optString("name", "Artista sconosciuto") ?: "Artista sconosciuto"
                val artistPicture = artistObj?.optString("picture_big", "") ?: ""
                val artistId = artistObj?.optLong("id", 0L)?.takeIf { it > 0 }?.toString()

                val albumObj = item.optJSONObject("album")
                val albumTitle = albumObj?.optString("title", "Album") ?: "Album"
                val albumId = albumObj?.optLong("id", 0L)?.takeIf { it > 0 }?.toString()
                // Extract 1000x1000 XL cover art, fallback to big cover art
                val coverUrl = albumObj?.optString("cover_xl", "")
                    ?.ifBlank { albumObj.optString("cover_big", "") }
                    ?: ""

                if (previewUrl.isNotBlank() && trackId != 0L) {
                    tracks.add(
                        Track(
                            id = "dz_$trackId",
                            title = title,
                            artist = artistName,
                            album = albumTitle,
                            coverUrl = coverUrl.ifBlank { artistPicture },
                            durationSeconds = durationSec,
                            streamUrl = previewUrl,
                            albumId = albumId,
                            artistId = artistId
                        )
                    )
                }
            }
                tracks.distinctBy { it.id }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching from Deezer API: ${e.localizedMessage}")
            emptyList()
        }
    }

    /**
     * Fetch album details and tracks directly from Deezer.
     */
    suspend fun getAlbumDetails(albumId: String): com.stavemusic.player.model.Album? = withContext(Dispatchers.IO) {
        val numericId = albumId.filter { it.isDigit() }
        if (numericId.isBlank()) return@withContext null
        val url = "$BASE_URL/album/$numericId"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "StaveApp/2.0")
            .build()

        return@withContext try {
            httpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string() ?: return@use null
                if (!response.isSuccessful) return@use null
                val json = JSONObject(bodyString)
                if (json.has("error")) return@use null

                val title = json.optString("title", "Album")
                val artistObj = json.optJSONObject("artist")
                val artistName = artistObj?.optString("name", "Artista sconosciuto") ?: "Artista sconosciuto"
                val coverUrl = json.optString("cover_xl", "").ifBlank { json.optString("cover_big", "") }
                val releaseDate = json.optString("release_date", "")
                val releaseYear = releaseDate.take(4)
                val recordType = json.optString("record_type", "album").lowercase()

                val tracksJson = json.optJSONObject("tracks")
                val dataArray = tracksJson?.optJSONArray("data") ?: json.optJSONArray("data")
                val tracks = mutableListOf<Track>()

                if (dataArray != null) {
                    for (i in 0 until dataArray.length()) {
                        val item = dataArray.optJSONObject(i) ?: continue
                        val trackId = item.optLong("id", 0L)
                        val tTitle = item.optString("title", "").ifBlank { "Brano sconosciuto" }
                        val durationSec = item.optInt("duration", 0)
                        val previewUrl = item.optString("preview", "")

                        val tArtistObj = item.optJSONObject("artist")
                        val tArtistName = tArtistObj?.optString("name", artistName) ?: artistName
                        val tArtistId = tArtistObj?.optLong("id", 0L)?.takeIf { it > 0 }?.toString()

                        if (trackId != 0L) {
                            tracks.add(
                                Track(
                                    id = "dz_$trackId",
                                    title = tTitle,
                                    artist = tArtistName,
                                    album = title,
                                    coverUrl = coverUrl,
                                    durationSeconds = durationSec,
                                    streamUrl = previewUrl.ifBlank { null },
                                    albumId = numericId,
                                    artistId = tArtistId
                                )
                            )
                        }
                    }
                }

                com.stavemusic.player.model.Album(
                    id = albumId,
                    title = title,
                    artist = artistName,
                    coverUrl = coverUrl,
                    releaseYear = releaseYear,
                    recordType = recordType,
                    tracks = tracks
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Deezer album details error: ${e.message}")
            null
        }
    }
}
