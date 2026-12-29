package com.stavemusic.player.audiofx

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.viewmodel.EqualizerUiState
import java.util.concurrent.atomic.AtomicInteger

/**
 * Thread-safe controller for native audio effects (Equalizer, BassBoost, Virtualizer).
 * Manages C++ native AudioFX handles attached to ExoPlayer audio session IDs,
 * ensuring clean releases and preventing memory leaks or dead object exceptions in audioserver.
 */
@Suppress("DEPRECATION")
@OptIn(UnstableApi::class)
class AudioFxSessionController {
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private val currentSessionId = AtomicInteger(C.AUDIO_SESSION_ID_UNSET)

    @Synchronized
    fun attachSession(sessionId: Int, state: EqualizerUiState) {
        if (sessionId <= 0 || sessionId == C.AUDIO_SESSION_ID_UNSET) {
            releaseNativeEffects()
            return
        }

        if (sessionId == currentSessionId.get()) {
            applyState(state)
            return
        }

        releaseNativeEffects()
        currentSessionId.set(sessionId)

        // 1. Inizializzazione isolata Equalizer hardware
        runCatching {
            equalizer = Equalizer(0, sessionId).apply {
                enabled = state.enabled
            }
            AppDiagnostics.log("dsp", "Equalizer hardware agganciato con successo: ID $sessionId")
        }.onFailure { error ->
            AppDiagnostics.log("dsp", "Equalizer non supportato per sessione $sessionId: ${error.message}", error)
            equalizer = null
        }

        // 2. Inizializzazione isolata BassBoost hardware
        runCatching {
            bassBoost = BassBoost(0, sessionId).apply {
                enabled = state.enabled
            }
            AppDiagnostics.log("dsp", "BassBoost hardware agganciato con successo: ID $sessionId")
        }.onFailure { error ->
            AppDiagnostics.log("dsp", "BassBoost non supportato per sessione $sessionId: ${error.message}", error)
            bassBoost = null
        }

        // 3. Inizializzazione isolata Virtualizer hardware
        runCatching {
            virtualizer = Virtualizer(0, sessionId).apply {
                enabled = state.enabled
            }
            AppDiagnostics.log("dsp", "Virtualizer hardware agganciato con successo: ID $sessionId")
        }.onFailure { error ->
            AppDiagnostics.log("dsp", "Virtualizer non supportato per sessione $sessionId: ${error.message}", error)
            virtualizer = null
        }

        applyState(state)
    }

    @Synchronized
    fun applyState(state: EqualizerUiState) {
        // Equalizer: applicazione protetta isolata
        equalizer?.let { eq ->
            runCatching {
                eq.enabled = state.enabled
                if (state.enabled && eq.numberOfBands > 0) {
                    val bandRange = eq.bandLevelRange
                    val minMB = bandRange[0]
                    val maxMB = bandRange[1]
                    state.bandGainsDb.forEachIndexed { i, gainDb ->
                        if (i < eq.numberOfBands) {
                            val levelMB = (gainDb * 100).coerceIn(minMB.toInt(), maxMB.toInt()).toShort()
                            eq.setBandLevel(i.toShort(), levelMB)
                        }
                    }
                }
            }.onFailure { error ->
                AppDiagnostics.log("dsp", "Errore configurazione Equalizer: ${error.message}", error)
            }
        }

        // BassBoost: applicazione protetta isolata
        bassBoost?.let { bb ->
            runCatching {
                bb.enabled = state.enabled
                if (state.enabled && bb.strengthSupported) {
                    val strengthMB = ((state.bassBoostStrength / 100f) * 1000f).toInt().toShort()
                    bb.setStrength(strengthMB)
                }
            }.onFailure { error ->
                AppDiagnostics.log("dsp", "Errore configurazione BassBoost: ${error.message}", error)
            }
        }

        // Virtualizer: applicazione protetta isolata
        virtualizer?.let { virt ->
            runCatching {
                virt.enabled = state.enabled
                if (state.enabled && virt.strengthSupported) {
                    val strengthMB = ((state.virtualizerStrength / 100f) * 1000f).toInt().toShort()
                    virt.setStrength(strengthMB)
                }
            }.onFailure { error ->
                AppDiagnostics.log("dsp", "Errore configurazione Virtualizer: ${error.message}", error)
            }
        }
    }

    @Synchronized
    fun releaseNativeEffects() {
        currentSessionId.set(C.AUDIO_SESSION_ID_UNSET)
        equalizer?.let { eq ->
            runCatching { eq.enabled = false }
            runCatching { eq.release() }
        }
        bassBoost?.let { bb ->
            runCatching { bb.enabled = false }
            runCatching { bb.release() }
        }
        virtualizer?.let { virt ->
            runCatching { virt.enabled = false }
            runCatching { virt.release() }
        }
        equalizer = null
        bassBoost = null
        virtualizer = null
    }

    fun getAttachedSessionId(): Int = currentSessionId.get()
}
