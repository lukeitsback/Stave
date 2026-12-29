package com.stavemusic.player.util

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

class HapticFeedbackManager internal constructor(
    private val context: Context,
    private val vibratorOverride: (() -> Vibrator?)? = null,
) {
    constructor(context: Context) : this(context, null)

    private val vibrator: Vibrator? by lazy {
        vibratorOverride?.let { return@lazy runCatching { it() }.getOrNull() }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vibratorManager?.defaultVibrator ?: (context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Feedback per click/tap leggero (50ms)
     */
    fun onTap() {
        try {
            val vib = vibrator ?: return
            if (!vib.hasVibrator()) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(35, 80))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(35)
            }
        } catch (_: Exception) {}
    }

    /**
     * Feedback per seek rapido (+10s / -10s)
     */
    fun onSeek() {
        try {
            val vib = vibrator ?: return
            if (!vib.hasVibrator()) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(55, 140))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(55)
            }
        } catch (_: Exception) {}
    }

    /**
     * Feedback per cambio brano (Skip Next / Prev con swipe)
     */
    fun onSkip() {
        try {
            val vib = vibrator ?: return
            if (!vib.hasVibrator()) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(80, 200))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(80)
            }
        } catch (_: Exception) {}
    }

    /**
     * Feedback per like / preferiti (doppio impulso burst)
     */
    fun onHeartBurst() {
        try {
            val vib = vibrator ?: return
            if (!vib.hasVibrator()) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val timings = longArrayOf(0, 40, 60, 80)
                val amplitudes = intArrayOf(0, 180, 0, 255)
                vib.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(longArrayOf(0, 40, 60, 80), -1)
            }
        } catch (_: Exception) {}
    }

    /**
     * Feedback per Play / Pause
     */
    fun onPlayPause() {
        onTap()
    }

    fun cancel() {
        try {
            vibrator?.cancel()
        } catch (_: Exception) {}
    }

    companion object {
        @Volatile
        private var instance: HapticFeedbackManager? = null

        fun from(context: Context): HapticFeedbackManager {
            return instance ?: synchronized(this) {
                instance ?: HapticFeedbackManager(context.applicationContext).also { instance = it }
            }
        }
    }
}
