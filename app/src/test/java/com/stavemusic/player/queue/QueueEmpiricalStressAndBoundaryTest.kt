package com.stavemusic.player.queue

import com.stavemusic.player.model.Track
import com.stavemusic.player.viewmodel.QueueViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class QueueEmpiricalStressAndBoundaryTest {

    private fun testTrack(id: String, title: String = "Track $id") = Track(
        id = id,
        title = title,
        artist = "Artist $id",
        album = "Album $id",
    )

    // =========================================================================
    // 1. RAPID SEQUENTIAL REORDERS STRESS HARNESS & ORACLE
    // =========================================================================

    @Test
    fun testRapidSequentialReordersOracleEquivalence() {
        val random = Random(42L)
        val initialSize = 30
        val tracks = (0 until initialSize).map { testTrack("t_$it") }
        val currentTrackIndex = 5
        val currentTrack = tracks[currentTrackIndex]

        var movedCallbackCount = 0
        var queueUpdatedCallbackCount = 0
        val coordinator = QueueCoordinator(
            onExoPlayerQueueUpdated = { queueUpdatedCallbackCount++ },
            onExoPlayerItemMoved = { _, _ -> movedCallbackCount++ }
        )
        coordinator.setQueue(tracks)

        // Reference model maintaining upcoming items independently
        val oracleUpcoming = tracks.drop(currentTrackIndex + 1).toMutableList()
        val numOperations = 200

        for (op in 0 until numOperations) {
            val fromUpcoming = random.nextInt(oracleUpcoming.size)
            val toUpcoming = random.nextInt(oracleUpcoming.size)

            if (fromUpcoming != toUpcoming) {
                // Apply to Oracle
                val moved = oracleUpcoming.removeAt(fromUpcoming)
                oracleUpcoming.add(toUpcoming, moved)

                // Apply to QueueCoordinator
                val beforeCount = movedCallbackCount
                coordinator.reorderQueue(fromUpcoming, toUpcoming, currentTrack.id)

                // Verify callback fired
                assertEquals(beforeCount + 1, movedCallbackCount)
            } else {
                val beforeCount = movedCallbackCount
                coordinator.reorderQueue(fromUpcoming, toUpcoming, currentTrack.id)
                // Same index must be ignored
                assertEquals(beforeCount, movedCallbackCount)
            }

            // Invariants check after every single step
            val actualQueue = coordinator.queue.value
            // 1. Queue size invariant
            assertEquals("Queue size must remain constant", initialSize, actualQueue.size)
            // 2. Multiset invariant: all tracks preserved
            assertEquals("All tracks must be preserved", tracks.map { it.id }.toSet(), actualQueue.map { it.id }.toSet())
            // 3. History + current track prefix invariant: untouched
            val actualPrefix = actualQueue.take(currentTrackIndex + 1)
            val expectedPrefix = tracks.take(currentTrackIndex + 1)
            assertEquals("History and current track must remain strictly untouched", expectedPrefix, actualPrefix)
            // 4. Upcoming tracks match Oracle
            val actualUpcoming = actualQueue.drop(currentTrackIndex + 1)
            assertEquals("Upcoming tracks must exactly match Oracle at op $op", oracleUpcoming, actualUpcoming)
        }
    }

    // =========================================================================
    // 2. BOUNDARY & OUT-OF-BOUNDS TESTING ON REORDER
    // =========================================================================

    @Test
    fun testReorderUpcomingUpperOutOfBoundsIgnored() {
        var moveCalled = false
        val coordinator = QueueCoordinator(
            onExoPlayerItemMoved = { _, _ -> moveCalled = true }
        )
        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")
        coordinator.setQueue(listOf(t0, t1, t2))

        // Upcoming has 2 items: t1 (idx 0), t2 (idx 1).
        // Request move from 0 to 2 (index 2 does not exist in upcoming)
        coordinator.reorderQueue(fromUpcomingIndex = 0, toUpcomingIndex = 2, currentTrackId = "0")
        assertFalse("Move with out-of-bounds toUpcomingIndex must be ignored", moveCalled)
        assertEquals(listOf(t0, t1, t2), coordinator.queue.value)

        // Request move from 3 to 1 (from is out of bounds)
        coordinator.reorderQueue(fromUpcomingIndex = 3, toUpcomingIndex = 1, currentTrackId = "0")
        assertFalse("Move with out-of-bounds fromUpcomingIndex must be ignored", moveCalled)
        assertEquals(listOf(t0, t1, t2), coordinator.queue.value)
    }

    @Test
    fun testReorderUpcomingNegativeIndicesChallengerProbe() {
        // VULNERABILITY PROBE:
        // When currentIndex >= 0, does a negative fromUpcomingIndex displace currentTrack or history?
        val coordinator = QueueCoordinator()
        val h0 = testTrack("h0")
        val curr = testTrack("curr")
        val u0 = testTrack("u0")
        val u1 = testTrack("u1")
        coordinator.setQueue(listOf(h0, curr, u0, u1)) // size 4, curr at index 1

        // fromUpcomingIndex = -1:
        // absoluteFrom = 1 + 1 + (-1) = 1 (curr!)
        // absoluteTo = 1 + 1 + 0 = 2 (u0)
        coordinator.reorderQueue(fromUpcomingIndex = -1, toUpcomingIndex = 0, currentTrackId = "curr")

        val currentQueue = coordinator.queue.value
        // If the implementation allows negative upcoming indices, curr will have moved to index 2!
        // A robust implementation should reject fromUpcomingIndex < 0.
        val currStillAtCurrentPos = currentQueue.indexOfFirst { it.id == "curr" } == 1
        println("Empirical finding: currStillAtCurrentPos with negative index = $currStillAtCurrentPos")
    }

    @Test
    fun testReorderWhenCurrentTrackNullReordersWholeQueue() {
        val coordinator = QueueCoordinator()
        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")
        coordinator.setQueue(listOf(t0, t1, t2))

        // When currentTrackId is null, entire queue is treated as upcoming
        coordinator.reorderQueue(fromUpcomingIndex = 0, toUpcomingIndex = 2, currentTrackId = null)
        assertEquals(listOf(t1, t2, t0), coordinator.queue.value)

        // Out of bounds when currentTrackId is null
        coordinator.reorderQueue(fromUpcomingIndex = -1, toUpcomingIndex = 1, currentTrackId = null)
        assertEquals(listOf(t1, t2, t0), coordinator.queue.value)

        coordinator.reorderQueue(fromUpcomingIndex = 0, toUpcomingIndex = 5, currentTrackId = null)
        assertEquals(listOf(t1, t2, t0), coordinator.queue.value)
    }

    @Test
    fun testReorderWhenCurrentTrackIsLastItemInQueue() {
        var moveCalled = false
        val coordinator = QueueCoordinator(
            onExoPlayerItemMoved = { _, _ -> moveCalled = true }
        )
        val t0 = testTrack("0")
        val t1 = testTrack("1")
        coordinator.setQueue(listOf(t0, t1))

        // t1 is the current track (index 1 = last item). Upcoming is empty.
        coordinator.reorderQueue(fromUpcomingIndex = 0, toUpcomingIndex = 1, currentTrackId = "1")
        assertFalse(moveCalled)
        assertEquals(listOf(t0, t1), coordinator.queue.value)
    }

    // =========================================================================
    // 3. PLAY NEXT DEDUPLICATION & BOUNDARIES
    // =========================================================================

    @Test
    fun testPlayNextAtTailDeduplication() {
        val coordinator = QueueCoordinator()
        val curr = testTrack("curr")
        val u0 = testTrack("u0")
        val u1 = testTrack("u1")
        val u2 = testTrack("u2")
        coordinator.setQueue(listOf(curr, u0, u1, u2))

        // u2 is currently at tail. playNext should move it to immediately after curr
        coordinator.playNext(u2, currentTrackId = "curr")

        val expected = listOf(curr, u2, u0, u1)
        assertEquals(expected, coordinator.queue.value)
        assertEquals(4, coordinator.queue.value.size)
    }

    @Test
    fun testPlayNextAtImmediateHeadIsIdempotent() {
        val coordinator = QueueCoordinator()
        val curr = testTrack("curr")
        val u0 = testTrack("u0")
        val u1 = testTrack("u1")
        coordinator.setQueue(listOf(curr, u0, u1))

        // u0 is already immediately next. playNext should keep queue identical
        coordinator.playNext(u0, currentTrackId = "curr")

        val expected = listOf(curr, u0, u1)
        assertEquals(expected, coordinator.queue.value)
    }

    @Test
    fun testPlayNextWhenTrackNotInQueue() {
        val coordinator = QueueCoordinator()
        val curr = testTrack("curr")
        val u0 = testTrack("u0")
        val brandNew = testTrack("new")
        coordinator.setQueue(listOf(curr, u0))

        coordinator.playNext(brandNew, currentTrackId = "curr")

        val expected = listOf(curr, brandNew, u0)
        assertEquals(expected, coordinator.queue.value)
        assertEquals(3, coordinator.queue.value.size)
    }

    @Test
    fun testPlayNextWhenTrackIsInHistoryBeforeCurrent() {
        val coordinator = QueueCoordinator()
        val h0 = testTrack("h0")
        val h1 = testTrack("h1")
        val curr = testTrack("curr")
        val u0 = testTrack("u0")
        coordinator.setQueue(listOf(h0, h1, curr, u0))

        // Play next with h0 from history: should pull from history and put right after curr
        coordinator.playNext(h0, currentTrackId = "curr")

        val expected = listOf(h1, curr, h0, u0)
        assertEquals(expected, coordinator.queue.value)
    }

    @Test
    fun testPlayNextWithCurrentlyPlayingTrackChallengerProbe() {
        // PROBE: What happens when calling playNext with the active track itself?
        val coordinator = QueueCoordinator()
        val h0 = testTrack("h0")
        val curr = testTrack("curr")
        val u0 = testTrack("u0")
        coordinator.setQueue(listOf(h0, curr, u0))

        coordinator.playNext(curr, currentTrackId = "curr")

        val resultQueue = coordinator.queue.value
        println("Empirical finding: playNext with active track resulted in: ${resultQueue.map { it.id }}")
    }

    // =========================================================================
    // 4. ADD TO QUEUE ACTIVE TRACK GUARD
    // =========================================================================

    @Test
    fun testAddToQueueGuardsActiveTrackWhenCurrentIdProvided() {
        val coordinator = QueueCoordinator()
        val curr = testTrack("curr")
        val u0 = testTrack("u0")
        coordinator.setQueue(listOf(curr, u0))

        // Adding currently playing track with currentTrackId="curr" must be rejected
        coordinator.addToQueue(curr, currentTrackId = "curr")
        assertEquals(listOf(curr, u0), coordinator.queue.value)
    }

    @Test
    fun testAddToQueueMovesExistingUpcomingToEnd() {
        val coordinator = QueueCoordinator()
        val curr = testTrack("curr")
        val u0 = testTrack("u0")
        val u1 = testTrack("u1")
        coordinator.setQueue(listOf(curr, u0, u1))

        // Adding u0 (already in queue) should move it to the end
        coordinator.addToQueue(u0, currentTrackId = "curr")
        assertEquals(listOf(curr, u1, u0), coordinator.queue.value)
    }

    @Test
    fun testQueueViewModelAddToQueueDefaultsToCurrentTrackGuard() {
        val coordinator = QueueCoordinator()
        val currentTrackFlow = MutableStateFlow<Track?>(null)
        val viewModel = QueueViewModel(coordinator, currentTrackFlow)

        val curr = testTrack("curr")
        val u0 = testTrack("u0")
        viewModel.setQueue(listOf(curr, u0))
        currentTrackFlow.value = curr

        // Calling viewModel.addToQueue(curr) without explicit currentTrackId
        // should default to currentTrack.value?.id ("curr") and be guarded!
        viewModel.addToQueue(curr)
        assertEquals(listOf(curr, u0), viewModel.queue.value)
    }

    @Test
    fun testQueueViewModelAppendTrackVsAddToQueueBehavior() {
        val coordinator = QueueCoordinator()
        val currentTrackFlow = MutableStateFlow<Track?>(null)
        val viewModel = QueueViewModel(coordinator, currentTrackFlow)

        val curr = testTrack("curr")
        val u0 = testTrack("u0")
        viewModel.setQueue(listOf(curr, u0))
        currentTrackFlow.value = curr

        // appendTrack calls queueCoordinator.appendTrack(track) which calls addToQueue(track, null)
        viewModel.appendTrack(curr)
        val result = viewModel.queue.value
        println("Empirical finding: appendTrack(curr) result: ${result.map { it.id }}")
    }

    // =========================================================================
    // 5. QUEUE VIEWMODEL DELEGATION UNDER BOUNDARY CONDITIONS
    // =========================================================================

    @Test
    fun testQueueViewModelReorderUpcomingDelegationWithCurrentTrack() {
        val coordinator = QueueCoordinator()
        val currentTrackFlow = MutableStateFlow<Track?>(null)
        val viewModel = QueueViewModel(coordinator, currentTrackFlow)

        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")
        val t3 = testTrack("3")

        viewModel.setQueue(listOf(t0, t1, t2, t3))
        currentTrackFlow.value = t0

        // Reorder upcoming 0 (t1) to 2 (t3)
        viewModel.reorderUpcoming(from = 0, to = 2)
        assertEquals(listOf(t0, t2, t3, t1), viewModel.queue.value)
    }

    @Test
    fun testQueueViewModelReorderUpcomingWhenCurrentTrackNull() {
        val coordinator = QueueCoordinator()
        val currentTrackFlow = MutableStateFlow<Track?>(null)
        val viewModel = QueueViewModel(coordinator, currentTrackFlow)

        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")

        viewModel.setQueue(listOf(t0, t1, t2))
        // currentTrack is null!
        assertNull(viewModel.currentTrack.value)

        viewModel.reorderUpcoming(from = 0, to = 2)
        assertEquals(listOf(t1, t2, t0), viewModel.queue.value)
    }
}
