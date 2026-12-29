package com.stavemusic.player.audio

import android.media.audiofx.PresetReverb
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * Gestore hardware del riverbero ausiliario [PresetReverb] di proprietà di `MusicPlaybackService`.
 *
 * Secondo la documentazione ufficiale Android (`android.media.audiofx.PresetReverb`),
 * `PresetReverb` è un effetto ausiliario di output mix e va istanziato su **audio session 0**
 * (richiede `MODIFY_AUDIO_SETTINGS`), collegando poi il bus send di ExoPlayer tramite
 * `exoPlayer.setAuxEffectInfo(AuxEffectInfo(reverb.id, sendLevel))`.
 */
@OptIn(UnstableApi::class)
class ReverbCoordinator {

    private var presetReverb: PresetReverb? = null
    private var isInitialized: Boolean = false
    private var isEnabled: Boolean = false

    @Synchronized
    fun initialize() {
        if (isInitialized && presetReverb != null) return
        releaseInternal()
        try {
            presetReverb = PresetReverb(0, 0).apply {
                preset = PresetReverb.PRESET_LARGEHALL
                enabled = isEnabled
            }
            isInitialized = true
        } catch (e: Throwable) {
            Log.w(
                "ReverbCoordinator",
                "Hardware PresetReverb non supportato dal DAC/HAL (${e.javaClass.simpleName}: ${e.message})"
            )
            presetReverb = null
            isInitialized = false
        }
    }

    @Synchronized
    fun bindAudioSession(audioSessionId: Int, player: ExoPlayer? = null) {
        if (audioSessionId <= 0 || audioSessionId == C.AUDIO_SESSION_ID_UNSET) return
        if (!isInitialized || presetReverb == null) {
            initialize()
        }
        applyAuxEffectToPlayer(player)
    }

    @Synchronized
    fun setReverbEnabled(enabled: Boolean, player: ExoPlayer? = null) {
        isEnabled = enabled
        if (enabled && presetReverb == null) {
            initialize()
        }
        try {
            presetReverb?.let {
                if (it.enabled != enabled) {
                    it.enabled = enabled
                }
            }
        } catch (e: Throwable) {
            Log.e("ReverbCoordinator", "Errore durante il toggle di PresetReverb", e)
        }
        applyAuxEffectToPlayer(player)
    }

    private fun applyAuxEffectToPlayer(player: ExoPlayer?) {
        if (player == null) return
        val reverb = presetReverb
        val auxEffectInfo = if (isEnabled && reverb != null) {
            AuxEffectInfo(reverb.id, DEFAULT_WET_SEND_LEVEL)
        } else {
            AuxEffectInfo(AuxEffectInfo.NO_AUX_EFFECT_ID, 0f)
        }
        runCatching {
            player.setAuxEffectInfo(auxEffectInfo)
        }.onFailure { e ->
            Log.w("ReverbCoordinator", "setAuxEffectInfo rifiutato dall'HAL: ${e.message}")
        }
    }

    @Synchronized
    fun release(player: ExoPlayer? = null) {
        if (player != null) {
            runCatching {
                player.setAuxEffectInfo(AuxEffectInfo(AuxEffectInfo.NO_AUX_EFFECT_ID, 0f))
            }
        }
        releaseInternal()
        isEnabled = false
    }

    private fun releaseInternal() {
        presetReverb?.let { reverb ->
            runCatching { reverb.enabled = false }
            runCatching { reverb.release() }
        }
        presetReverb = null
        isInitialized = false
    }

    companion object {
        const val DEFAULT_WET_SEND_LEVEL = 0.85f
    }
}
