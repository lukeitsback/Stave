package com.stavemusic.player.data.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Eventi granulari di riproduzione per l'analisi del comportamento d'ascolto.
 */
@Entity(
    tableName = "listening_events",
    indices = [
        Index(value = ["trackId"]),
        Index(value = ["artistId"]),
        Index(value = ["timestamp"]),
    ]
)
data class ListeningEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val trackId: String,
    val artistId: String,
    val albumId: String,
    val eventType: String, // "PLAY", "SKIP", "COMPLETE", "REPLAY"
    val timestamp: Long = System.currentTimeMillis(),
    val playbackPositionMs: Long = 0L,
    val trackDurationMs: Long = 0L,
    val context: String = "unknown", // "home", "search", "playlist", "artist", "album"
)

/**
 * Punteggio di affinità calcolato per ciascun brano (scoring dinamico da -10 a +10).
 */
@Entity(
    tableName = "track_affinity",
    indices = [
        Index(value = ["score"]),
        Index(value = ["lastPlayedAt"]),
    ]
)
data class TrackAffinityEntity(
    @PrimaryKey
    val trackId: String,
    val artistId: String,
    val albumId: String,
    val score: Float = 0f,
    val playCount: Int = 0,
    val skipCount: Int = 0,
    val completionCount: Int = 0,
    val lastPlayedAt: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * Punteggio di affinità per artista per raccomandazioni cross-album e mix personalizzati.
 */
@Entity(
    tableName = "artist_affinity",
    indices = [
        Index(value = ["score"]),
    ]
)
data class ArtistAffinityEntity(
    @PrimaryKey
    val artistId: String,
    val artistName: String,
    val score: Float = 0f,
    val playCount: Int = 0,
    val skipCount: Int = 0,
    val lastPlayedAt: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
)
