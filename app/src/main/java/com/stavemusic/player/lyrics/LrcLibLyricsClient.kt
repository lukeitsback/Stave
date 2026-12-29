package com.stavemusic.player.lyrics

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.stavemusic.player.model.LyricLine
import com.stavemusic.player.network.LyricsResponse
import com.stavemusic.player.network.StaveHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Direct on-device lyrics client backed by the public LRCLIB API (https://lrclib.net/api).
 * Ports the backend matching, scoring, cleaning, and LRC parsing logic so synced lyrics work
 * with zero dependency on any Stave backend server.
 */
object LrcLibLyricsClient {

    private const val LRCLIB_BASE_URL = "https://lrclib.net/api"
    private const val USER_AGENT = "Stave/2.0.0 (Android; standalone)"

    private val httpClient: OkHttpClient by lazy {
        StaveHttpClient.externalClientBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val TIMESTAMP_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val TITLE_CLEAN_REGEX = Regex(
        """(?i)\s*[\(\[\{]?(?:official\s*(?:audio|video|music\s*video|lyric\s*video|visualizer|clip)|audio\s*ufficiale|video\s*ufficiale|testo|lyrics?|visualizer|hd|4k|hq|remastered|feat\.?.*?)[\)\]\}]?"""
    )
    private val ARTIST_TOPIC_REGEX = Regex("""(?i)\s*-\s*topic""")
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    internal fun normalizeMatch(value: String?): String =
        NON_ALNUM_REGEX.replace(value.orEmpty().lowercase(), " ").trim()

    internal fun cleanTrackTitle(title: String): String {
        val cleaned = MULTI_SPACE_REGEX.replace(TITLE_CLEAN_REGEX.replace(title, ""), " ").trim()
        return cleaned.ifBlank { title.trim() }
    }

    internal fun cleanArtist(artist: String): String {
        val cleaned = ARTIST_TOPIC_REGEX.replace(artist, "").trim()
        return cleaned.ifBlank { artist.trim() }
    }

    internal fun parseLrc(rawSynced: String?): List<LyricLine> {
        if (rawSynced.isNullOrBlank()) return emptyList()
        val lines = mutableListOf<LyricLine>()
        for (rawLine in rawSynced.lineSequence()) {
            val text = TIMESTAMP_REGEX.replace(rawLine, "").trim()
            if (text.isEmpty()) continue
            val matches = TIMESTAMP_REGEX.findAll(rawLine).toList()
            for (match in matches) {
                val minutes = match.groupValues[1].toLongOrNull() ?: 0L
                val seconds = match.groupValues[2].toLongOrNull() ?: 0L
                val fracRaw = match.groupValues.getOrNull(3).orEmpty()
                val fracMs = fracRaw.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
                val timestampMs = (minutes * 60L + seconds) * 1000L + fracMs
                lines.add(
                    LyricLine(
                        timestampSeconds = (timestampMs / 1000L).toInt(),
                        timestampMs = timestampMs,
                        text = text
                    )
                )
            }
        }
        return lines.sortedBy { it.timestampMs }
    }

    internal fun parsePlainLyrics(rawPlain: String?): List<LyricLine> {
        if (rawPlain.isNullOrBlank()) return emptyList()
        return rawPlain.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { LyricLine(timestampSeconds = 0, timestampMs = 0L, text = it) }
            .toList()
    }

    internal data class LrcCandidate(
        val trackName: String,
        val artistName: String,
        val albumName: String,
        val durationSeconds: Int,
        val syncedLyrics: String?,
        val plainLyrics: String?,
        val instrumental: Boolean,
    )

    internal fun scoreCandidate(
        candidate: LrcCandidate,
        normalizedTitle: String,
        normalizedArtist: String,
        normalizedAlbum: String,
        durationSeconds: Int,
    ): Int {
        var points = 0
        val candTitle = normalizeMatch(candidate.trackName)
        if (normalizedTitle.isNotEmpty()) {
            when {
                candTitle == normalizedTitle -> points += 100
                candTitle.isNotEmpty() && (candTitle.contains(normalizedTitle) || normalizedTitle.contains(candTitle)) -> points += 60
            }
        }

        val candArtist = normalizeMatch(candidate.artistName)
        if (normalizedArtist.isNotEmpty()) {
            when {
                candArtist == normalizedArtist -> points += 50
                candArtist.isNotEmpty() && (candArtist.contains(normalizedArtist) || normalizedArtist.contains(candArtist)) -> points += 30
            }
        }

        if (normalizedAlbum.isNotEmpty() && normalizeMatch(candidate.albumName) == normalizedAlbum) {
            points += 20
        }

        if (durationSeconds > 0 && candidate.durationSeconds > 0) {
            val diff = abs(candidate.durationSeconds - durationSeconds)
            when {
                diff <= 2 -> points += 40
                diff <= 5 -> points += 25
                diff <= 10 -> points += 10
            }
        }

        if (!candidate.syncedLyrics.isNullOrBlank()) {
            points += 50
        }
        return points
    }

    internal fun selectBestCandidate(
        candidates: List<LrcCandidate>,
        queryTitle: String,
        queryArtist: String,
        album: String,
        durationSeconds: Int,
    ): LrcCandidate? {
        if (candidates.isEmpty()) return null
        val normTitle = normalizeMatch(queryTitle)
        val normArtist = normalizeMatch(queryArtist)
        val normAlbum = normalizeMatch(album)

        val scored = candidates.map { candidate ->
            candidate to scoreCandidate(candidate, normTitle, normArtist, normAlbum, durationSeconds)
        }
        val best = scored.maxByOrNull { it.second } ?: return null
        // Require at least title or artist relevance so completely unrelated tracks are rejected
        val bestCandTitle = normalizeMatch(best.first.trackName)
        val bestCandArtist = normalizeMatch(best.first.artistName)
        val titleMatches = normTitle.isNotEmpty() && bestCandTitle.isNotEmpty() &&
            (bestCandTitle == normTitle || bestCandTitle.contains(normTitle) || normTitle.contains(bestCandTitle))
        val artistMatches = normArtist.isEmpty() || (bestCandArtist.isNotEmpty() &&
            (bestCandArtist == normArtist || bestCandArtist.contains(normArtist) || normArtist.contains(bestCandArtist)))
        return if (titleMatches && artistMatches) best.first else null
    }

    private fun parseCandidate(obj: JsonObject): LrcCandidate {
        val trackName = obj.get("trackName")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val artistName = obj.get("artistName")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val albumName = obj.get("albumName")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val duration = obj.get("duration")?.takeIf { !it.isJsonNull }?.runCatching { asDouble.toInt() }?.getOrDefault(0) ?: 0
        val synced = obj.get("syncedLyrics")?.takeIf { !it.isJsonNull }?.asString
        val plain = obj.get("plainLyrics")?.takeIf { !it.isJsonNull }?.asString
        val instrumental = obj.get("instrumental")?.takeIf { !it.isJsonNull }?.runCatching { asBoolean }?.getOrDefault(false) ?: false
        return LrcCandidate(trackName, artistName, albumName, duration, synced, plain, instrumental)
    }

    private fun executeGet(path: String, params: Map<String, String>): String? {
        val urlBuilder = "$LRCLIB_BASE_URL$path".toHttpUrl().newBuilder()
        params.forEach { (k, v) ->
            if (v.isNotBlank()) urlBuilder.addQueryParameter(k, v)
        }
        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        return httpClient.newCall(request).execute().use { response ->
            if (response.code == 404) return@use null
            if (!response.isSuccessful) return@use null
            response.body?.string()
        }
    }

    suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String = "",
        durationSeconds: Int = 0,
    ): LyricsResponse = withContext(Dispatchers.IO) {
        val cleanTitle = cleanTrackTitle(title)
        val cleanArtist = cleanArtist(artist)
        if (cleanTitle.isBlank()) {
            return@withContext LyricsResponse()
        }

        // 1. Exact lookup when title, artist and duration are known
        if (cleanArtist.isNotBlank() && durationSeconds > 0) {
            if (album.isNotBlank()) {
                val exactRaw = runCatching {
                    executeGet(
                        "/get",
                        mapOf(
                            "track_name" to cleanTitle,
                            "artist_name" to cleanArtist,
                            "album_name" to album,
                            "duration" to durationSeconds.toString()
                        )
                    )
                }.getOrNull()
                val exact = exactRaw?.let { runCatching { parseCandidate(JsonParser.parseString(it).asJsonObject) }.getOrNull() }
                if (exact != null && !exact.syncedLyrics.isNullOrBlank()) {
                    return@withContext toLyricsResponse(exact)
                }
            }

            val exactNoAlbumRaw = runCatching {
                executeGet(
                    "/get",
                    mapOf(
                        "track_name" to cleanTitle,
                        "artist_name" to cleanArtist,
                        "duration" to durationSeconds.toString()
                    )
                )
            }.getOrNull()
            val exactNoAlbum = exactNoAlbumRaw?.let { runCatching { parseCandidate(JsonParser.parseString(it).asJsonObject) }.getOrNull() }
            if (exactNoAlbum != null && !exactNoAlbum.syncedLyrics.isNullOrBlank()) {
                return@withContext toLyricsResponse(exactNoAlbum)
            }
        }

        // 2. Search candidates and score locally
        val searchCandidates = fetchSearchCandidates(cleanTitle, cleanArtist).ifEmpty {
            if (title.trim() != cleanTitle) fetchSearchCandidates(title.trim(), cleanArtist) else emptyList()
        }
        val best = selectBestCandidate(searchCandidates, cleanTitle, cleanArtist, album, durationSeconds)
            ?: return@withContext LyricsResponse()
        toLyricsResponse(best)
    }

    private fun fetchSearchCandidates(trackName: String, artistName: String): List<LrcCandidate> {
        val raw = runCatching {
            executeGet(
                "/search",
                mapOf(
                    "track_name" to trackName,
                    "artist_name" to artistName
                )
            )
        }.getOrNull() ?: return emptyList()

        return runCatching {
            val array: JsonArray = JsonParser.parseString(raw).asJsonArray
            array.mapNotNull { elem ->
                if (elem.isJsonObject) parseCandidate(elem.asJsonObject) else null
            }
        }.getOrDefault(emptyList())
    }

    private fun toLyricsResponse(candidate: LrcCandidate): LyricsResponse {
        val synced = parseLrc(candidate.syncedLyrics)
        val plain = parsePlainLyrics(candidate.plainLyrics)
        return LyricsResponse(
            lyrics = synced.ifEmpty { plain },
            synced = synced.isNotEmpty(),
            instrumental = candidate.instrumental
        )
    }
}
