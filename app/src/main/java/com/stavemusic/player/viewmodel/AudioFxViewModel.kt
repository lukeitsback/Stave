package com.stavemusic.player.viewmodel

import androidx.lifecycle.ViewModel
import com.stavemusic.player.audiofx.EqualizerCoordinator
import com.stavemusic.player.playback.MediaControllerManager
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/**
 * Data class representing frequency band configuration and limits.
 */
data class BandInfo(
    val index: Int,
    val centerFreqHz: Int,
    val minLevelMb: Int = -1200,
    val maxLevelMb: Int = 1200
)

/**
 * Lightweight, zero-coroutine StateFlow adapter that derives reactive values
 * from a parent StateFlow synchronously without requiring a CoroutineScope or Main Looper.
 * This guarantees safe execution in both Android runtime and JVM unit tests.
 */
internal class DerivedStateFlow<T>(
    private val source: StateFlow<*>,
    private val mapper: () -> T
) : StateFlow<T> {
    override val value: T get() = mapper()
    override val replayCache: List<T> get() = listOf(value)
    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        var hasLast = false
        var lastValue: Any? = null
        source.collect {
            val next = mapper()
            if (!hasLast || next != lastValue) {
                hasLast = true
                lastValue = next
                collector.emit(next)
            }
        }
    }
}

/**
 * ViewModel responsible for hardware DSP audio effects:
 * - 5-band Graphic Equalizer (-12 dB to +12 dB / -1200 mB to +1200 mB)
 * - Music presets (Rock, Pop, Jazz, Flat, Bass Boost, etc.)
 * - Bass Boost (0 - 100 / 0.0f - 1.0f)
 * - 3D Spatial Virtualizer (0 - 100 / 0.0f - 1.0f)
 * - Hardware AudioSessionId binding
 *
 * Implements the Strangler Fig pattern to decouple audio FX logic from MusicViewModel.
 */
class AudioFxViewModel(
    val equalizerCoordinator: EqualizerCoordinator,
    val mediaControllerManager: MediaControllerManager? = null
) : ViewModel() {

    /**
     * Standard 5-band frequencies for Sonora hardware DSP.
     */
    val availableBands: List<BandInfo> = listOf(
        BandInfo(index = 0, centerFreqHz = 60, minLevelMb = -1200, maxLevelMb = 1200),
        BandInfo(index = 1, centerFreqHz = 230, minLevelMb = -1200, maxLevelMb = 1200),
        BandInfo(index = 2, centerFreqHz = 910, minLevelMb = -1200, maxLevelMb = 1200),
        BandInfo(index = 3, centerFreqHz = 3600, minLevelMb = -1200, maxLevelMb = 1200),
        BandInfo(index = 4, centerFreqHz = 14000, minLevelMb = -1200, maxLevelMb = 1200)
    )

    /**
     * List of musical presets available in EqualizerCoordinator.
     */
    val presets: List<EqualizerPreset>
        get() = equalizerCoordinator.equalizerState.value.presets

    /**
     * Full reactive state of the equalizer for backward compatibility with UI dialogs and legacy tests.
     */
    val equalizerState: StateFlow<EqualizerUiState> = equalizerCoordinator.equalizerState

    /**
     * StateFlow indicating whether the hardware equalizer is active.
     */
    val eqEnabled: StateFlow<Boolean> = DerivedStateFlow(equalizerCoordinator.equalizerState) {
        equalizerCoordinator.equalizerState.value.enabled
    }

    /**
     * StateFlow of band levels in millibels (key: band index 0..4, value: level in mB, e.g. -1200 to +1200).
     */
    val bandLevels: StateFlow<Map<Int, Int>> = DerivedStateFlow(equalizerCoordinator.equalizerState) {
        equalizerCoordinator.equalizerState.value.bandGainsDb.mapIndexed { index, gainDb ->
            index to (gainDb * 100)
        }.toMap()
    }

    /**
     * StateFlow of currently selected preset name (e.g. "Flat", "Rock", "Custom").
     */
    val presetName: StateFlow<String> = DerivedStateFlow(equalizerCoordinator.equalizerState) {
        equalizerCoordinator.equalizerState.value.selectedPresetName
    }

    /**
     * StateFlow of bass boost strength (0.0f to 100.0f).
     */
    val bassBoost: StateFlow<Float> = DerivedStateFlow(equalizerCoordinator.equalizerState) {
        equalizerCoordinator.equalizerState.value.bassBoostStrength.toFloat()
    }

    /**
     * StateFlow of virtualizer strength (0.0f to 100.0f).
     */
    val virtualizer: StateFlow<Float> = DerivedStateFlow(equalizerCoordinator.equalizerState) {
        equalizerCoordinator.equalizerState.value.virtualizerStrength.toFloat()
    }

    /**
     * Enable or disable the equalizer.
     */
    fun setEqualizerEnabled(enabled: Boolean) {
        equalizerCoordinator.toggleEqualizer(enabled)
    }

    /**
     * Backward-compatible alias for setEqualizerEnabled.
     */
    fun toggleEqualizer(enabled: Boolean) {
        setEqualizerEnabled(enabled)
    }

    /**
     * Set the level of a specific band in millibels (-1200 to +1200 mB) or decibels (-12 to +12 dB).
     * Preserves legacy contract for direct dB inputs while accepting hardware millibel values.
     */
    fun setBandLevel(band: Int, levelMb: Int) {
        val gainDb = if (levelMb in -12..12) levelMb else (levelMb / 100).coerceIn(-12, 12)
        equalizerCoordinator.setEqualizerBandGain(band, gainDb)
    }

    /**
     * Backward-compatible method to set band gain in decibels (-12 dB to +12 dB).
     */
    fun setBandGain(bandIndex: Int, gainDb: Int) {
        equalizerCoordinator.setEqualizerBandGain(bandIndex, gainDb)
    }

    /**
     * Apply a predefined musical preset by name.
     */
    fun applyPreset(presetName: String) {
        equalizerCoordinator.selectEqualizerPreset(presetName)
    }

    /**
     * Backward-compatible alias for applyPreset.
     */
    fun selectPreset(presetName: String) {
        applyPreset(presetName)
    }

    /**
     * Set bass boost strength accepting either normalized (0.0f - 1.0f) or direct (0.0f - 100.0f).
     */
    fun setBassBoost(strength: Float) {
        val intStrength = if (strength in 0.0f..1.0f && strength != 0.0f) {
            (strength * 100f).roundToInt()
        } else {
            strength.roundToInt().coerceIn(0, 100)
        }
        equalizerCoordinator.setEqualizerBassBoost(intStrength)
    }

    /**
     * Backward-compatible method to set bass boost strength as Int (0 - 100).
     */
    fun setBassBoost(strength: Int) {
        equalizerCoordinator.setEqualizerBassBoost(strength)
    }

    /**
     * Set virtualizer strength accepting either normalized (0.0f - 1.0f) or direct (0.0f - 100.0f).
     */
    fun setVirtualizer(strength: Float) {
        val intStrength = if (strength in 0.0f..1.0f && strength != 0.0f) {
            (strength * 100f).roundToInt()
        } else {
            strength.roundToInt().coerceIn(0, 100)
        }
        equalizerCoordinator.setEqualizerVirtualizer(intStrength)
    }

    /**
     * Backward-compatible method to set virtualizer strength as Int (0 - 100).
     */
    fun setVirtualizer(strength: Int) {
        equalizerCoordinator.setEqualizerVirtualizer(strength)
    }

    /**
     * Reset all equalizer bands and effects to Flat (0 dB, 0% boost, 0% virtualizer).
     */
    fun resetToFlat() {
        equalizerCoordinator.resetToFlat()
    }

    /**
     * Bind native DSP hardware effects to the active audio session ID from ExoPlayer.
     */
    fun onAudioSessionIdChanged(audioSessionId: Int) {
        equalizerCoordinator.setupEqualizerEffects(audioSessionId)
    }

    /**
     * Release DSP effects and cancel pending persistence jobs.
     */
    fun release() {
        equalizerCoordinator.release()
    }
}
