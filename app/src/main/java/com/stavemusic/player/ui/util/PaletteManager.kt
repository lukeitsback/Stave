package com.stavemusic.player.ui.util

import android.content.Context
import androidx.collection.LruCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Scale
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.ui.theme.AuroraPalette
import com.stavemusic.player.ui.theme.BackgroundDark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Memory-efficient asynchronous Palette color extractor with LRU caching.
 * Downsamples album covers to 100x100 px thumbnails to reduce CPU/memory overhead by >90%
 * and prevents frame drops during player transitions.
 */
object PaletteManager {
    private val colorCache = LruCache<String, Color>(50)
    private val auroraCache = LruCache<String, AuroraPalette>(50)

    private fun isColorDesaturated(color: Color, threshold: Float = 0.20f): Boolean {
        val r = color.red
        val g = color.green
        val b = color.blue
        val max = maxOf(r, maxOf(g, b))
        val min = minOf(r, minOf(g, b))
        val delta = max - min
        val sat = if (max == 0f) 0f else delta / max
        return sat < threshold
    }

    /**
     * Extracts an [AuroraPalette] containing primary, secondary, and ambient colors
     * extracted from the album cover artwork, with contrast classification.
     */
    suspend fun getAuroraPalette(
        context: Context,
        imageUrl: String,
        fallback: Color = Color.White
    ): AuroraPalette {
        if (imageUrl.isBlank()) return AuroraPalette.Default
        auroraCache[imageUrl]?.let { return it }

        return withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(context.applicationContext)
                    .data(imageUrl)
                    .size(50, 50)
                    .scale(Scale.FIT)
                    .allowHardware(false)
                    .build()

                val result = (context.applicationContext.imageLoader.execute(request) as? SuccessResult)?.drawable
                val bitmap = (result as? android.graphics.drawable.BitmapDrawable)?.bitmap
                    ?: return@withContext AuroraPalette.Default

                withContext(Dispatchers.Default) {
                    val palette = Palette.from(bitmap).generate()

                    val fallbackInt = fallback.toArgb()
                    val vibrantInt = palette.getVibrantColor(fallbackInt)
                    val darkVibrantInt = palette.getDarkVibrantColor(
                        palette.getDarkMutedColor(palette.getDominantColor(fallbackInt))
                    )
                    val lightVibrantInt = palette.getLightVibrantColor(
                        palette.getMutedColor(vibrantInt)
                    )

                    val primaryCandidate = Color(vibrantInt)
                    val isMonochromeOrDesaturated = isColorDesaturated(primaryCandidate)

                    val (primary, secondary, ambient) = if (isMonochromeOrDesaturated) {
                        Triple(
                            com.stavemusic.player.ui.theme.StavePlatinum,
                            com.stavemusic.player.ui.theme.StaveSurfaceSmokeElevatedDark,
                            com.stavemusic.player.ui.theme.StaveSurfaceSmokeDark
                        )
                    } else {
                        val clampedPrimary = clampAuroraSaturation(primaryCandidate)
                        val sec = Color(darkVibrantInt)
                        val amb = Color(lightVibrantInt)
                        Triple(
                            clampedPrimary,
                            if (isColorDesaturated(sec)) clampedPrimary.copy(alpha = 0.8f) else clampAuroraSaturation(sec),
                            if (isColorDesaturated(amb)) clampedPrimary.copy(alpha = 0.6f) else clampAuroraSaturation(amb)
                        )
                    }

                    val isLight = ColorContrastUtil.calculateLuminance(primary) > 0.45f

                    val auroraPalette = AuroraPalette(
                        primary = primary,
                        secondary = secondary,
                        ambient = ambient,
                        backgroundBase = com.stavemusic.player.ui.theme.StaveBackgroundDark,
                        isLightArtwork = isLight,
                        minContrastRatio = 7.0f
                    )

                    auroraCache.put(imageUrl, auroraPalette)
                    colorCache.put(imageUrl, primary)
                    auroraPalette
                }
            }.getOrElse { error ->
                AppDiagnostics.log("palette", "Estrazione AuroraPalette fallita per $imageUrl: ${error.message}")
                AuroraPalette.Default
            }
        }
    }

    suspend fun getDominantColor(context: Context, imageUrl: String, fallback: Color): Color {
        if (imageUrl.isBlank()) return fallback
        colorCache[imageUrl]?.let { return it }

        val aurora = getAuroraPalette(context, imageUrl, fallback)
        return aurora.primary.also { colorCache.put(imageUrl, it) }
    }
}

/**
 * Clamps HSV saturation of an Aurora palette color to [maxSaturation] (DESIGN.md: <= 0.45f)
 * using pure floating-point RGB<->HSV math so monochrome controls stay legible without android.graphics stubs.
 */
internal fun clampAuroraSaturation(
    color: Color,
    maxSaturation: Float = 0.45f
): Color {
    val r = color.red.coerceIn(0f, 1f)
    val g = color.green.coerceIn(0f, 1f)
    val b = color.blue.coerceIn(0f, 1f)
    val maxC = maxOf(r, g, b)
    val minC = minOf(r, g, b)
    val delta = maxC - minC
    if (maxC <= 0f || delta <= 0f) return color

    val saturation = delta / maxC
    if (saturation <= maxSaturation) return color

    val hue = when (maxC) {
        r -> ((g - b) / delta).let { if (it < 0f) it + 6f else it } * 60f
        g -> (((b - r) / delta) + 2f) * 60f
        else -> (((r - g) / delta) + 4f) * 60f
    }
    val value = maxC
    val c = value * maxSaturation
    val hPrime = (hue / 60f) % 6f
    val x = c * (1f - kotlin.math.abs((hPrime % 2f) - 1f))
    val m = value - c

    val (r1, g1, b1) = when {
        hPrime < 1f -> Triple(c, x, 0f)
        hPrime < 2f -> Triple(x, c, 0f)
        hPrime < 3f -> Triple(0f, c, x)
        hPrime < 4f -> Triple(0f, x, c)
        hPrime < 5f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }

    return Color(
        red = (r1 + m).coerceIn(0f, 1f),
        green = (g1 + m).coerceIn(0f, 1f),
        blue = (b1 + m).coerceIn(0f, 1f),
        alpha = color.alpha
    )
}
