package com.stavemusic.player.playback

import android.content.Context
import android.content.SharedPreferences
import com.stavemusic.player.diagnostics.AppDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.min

/**
 * Gestore del Loudness conforme allo standard AES TD1008 (AESTD1008.1.21-9)
 * e ITU-R BS.1770-5, con supporto per Album Normalization e True-Peak Limiting (-1.0 dBTP).
 */
object LoudnessLimiterManager {
    private const val PREFS_NAME = "stave_loudness_prefs"
    private const val KEY_ENABLED = "loudness_enabled"
    private const val KEY_TARGET = "loudness_target"
    private const val KEY_MODE = "loudness_mode"

    const val DEFAULT_TRUE_PEAK_CEILING_DBTP = -1.0f

    enum class LoudnessTarget(val label: String, val targetLufs: Float, val description: String) {
        AES_TD1008("AES TD1008 (Studio)", -16.0f, "Standard AES per audiofili: massima fedeltà e microdinamica"),
        COMMERCIAL("Streaming Commerciale", -14.0f, "Standard Spotify / YouTube: volume medio più elevato"),
        SPEECH("Parlato / Podcast", -18.0f, "Ottimizzato per dialoghi chiari e contenuti vocali")
    }

    enum class NormalizationMode(val label: String, val description: String) {
        ALBUM("Album Normalization", "Preserva i rapporti dinamici tra le tracce dello stesso album"),
        TRACK("Track Normalization", "Normalizza ogni singolo brano individualmente al target")
    }

    data class LoudnessState(
        val enabled: Boolean = true,
        val target: LoudnessTarget = LoudnessTarget.AES_TD1008,
        val mode: NormalizationMode = NormalizationMode.ALBUM,
        val currentGainDb: Float = 0.0f
    )

    private val _state = MutableStateFlow(LoudnessState())
    val state: StateFlow<LoudnessState> = _state.asStateFlow()

    @Volatile private var lastMeasuredLufs: Float? = null
    @Volatile private var lastAlbumLoudnessLufs: Float? = null
    @Volatile private var lastTruePeakDbTp: Float? = null

    @Volatile
    internal var prefsProviderForTesting: ((Context) -> SharedPreferences)? = null

    private val activeProcessors = java.util.Collections.newSetFromMap(
        java.util.WeakHashMap<GainAudioProcessor, Boolean>()
    )

    /**
     * Genera un'istanza dedicata e isolata di [GainAudioProcessor] per ciascun AudioSink.
     * Previene la corruzione dei buffer PCM da accessi concorrenti multi-player e
     * viene debolmente tracciata per sincronizzare deterministicamente il guadagno LUFS.
     */
    fun createAudioProcessor(): GainAudioProcessor {
        val processor = GainAudioProcessor()
        processor.gainDb = if (_state.value.enabled) _state.value.currentGainDb else 0.0f
        synchronized(activeProcessors) {
            activeProcessors.add(processor)
        }
        return processor
    }

    fun initialize(context: Context) {
        val prefs = getPrefs(context)
        val enabled = prefs.getBoolean(KEY_ENABLED, true)
        val targetName = prefs.getString(KEY_TARGET, LoudnessTarget.AES_TD1008.name)
        val target = LoudnessTarget.entries.firstOrNull { it.name == targetName } ?: LoudnessTarget.AES_TD1008
        val modeName = prefs.getString(KEY_MODE, NormalizationMode.ALBUM.name)
        val mode = NormalizationMode.entries.firstOrNull { it.name == modeName } ?: NormalizationMode.ALBUM

        _state.value = LoudnessState(
            enabled = enabled,
            target = target,
            mode = mode,
            currentGainDb = 0.0f
        )
        applyGainToPipeline(0.0f)
    }

    private fun getPrefs(context: Context): SharedPreferences =
        prefsProviderForTesting?.invoke(context)
            ?: context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun setEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        _state.value = _state.value.copy(enabled = enabled)
        recalculateAndApplyCurrentGain()
    }

    fun setTarget(context: Context, target: LoudnessTarget) {
        getPrefs(context).edit().putString(KEY_TARGET, target.name).apply()
        _state.value = _state.value.copy(target = target)
        recalculateAndApplyCurrentGain()
    }

    fun setMode(context: Context, mode: NormalizationMode) {
        getPrefs(context).edit().putString(KEY_MODE, mode.name).apply()
        _state.value = _state.value.copy(mode = mode)
        recalculateAndApplyCurrentGain()
    }

    /**
     * Calcola il guadagno ottimale in dB applicando la formula AES TD1008:
     * DeltaG = TargetLUFS - MeasuredLUFS
     * Con vincolo True-Peak Limiter: DeltaG <= TruePeakCeiling (-1.0 dBTP) - MeasuredTruePeak
     */
    fun calculateGainOffsetDb(
        measuredLufs: Float?,
        albumLoudnessLufs: Float?,
        truePeakDbTp: Float?,
        target: LoudnessTarget = _state.value.target,
        mode: NormalizationMode = _state.value.mode
    ): Float {
        // Se non specificato, assumiamo un mastering standard tipico di -14 LUFS / -0.5 dBTP
        val effectiveTrackLufs = measuredLufs ?: -14.0f
        val effectiveAlbumLufs = albumLoudnessLufs ?: effectiveTrackLufs
        val effectivePeak = truePeakDbTp ?: -0.5f

        val sourceLufs = if (mode == NormalizationMode.ALBUM) effectiveAlbumLufs else effectiveTrackLufs
        val rawGainDb = target.targetLufs - sourceLufs

        // True-Peak Safety Ceiling a -1.0 dBTP (previene l'inter-sample clipping nei filtri DAC)
        val maxAllowedGainDb = DEFAULT_TRUE_PEAK_CEILING_DBTP - effectivePeak
        return min(rawGainDb, maxAllowedGainDb).coerceIn(-12.0f, 12.0f)
    }

    /**
     * Applica il guadagno calcolato per il brano corrente in riproduzione.
     */
    fun onTrackChanged(
        measuredLufs: Float?,
        albumLoudnessLufs: Float?,
        truePeakDbTp: Float?
    ) {
        lastMeasuredLufs = measuredLufs
        lastAlbumLoudnessLufs = albumLoudnessLufs
        lastTruePeakDbTp = truePeakDbTp
        recalculateAndApplyCurrentGain()
    }

    private fun recalculateAndApplyCurrentGain() {
        val current = _state.value
        if (!current.enabled) {
            _state.value = current.copy(currentGainDb = 0.0f)
            applyGainToPipeline(0.0f)
            return
        }

        val calculatedGain = calculateGainOffsetDb(
            measuredLufs = lastMeasuredLufs,
            albumLoudnessLufs = lastAlbumLoudnessLufs,
            truePeakDbTp = lastTruePeakDbTp,
            target = current.target,
            mode = current.mode,
        )
        _state.value = current.copy(currentGainDb = calculatedGain)
        applyGainToPipeline(calculatedGain)
        AppDiagnostics.log(
            "loudness",
            "AES TD1008 Loudness (Linear PCM Gain): target=${current.target.targetLufs} LUFS, mode=${current.mode.name}, gain=${"%.2f".format(calculatedGain)} dB"
        )
    }

    internal fun resetForTesting() {
        prefsProviderForTesting = null
        lastMeasuredLufs = null
        lastAlbumLoudnessLufs = null
        lastTruePeakDbTp = null
        _state.value = LoudnessState()
        release()
    }

    private fun applyGainToPipeline(gainDb: Float) {
        val targetGain = if (_state.value.enabled) gainDb else 0.0f
        synchronized(activeProcessors) {
            val iterator = activeProcessors.iterator()
            while (iterator.hasNext()) {
                val proc = iterator.next()
                proc.gainDb = targetGain
            }
        }
    }

    fun release() {
        applyGainToPipeline(0.0f)
        synchronized(activeProcessors) {
            activeProcessors.clear()
        }
    }
}
