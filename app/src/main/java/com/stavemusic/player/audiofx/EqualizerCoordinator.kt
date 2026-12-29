package com.stavemusic.player.audiofx

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.stavemusic.player.viewmodel.EqualizerUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Suppress("DEPRECATION")
@OptIn(UnstableApi::class)
class EqualizerCoordinator(
    private val scope: CoroutineScope,
    private val onSavePreferences: (enabled: Boolean, preset: String, gains: String, bass: Int, virtualizer: Int) -> Unit,
    private val canUseEqualizer: () -> Boolean = { true },
    private val attachHardwareLocally: Boolean = true,
    private val onStateChanged: ((EqualizerUiState) -> Unit)? = null,
    private val audioFxController: AudioFxSessionController = AudioFxSessionController(),
) {
    private var equalizerPersistJob: Job? = null
    @Volatile
    private var lastBoundSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    private val _equalizerState = MutableStateFlow(EqualizerUiState())
    val equalizerState: StateFlow<EqualizerUiState> = _equalizerState.asStateFlow()

    fun loadInitialSettings(
        enabled: Boolean,
        preset: String,
        gains: List<Int>,
        bass: Int,
        virtualizer: Int,
    ) {
        val effectiveEnabled = enabled && canUseEqualizer()
        _equalizerState.value = EqualizerUiState(
            enabled = effectiveEnabled,
            selectedPresetName = preset,
            bandGainsDb = gains,
            bassBoostStrength = bass,
            virtualizerStrength = virtualizer,
        )
        applyEqualizerSettingsToHardware()
    }

    /**
     * Applica uno stato completo proveniente dal livello UI/ViewModel al coordinatore
     * proprietario dei DSP hardware in [MusicPlaybackService], ri-verificando sempre
     * il gate di entitlement Pro (`AGENTS.md` #2).
     */
    fun applyExternalState(state: EqualizerUiState) {
        val allowed = canUseEqualizer()
        val effectiveState = if (state.enabled && !allowed) {
            state.copy(enabled = false)
        } else {
            state
        }
        _equalizerState.value = effectiveState
        applyEqualizerSettingsToHardware(notifyExternalListener = false)
    }

    fun toggleEqualizer(enabled: Boolean) {
        // Il gate Pro vive qui, non solo nella UI: l'equalizer hardware non si
        // attiva senza entitlement anche se il toggle viene forzato.
        if (enabled && !canUseEqualizer()) {
            _equalizerState.update { it.copy(enabled = false) }
            applyEqualizerSettingsToHardware()
            return
        }
        _equalizerState.update { it.copy(enabled = enabled) }
        applyEqualizerSettingsToHardware()
        scheduleEqualizerSettingsSave()
    }

    fun selectEqualizerPreset(presetName: String) {
        val preset = _equalizerState.value.presets.firstOrNull { it.name == presetName } ?: return
        _equalizerState.update {
            it.copy(
                selectedPresetName = presetName,
                bandGainsDb = preset.bandGains,
                bassBoostStrength = preset.bassBoost,
                virtualizerStrength = preset.virtualizer,
            )
        }
        applyEqualizerSettingsToHardware()
        scheduleEqualizerSettingsSave()
    }

    fun setEqualizerBandGain(bandIndex: Int, gainDb: Int) {
        val currentGains = _equalizerState.value.bandGainsDb.toMutableList()
        if (bandIndex in currentGains.indices) {
            currentGains[bandIndex] = gainDb.coerceIn(-12, 12)
            _equalizerState.update {
                it.copy(
                    selectedPresetName = "Custom",
                    bandGainsDb = currentGains,
                )
            }
            applyEqualizerSettingsToHardware()
            scheduleEqualizerSettingsSave()
        }
    }

    fun setEqualizerBassBoost(strength: Int) {
        val clampedStrength = strength.coerceIn(0, 100)
        _equalizerState.update {
            it.copy(
                selectedPresetName = "Custom",
                bassBoostStrength = clampedStrength,
            )
        }
        applyEqualizerSettingsToHardware()
        scheduleEqualizerSettingsSave()
    }

    fun setEqualizerVirtualizer(strength: Int) {
        val clampedStrength = strength.coerceIn(0, 100)
        _equalizerState.update {
            it.copy(
                selectedPresetName = "Custom",
                virtualizerStrength = clampedStrength,
            )
        }
        applyEqualizerSettingsToHardware()
        scheduleEqualizerSettingsSave()
    }

    fun resetToFlat() {
        _equalizerState.update {
            it.copy(
                selectedPresetName = "Flat",
                bandGainsDb = listOf(0, 0, 0, 0, 0),
                bassBoostStrength = 0,
                virtualizerStrength = 0,
            )
        }
        applyEqualizerSettingsToHardware()
        scheduleEqualizerSettingsSave()
    }

    fun setupEqualizerEffects(audioSessionId: Int) {
        if (audioSessionId > 0 && audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
            lastBoundSessionId = audioSessionId
        }
        if (!attachHardwareLocally) return

        val allowed = canUseEqualizer()
        if (!allowed) {
            if (_equalizerState.value.enabled) {
                _equalizerState.update { it.copy(enabled = false) }
            }
            audioFxController.releaseNativeEffects()
            return
        }

        if (audioSessionId > 0 && audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
            audioFxController.attachSession(audioSessionId, _equalizerState.value)
        }
    }

    internal fun getAttachedHardwareSessionId(): Int = audioFxController.getAttachedSessionId()

    private fun applyEqualizerSettingsToHardware(notifyExternalListener: Boolean = true) {
        val allowed = canUseEqualizer()
        if (!allowed && _equalizerState.value.enabled) {
            _equalizerState.update { it.copy(enabled = false) }
        }
        val state = _equalizerState.value
        if (notifyExternalListener) {
            onStateChanged?.invoke(state)
        }
        if (!attachHardwareLocally) return

        if (!allowed) {
            audioFxController.releaseNativeEffects()
            return
        }

        val sessionId = lastBoundSessionId
        if (audioFxController.getAttachedSessionId() == C.AUDIO_SESSION_ID_UNSET &&
            sessionId > 0 && sessionId != C.AUDIO_SESSION_ID_UNSET
        ) {
            audioFxController.attachSession(sessionId, state)
        } else {
            audioFxController.applyState(state)
        }
    }

    private fun scheduleEqualizerSettingsSave() {
        equalizerPersistJob?.cancel()
        equalizerPersistJob = scope.launch {
            delay(350L)
            val state = _equalizerState.value
            onSavePreferences(
                state.enabled,
                state.selectedPresetName,
                state.bandGainsDb.joinToString(","),
                state.bassBoostStrength,
                state.virtualizerStrength,
            )
        }
    }

    fun release() {
        equalizerPersistJob?.cancel()
        if (attachHardwareLocally) {
            audioFxController.releaseNativeEffects()
        }
        lastBoundSessionId = C.AUDIO_SESSION_ID_UNSET
    }
}
