package com.stavemusic.player.core.event

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Global decoupled Event Bus for playback actions, audio session transitions, and UI messaging.
 * Facilitates gradual decoupling of ViewModel sub-modules without tight coupling or multiple MediaControllers.
 */
sealed interface PlaybackAction {
    data class PlayTrack(val trackId: String, val origin: String = "ui") : PlaybackAction
    data object Pause : PlaybackAction
    data object TogglePlayPause : PlaybackAction
    data class SeekTo(val positionMs: Long) : PlaybackAction
    data class AudioSessionBound(val sessionId: Int) : PlaybackAction
    data class ErrorMessage(val message: String) : PlaybackAction
}

object AppEventBus {
    private val _events = MutableSharedFlow<PlaybackAction>(extraBufferCapacity = 64)
    val events: SharedFlow<PlaybackAction> = _events.asSharedFlow()

    fun emit(action: PlaybackAction) {
        _events.tryEmit(action)
    }
}
