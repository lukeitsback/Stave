package com.stavemusic.player.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// ==========================================
// Stave Obsidian Monolith × Apple Music Spec — Canonical Tokens
// ==========================================

// --- Dark Theme (Obsidian Monolith) ---
val StaveBackgroundDark = Color(0xFF121414)
val StaveSurfaceSmokeLowDark = Color(0xFF181919)
val StaveSurfaceSmokeDark = Color(0xFF1F201F)
val StaveSurfaceSmokeElevatedDark = Color(0xFF2A2A29)
val StaveAccentDark = Color(0xFFFFFFFF)
val StaveOnAccentDark = Color(0xFF121414)
val StavePlatinum = Color(0xFFE4E2E0)
val StaveTextHeroDark = Color(0xFFFFFFFF)
val StaveTextPrimaryDark = StavePlatinum
val StaveTextSecondaryDark = Color(0x99E4E2E0) // #E4E2E0 @ 60%
val StaveTextTertiaryDark = Color(0x66E4E2E0)  // #E4E2E0 @ 40%
val StaveDisabledBgDark = Color(0xFF2A2A29)    // DESIGN.md v2.1.0 opaque disabled bg
val StaveDisabledFgDark = Color(0xFFA3A2A0)    // DESIGN.md v2.1.0 opaque disabled fg (5.63:1)
val StaveHairlineDark = Color(0x14FFFFFF)      // #FFFFFF @ 8%
val StaveHairlineStrongDark = Color(0x24FFFFFF)// #FFFFFF @ 14%
val StaveDestructiveDark = Color(0xFFFF453A)
val StaveDockBackgroundDark = Color(0xF0121414) // #121414 @ 94%

// --- Light Theme (Editorial High-Contrast Monochrome) ---
val StaveBackgroundLight = Color(0xFFEEF0F5)
val StaveSurfaceSmokeLowLight = Color(0xFFF6F7FA)
val StaveSurfaceSmokeLight = Color(0xFFFFFFFF)
val StaveSurfaceSmokeElevatedLight = Color(0xFFE2E5EC)
val StaveAccentLight = Color(0xFF121414)
val StaveOnAccentLight = Color(0xFFFFFFFF)
val StaveTextHeroLight = Color(0xFF121414)
val StaveTextPrimaryLight = Color(0xFF121414)
val StaveTextSecondaryLight = Color(0x99121414) // #121414 @ 60%
val StaveTextTertiaryLight = Color(0x66121414)  // #121414 @ 40%
val StaveDisabledBgLight = Color(0xFFE2E5EC)    // DESIGN.md v2.1.0 opaque disabled bg
val StaveDisabledFgLight = Color(0xFF52565E)    // DESIGN.md v2.1.0 opaque disabled fg (5.84:1)
val StaveHairlineLight = Color(0x14121414)      // #121414 @ 8%
val StaveHairlineStrongLight = Color(0x24121414)// #121414 @ 14%
val StaveDestructiveLight = Color(0xFFD70015)
val StaveDockBackgroundLight = Color(0xF0EEF0F5) // #EEF0F5 @ 94%

/**
 * Semantic extended color palette for Stave Obsidian Monolith (Dark & Light).
 * Access via [StaveTheme.colors] or [LocalStaveColors.current].
 */
@Immutable
data class StaveExtendedColors(
    val isDark: Boolean,
    val background: Color,
    val surfaceSmokeLow: Color,
    val surfaceSmoke: Color,
    val surfaceSmokeElevated: Color,
    val accentPrimary: Color,
    val onAccentPrimary: Color,
    val textHero: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val disabledContainer: Color,
    val disabledContent: Color,
    val hairline: Color,
    val hairlineStrong: Color,
    val destructive: Color,
    val scrim: Color,
    val dockBackground: Color,
)

val DarkStaveExtendedColors = StaveExtendedColors(
    isDark = true,
    background = StaveBackgroundDark,
    surfaceSmokeLow = StaveSurfaceSmokeLowDark,
    surfaceSmoke = StaveSurfaceSmokeDark,
    surfaceSmokeElevated = StaveSurfaceSmokeElevatedDark,
    accentPrimary = StaveAccentDark,
    onAccentPrimary = StaveOnAccentDark,
    textHero = StaveTextHeroDark,
    textPrimary = StaveTextPrimaryDark,
    textSecondary = StaveTextSecondaryDark,
    textTertiary = StaveTextTertiaryDark,
    disabledContainer = StaveDisabledBgDark,
    disabledContent = StaveDisabledFgDark,
    hairline = StaveHairlineDark,
    hairlineStrong = StaveHairlineStrongDark,
    destructive = StaveDestructiveDark,
    scrim = Color.Black.copy(alpha = 0.60f),
    dockBackground = StaveDockBackgroundDark,
)

val LightStaveExtendedColors = StaveExtendedColors(
    isDark = false,
    background = StaveBackgroundLight,
    surfaceSmokeLow = StaveSurfaceSmokeLowLight,
    surfaceSmoke = StaveSurfaceSmokeLight,
    surfaceSmokeElevated = StaveSurfaceSmokeElevatedLight,
    accentPrimary = StaveAccentLight,
    onAccentPrimary = StaveOnAccentLight,
    textHero = StaveTextHeroLight,
    textPrimary = StaveTextPrimaryLight,
    textSecondary = StaveTextSecondaryLight,
    textTertiary = StaveTextTertiaryLight,
    disabledContainer = StaveDisabledBgLight,
    disabledContent = StaveDisabledFgLight,
    hairline = StaveHairlineLight,
    hairlineStrong = StaveHairlineStrongLight,
    destructive = StaveDestructiveLight,
    scrim = Color.Black.copy(alpha = 0.45f),
    dockBackground = StaveDockBackgroundLight,
)

val LocalStaveColors = staticCompositionLocalOf { DarkStaveExtendedColors }

// ==========================================
// Surface & Theme-Aware Aliases
// ==========================================

val BackgroundDark = StaveBackgroundDark
val SurfaceDark = StaveSurfaceSmokeLowDark
val SurfaceContainerLowestDark = Color(0xFF0E1010)
val SurfaceContainerLowDark = StaveSurfaceSmokeLowDark
val SurfaceContainerDark = StaveSurfaceSmokeDark
val SurfaceContainerHighDark = StaveSurfaceSmokeElevatedDark
val SurfaceContainerHighestDark = Color(0xFF353534)

val PlatinumWhite = StavePlatinum
val SmokeGray = Color(0xFF8E9192)

val TextPrimaryDark = StaveTextPrimaryDark
val TextSecondaryDark = StaveTextSecondaryDark
val TextMutedDark = StaveTextTertiaryDark
val OutlineDark = StaveTextTertiaryDark
val OutlineVariantDark = StaveHairlineDark

val CardHoverDark = SurfaceContainerHighDark
val NavBackgroundDark = StaveDockBackgroundDark

val SurfaceContainerLow: Color
    @Composable get() = LocalStaveColors.current.surfaceSmokeLow

val SurfaceContainer: Color
    @Composable get() = LocalStaveColors.current.surfaceSmoke

val SurfaceContainerHigh: Color
    @Composable get() = LocalStaveColors.current.surfaceSmokeElevated

val SurfaceContainerHighest: Color
    @Composable get() = LocalStaveColors.current.surfaceSmokeElevated

val TextPrimary: Color
    @Composable get() = LocalStaveColors.current.textPrimary

val TextSecondary: Color
    @Composable get() = LocalStaveColors.current.textSecondary

val TextMuted: Color
    @Composable get() = LocalStaveColors.current.textTertiary

val CardHover: Color
    @Composable get() = LocalStaveColors.current.surfaceSmokeElevated

val NavBackground: Color
    @Composable get() = LocalStaveColors.current.dockBackground
