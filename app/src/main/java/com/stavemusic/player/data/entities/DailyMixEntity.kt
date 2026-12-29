package com.stavemusic.player.data.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * Entità Room per la persistenza e il caching offline dei Daily Mix con TTL 24h.
 */
@Entity(
    tableName = "daily_mixes",
    indices = [
        Index(value = ["generatedAt"])
    ]
)
data class DailyMixEntity(
    @PrimaryKey
    val id: String,
    val title: String,
    val description: String,
    val coverUrl: String,
    val tracksJson: String,
    val generatedAt: Long = System.currentTimeMillis()
) {
    fun toDomainPlaylist(gson: Gson = Gson()): Playlist {
        val type = object : TypeToken<List<Track>>() {}.type
        val tracks = runCatching {
            gson.fromJson<List<Track>>(tracksJson, type)
        }.getOrNull().orEmpty()
        return Playlist(
            id = id,
            title = title,
            description = description,
            coverUrl = coverUrl,
            trackCount = tracks.size,
            tracks = tracks
        )
    }

    companion object {
        fun fromDomainPlaylist(playlist: Playlist, gson: Gson = Gson(), generatedAt: Long = System.currentTimeMillis()): DailyMixEntity {
            val json = gson.toJson(playlist.tracks)
            return DailyMixEntity(
                id = playlist.id,
                title = playlist.title,
                description = playlist.description,
                coverUrl = playlist.coverUrl,
                tracksJson = json,
                generatedAt = generatedAt
            )
        }
    }
}
