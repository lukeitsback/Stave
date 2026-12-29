package com.stavemusic.player.ui

import com.stavemusic.player.ui.components.sliderFractionToSnappedValue
import com.stavemusic.player.ui.components.sliderValueToFraction
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.roundToInt

class StaveHairlineSliderTest {

    @Test
    fun equalizerBandSnapping_usesRoundToIntWithoutTruncationBias() {
        val range = -12f..12f
        val steps = 23 // 24 intervals => exact integer dB from -12 to +12

        assertEquals(-12f, sliderFractionToSnappedValue(0f, range, steps), 0.001f)
        assertEquals(0f, sliderFractionToSnappedValue(0.5f, range, steps), 0.001f)
        assertEquals(12f, sliderFractionToSnappedValue(1f, range, steps), 0.001f)

        // Values just below +3 dB (e.g. +2.9f) must round to +3, not truncate to +2.
        val nearPlusThreeFraction = sliderValueToFraction(2.9f, range)
        assertEquals(3, sliderFractionToSnappedValue(nearPlusThreeFraction, range, steps).roundToInt())

        // Negative values near -3 dB (-2.9f) must round to -3, not truncate toward zero (-2).
        val nearMinusThreeFraction = sliderValueToFraction(-2.9f, range)
        assertEquals(-3, sliderFractionToSnappedValue(nearMinusThreeFraction, range, steps).roundToInt())
    }

    @Test
    fun continuousStrengthSlider_clampsAndMapsAccurately() {
        val range = 0f..100f

        assertEquals(0f, sliderValueToFraction(-5f, range), 0.001f)
        assertEquals(0.5f, sliderValueToFraction(50f, range), 0.001f)
        assertEquals(1f, sliderValueToFraction(150f, range), 0.001f)
        assertEquals(0f, sliderValueToFraction(Float.NaN, range), 0.001f)

        assertEquals(0f, sliderFractionToSnappedValue(-0.2f, range, steps = 0), 0.001f)
        assertEquals(75, sliderFractionToSnappedValue(0.748f, range, steps = 0).roundToInt())
        assertEquals(100f, sliderFractionToSnappedValue(1.5f, range, steps = 0), 0.001f)
        assertEquals(0f, sliderFractionToSnappedValue(Float.NaN, range, steps = 0), 0.001f)
    }
}
