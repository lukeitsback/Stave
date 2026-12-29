package com.stavemusic.player.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.Spatializer
import android.os.Build
import com.stavemusic.player.diagnostics.AppDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Gestore dello Spatial Audio (Android 13+ Spatializer API) e 3D Spatial Virtualizer.
 */
object SpatialAudioManager {

    enum class SpatialMode(val label: String, val badge: String) {
        NATIVE_SPATIALIZER("Spatial Audio Hardware (Dolby / Binaural)", "SPATIAL AUDIO"),
        VIRTUALIZER_3D("3D Spatial Virtualizer (Stereo Upmix)", "3D SPATIAL"),
        STEREO("Stereo 2.0 Standard", "STEREO")
    }

    data class SpatialState(
        val isHardwareAvailable: Boolean = false,
        val isSpatializerEnabled: Boolean = false,
        val isHeadTrackingAvailable: Boolean = false,
        val spatialMode: SpatialMode = SpatialMode.STEREO
    )

    private val _state = MutableStateFlow(SpatialState())
    val state: StateFlow<SpatialState> = _state.asStateFlow()

    private var spatializer: Spatializer? = null
    private var isInitialized = false

    fun initialize(context: Context) {
        if (isInitialized) return
        val appContext = context.applicationContext
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && am != null) {
            try {
                val sp = am.spatializer
                spatializer = sp
                updateSpatialState()

                sp.addOnSpatializerStateChangedListener(
                    { it.run() },
                    object : Spatializer.OnSpatializerStateChangedListener {
                        override fun onSpatializerAvailableChanged(spatializer: Spatializer, available: Boolean) {
                            updateSpatialState()
                        }

                        override fun onSpatializerEnabledChanged(spatializer: Spatializer, enabled: Boolean) {
                            updateSpatialState()
                        }
                    }
                )
            } catch (e: Exception) {
                AppDiagnostics.log("spatial", "Errore inizializzazione Spatializer API", e)
            }
        } else {
            _state.value = SpatialState(
                isHardwareAvailable = false,
                isSpatializerEnabled = false,
                isHeadTrackingAvailable = false,
                spatialMode = SpatialMode.VIRTUALIZER_3D
            )
        }

        isInitialized = true
    }

    fun updateSpatialState(audioAttributes: AudioAttributes? = null, audioFormat: AudioFormat? = null) {
        val sp = spatializer
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && sp != null) {
            val available = sp.isAvailable
            val enabled = sp.isEnabled
            val headTracking = sp.isHeadTrackerAvailable

            val mode = when {
                enabled -> SpatialMode.NATIVE_SPATIALIZER
                available -> SpatialMode.VIRTUALIZER_3D
                else -> SpatialMode.STEREO
            }

            _state.value = SpatialState(
                isHardwareAvailable = available,
                isSpatializerEnabled = enabled,
                isHeadTrackingAvailable = headTracking,
                spatialMode = mode
            )
        }
    }
}
