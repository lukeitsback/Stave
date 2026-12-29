package com.stavemusic.player.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Standard hairline width across Stave Obsidian Monolith × Apple Music UI.
 */
object StaveHairline {
    val Width: Dp = 0.5.dp
}

/**
 * Applies a crisp 0.5.dp monochrome hairline border aligned with the current Stave theme.
 */
@Composable
fun Modifier.hairlineBorder(
    cornerRadiusDp: Dp = 10.dp,
    strong: Boolean = false
): Modifier {
    val colors = StaveTheme.colors
    val borderColor = if (strong) colors.hairlineStrong else colors.hairline
    return this.border(
        width = StaveHairline.Width,
        color = borderColor,
        shape = RoundedCornerShape(cornerRadiusDp)
    )
}

/**
 * Android-safe Smoke Glass surface (zero live Modifier.blur()).
 * Combines translucent Smoke fill, subtle top sheen in dark mode, optional soft shadow,
 * and a 0.5.dp monochrome hairline edge.
 */
@Composable
fun Modifier.smokeGlass(
    cornerRadiusDp: Dp = 14.dp,
    isFloating: Boolean = false,
    alpha: Float? = null,
    elevation: Dp = if (isFloating) 8.dp else 0.dp
): Modifier {
    val colors = StaveTheme.colors
    val shape = RoundedCornerShape(cornerRadiusDp)
    val effectiveAlpha = alpha ?: when {
        colors.isDark && isFloating -> 0.94f
        colors.isDark -> 0.90f
        isFloating -> 0.96f
        else -> 0.94f
    }
    val borderColor = if (isFloating) colors.hairlineStrong else colors.hairline

    var result = this
    if (elevation > 0.dp) {
        result = result.shadow(
            elevation = elevation,
            shape = shape,
            ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.35f else 0.08f),
            spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.45f else 0.10f)
        )
    }

    result = result
        .clip(shape)
        .background(colors.surfaceSmoke.copy(alpha = effectiveAlpha))

    if (colors.isDark) {
        result = result.background(
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.04f),
                    Color.Transparent
                )
            )
        )
    }

    return result.border(
        width = StaveHairline.Width,
        color = borderColor,
        shape = shape
    )
}

/**
 * Full-width translucent dock bar surface (Bottom Navigation Bar) with a single 0.5.dp top hairline.
 * Zero live blur for rock-solid 60/120fps scroll performance across API 24-36.
 */
@Composable
fun Modifier.staveDockSurface(): Modifier {
    val colors = StaveTheme.colors
    val hairlineColor = colors.hairline
    return this
        .background(colors.dockBackground)
        .drawBehind {
            val strokePx = StaveHairline.Width.toPx()
            drawLine(
                color = hairlineColor,
                start = Offset(0f, strokePx / 2f),
                end = Offset(size.width, strokePx / 2f),
                strokeWidth = strokePx
            )
        }
}

/**
 * Standard 0.5.dp hairline horizontal divider matching Stave theme tokens.
 */
@Composable
fun StaveHairlineDivider(
    modifier: Modifier = Modifier,
    startIndent: Dp = 0.dp
) {
    HorizontalDivider(
        modifier = modifier.padding(start = startIndent),
        thickness = StaveHairline.Width,
        color = StaveTheme.colors.hairline
    )
}
