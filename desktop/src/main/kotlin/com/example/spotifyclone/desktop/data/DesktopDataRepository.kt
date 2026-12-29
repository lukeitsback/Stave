package com.example.spotifyclone.desktop.data

import com.example.spotifyclone.desktop.model.DesktopTrack
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object DesktopDataRepository {

    private val dataFile: File by lazy {
        val userHome = System.getProperty("user.home", "")
        val dir = File(userHome, ".sonora_desktop").also { if (!it.exists()) it.mkdirs() }
        File(dir, "sonora_desktop_data.json")
    }

    val likedTracks = mutableSetOf<DesktopTrack>()
    val playlists = mutableMapOf<String, MutableList<DesktopTrack>>()
    val playlistCovers = mutableMapOf<String, String>()
    val playHistory = mutableListOf<DesktopTrack>()
    val followedArtists = mutableSetOf<String>()
    var totalListenedSeconds: Int = 0
    var isHdStreamingEnabled: Boolean = true
    var isEqEnabled: Boolean = false
    var selectedEqPreset: String = "Normal"
    var eqBandGains: List<Int> = listOf(0, 0, 0, 0, 0)
    var eqBassBoost: Int = 40
    var userName: String = "Guest"

    init {
        loadData()
    }

    @Synchronized
    fun loadData() {
        if (!dataFile.exists() || dataFile.length() == 0L) {
            // Default initial state
            if (playlists.isEmpty()) {
                playlists["Preferiti VIP"] = mutableListOf()
                playlists["Workout Power"] = mutableListOf()
            }
            return
        }
        try {
            val jsonString = dataFile.readText()
            val root = JSONObject(jsonString)

            totalListenedSeconds = root.optInt("totalListenedSeconds", 0)
            isHdStreamingEnabled = root.optBoolean("isHdStreamingEnabled", true)
            isEqEnabled = root.optBoolean("isEqEnabled", false)
            selectedEqPreset = root.optString("selectedEqPreset", "Normal")
            eqBassBoost = root.optInt("eqBassBoost", 40)
            userName = root.optString("userName", "Guest")
            
            val bandsArr = root.optJSONArray("eqBandGains")
            if (bandsArr != null && bandsArr.length() == 5) {
                eqBandGains = List(5) { i -> bandsArr.optInt(i, 0) }
            }

            // Liked tracks
            val likedArr = root.optJSONArray("likedTracks")
            likedTracks.clear()
            if (likedArr != null) {
                for (i in 0 until likedArr.length()) {
                    likedArr.optJSONObject(i)?.let { likedTracks.add(parseTrack(it)) }
                }
            }

            // Playlists
            val plObj = root.optJSONObject("playlists")
            playlists.clear()
            if (plObj != null) {
                for (key in plObj.keys()) {
                    val arr = plObj.optJSONArray(key)
                    val list = mutableListOf<DesktopTrack>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let { list.add(parseTrack(it)) }
                        }
                    }
                    playlists[key] = list
                }
            }
            if (playlists.isEmpty()) {
                playlists["Preferiti VIP"] = mutableListOf()
                playlists["Workout Power"] = mutableListOf()
            }

            // Playlist Covers
            val plCoversObj = root.optJSONObject("playlistCovers")
            playlistCovers.clear()
            if (plCoversObj != null) {
                for (key in plCoversObj.keys()) {
                    playlistCovers[key] = plCoversObj.optString(key)
                }
            }

            // History
            val histArr = root.optJSONArray("playHistory")
            playHistory.clear()
            if (histArr != null) {
                for (i in 0 until histArr.length()) {
                    histArr.optJSONObject(i)?.let { playHistory.add(parseTrack(it)) }
                }
            }

            // Followed Artists
            val artArr = root.optJSONArray("followedArtists")
            followedArtists.clear()
            if (artArr != null) {
                for (i in 0 until artArr.length()) {
                    followedArtists.add(artArr.optString(i))
                }
            }
        } catch (e: Exception) {
            System.err.println("Error loading DesktopDataRepository: ${e.message}")
        }
    }

    @Synchronized
    fun saveData() {
        try {
            val root = JSONObject()
            root.put("totalListenedSeconds", totalListenedSeconds)
            root.put("isHdStreamingEnabled", isHdStreamingEnabled)
            root.put("isEqEnabled", isEqEnabled)
            root.put("selectedEqPreset", selectedEqPreset)
            root.put("eqBassBoost", eqBassBoost)
            root.put("userName", userName)
            val bandsArr = JSONArray()
            eqBandGains.forEach { bandsArr.put(it) }
            root.put("eqBandGains", bandsArr)

            val likedArr = JSONArray()
            likedTracks.forEach { likedArr.put(trackToJson(it)) }
            root.put("likedTracks", likedArr)

            val plObj = JSONObject()
            playlists.forEach { (name, list) ->
                val arr = JSONArray()
                list.forEach { arr.put(trackToJson(it)) }
                plObj.put(name, arr)
            }
            root.put("playlists", plObj)

            val plCoversObj = JSONObject()
            playlistCovers.forEach { (name, coverUrl) ->
                plCoversObj.put(name, coverUrl)
            }
            root.put("playlistCovers", plCoversObj)

            val histArr = JSONArray()
            playHistory.take(100).forEach { histArr.put(trackToJson(it)) }
            root.put("playHistory", histArr)

            val artArr = JSONArray()
            followedArtists.forEach { artArr.put(it) }
            root.put("followedArtists", artArr)

            // Atomic write: serialize to a temp file in the same directory, then move it into
            // place. A crash during writeText() would otherwise leave a truncated/corrupt JSON
            // and the user would lose their whole library on next load.
            val tmp = File(dataFile.parentFile, "sonora_desktop_data.json.tmp")
            tmp.writeText(root.toString(2))
            try {
                Files.move(
                    tmp.toPath(),
                    dataFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Throwable) {
                // ATOMIC_MOVE is not supported on every filesystem; fall back to a plain rename.
                tmp.renameTo(dataFile)
            }
        } catch (e: Exception) {
            System.err.println("Error saving DesktopDataRepository: ${e.message}")
        }
    }

    @Synchronized
    fun toggleLike(track: DesktopTrack): Boolean {
        val exists = likedTracks.any { it.id == track.id || (it.title == track.title && it.artist == track.artist) }
        val updated = if (exists) {
            likedTracks.removeIf { it.id == track.id || (it.title == track.title && it.artist == track.artist) }
            false
        } else {
            likedTracks.add(track.copy(isLiked = true))
            true
        }
        saveData()
        return updated
    }

    @Synchronized
    fun isLiked(track: DesktopTrack): Boolean {
        return likedTracks.any { it.id == track.id || (it.title == track.title && it.artist == track.artist) }
    }

    @Synchronized
    fun addHistory(track: DesktopTrack) {
        playHistory.removeIf { it.id == track.id }
        playHistory.add(0, track)
        if (playHistory.size > 100) {
            playHistory.removeAt(playHistory.size - 1)
        }
        totalListenedSeconds += (track.durationSeconds.takeIf { it > 0 } ?: 210)
        saveData()
    }

    @Synchronized
    fun createPlaylist(name: String) {
        if (name.isNotBlank() && !playlists.containsKey(name)) {
            playlists[name] = mutableListOf()
            saveData()
        }
    }

    @Synchronized
    fun addToPlaylist(playlistName: String, track: DesktopTrack) {
        val list = playlists[playlistName] ?: mutableListOf<DesktopTrack>().also { playlists[playlistName] = it }
        if (list.none { it.id == track.id }) {
            list.add(track)
            saveData()
        }
    }

    @Synchronized
    fun removeFromPlaylist(playlistName: String, track: DesktopTrack) {
        playlists[playlistName]?.removeIf { it.id == track.id }
        saveData()
    }

    @Synchronized
    fun setPlaylistCover(playlistName: String, coverUrl: String) {
        playlistCovers[playlistName] = coverUrl
        saveData()
    }

    @Synchronized
    fun reorderPlaylist(playlistName: String, fromIndex: Int, toIndex: Int) {
        val list = playlists[playlistName] ?: return
        if (fromIndex in list.indices && toIndex in list.indices) {
            val track = list.removeAt(fromIndex)
            list.add(toIndex, track)
            saveData()
        }
    }

    @Synchronized
    fun deletePlaylist(name: String) {
        playlists.remove(name)
        playlistCovers.remove(name)
        saveData()
    }

    @Synchronized
    fun renamePlaylist(oldName: String, newName: String) {
        if (newName.isNotBlank() && oldName != newName && playlists.containsKey(oldName)) {
            val list = playlists.remove(oldName) ?: mutableListOf()
            val cover = playlistCovers.remove(oldName)
            playlists[newName] = list
            if (cover != null) playlistCovers[newName] = cover
            saveData()
        }
    }

    @Synchronized
    fun toggleFollowArtist(artistName: String): Boolean {
        val followed = if (followedArtists.contains(artistName)) {
            followedArtists.remove(artistName)
            false
        } else {
            followedArtists.add(artistName)
            true
        }
        saveData()
        return followed
    }

    private fun trackToJson(t: DesktopTrack): JSONObject {
        val json = JSONObject()
        json.put("id", t.id)
        json.put("title", t.title)
        json.put("artist", t.artist)
        json.put("album", t.album)
        json.put("coverUrl", t.coverUrl)
        json.put("durationSeconds", t.durationSeconds)
        json.put("streamUrl", t.streamUrl)
        json.put("isLiked", t.isLiked)
        return json
    }

    private fun parseTrack(json: JSONObject): DesktopTrack {
        return DesktopTrack(
            id = json.optString("id", ""),
            title = json.optString("title", ""),
            artist = json.optString("artist", ""),
            album = json.optString("album", ""),
            coverUrl = json.optString("coverUrl", ""),
            durationSeconds = json.optInt("durationSeconds", 0),
            streamUrl = json.optString("streamUrl", ""),
            isLiked = json.optBoolean("isLiked", false)
        )
    }
}
