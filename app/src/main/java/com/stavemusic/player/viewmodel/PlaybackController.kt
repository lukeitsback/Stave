package com.stavemusic.player.viewmodel

import com.stavemusic.player.model.Track
import kotlinx.coroutines.flow.StateFlow

/** Stable playback boundary used by UI code while MusicViewModel is decomposed incrementally. */
interface PlaybackController {
    val currentTrack: StateFlow<Track?>
    val isPlaying: StateFlow<Boolean>
    val playbackProgress: StateFlow<Int>
    val queue: StateFlow<List<Track>>
    val isShuffle: StateFlow<Boolean>
    val isRepeat: StateFlow<Boolean>

    fun playTrack(track: Track, newQueue: List<Track>? = null)
    fun togglePlayPause()
    fun playNextTrack()
    fun playPreviousTrack()
    fun seekTo(seconds: Int)
    fun toggleShuffle()
    fun toggleRepeat()
    fun addTrackToQueue(track: Track)
    fun removeTrackFromQueue(trackId: String)
    fun clearQueue()
}
