package com.stavemusic.player.ui.util

import android.content.Context
import android.os.PowerManager
import android.provider.Settings

/**
 * Manages detection of system battery saver, animator scale, and accessibility motion preferences.
 */
object MotionPreferenceManager {

    /**
     * Checks if the device is currently in Power Save mode.
     */
    fun isPowerSaveMode(context: Context): Boolean {
        return runCatching {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            powerManager?.isPowerSaveMode ?: false
        }.getOrDefault(false)
    }

    /**
     * Checks if the system or user has disabled animations or requested reduced motion.
     */
    fun isReducedMotionRequested(context: Context): Boolean {
        return runCatching {
            val resolver = context.contentResolver
            val animatorScale = Settings.Global.getFloat(
                resolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f
            )
            val transitionScale = Settings.Global.getFloat(
                resolver,
                Settings.Global.TRANSITION_ANIMATION_SCALE,
                1.0f
            )
            animatorScale == 0f || transitionScale == 0f
        }.getOrDefault(false)
    }
}
