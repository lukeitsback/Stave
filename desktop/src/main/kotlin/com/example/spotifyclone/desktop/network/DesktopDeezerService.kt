package com.example.spotifyclone.desktop.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import com.example.spotifyclone.desktop.model.DesktopTrack
import com.example.spotifyclone.desktop.model.DesktopArtist
import com.example.spotifyclone.desktop.model.DesktopAlbum
import java.util.concurrent.TimeUnit

object DesktopDeezerService {

    private const val BASE_URL = "https://api.deezer.com"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    suspend fun searchTracks(query: String, limit: Int = 30): List<DesktopTrack> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val encodedQuery = runCatching { URLEncoder.encode(query, "UTF-8") }.getOrDefault(query)
        val url = "$BASE_URL/search?q=$encodedQuery&limit=$limit"
        return@withContext fetchTracks(url)
    }

    suspend fun searchArtists(query: String, limit: Int = 10): List<DesktopArtist> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val encodedQuery = runCatching { URLEncoder.encode(query, "UTF-8") }.getOrDefault(query)
        val url = "$BASE_URL/search/artist?q=$encodedQuery&limit=$limit"
        
        return@withContext try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "SonoraDesktop/1.0")
                .build()
            httpClient.newCall(request).execute().use { response ->
                val json = JSONObject(response.body?.string() ?: "")
                val dataArray = json.optJSONArray("data") ?: return@withContext emptyList()

                val artists = mutableListOf<DesktopArtist>()
                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val id = item.optLong("id", 0L).toString()
                    val name = item.optString("name", "Artista")
                    val picture = item.optString("picture_xl", "").ifBlank { item.optString("picture_big", "") }
                    if (id != "0" && name.isNotBlank()) {
                        artists.add(DesktopArtist(id, name, picture))
                    }
                }
                artists
            }
        } catch (e: Exception) {
            System.err.println("Deezer searchArtists error: ${e.message}")
            emptyList()
        }
    }

    suspend fun searchAlbums(query: String, limit: Int = 15): List<DesktopAlbum> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val encodedQuery = runCatching { URLEncoder.encode(query, "UTF-8") }.getOrDefault(query)
        val url = "$BASE_URL/search/album?q=$encodedQuery&limit=$limit"
        
        return@withContext try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "SonoraDesktop/1.0")
                .build()
            httpClient.newCall(request).execute().use { response ->
                val json = JSONObject(response.body?.string() ?: "")
                val dataArray = json.optJSONArray("data") ?: return@withContext emptyList()

                val albums = mutableListOf<DesktopAlbum>()
                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val id = item.optLong("id", 0L).toString()
                    val title = item.optString("title", "Album")
                    val cover = item.optString("cover_xl", "").ifBlank { item.optString("cover_big", "") }
                    val artistName = item.optJSONObject("artist")?.optString("name", "") ?: ""
                    if (id != "0") {
                        albums.add(DesktopAlbum(id, title, cover, artistName))
                    }
                }
                albums
            }
        } catch (e: Exception) {
            System.err.println("Deezer searchAlbums error: ${e.message}")
            emptyList()
        }
    }

    suspend fun getArtistTopTracks(artistId: String, limit: Int = 15): List<DesktopTrack> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/artist/$artistId/top?limit=$limit"
        return@withContext fetchTracks(url)
    }

    suspend fun getArtistAlbums(artistId: String, limit: Int = 20): List<DesktopAlbum> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/artist/$artistId/albums?limit=$limit"
        return@withContext try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "SonoraDesktop/1.0")
                .build()
            httpClient.newCall(request).execute().use { response ->
                val json = JSONObject(response.body?.string() ?: "")
                val dataArray = json.optJSONArray("data") ?: return@withContext emptyList()

                val albums = mutableListOf<DesktopAlbum>()
                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val id = item.optLong("id", 0L).toString()
                    val title = item.optString("title", "Album")
                    val cover = item.optString("cover_xl", "").ifBlank { item.optString("cover_big", "") }
                    if (id != "0") {
                        albums.add(DesktopAlbum(id, title, cover, ""))
                    }
                }
                albums
            }
        } catch (e: Exception) {
            System.err.println("Deezer getArtistAlbums error: ${e.message}")
            emptyList()
        }
    }

    suspend fun getAlbumTracks(albumId: String): List<DesktopTrack> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/album/$albumId/tracks"
        // Le chiamate album/tracks su Deezer non restituiscono l'oggetto 'album' o la 'cover_xl' dentro ogni traccia,
        // quindi dobbiamo assicurarci di completarle (potremmo scaricare l'album prima, ma fetchTracks() farà del suo meglio).
        // Per semplicità usiamo l'endpoint dell'album completo
        return@withContext try {
            val albumUrl = "$BASE_URL/album/$albumId"
            val request = Request.Builder()
                .url(albumUrl)
                .header("User-Agent", "SonoraDesktop/1.0")
                .build()
            httpClient.newCall(request).execute().use { albumResp ->
                val albumJson = JSONObject(albumResp.body?.string() ?: "")

                val albumTitle = albumJson.optString("title", "Album")
                val coverUrl = albumJson.optString("cover_xl", "").ifBlank { albumJson.optString("cover_big", "") }
                val artistName = albumJson.optJSONObject("artist")?.optString("name", "Artista sconosciuto") ?: "Artista"

                val tracksObj = albumJson.optJSONObject("tracks")
                val dataArray = tracksObj?.optJSONArray("data") ?: return@withContext emptyList()

                val tracks = mutableListOf<DesktopTrack>()
                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i) ?: continue
                    val trackId = item.optLong("id", 0L)
                    val title = item.optString("title", "Brano sconosciuto")
                    val durationSec = item.optInt("duration", 0)
                    val previewUrl = item.optString("preview", "")

                    val trArtistName = item.optJSONObject("artist")?.optString("name") ?: artistName

                    if (previewUrl.isNotBlank() && trackId != 0L) {
                        tracks.add(
                            DesktopTrack(
                                id = "dz_$trackId",
                                title = title,
                                artist = trArtistName,
                                album = albumTitle,
                                coverUrl = coverUrl,
                                durationSeconds = durationSec,
                                streamUrl = previewUrl
                            )
                        )
                    }
                }
                tracks
            }
        } catch (e: Exception) {
            System.err.println("Deezer getAlbumTracks error: ${e.message}")
            emptyList()
        }
    }

    suspend fun getTopCharts(limit: Int = 25): List<DesktopTrack> = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/chart/0/tracks?limit=$limit"
        return@withContext fetchTracks(url)
    }

    private fun fetchTracks(url: String): List<DesktopTrack> {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "SonoraDesktop/1.0")
            .build()

        return try {
            // Read the body inside .use {} so the response/connection is always released,
            // then parse outside (the early returns below are function-level, which is fine).
            val bodyString = httpClient.newCall(request).execute().use { response ->
                response.body?.string()
            } ?: return emptyList()
            val json = JSONObject(bodyString)
            val dataArray = json.optJSONArray("data") ?: return emptyList()

            val tracks = mutableListOf<DesktopTrack>()
            for (i in 0 until dataArray.length()) {
                val item = dataArray.optJSONObject(i) ?: continue
                val trackId = item.optLong("id", 0L)
                val title = item.optString("title", "").ifBlank { "Brano sconosciuto" }
                val durationSec = item.optInt("duration", 0)
                val previewUrl = item.optString("preview", "")

                val artistObj = item.optJSONObject("artist")
                val artistName = artistObj?.optString("name", "Artista sconosciuto") ?: "Artista sconosciuto"
                val artistPicture = artistObj?.optString("picture_big", "") ?: ""

                val albumObj = item.optJSONObject("album")
                val albumTitle = albumObj?.optString("title", "Album") ?: "Album"
                val coverUrl = albumObj?.optString("cover_xl", "")
                    ?.ifBlank { albumObj.optString("cover_big", "") }
                    ?: artistPicture

                if (previewUrl.isNotBlank() && trackId != 0L) {
                    tracks.add(
                        DesktopTrack(
                            id = "dz_$trackId",
                            title = title,
                            artist = artistName,
                            album = albumTitle,
                            coverUrl = coverUrl,
                            durationSeconds = durationSec,
                            streamUrl = previewUrl
                        )
                    )
                }
            }
            tracks
        } catch (e: Exception) {
            System.err.println("DesktopDeezerService error: ${e.message}")
            emptyList()
        }
    }
}
