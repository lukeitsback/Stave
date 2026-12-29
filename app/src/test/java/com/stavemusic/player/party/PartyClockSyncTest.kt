package com.stavemusic.player.party

import com.stavemusic.player.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyClockSyncTest {

    private fun createDummyTrack(id: String = "track1", durationSeconds: Int = 200): Track {
        return Track(
            id = id,
            title = "Test Song",
            artist = "Test Artist",
            durationSeconds = durationSeconds,
            album = "Test Album",
            coverUrl = ""
        )
    }

    private fun createDummyWireState(
        positionMs: Long = 10_000L,
        isPlaying: Boolean = true,
        playbackUpdatedAtMs: Long = 1_000_000L,
        serverSentAtMs: Long = 1_000_100L,
        currentQueueItemId: String = "q1",
        durationSeconds: Int = 200
    ): PartyWireState {
        val track = createDummyTrack(durationSeconds = durationSeconds)
        return PartyWireState(
            type = "party_state",
            roomCode = "PARTY1",
            currentQueueItemId = currentQueueItemId,
            isPlaying = isPlaying,
            positionSeconds = (positionMs / 1000).toInt(),
            positionMs = positionMs,
            playbackUpdatedAtMs = playbackUpdatedAtMs,
            serverSentAtMs = serverSentAtMs,
            queue = listOf(
                PartyQueueItem(
                    queueItemId = currentQueueItemId,
                    track = track,
                    addedById = "host-1",
                    addedByName = "Host"
                )
            )
        )
    }

    @Test
    fun calculateTargetPositionMs_whenPaused_returnsExactBasePosition() {
        val wire = createDummyWireState(positionMs = 15_000L, isPlaying = false, playbackUpdatedAtMs = 1_000_000L)
        val target = PartyClockSync.calculateTargetPositionMs(wire, serverClockOffsetMs = 0L, clientNowMs = 1_005_000L)
        assertEquals(15_000L, target)
    }

    @Test
    fun calculateTargetPositionMs_whenPlaying_advancesByElapsedTime() {
        val wire = createDummyWireState(positionMs = 10_000L, isPlaying = true, playbackUpdatedAtMs = 1_000_000L)
        // 3.5 seconds elapsed on server
        val target = PartyClockSync.calculateTargetPositionMs(wire, serverClockOffsetMs = 0L, clientNowMs = 1_003_500L)
        assertEquals(13_500L, target)
    }

    @Test
    fun calculateTargetPositionMs_withServerClockOffset_correctsDrift() {
        val wire = createDummyWireState(positionMs = 20_000L, isPlaying = true, playbackUpdatedAtMs = 1_000_000L)
        // Client clock is 500ms ahead of server (offset = 500ms)
        // clientNow = 1_004_500 -> serverNow = 1_004_000 -> elapsed = 4_000ms
        val target = PartyClockSync.calculateTargetPositionMs(wire, serverClockOffsetMs = 500L, clientNowMs = 1_004_500L)
        assertEquals(24_000L, target)
    }

    @Test
    fun calculateTargetPositionMs_clampsAtTrackDuration() {
        val wire = createDummyWireState(positionMs = 195_000L, isPlaying = true, playbackUpdatedAtMs = 1_000_000L, durationSeconds = 200)
        // 10s elapsed -> 195s + 10s = 205s > 200s duration -> should clamp to 200_000ms
        val target = PartyClockSync.calculateTargetPositionMs(wire, serverClockOffsetMs = 0L, clientNowMs = 1_010_000L)
        assertEquals(200_000L, target)
    }

    @Test
    fun calculateTargetPositionMs_clampsMaxClockAdvance() {
        val wire = createDummyWireState(positionMs = 10_000L, isPlaying = true, playbackUpdatedAtMs = 1_000_000L)
        // 30 seconds elapsed since packet -> should clamp advance to PARTY_MAX_CLOCK_ADVANCE_MS (10s)
        val target = PartyClockSync.calculateTargetPositionMs(wire, serverClockOffsetMs = 0L, clientNowMs = 1_030_000L)
        assertEquals(10_000L + PartyClockSync.PARTY_MAX_CLOCK_ADVANCE_MS, target)
    }

    @Test
    fun computeUpdatedServerOffset_tracksLowestLatency() {
        // Initial sample: client=1050, serverSent=1000 -> offset=50ms
        val offset1 = PartyClockSync.computeUpdatedServerOffset(null, serverSentAtMs = 1000L, clientNowMs = 1050L)
        assertEquals(50L, offset1)

        // Lower latency sample: client=2030, serverSent=2000 -> offset=30ms (should update)
        val offset2 = PartyClockSync.computeUpdatedServerOffset(offset1, serverSentAtMs = 2000L, clientNowMs = 2030L)
        assertEquals(30L, offset2)

        // Higher latency sample (jitter/lag): client=3080, serverSent=3000 -> offset=80ms (should keep 30ms)
        val offset3 = PartyClockSync.computeUpdatedServerOffset(offset2, serverSentAtMs = 3000L, clientNowMs = 3080L)
        assertEquals(30L, offset3)
    }

    @Test
    fun shouldTransmitHostSync_initialSync_alwaysTransmits() {
        val should = PartyClockSync.shouldTransmitHostSync(
            nowElapsedMs = 1000L,
            lastSyncSentElapsedMs = 0L,
            currentPlaying = true,
            lastSyncedPlaying = null,
            currentQueueItemId = "q1",
            lastSyncedQueueItemId = null,
            currentPositionMs = 0L,
            lastSyncedPositionMs = -1L
        )
        assertTrue(should)
    }

    @Test
    fun shouldTransmitHostSync_playPauseStateChange_transmitsImmediately() {
        val should = PartyClockSync.shouldTransmitHostSync(
            nowElapsedMs = 1200L,
            lastSyncSentElapsedMs = 1000L,
            currentPlaying = false, // Changed from true to false
            lastSyncedPlaying = true,
            currentQueueItemId = "q1",
            lastSyncedQueueItemId = "q1",
            currentPositionMs = 5000L,
            lastSyncedPositionMs = 5000L
        )
        assertTrue(should)
    }

    @Test
    fun shouldTransmitHostSync_seekDetection_transmitsImmediately() {
        // User dragged seekbar from 5000ms to 40000ms
        val should = PartyClockSync.shouldTransmitHostSync(
            nowElapsedMs = 1300L,
            lastSyncSentElapsedMs = 1000L, // 300ms elapsed -> expected pos ~5300ms
            currentPlaying = true,
            lastSyncedPlaying = true,
            currentQueueItemId = "q1",
            lastSyncedQueueItemId = "q1",
            currentPositionMs = 40000L,
            lastSyncedPositionMs = 5000L
        )
        assertTrue(should)
    }

    @Test
    fun shouldTransmitHostSync_steadyPlaying_transmitsOnlyOnHeartbeatInterval() {
        // 1000ms elapsed since last sync -> under 2500ms interval -> should NOT transmit
        val shouldEarly = PartyClockSync.shouldTransmitHostSync(
            nowElapsedMs = 2000L,
            lastSyncSentElapsedMs = 1000L,
            currentPlaying = true,
            lastSyncedPlaying = true,
            currentQueueItemId = "q1",
            lastSyncedQueueItemId = "q1",
            currentPositionMs = 11000L,
            lastSyncedPositionMs = 10000L
        )
        assertFalse(shouldEarly)

        // 2600ms elapsed since last sync -> exceeds 2500ms interval -> MUST transmit
        val shouldDue = PartyClockSync.shouldTransmitHostSync(
            nowElapsedMs = 3600L,
            lastSyncSentElapsedMs = 1000L,
            currentPlaying = true,
            lastSyncedPlaying = true,
            currentQueueItemId = "q1",
            lastSyncedQueueItemId = "q1",
            currentPositionMs = 12600L,
            lastSyncedPositionMs = 10000L
        )
        assertTrue(shouldDue)
    }

    @Test
    fun determineSyncAction_classifiesDriftAccurately() {
        val now = 10_000L

        // In sync (< 80ms)
        val inSync = PartyClockSync.determineSyncAction(currentPositionMs = 10_050L, targetPositionMs = 10_000L, nowElapsedMs = now, lastHardSeekElapsedMs = 0L)
        assertEquals(PartyClockSync.SyncAction.AdjustSpeed(PartyClockSync.SPEED_NORMAL), inSync)

        // Guest is behind by 200ms -> accelerate (1.03x)
        val behind = PartyClockSync.determineSyncAction(currentPositionMs = 9_800L, targetPositionMs = 10_000L, nowElapsedMs = now, lastHardSeekElapsedMs = 0L)
        assertEquals(PartyClockSync.SyncAction.AdjustSpeed(PartyClockSync.SPEED_SPEEDUP), behind)

        // Guest is ahead by 300ms -> decelerate (0.97x)
        val ahead = PartyClockSync.determineSyncAction(currentPositionMs = 10_300L, targetPositionMs = 10_000L, nowElapsedMs = now, lastHardSeekElapsedMs = 0L)
        assertEquals(PartyClockSync.SyncAction.AdjustSpeed(PartyClockSync.SPEED_SLOWDOWN), ahead)

        // Large drift (2000ms) with cooldown passed -> Hard Seek
        val hardSeek = PartyClockSync.determineSyncAction(currentPositionMs = 12_000L, targetPositionMs = 10_000L, nowElapsedMs = now, lastHardSeekElapsedMs = 0L)
        assertEquals(PartyClockSync.SyncAction.HardSeek(10_000L), hardSeek)
    }

    @Test
    fun determineSyncAction_hardSeekCooldownActive_downgradesToSpeedAdjust() {
        val now = 10_000L
        // Cooldown is 3000ms. Last seek was 1500ms ago -> within cooldown window.
        val lastSeek = 8_500L
        // Drift is 2000ms (ahead)
        val actionAhead = PartyClockSync.determineSyncAction(
            currentPositionMs = 12_000L,
            targetPositionMs = 10_000L,
            nowElapsedMs = now,
            lastHardSeekElapsedMs = lastSeek
        )
        assertEquals(PartyClockSync.SyncAction.AdjustSpeed(PartyClockSync.SPEED_SLOWDOWN), actionAhead)

        // Drift is -2000ms (behind)
        val actionBehind = PartyClockSync.determineSyncAction(
            currentPositionMs = 8_000L,
            targetPositionMs = 10_000L,
            nowElapsedMs = now,
            lastHardSeekElapsedMs = lastSeek
        )
        assertEquals(PartyClockSync.SyncAction.AdjustSpeed(PartyClockSync.SPEED_SPEEDUP), actionBehind)
    }

    @Test
    fun shouldTransmitHostSync_pausedInterval_transmitsAfter5Seconds() {
        // Paused: under 5000ms -> should not transmit
        val shouldEarly = PartyClockSync.shouldTransmitHostSync(
            nowElapsedMs = 4000L,
            lastSyncSentElapsedMs = 1000L,
            currentPlaying = false,
            lastSyncedPlaying = false,
            currentQueueItemId = "q1",
            lastSyncedQueueItemId = "q1",
            currentPositionMs = 5000L,
            lastSyncedPositionMs = 5000L
        )
        assertFalse(shouldEarly)

        // Paused: exceeds 5000ms -> must transmit heartbeat
        val shouldDue = PartyClockSync.shouldTransmitHostSync(
            nowElapsedMs = 6500L,
            lastSyncSentElapsedMs = 1000L,
            currentPlaying = false,
            lastSyncedPlaying = false,
            currentQueueItemId = "q1",
            lastSyncedQueueItemId = "q1",
            currentPositionMs = 5000L,
            lastSyncedPositionMs = 5000L
        )
        assertTrue(shouldDue)
    }

    @Test
    fun calculateTargetPositionMs_withoutPositionMs_usesPositionSecondsFallback() {
        val track = createDummyTrack(durationSeconds = 300)
        val wire = PartyWireState(
            type = "party_state",
            roomCode = "PARTY1",
            currentQueueItemId = "q1",
            isPlaying = false,
            positionSeconds = 42,
            positionMs = 0L,
            playbackUpdatedAtMs = 1_000_000L,
            serverSentAtMs = 1_000_000L,
            queue = listOf(PartyQueueItem(queueItemId = "q1", track = track, addedById = "h1", addedByName = "H"))
        )
        val target = PartyClockSync.calculateTargetPositionMs(wire, serverClockOffsetMs = 0L, clientNowMs = 1_000_000L)
        assertEquals(42_000L, target)
    }

    @Test
    fun calculateTargetPositionMs_zeroDuration_doesNotCrash() {
        val wire = createDummyWireState(positionMs = 5_000L, isPlaying = true, durationSeconds = 0)
        val target = PartyClockSync.calculateTargetPositionMs(wire, serverClockOffsetMs = 0L, clientNowMs = 1_002_000L)
        assertEquals(7_000L, target)
    }

    @Test
    fun pollIntervals_pausedIsAtLeast2000MsAndAdaptiveIs250Ms() {
        assertEquals(2_000L, PartyClockSync.PARTY_HOST_PAUSED_POLL_MS)
        assertEquals(250L, PartyClockSync.PARTY_HOST_ADAPTIVE_POLL_MS)
        assertTrue(PartyClockSync.PARTY_HOST_PAUSED_POLL_MS >= 2_000L)
    }

    @Test
    fun calculateContinuousSpeed_withinTolerance_returnsNormalSpeed() {
        // Drift within 20ms tolerance
        val speedExact = PartyClockSync.calculateContinuousSpeed(0L)
        assertEquals(1.00f, speedExact, 0.0001f)

        val speedSmallAhead = PartyClockSync.calculateContinuousSpeed(15L)
        assertEquals(1.00f, speedSmallAhead, 0.0001f)

        val speedSmallBehind = PartyClockSync.calculateContinuousSpeed(-15L)
        assertEquals(1.00f, speedSmallBehind, 0.0001f)
    }

    @Test
    fun calculateContinuousSpeed_microStretch_boundsBetween985And1015() {
        // 100ms behind -> speed up smoothly within (1.00, 1.015]
        val speedBehind = PartyClockSync.calculateContinuousSpeed(-100L)
        assertTrue("Speed behind ($speedBehind) should be > 1.0f", speedBehind > 1.00f)
        assertTrue("Speed behind ($speedBehind) should be <= 1.015f", speedBehind <= 1.015f)

        // 100ms ahead -> slow down smoothly within [0.985, 1.00)
        val speedAhead = PartyClockSync.calculateContinuousSpeed(100L)
        assertTrue("Speed ahead ($speedAhead) should be < 1.0f", speedAhead < 1.00f)
        assertTrue("Speed ahead ($speedAhead) should be >= 0.985f", speedAhead >= 0.985f)
    }

    @Test
    fun calculateContinuousSpeed_moderateStretch_boundsBetween960And1040() {
        // 600ms behind -> speed up within (1.015, 1.04]
        val speedBehind = PartyClockSync.calculateContinuousSpeed(-600L)
        assertTrue("Speed behind ($speedBehind) should be > 1.015f", speedBehind > 1.015f)
        assertTrue("Speed behind ($speedBehind) should be <= 1.04f", speedBehind <= 1.04f)

        // 600ms ahead -> slow down within [0.96, 0.985)
        val speedAhead = PartyClockSync.calculateContinuousSpeed(600L)
        assertTrue("Speed ahead ($speedAhead) should be < 0.985f", speedAhead < 0.985f)
        assertTrue("Speed ahead ($speedAhead) should be >= 0.96f", speedAhead >= 0.96f)
    }

    @Test
    fun determineSyncAction_withContinuousSpeed_returnsMicroStretchedSpeed() {
        val now = 10_000L
        val action = PartyClockSync.determineSyncAction(
            currentPositionMs = 9_900L,
            targetPositionMs = 10_000L,
            nowElapsedMs = now,
            lastHardSeekElapsedMs = 0L,
            useContinuousSpeed = true
        )
        assertTrue("Expected AdjustSpeed action", action is PartyClockSync.SyncAction.AdjustSpeed)
        val speed = (action as PartyClockSync.SyncAction.AdjustSpeed).speed
        assertTrue("Speed ($speed) should be > 1.0f and <= 1.015f", speed > 1.0f && speed <= 1.015f)
    }

    @Test
    fun ntpSynchronizer_bootstrapPhase_usesMinRttOffset() {
        val testScope = CoroutineScope(Dispatchers.Unconfined)
        var pingsSent = 0
        val sync = PartyNtpSynchronizer(testScope) { pingsSent++ }

        assertFalse(sync.isSynchronized)
        assertEquals(0L, sync.estimatedOffsetMs)

        // Sample 1: RTT = 100ms, offset = 50ms
        // t1=1000, t2=1040, t3=1040, t4=1100 -> RTT = (1100-1000) - 0 = 100ms. offset = ((1000-1040)+(1100-1040))/2 = (-40+60)/2 = 10ms
        sync.onPong(t1 = 1000L, t2 = 1040L, t3 = 1040L, t4 = 1100L)
        assertTrue(sync.isSynchronized)
        assertEquals(10L, sync.estimatedOffsetMs)
        assertEquals(100L, sync.lastRttMs)

        // Sample 2: lower RTT = 40ms, offset = 5ms
        // t1=2000, t2=2015, t3=2015, t4=2040 -> RTT = 40ms. offset = ((2000-2015)+(2040-2015))/2 = (-15+25)/2 = 5ms
        sync.onPong(t1 = 2000L, t2 = 2015L, t3 = 2015L, t4 = 2040L)
        assertEquals(5L, sync.estimatedOffsetMs)
        assertEquals(40L, sync.lastRttMs)

        // Sample 3: higher RTT = 120ms (offset = 20ms) -> min RTT remains sample 2 (5ms)
        sync.onPong(t1 = 3000L, t2 = 3080L, t3 = 3080L, t4 = 3120L)
        assertEquals(5L, sync.estimatedOffsetMs)
    }

    @Test
    fun ntpSynchronizer_iqrFilter_rejectsBufferbloatOutliers() {
        val testScope = CoroutineScope(Dispatchers.Unconfined)
        val sync = PartyNtpSynchronizer(testScope) {}

        // Add 5 stable low-RTT samples around 30ms with offset around 100ms (client is 100ms ahead)
        // t1=clientSend, t2=serverRecv, t3=serverSent, t4=clientRecv
        // offset = ((t1 - t2) + (t4 - t3)) / 2
        for (i in 1..6) {
            val t1 = i * 1000L
            val t2 = t1 - 100L + 15L // 15ms transit
            val t3 = t2 // 0ms server proc
            val t4 = t1 + 30L // 30ms RTT
            sync.onPong(t1 = t1, t2 = t2, t3 = t3, t4 = t4)
        }
        assertEquals(100L, sync.estimatedOffsetMs)

        // Add 1 extreme bufferbloat spike: RTT = 800ms with skewed transit
        // t1=10000, t2=10400, t3=10400, t4=10800 -> RTT = 800ms
        sync.onPong(t1 = 10000L, t2 = 10400L, t3 = 10400L, t4 = 10800L)

        // IQR must filter out the 800ms spike; estimatedOffsetMs should remain ~100ms
        assertEquals(100L, sync.estimatedOffsetMs)
    }

    @Test
    fun ntpSynchronizer_handoffDetection_resetsWindowOnConsecutiveSpikes() {
        val testScope = CoroutineScope(Dispatchers.Unconfined)
        val sync = PartyNtpSynchronizer(testScope) {}

        // Wi-Fi baseline: RTT = 20ms, offset = 50ms
        for (i in 1..5) {
            val t1 = i * 1000L
            sync.onPong(t1 = t1, t2 = t1 - 40L, t3 = t1 - 40L, t4 = t1 + 20L)
        }
        assertEquals(50L, sync.estimatedOffsetMs)

        // 3 consecutive spikes > 2.5x average (RTT 150ms on mobile handoff, offset 200ms)
        sync.onPong(t1 = 10000L, t2 = 9875L, t3 = 9875L, t4 = 10150L) // Spike 1
        sync.onPong(t1 = 11000L, t2 = 10875L, t3 = 10875L, t4 = 11150L) // Spike 2
        sync.onPong(t1 = 12000L, t2 = 11875L, t3 = 11875L, t4 = 12150L) // Spike 3 -> resets window!

        // After reset on spike 3, the synchronizer adapts to the new network route without stale Wi-Fi pollution
        assertEquals(200L, sync.estimatedOffsetMs)
    }

    @Test
    fun ntpSynchronizer_dropsInvalidPackets() {
        val testScope = CoroutineScope(Dispatchers.Unconfined)
        val sync = PartyNtpSynchronizer(testScope) {}

        // Negative RTT (clock jump backwards or corrupt packet)
        sync.onPong(t1 = 1000L, t2 = 500L, t3 = 2000L, t4 = 1010L) // RTT = (1010 - 1000) - (2000 - 500) = 10 - 1500 = -1490
        assertFalse(sync.isSynchronized)

        // RTT > 4000ms
        sync.onPong(t1 = 1000L, t2 = 1000L, t3 = 1000L, t4 = 6000L) // RTT = 5000ms
        assertFalse(sync.isSynchronized)
    }

    @Test
    fun ntpSynchronizer_toServerTimeAndReset() {
        val testScope = CoroutineScope(Dispatchers.Unconfined)
        val sync = PartyNtpSynchronizer(testScope) {}

        // client is 80ms ahead of server (offset = 80ms)
        sync.onPong(t1 = 1000L, t2 = 930L, t3 = 930L, t4 = 1020L)
        assertEquals(80L, sync.estimatedOffsetMs)
        assertEquals(920L, sync.toServerTime(1000L))

        sync.reset()
        assertFalse(sync.isSynchronized)
        assertEquals(0L, sync.estimatedOffsetMs)
        assertEquals(1000L, sync.toServerTime(1000L))
    }
}
