package com.stavemusic.player.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val DarkColorScheme = darkColorScheme(
    primary = StaveAccentDark,
    onPrimary = StaveOnAccentDark,
    primaryContainer = StaveSurfaceSmokeElevatedDark,
    onPrimaryContainer = StaveTextPrimaryDark,
    secondary = StavePlatinum,
    onSecondary = StaveOnAccentDark,
    secondaryContainer = StaveSurfaceSmokeElevatedDark,
    onSecondaryContainer = StaveTextPrimaryDark,
    tertiary = StaveAccentDark,
    onTertiary = StaveOnAccentDark,
    tertiaryContainer = StaveSurfaceSmokeDark,
    onTertiaryContainer = StaveTextPrimaryDark,
    background = StaveBackgroundDark,
    onBackground = StaveTextPrimaryDark,
    surface = StaveSurfaceSmokeLowDark,
    onSurface = StaveTextPrimaryDark,
    surfaceVariant = StaveSurfaceSmokeDark,
    onSurfaceVariant = StaveTextSecondaryDark,
    outline = StaveTextTertiaryDark,
    outlineVariant = StaveHairlineDark,
    error = StaveDestructiveDark,
    onError = StaveAccentDark,
)

private val LightColorScheme = lightColorScheme(
    primary = StaveAccentLight,
    onPrimary = StaveOnAccentLight,
    primaryContainer = StaveSurfaceSmokeElevatedLight,
    onPrimaryContainer = StaveTextPrimaryLight,
    secondary = StaveTextPrimaryLight,
    onSecondary = StaveOnAccentLight,
    secondaryContainer = StaveSurfaceSmokeElevatedLight,
    onSecondaryContainer = StaveTextPrimaryLight,
    tertiary = StaveAccentLight,
    onTertiary = StaveOnAccentLight,
    tertiaryContainer = StaveSurfaceSmokeLight,
    onTertiaryContainer = StaveTextPrimaryLight,
    background = StaveBackgroundLight,
    onBackground = StaveTextPrimaryLight,
    surface = StaveSurfaceSmokeLight,
    onSurface = StaveTextPrimaryLight,
    surfaceVariant = StaveSurfaceSmokeLight,
    onSurfaceVariant = StaveTextSecondaryLight,
    outline = StaveTextTertiaryLight,
    outlineVariant = StaveHairlineLight,
    error = StaveDestructiveLight,
    onError = StaveOnAccentLight,
)

enum class ThemeMode {
    SYSTEM,
    DARK,
    LIGHT
}

fun resolveDarkTheme(themeMode: ThemeMode, systemInDarkTheme: Boolean): Boolean = when (themeMode) {
    ThemeMode.SYSTEM -> systemInDarkTheme
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
}

/**
 * Convenience accessor matching MaterialTheme pattern for Stave extended monochrome tokens.
 */
object StaveTheme {
    val colors: StaveExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalStaveColors.current
}

@Composable
fun StaveTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val extendedColors = if (darkTheme) DarkStaveExtendedColors else LightStaveExtendedColors
    val view = LocalView.current

    if (!view.isInEditMode) {
        DisposableEffect(view, darkTheme) {
            val activity = view.context.findActivity()
            if (activity != null) {
                val insetsController = WindowCompat.getInsetsController(activity.window, view)
                insetsController.isAppearanceLightStatusBars = !darkTheme
                insetsController.isAppearanceLightNavigationBars = !darkTheme
            }
            onDispose {}
        }
    }

    CompositionLocalProvider(LocalStaveColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
