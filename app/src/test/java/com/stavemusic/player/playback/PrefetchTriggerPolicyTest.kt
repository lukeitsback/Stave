package com.stavemusic.player.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class PrefetchTriggerPolicyTest {

    @Test
    fun `test real PrefetchTriggerPolicy fires once at 90 percent and resets on track change`() {
        val policy = PrefetchTriggerPolicy()
        val trackA = "track_alpha_1"
        val durationMs = 200_000L // 3m 20s

        // Sotto soglia 90% -> nessun trigger
        assertFalse(policy.shouldTriggerPrefetch(trackA, 100_000L, durationMs)) // 50%
        assertFalse(policy.shouldTriggerPrefetch(trackA, 160_000L, durationMs)) // 80%
        assertFalse(policy.shouldTriggerPrefetch(trackA, 179_999L, durationMs)) // 89.99%
        assertNull(policy.lastPrefetchedTrackId)

        // Esattamente al 90% (180_000 ms) -> trigger singolo
        assertTrue(policy.shouldTriggerPrefetch(trackA, 180_000L, durationMs))
        assertEquals(trackA, policy.lastPrefetchedTrackId)

        // Tick successivi >= 90% sulla stessa traccia -> NON deve riattivarsi
        assertFalse(policy.shouldTriggerPrefetch(trackA, 182_000L, durationMs))
        assertFalse(policy.shouldTriggerPrefetch(trackA, 195_000L, durationMs))
        assertEquals(trackA, policy.lastPrefetchedTrackId)

        // Cambio traccia -> reset dello stato
        policy.onTrackChanged()
        assertNull(policy.lastPrefetchedTrackId)

        val trackB = "track_beta_2"
        assertFalse(policy.shouldTriggerPrefetch(trackB, 50_000L, durationMs))
        assertTrue(policy.shouldTriggerPrefetch(trackB, 185_000L, durationMs))
        assertEquals(trackB, policy.lastPrefetchedTrackId)
        assertFalse(policy.shouldTriggerPrefetch(trackB, 195_000L, durationMs))
    }

    @Test
    fun `test real PrefetchTriggerPolicy rejects short tracks, zero positions and blank ids`() {
        val policy = PrefetchTriggerPolicy()

        assertFalse(policy.shouldTriggerPrefetch(null, 15_000L, 20_000L))
        assertFalse(policy.shouldTriggerPrefetch("   ", 15_000L, 20_000L))
        assertFalse(policy.shouldTriggerPrefetch("short_track", 9_500L, 10_000L)) // <= minDurationMs
        assertFalse(policy.shouldTriggerPrefetch("short_track", 5_000L, 5_500L))
        assertFalse(policy.shouldTriggerPrefetch("valid_track", 0L, 180_000L))
        assertFalse(policy.shouldTriggerPrefetch("valid_track", -100L, 180_000L))
        assertNull(policy.lastPrefetchedTrackId)
    }

    @Test
    fun `test AdaptiveLoadControlBuilder calibration and built DefaultLoadControl honor contract`() {
        val wifiCalibration = AdaptiveLoadControlBuilder.calibrationFor(isCellular = false)
        val cellularCalibration = AdaptiveLoadControlBuilder.calibrationFor(isCellular = true)

        assertEquals(10_000, wifiCalibration.minBufferMs)
        assertEquals(250, wifiCalibration.bufferForPlaybackMs)
        assertEquals(600, wifiCalibration.bufferForPlaybackAfterRebufferMs)
        assertEquals(20_000, wifiCalibration.backBufferDurationMs)
        assertTrue(wifiCalibration.retainBackBufferFromKeyframe)
        assertEquals(32 * 1024, wifiCalibration.allocatorSegmentBytes)

        assertEquals(15_000, cellularCalibration.minBufferMs)
        assertEquals(450, cellularCalibration.bufferForPlaybackMs)
        assertEquals(1_000, cellularCalibration.bufferForPlaybackAfterRebufferMs)
        assertEquals(45_000, cellularCalibration.maxBufferMs)

        assertTrue(cellularCalibration.minBufferMs > wifiCalibration.minBufferMs)
        assertTrue(cellularCalibration.bufferForPlaybackMs > wifiCalibration.bufferForPlaybackMs)
        assertTrue(cellularCalibration.bufferForPlaybackAfterRebufferMs > wifiCalibration.bufferForPlaybackAfterRebufferMs)

        val wifiControl = AdaptiveLoadControlBuilder.build(isCellular = false)
        val cellularControl = AdaptiveLoadControlBuilder.build(isCellular = true)

        assertEquals(20_000_000L, wifiControl.getBackBufferDurationUs(PlayerId.UNSET))
        assertEquals(20_000_000L, cellularControl.getBackBufferDurationUs(PlayerId.UNSET))
        assertTrue(wifiControl.retainBackBufferFromKeyframe(PlayerId.UNSET))
        assertTrue(cellularControl.retainBackBufferFromKeyframe(PlayerId.UNSET))
        assertEquals(32 * 1024, wifiControl.getAllocator(PlayerId.UNSET).individualAllocationLength)
        assertEquals(32 * 1024, cellularControl.getAllocator(PlayerId.UNSET).individualAllocationLength)
    }
}
