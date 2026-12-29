package com.example.spotifyclone.desktop.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object FullAudioResolver {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private val cacheDir = File(System.getProperty("user.home"), ".sonora_desktop/audio_cache").apply { mkdirs() }

    private fun md5(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        return md.digest(input.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    suspend fun resolveFullStreamUrl(artist: String, title: String): String? = withContext(Dispatchers.IO) {
        val cleanArtist = artist.trim()
        val cleanTitle = title.replace(Regex("""\(.*?\)"""), "").replace(Regex("""\[.*?\]"""), "").trim()
        val cacheKey = md5("${cleanArtist.lowercase()}_${cleanTitle.lowercase()}")
        val cachedM4a = File(cacheDir, "$cacheKey.m4a")
        val cachedMp3 = File(cacheDir, "$cacheKey.mp3")

        // 1. Check local audio cache on disk
        if (cachedM4a.exists() && cachedM4a.length() > 50_000L) {
            return@withContext cachedM4a.toURI().toString()
        }
        if (cachedMp3.exists() && cachedMp3.length() > 50_000L) {
            return@withContext cachedMp3.toURI().toString()
        }

        val cleanQuery = "$cleanArtist $cleanTitle".trim()
        val encodedQuery = runCatching { URLEncoder.encode(cleanQuery, "UTF-8") }.getOrDefault(cleanQuery)

        // 2. Check local Sonora Backend (/api/stream) if running
        try {
            val backendUrl = "http://127.0.0.1:8000/api/stream?q=$encodedQuery"
            val req = Request.Builder()
                .url(backendUrl)
                .header("X-API-Key", System.getenv("SONORA_API_KEY").orEmpty())
                .build()
            val bodyStr = httpClient.newCall(req).execute().use { it.body?.string() }
            if (!bodyStr.isNullOrBlank()) {
                val json = JSONObject(bodyStr)
                val direct = json.optString("directStreamUrl", "")
                val stream = json.optString("streamUrl", "")
                val chosen = direct.ifBlank { stream }
                if (chosen.isNotBlank()) {
                    return@withContext chosen
                }
            }
        } catch (_: Exception) {}

        // 3. Resolve & Download full official track via Python yt_dlp module
        val ytStream = resolveWithPythonYtDlp(cleanArtist, cleanTitle, cachedM4a)
        if (!ytStream.isNullOrBlank()) {
            return@withContext ytStream
        }

        // 4. Try standalone yt-dlp CLI if present
        val cliStream = resolveWithYtDlpCli(cleanArtist, cleanTitle, cachedM4a)
        if (!cliStream.isNullOrBlank()) {
            return@withContext cliStream
        }

        return@withContext null
    }

    private fun resolveWithPythonYtDlp(artist: String, title: String, targetFile: File): String? {
        val query = "$artist $title official audio"
        val pyScript = """
import sys
try:
    import yt_dlp
    out_file = sys.argv[1]
    query_str = sys.argv[2]
    ydl_opts = {
        'format': 'bestaudio[ext=m4a]/140/bestaudio/best',
        'outtmpl': out_file,
        'quiet': True,
        'no_warnings': True,
        'ignoreerrors': True,
        'max_downloads': 1,
        'nocheckcertificate': True,
        'extractor_args': {'youtube': {'player_client': ['android', 'ios', 'mweb']}}
    }
    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        ydl.download(['ytsearch3:' + query_str])
except Exception as e:
    sys.exit(1)
        """.trimIndent()

        return try {
            val pb = ProcessBuilder("python", "-c", pyScript, targetFile.absolutePath, query)
                .redirectErrorStream(true)
            val process = pb.start()
            val finishedInTime = process.waitFor(12, TimeUnit.SECONDS)
            if (!finishedInTime) {
                process.destroyForcibly()
                return null
            }
            if (targetFile.exists() && targetFile.length() > 50_000L) {
                targetFile.toURI().toString()
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun resolveWithYtDlpCli(artist: String, title: String, targetFile: File): String? {
        val query = "ytsearch3:$artist $title official audio"
        return try {
            val pb = ProcessBuilder(
                "yt-dlp",
                "--extractor-args", "youtube:player_client=android,ios,mweb",
                "-f", "bestaudio[ext=m4a]/140/bestaudio/best",
                "-o", targetFile.absolutePath,
                "--ignore-errors",
                "--max-downloads", "1",
                "--quiet",
                "--no-warnings",
                query
            ).redirectErrorStream(true)
            val process = pb.start()
            val finishedInTime = process.waitFor(12, TimeUnit.SECONDS)
            if (!finishedInTime) {
                process.destroyForcibly()
                return null
            }
            if (targetFile.exists() && targetFile.length() > 50_000L) {
                targetFile.toURI().toString()
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }
}
