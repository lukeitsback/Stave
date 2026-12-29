package com.example.spotifyclone.desktop.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class LyricLine(val timestampSeconds: Int, val text: String)

object LyricsService {
    private val client = OkHttpClient()

    /**
     * Fetches synced lyrics from LRCLIB and parses the LRC format.
     */
    suspend fun fetchSyncedLyrics(artist: String, track: String): List<LyricLine> = withContext(Dispatchers.IO) {
        if (artist.isBlank() || track.isBlank()) return@withContext emptyList()
        
        try {
            val url = "https://lrclib.net/api/get".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("artist_name", artist)
                ?.addQueryParameter("track_name", track)
                ?.build() ?: return@withContext emptyList()

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "SonoraDesktop/1.0")
                .build()

            val response = client.newCall(request).execute()
            if (!response.isSuccessful) return@withContext emptyList()
            
            val responseBody = response.body?.string() ?: return@withContext emptyList()
            val json = JSONObject(responseBody)
            
            val syncedLyrics = json.optString("syncedLyrics", "")
            if (syncedLyrics.isNotBlank()) {
                return@withContext parseLrc(syncedLyrics)
            }
        } catch (e: Exception) {
            System.err.println("Failed to fetch lyrics: ${e.message}")
        }
        return@withContext emptyList()
    }

    /**
     * Parses LRC string into a list of LyricLine.
     * LRC format typically looks like: [00:15.30] Example text
     */
    private fun parseLrc(lrcContent: String): List<LyricLine> {
        val lines = mutableListOf<LyricLine>()
        // Regex to match [mm:ss.xx] or [mm:ss]
        val regex = Regex("""\[(\d{2}):(\d{2})(?:\.(\d{2,3}))?]""")
        
        lrcContent.lines().forEach { line ->
            val matchResult = regex.find(line)
            if (matchResult != null) {
                val minutes = matchResult.groupValues[1].toInt()
                val seconds = matchResult.groupValues[2].toInt()
                val totalSeconds = minutes * 60 + seconds
                
                val text = line.replace(regex, "").trim()
                if (text.isNotBlank()) {
                    lines.add(LyricLine(totalSeconds, text))
                }
            }
        }
        return lines.sortedBy { it.timestampSeconds }
    }
}
