package com.stavemusic.player.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Visual profiles available to the user in Settings.
 * - [IMMERSIVE]: Fluid animated Aurora mesh + breathing pulse + glass surfaces.
 * - [BALANCED]: Static Aurora mesh + glass surfaces (zero continuous CPU/GPU load, battery friendly).
 * - [CLASSIC]: Original high-contrast Obsidian Monolith monochrome aesthetic.
 */
enum class VisualProfile {
    IMMERSIVE,
    BALANCED,
    CLASSIC
}

/**
 * Dynamic multi-color palette extracted from album cover art.
 */
@Immutable
data class AuroraPalette(
    val primary: Color,
    val secondary: Color,
    val ambient: Color,
    val backgroundBase: Color = BackgroundDark,
    val isLightArtwork: Boolean = false,
    val minContrastRatio: Float = 7.0f
) {
    companion object {
        val Default = AuroraPalette(
            primary = StavePlatinum,
            secondary = StaveSurfaceSmokeElevatedDark,
            ambient = StaveSurfaceSmokeDark,
            backgroundBase = StaveBackgroundDark,
            isLightArtwork = false,
            minContrastRatio = 7.0f
        )
    }
}

/**
 * Unified shared UI theme state across Player, MiniPlayer, BottomBar and HomeScreen.
 *
 * Intentionally excludes high-frequency playback flags (e.g. `isPlaying`) so play/pause
 * toggles never trigger full-app recompositions through [LocalVisualThemeState].
 */
@Immutable
data class VisualThemeState(
    val palette: AuroraPalette = AuroraPalette.Default,
    val profile: VisualProfile = VisualProfile.IMMERSIVE,
    val isPowerSaveMode: Boolean = false,
    val reduceMotion: Boolean = false
) {
    /**
     * Whether global theme settings allow continuous Aurora background motion.
     * Suspends when profile is not IMMERSIVE, power save mode is active, or
     * the system requests reduced motion.
     */
    val canAnimateAurora: Boolean
        get() = profile == VisualProfile.IMMERSIVE &&
                !isPowerSaveMode &&
                !reduceMotion

    /**
     * Determines whether continuous Aurora background motion should run for a screen.
     */
    fun shouldAnimateAurora(
        isPlaying: Boolean,
        isPlayerVisible: Boolean = true
    ): Boolean = canAnimateAurora && isPlayerVisible && isPlaying

    /**
     * True if modern glass surfaces and dynamic palette are enabled.
     */
    val effectsEnabled: Boolean
        get() = profile != VisualProfile.CLASSIC
}

val LocalVisualThemeState = staticCompositionLocalOf { VisualThemeState() }
