package com.stavemusic.player.viewmodel

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.Track
import com.stavemusic.player.playback.AudioQuality
import com.stavemusic.player.playback.MediaControllerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * ViewModel responsible for the active player UI state, position progress,
 * playback speed, audio quality, sleep timer and output audio device routing.
 * Scoped at Activity level to ensure single MediaController binding across Composables.
 */
class PlayerViewModel(
    val mediaControllerManager: MediaControllerManager,
    private val playbackProgressFlow: StateFlow<Int>? = null,
    private val playbackPositionMsFlow: StateFlow<Long>? = null,
    private val externalScope: CoroutineScope? = null,
) : ViewModel() {

    private val ownedScopeJob = SupervisorJob()
    internal val activeScope: CoroutineScope =
        externalScope ?: CoroutineScope(ownedScopeJob + Dispatchers.Main.immediate)

    private val _currentTrack = MutableStateFlow<Track?>(null)
    val currentTrack: StateFlow<Track?> = _currentTrack.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _fallbackPlaybackPositionMs = MutableStateFlow(0L)
    val playbackPositionMs: StateFlow<Long> = playbackPositionMsFlow ?: _fallbackPlaybackPositionMs.asStateFlow()

    private val _fallbackPlaybackProgress = MutableStateFlow(0) // Seconds
    val playbackProgress: StateFlow<Int> = playbackProgressFlow ?: _fallbackPlaybackProgress.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1.0f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    val currentModifierPreset: StateFlow<com.stavemusic.player.audio.ModifierPreset> =
        com.stavemusic.player.playback.PlaybackConnection.currentModifier

    private val _audioQuality = MutableStateFlow(AudioQuality.AUTO)
    val audioQuality: StateFlow<AudioQuality> = _audioQuality.asStateFlow()

    private val _sleepTimerMinutes = MutableStateFlow<Int?>(null)
    val sleepTimerMinutes: StateFlow<Int?> = _sleepTimerMinutes.asStateFlow()

    private val _sleepTimerRemainingMs = MutableStateFlow<Long?>(null)
    val sleepTimerRemainingMs: StateFlow<Long?> = _sleepTimerRemainingMs.asStateFlow()

    private val _sleepTimerEndOfTrack = MutableStateFlow(false)
    val sleepTimerEndOfTrack: StateFlow<Boolean> = _sleepTimerEndOfTrack.asStateFlow()

    private var playerObserverJob: Job? = null
    private var playbackProgressJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var appContext: Context? = null
    private var playbackContext: String = "home"

    // Deduplica della finalizzazione analitica: a fine brano sia STATE_ENDED sia la
    // transizione di media item scattano per la stessa traccia. Senza questa guardia
    // ogni ascolto completato registrerebbe 2 eventi COMPLETE e +2.0 di affinity.
    private var lastFinalizedTrackId: String? = null
    private var lastFinalizedAtMs: Long = 0L

    private fun finalizeTrack(track: Track, positionMs: Long, context: String) {
        if (track.id.isBlank()) return
        val now = SystemClock.elapsedRealtime()
        if (track.id == lastFinalizedTrackId && now - lastFinalizedAtMs < FINALIZE_DEDUP_WINDOW_MS) {
            return
        }
        lastFinalizedTrackId = track.id
        lastFinalizedAtMs = now
        val appCtx = appContext ?: return
        val durationMs = track.durationSeconds * 1000L
        com.stavemusic.player.data.analytics.ListeningMetricsTracker.getInstance(appCtx)
            .onPlaybackEnd(track, positionMs, durationMs, context)
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
            _isPlaying.value = playing
            if (playing) ensurePlaybackProgressLoop() else stopPlaybackProgressLoopIfIdle()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _isBuffering.value = (playbackState == Player.STATE_BUFFERING)
            if (playbackState == Player.STATE_ENDED) {
                if (_sleepTimerEndOfTrack.value) {
                    handleEndOfTrackSleepTimer()
                }
                _currentTrack.value?.let { track ->
                    finalizeTrack(track, track.durationSeconds * 1000L, playbackContext)
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            if (mediaItem == null) {
                _currentTrack.value = null
            }
            if (_sleepTimerEndOfTrack.value && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                handleEndOfTrackSleepTimer()
            }
        }
    }

    private var lastObservedPlayer: Player? = null

    init {
        // Invariante Media3: qualsiasi accesso a MediaController (isPlaying, playbackState,
        // currentPosition) deve avvenire sul Main Looper. activeScope eredita viewModelScope
        // di MusicViewModel quando presente o uno scope proprietario cancellato in release().
        playerObserverJob = activeScope.launch(Dispatchers.Main.immediate) {
            mediaControllerManager.player.collectLatest { player ->
                lastObservedPlayer?.removeListener(playerListener)
                lastObservedPlayer = player
                player?.addListener(playerListener)
                if (player != null) {
                    _isPlaying.value = player.isPlaying
                    _isBuffering.value = (player.playbackState == Player.STATE_BUFFERING)
                    _fallbackPlaybackPositionMs.value = player.currentPosition.coerceAtLeast(0L)
                    _fallbackPlaybackProgress.value = (player.currentPosition.coerceAtLeast(0L) / 1000L).toInt()
                } else {
                    resetPlaybackState()
                }
            }
        }
    }

    fun initContext(context: Context) {
        appContext = context.applicationContext
        _audioQuality.value = AudioQuality.getSelectedQuality(context)
    }

    fun setAudioQuality(quality: AudioQuality) {
        _audioQuality.value = quality
        appContext?.let {
            AudioQuality.setSelectedQuality(it, quality)
            AppDiagnostics.log("audio", "Qualità streaming impostata a: ${quality.label}")
        }
    }

    fun updateCurrentTrack(track: Track?, context: String = "home") {
        val oldTrack = _currentTrack.value
        if (oldTrack != null && oldTrack.id != track?.id) {
            finalizeTrack(oldTrack, playbackPositionMs.value, playbackContext)
        }

        playbackContext = context
        _currentTrack.value = track

        if (track != null && appContext != null) {
            com.stavemusic.player.data.analytics.ListeningMetricsTracker.getInstance(appContext!!)
                .onPlaybackStart(track, playbackContext)
        }
    }

    fun updatePlayingState(playing: Boolean) {
        _isPlaying.value = playing
        if (playing) ensurePlaybackProgressLoop() else stopPlaybackProgressLoopIfIdle()
    }

    fun updateBufferingState(buffering: Boolean) {
        _isBuffering.value = buffering
    }

    fun togglePlayPause() {
        val player = mediaControllerManager.player.value ?: return
        if (player.isPlaying) {
            player.pause()
        } else {
            val isAtEnd = player.playbackState == Player.STATE_ENDED ||
                (player.duration > 0L && player.currentPosition >= player.duration)
            if (isAtEnd) {
                _fallbackPlaybackPositionMs.value = 0L
                _fallbackPlaybackProgress.value = 0
                player.seekTo(0L)
                player.prepare()
            }
            player.play()
        }
    }

    fun seekTo(positionMs: Long) {
        val player = mediaControllerManager.player.value ?: return
        val clamped = positionMs.coerceAtLeast(0L)
        player.seekTo(clamped)
        if (player.playbackState == Player.STATE_ENDED) {
            player.prepare()
        }
        _fallbackPlaybackPositionMs.value = clamped
        _fallbackPlaybackProgress.value = (clamped / 1000L).toInt()
    }

    fun seekRelative(offsetMs: Long) {
        val player = mediaControllerManager.player.value ?: return
        val current = player.currentPosition
        val duration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        val target = (current + offsetMs).coerceIn(0L, duration)
        seekTo(target)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 3.0f)
        _playbackSpeed.value = clamped
        val player = mediaControllerManager.player.value ?: return
        if (player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
            player.playbackParameters = PlaybackParameters(clamped)
        } else {
            AppDiagnostics.log("player", "COMMAND_SET_SPEED_AND_PITCH non disponibile sul player attivo")
        }
    }

    fun setModifierPreset(preset: com.stavemusic.player.audio.ModifierPreset) {
        _playbackSpeed.value = preset.speed
        com.stavemusic.player.playback.PlaybackConnection.setModifierPreset(preset)
    }

    fun setSleepTimer(minutes: Int?, endOfTrack: Boolean = false) {
        _sleepTimerMinutes.value = minutes
        _sleepTimerEndOfTrack.value = endOfTrack
        sleepTimerJob?.cancel()
        _sleepTimerRemainingMs.value = null

        if (endOfTrack) {
            AppDiagnostics.log("player", "Sleep timer attivato: si fermerà al termine del brano attuale")
            return
        }

        if (minutes != null && minutes > 0) {
            val totalDurationMs = minutes * 60 * 1000L
            val targetEndTime = SystemClock.elapsedRealtime() + totalDurationMs

            // Dispatchers.Main.immediate garantisce che player.isPlaying e player.volume
            // (chiamate MediaController) restino sempre sul Main Looper dopo ogni delay().
            sleepTimerJob = activeScope.launch(Dispatchers.Main.immediate) {
                AppDiagnostics.log("player", "Sleep timer attivato per $minutes minuti")
                while (isActive) {
                    val remaining = targetEndTime - SystemClock.elapsedRealtime()
                    if (remaining <= 0L) {
                        break
                    }
                    _sleepTimerRemainingMs.value = remaining

                    // Avvia dissolvenza morbida negli ultimi 4 secondi
                    if (remaining in 1..4000L) {
                        val player = mediaControllerManager.player.value
                        if (player != null && player.isPlaying) {
                            val volumeFactor = (remaining.toFloat() / 4000f).coerceIn(0f, 1f)
                            player.volume = volumeFactor
                        }
                    }
                    delay(500L)
                }

                // Fine timer: pausa e ripristino volume normale
                val player = mediaControllerManager.player.value
                player?.pause()
                player?.volume = 1.0f

                _sleepTimerMinutes.value = null
                _sleepTimerRemainingMs.value = null
                _sleepTimerEndOfTrack.value = false
                AppDiagnostics.log("player", "Sleep timer completato con dissolvenza: musica in pausa")
            }
        }
    }

    private fun handleEndOfTrackSleepTimer() {
        activeScope.launch(Dispatchers.Main.immediate) {
            val player = mediaControllerManager.player.value ?: return@launch
            player.pause()
            _sleepTimerEndOfTrack.value = false
            _sleepTimerMinutes.value = null
            _sleepTimerRemainingMs.value = null
            AppDiagnostics.log("player", "Sleep timer 'Fine brano' completato: riproduzione in pausa")
        }
    }

    fun setAudioOutputDevice(deviceName: String) {
        val context = appContext ?: return
        try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

            if (deviceName == "Questo smartphone") {
                mediaControllerManager.setPreferredAudioDevice(null)
                AppDiagnostics.log("controls", "Audio output reset to default USAGE_MEDIA route")
                return
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && audioManager != null) {
                val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                val targetDevice = devices.firstOrNull {
                    it.isSink && it.productName?.toString() == deviceName
                } ?: devices.firstOrNull { it.productName?.toString() == deviceName }

                if (targetDevice != null) {
                    // Routing multimediale USAGE_MEDIA tramite ExoPlayer.setPreferredAudioDevice
                    // (evita setCommunicationDevice che è riservato a chiamate VoIP/SCO).
                    mediaControllerManager.setPreferredAudioDevice(targetDevice)
                    AppDiagnostics.log("controls", "setPreferredAudioDevice (USAGE_MEDIA): $deviceName (id=${targetDevice.id})")
                }
            }
        } catch (e: Exception) {
            Log.e("PlayerViewModel", "Error routing audio device: ${e.message}")
        }
    }

    private fun ensurePlaybackProgressLoop() {
        if (playbackProgressFlow != null || playbackProgressJob?.isActive == true) return
        playbackProgressJob = activeScope.launch(Dispatchers.Main.immediate) {
            while (isActive) {
                val player = mediaControllerManager.player.value
                if (player != null && player.isPlaying) {
                    val pos = max(0L, player.currentPosition)
                    _fallbackPlaybackPositionMs.value = pos
                    _fallbackPlaybackProgress.value = (pos / 1000L).toInt()
                }
                val isForeground = runCatching {
                    ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                }.getOrDefault(true)
                val intervalMs = if (isForeground) 100L else 1000L
                delay(intervalMs)
            }
        }
    }

    private fun stopPlaybackProgressLoopIfIdle() {
        playbackProgressJob?.cancel()
        playbackProgressJob = null
    }

    fun logFeatureUsed(feature: String, context: Map<String, String> = emptyMap()) {
        val appCtx = appContext ?: return
        com.stavemusic.player.data.analytics.ListeningMetricsTracker.getInstance(appCtx)
            .onFeatureUsed(feature, context)
    }

    fun resetPlaybackState() {
        _currentTrack.value = null
        _isPlaying.value = false
        _isBuffering.value = false
        _fallbackPlaybackPositionMs.value = 0L
        _fallbackPlaybackProgress.value = 0
        playbackProgressJob?.cancel()
        playbackProgressJob = null
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimerMinutes.value = null
        _sleepTimerRemainingMs.value = null
        _sleepTimerEndOfTrack.value = false
    }

    fun release() {
        playerObserverJob?.cancel()
        playerObserverJob = null
        playbackProgressJob?.cancel()
        playbackProgressJob = null
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        if (externalScope == null) {
            ownedScopeJob.cancel()
        }
        lastObservedPlayer?.removeListener(playerListener)
        lastObservedPlayer = null
        mediaControllerManager.player.value?.removeListener(playerListener)
    }

    override fun onCleared() {
        super.onCleared()
        release()
    }

    private companion object {
        const val FINALIZE_DEDUP_WINDOW_MS = 2_000L
    }
}
