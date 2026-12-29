package com.stavemusic.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ExtendedAudioEngineTest {

    @Test
    fun `test extended DASH-IF BBA ladder buffer thresholds`() {
        // Buffer < 5s -> NORMAL (128k)
        assertEquals(AudioQuality.NORMAL, AudioQuality.AUTO.resolveEffectiveQuality(null, bufferedDurationMs = 2_000L))

        // Buffer 5s..12s -> HIGH (256k)
        assertEquals(AudioQuality.HIGH, AudioQuality.AUTO.resolveEffectiveQuality(null, bufferedDurationMs = 8_000L))

        // Buffer 12s..20s -> ULTRA_HQ (320k)
        assertEquals(AudioQuality.ULTRA_HQ, AudioQuality.AUTO.resolveEffectiveQuality(null, bufferedDurationMs = 15_000L))

        // Buffer 20s..30s -> LOSSLESS o ULTRA_HQ
        val quality25s = AudioQuality.AUTO.resolveEffectiveQuality(null, bufferedDurationMs = 25_000L)
        assertTrue(quality25s == AudioQuality.LOSSLESS || quality25s == AudioQuality.ULTRA_HQ)
    }
}
