package com.stavemusic.player.ui

import androidx.compose.ui.graphics.Color
import com.stavemusic.player.ui.util.clampAuroraSaturation
import com.stavemusic.player.ui.util.formatCompactMinutesLabel
import com.stavemusic.player.ui.util.formatItalianCount
import com.stavemusic.player.ui.util.formatRemainingItalianTracks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class EditorialHelpersTest {

    @Test
    fun formatItalianCountHandlesSingularZeroAndPlural() {
        assertEquals("0 brani", formatItalianCount(0, "brano", "brani"))
        assertEquals("1 brano", formatItalianCount(1, "brano", "brani"))
        assertEquals("2 brani", formatItalianCount(2, "brano", "brani"))
        assertEquals("1 ascolto", formatItalianCount(1, "ascolto", "ascolti"))
        assertEquals("34 ascolti", formatItalianCount(34, "ascolto", "ascolti"))
        assertEquals("1 verso", formatItalianCount(1, "verso", "versi"))
        assertEquals("4 versi", formatItalianCount(4, "verso", "versi"))
    }

    @Test
    fun formatRemainingItalianTracksHandlesSingularAndPlural() {
        assertEquals("+ 1 altro brano", formatRemainingItalianTracks(1))
        assertEquals("+ altri 5 brani", formatRemainingItalianTracks(5))
    }

    @Test
    fun formatCompactMinutesLabelAvoidsZeroMinutesForSubMinuteActivity() {
        assertEquals("", formatCompactMinutesLabel(0L))
        assertEquals("<1m", formatCompactMinutesLabel(1L))
        assertEquals("<1m", formatCompactMinutesLabel(59L))
        assertEquals("1m", formatCompactMinutesLabel(60L))
        assertEquals("64m", formatCompactMinutesLabel(64L * 60L + 15L))
    }

    @Test
    fun clampAuroraSaturationCapsSaturatedColorsAtMaxThreshold() {
        val neonRed = Color(0xFFFF0000)
        val neonCyan = Color(0xFF00FFFF)
        val gray = Color(0xFF808080)

        listOf(neonRed, neonCyan).forEach { input ->
            val clamped = clampAuroraSaturation(input, maxSaturation = 0.45f)
            val maxC = max(clamped.red, max(clamped.green, clamped.blue))
            val minC = min(clamped.red, min(clamped.green, clamped.blue))
            val saturation = if (maxC <= 0f) 0f else (maxC - minC) / maxC
            assertTrue("Expected saturation <= 0.455f, got $saturation", saturation <= 0.455f)
            assertTrue("Expected clamped color to retain hue saturation >= 0.40f, got $saturation", saturation >= 0.40f)
        }

        val clampedGray = clampAuroraSaturation(gray, maxSaturation = 0.45f)
        assertEquals(gray.red, clampedGray.red, 0.01f)
        assertEquals(gray.green, clampedGray.green, 0.01f)
        assertEquals(gray.blue, clampedGray.blue, 0.01f)
    }
}
