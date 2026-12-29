package com.stavemusic.player.ui.util

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Mathematical WCAG 2.1 / W3C Relative Luminance and Contrast Ratio calculator.
 * Guarantees contrast verification (WCAG AAA >= 7.0:1, AA >= 4.5:1) for dynamic palettes.
 */
object ColorContrastUtil {

    /**
     * Converts sRGB component [0..1] to linear gamma luminance.
     */
    private fun toLinear(component: Float): Float {
        return if (component <= 0.04045f) {
            component / 12.92f
        } else {
            ((component + 0.055f) / 1.055f).pow(2.4f)
        }
    }

    /**
     * Calculates the W3C relative luminance of a color.
     * Range: [0.0..1.0] where 0.0 is pure black and 1.0 is pure white.
     */
    fun calculateLuminance(color: Color): Float {
        val r = toLinear(color.red)
        val g = toLinear(color.green)
        val b = toLinear(color.blue)
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    /**
     * Calculates the WCAG contrast ratio between two colors.
     * Range: [1.0..21.0].
     */
    fun calculateContrastRatio(foreground: Color, background: Color): Float {
        val lum1 = calculateLuminance(foreground)
        val lum2 = calculateLuminance(background)
        val brightest = max(lum1, lum2)
        val darkest = min(lum1, lum2)
        return (brightest + 0.05f) / (darkest + 0.05f)
    }

    /**
     * Blends a [foreground] color with alpha over a solid [background] color.
     */
    fun compositeOver(foreground: Color, background: Color): Color {
        val alpha = foreground.alpha
        val invAlpha = 1.0f - alpha
        return Color(
            red = (foreground.red * alpha) + (background.red * invAlpha),
            green = (foreground.green * alpha) + (background.green * invAlpha),
            blue = (foreground.blue * alpha) + (background.blue * invAlpha),
            alpha = 1.0f
        )
    }

    /**
     * Computes the minimum alpha for a dark scrim ([scrimBaseColor]) over [surfaceColor]
     * required to achieve at least [targetRatio] (default 7.0 for WCAG AAA)
     * against [textColor] (default pure white or light text).
     */
    fun calculateRequiredScrimAlpha(
        surfaceColor: Color,
        textColor: Color = Color.White,
        scrimBaseColor: Color = Color(0xFF121414),
        targetRatio: Float = 7.0f,
        minScrim: Float = 0.35f,
        maxScrim: Float = 0.85f
    ): Float {
        // Test current contrast without extra scrim
        if (calculateContrastRatio(textColor, surfaceColor) >= targetRatio) {
            return minScrim
        }

        // Iterative binary search / stepwise check to find required alpha
        var low = minScrim
        var high = maxScrim
        var bestAlpha = maxScrim

        for (i in 0 until 10) {
            val mid = (low + high) / 2.0f
            val blended = compositeOver(scrimBaseColor.copy(alpha = mid), surfaceColor)
            val ratio = calculateContrastRatio(textColor, blended)

            if (ratio >= targetRatio) {
                bestAlpha = mid
                high = mid // try lower alpha
            } else {
                low = mid // need higher alpha
            }
        }

        return bestAlpha.coerceIn(minScrim, maxScrim)
    }
}
