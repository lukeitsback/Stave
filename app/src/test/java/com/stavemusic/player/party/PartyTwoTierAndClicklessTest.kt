package com.stavemusic.player.party

import com.stavemusic.player.playback.StreamUrlCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyTwoTierAndClicklessTest {

    private val streamCache = StreamUrlCache(prefsProvider = { null }, isOnWifi = { true })

    private fun newCoordinator(
        scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined),
        isPlaying: () -> Boolean = { false },
        hostBackgroundGraceMs: Long = PartyCoordinator.HOST_BACKGROUND_GRACE_MS
    ): PartyCoordinator = PartyCoordinator(
        scope = scope,
        streamCache = streamCache,
        getPlayer = { null },
        getCurrentTrack = { null },
        isLiked = { false },
        isPlaying = isPlaying,
        getProgressSeconds = { 0 },
        playTrackFromParty = { _, _ -> },
        togglePlayPauseAction = {},
        resolveAudioUrl = { null },
        buildMediaItem = { _, _ -> androidx.media3.common.MediaItem.Builder().build() },
        onPlaybackError = {},
        onTrackChanged = {},
        onQueueChanged = {},
        onProgressChanged = {},
        hostBackgroundGraceMs = hostBackgroundGraceMs
    )

    @Test
    fun testSpeedStabilizationIntervalConstant() {
        assertEquals(500L, PartyCoordinator.SPEED_STABILIZATION_INTERVAL_MS)
    }

    @Test
    fun testTwoTier_onAppBackgrounded_whenIdle_disconnectsGuestWebSocket() {
        val coordinator = newCoordinator(isPlaying = { false })
        coordinator.onAppBackgrounded()
        assertFalse(coordinator.partyState.value.isConnected)
        coordinator.onAppForegrounded()
        assertFalse(coordinator.partyState.value.isConnected)
    }

    @Test
    fun testTwoTier_onAppBackgrounded_tier2CancelsAllActiveGuestJobs() {
        val coordinator = newCoordinator(isPlaying = { false })
        coordinator.seedActiveLoopsForTesting(isHost = false, listenAlongEnabled = true)
        assertTrue(coordinator.hasActiveBackgroundJobsForTesting())

        coordinator.onAppBackgrounded()
        assertFalse(coordinator.partyState.value.isConnected)
        assertFalse("Tutti i loop Party guest devono essere sospesi in Tier 2", coordinator.hasActiveBackgroundJobsForTesting())
    }

    @Test
    fun testTwoTier_hostPausedInBackground_usesShareGraceWindowBeforeTier2() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val coordinator = newCoordinator(
                scope = scope,
                isPlaying = { false },
                hostBackgroundGraceMs = 80L
            )
            coordinator.seedActiveLoopsForTesting(isHost = true, listenAlongEnabled = true)

            coordinator.onAppBackgrounded()
            assertTrue("Host resta connesso durante la finestra di grazia", coordinator.partyState.value.isConnected)
            assertTrue(coordinator.isHostBackgroundGraceActiveForTesting())

            delay(130L)
            assertFalse("Dopo la scadenza del grace timer l'host entra in Tier 2", coordinator.partyState.value.isConnected)
            assertFalse(coordinator.hasActiveBackgroundJobsForTesting())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun testTwoTier_onAppBackgrounded_tier1WidensNtpIntervalTo60sAndForegroundRestores30s() {
        val coordinator = newCoordinator(isPlaying = { true })
        coordinator.seedActiveLoopsForTesting(isHost = true, listenAlongEnabled = true)
        coordinator.onAppBackgrounded()
        assertTrue("Host in riproduzione resta in Tier 1", coordinator.partyState.value.isConnected)
        assertEquals(
            PartyNtpSynchronizer.BACKGROUND_STEADY_INTERVAL_MS,
            coordinator.currentNtpSteadyIntervalForTesting()
        )

        coordinator.onAppForegrounded()
        assertEquals(
            PartyNtpSynchronizer.FOREGROUND_STEADY_INTERVAL_MS,
            coordinator.currentNtpSteadyIntervalForTesting()
        )
        coordinator.leaveParty()
    }

    @Test
    fun testPartyContinuousSpeed_boundsAndTolerance() {
        assertEquals(1.00f, PartyClockSync.calculateContinuousSpeed(0L), 0.0001f)
        assertEquals(1.00f, PartyClockSync.calculateContinuousSpeed(18L), 0.0001f)
        assertEquals(1.00f, PartyClockSync.calculateContinuousSpeed(-18L), 0.0001f)

        val speedSmallAhead = PartyClockSync.calculateContinuousSpeed(150L)
        assertTrue(speedSmallAhead < 1.0f)
        assertTrue(speedSmallAhead >= 0.985f)

        val speedSmallBehind = PartyClockSync.calculateContinuousSpeed(-150L)
        assertTrue(speedSmallBehind > 1.0f)
        assertTrue(speedSmallBehind <= 1.015f)

        val speedModAhead = PartyClockSync.calculateContinuousSpeed(800L)
        assertTrue(speedModAhead < 0.985f)
        assertTrue(speedModAhead >= 0.96f)

        val speedModBehind = PartyClockSync.calculateContinuousSpeed(-800L)
        assertTrue(speedModBehind > 1.015f)
        assertTrue(speedModBehind <= 1.04f)
    }

    @Test
    fun testApplyPartyState_preservesNtpSyncMetadata() {
        val coordinator = newCoordinator(isPlaying = { false })
        coordinator.seedActiveLoopsForTesting(
            isHost = false,
            listenAlongEnabled = false,
            ntpOffsetMs = 142L,
            ntpRttMs = 38L,
            isClockSynced = true
        )

        coordinator.applyPartyState(
            wire = PartyWireState(
                type = "state",
                roomCode = "TEST99",
                isPlaying = false,
                positionSeconds = 12,
                positionMs = 12_000L,
                allowGuestControls = true
            ),
            isHost = false
        )

        val updated = coordinator.partyState.value
        assertTrue("isClockSynced deve essere preservato dopo applyPartyState", updated.isClockSynced)
        assertEquals(142L, updated.ntpOffsetMs)
        assertEquals(38L, updated.ntpRttMs)
        assertTrue(updated.allowGuestControls)
        coordinator.leaveParty()
    }

    @Test
    fun testPartyNtpAdaptiveInterval_backsOffWhenDriftIsStable() {
        val testScope = CoroutineScope(Dispatchers.Unconfined)
        val ntp = PartyNtpSynchronizer(testScope) {}
        assertEquals(250L, ntp.nextPollDelayMs(pingsSent = 1))

        for (i in 1..7) {
            val t1 = i * 1_000L
            ntp.onPong(t1 = t1, t2 = t1 - 85L, t3 = t1 - 85L, t4 = t1 + 30L)
        }
        assertTrue(ntp.isSynchronized)
        assertTrue(ntp.isDriftStable)
        assertEquals(
            PartyNtpSynchronizer.FOREGROUND_STEADY_INTERVAL_MS,
            ntp.nextPollDelayMs(pingsSent = 7)
        )

        ntp.setSteadyIntervalMs(PartyNtpSynchronizer.BACKGROUND_STEADY_INTERVAL_MS)
        assertEquals(
            PartyNtpSynchronizer.BACKGROUND_STEADY_INTERVAL_MS,
            ntp.nextPollDelayMs(pingsSent = 8)
        )
    }

    @Test
    fun testReconnectBackoff_usesBoundedJitter() {
        val partyLow = PartyCoordinator.computeReconnectDelayMs(attempt = 2, randomFraction = 0.0)
        val partyHigh = PartyCoordinator.computeReconnectDelayMs(attempt = 2, randomFraction = 1.0)
        assertEquals(1_500L, partyLow)
        assertEquals(3_000L, partyHigh)
    }
}
