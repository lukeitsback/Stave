package com.stavemusic.player.playback

import android.content.ComponentName
import android.content.Context
import android.media.AudioDeviceInfo
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages the lifecycle of a Media3 [MediaController] bound to [MusicPlaybackService].
 * Provides a reactive [player] StateFlow for ViewModels and UI layers to interact
 * with the active playback session without holding direct static references to ExoPlayer.
 */
open class MediaControllerManager(private val context: Context? = null) {

    private val appContext: Context? = context?.applicationContext
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    private val _player = MutableStateFlow<Player?>(null)
    open val player: StateFlow<Player?> = _player.asStateFlow()

    private val _audioSessionId = MutableStateFlow<Int>(0)
    open val audioSessionId: StateFlow<Int> = _audioSessionId.asStateFlow()

    open fun connect() {
        val ctx = appContext ?: return
        if (mediaController != null || controllerFuture != null) return

        val sessionToken = SessionToken(
            ctx,
            ComponentName(ctx, MusicPlaybackService::class.java)
        )

        val future = MediaController.Builder(ctx, sessionToken)
            .buildAsync()
        controllerFuture = future

        future.addListener({
            try {
                val controller = future.get()
                mediaController = controller
                _player.value = controller
                AppDiagnostics.log("media", "MediaController collegato con successo alla sessione")
                requestAudioSessionId()
            } catch (e: Exception) {
                AppDiagnostics.log("media", "Errore connessione MediaController: ${e.message}", e)
                controllerFuture = null
            }
        }, ContextCompat.getMainExecutor(ctx))
    }

    fun requestAudioSessionId() {
        val controller = mediaController ?: return
        val command = SessionCommand(MusicPlaybackService.COMMAND_GET_AUDIO_SESSION_ID, Bundle.EMPTY)
        val resultFuture = controller.sendCustomCommand(command, Bundle.EMPTY)
        val executor = appContext?.let { ContextCompat.getMainExecutor(it) } ?: MoreExecutors.directExecutor()
        resultFuture.addListener({
            try {
                val result = resultFuture.get()
                val sessionId = result.extras.getInt("audio_session_id", 0)
                if (sessionId != 0) {
                    _audioSessionId.value = sessionId
                }
            } catch (e: Exception) {
                AppDiagnostics.log("media", "Impossibile recuperare audioSessionId: ${e.message}")
            }
        }, executor)
    }

    fun setPreferredAudioDevice(device: AudioDeviceInfo?) {
        val controller = mediaController ?: return
        val bundle = Bundle().apply {
            putInt("device_id", device?.id ?: -1)
        }
        val command = SessionCommand(MusicPlaybackService.COMMAND_SET_AUDIO_DEVICE, bundle)
        controller.sendCustomCommand(command, bundle)
    }

    fun resetPlayback() {
        val controller = mediaController ?: return
        runCatching {
            controller.pause()
            controller.clearMediaItems()
            controller.stop()
        }
        val command = SessionCommand(MusicPlaybackService.COMMAND_RESET_PLAYBACK, Bundle.EMPTY)
        controller.sendCustomCommand(command, Bundle.EMPTY)
    }

    fun release() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        mediaController = null
        _player.value = null
    }
}
