package com.stavemusic.player.model

import androidx.compose.runtime.Immutable

@Immutable
data class TrackListeningStat(
    val track: Track = Track(),
    val playCount: Int = 0,
    val listenedSeconds: Long = 0L,
    val lastPlayedAt: Long = 0L,
)

@Immutable
data class DailyListeningStat(
    val day: String = "",
    val listenedSeconds: Long = 0L,
    val playCount: Int = 0,
)

@Immutable
data class ListeningStatsSnapshot(
    val totalListeningSeconds: Long = 0L,
    val totalPlays: Int = 0,
    val tracks: Map<String, TrackListeningStat> = emptyMap(),
    val days: Map<String, DailyListeningStat> = emptyMap(),
)
