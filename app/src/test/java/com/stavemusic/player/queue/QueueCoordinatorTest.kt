package com.stavemusic.player.queue

import com.stavemusic.player.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueCoordinatorTest {

    private fun testTrack(id: String, title: String = "Title $id") = Track(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
    )

    @Test
    fun testAddToQueueAndRemove() {
        var updatedQueue: List<Track>? = null
        val coordinator = QueueCoordinator(
            onExoPlayerQueueUpdated = { updatedQueue = it }
        )

        val t1 = testTrack("1")
        val t2 = testTrack("2")

        coordinator.addToQueue(t1)
        assertEquals(listOf(t1), coordinator.queue.value)
        assertEquals(listOf(t1), updatedQueue)

        coordinator.addToQueue(t2)
        assertEquals(listOf(t1, t2), coordinator.queue.value)
        assertEquals(listOf(t1, t2), updatedQueue)

        coordinator.removeTrackFromQueue("1")
        assertEquals(listOf(t2), coordinator.queue.value)
        assertEquals(listOf(t2), updatedQueue)
    }

    @Test
    fun testClearQueue() {
        val coordinator = QueueCoordinator()
        val t1 = testTrack("1")
        val t2 = testTrack("2")

        coordinator.setQueue(listOf(t1, t2))
        assertEquals(2, coordinator.queue.value.size)

        coordinator.clearQueue(currentTrack = t1)
        assertEquals(listOf(t1), coordinator.queue.value)

        coordinator.clearQueue(currentTrack = null)
        assertTrue(coordinator.queue.value.isEmpty())
    }

    @Test
    fun testReorderQueue() {
        var movedFrom: Int? = null
        var movedTo: Int? = null
        val coordinator = QueueCoordinator(
            onExoPlayerItemMoved = { from, to ->
                movedFrom = from
                movedTo = to
            }
        )

        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")
        val t3 = testTrack("3")

        coordinator.setQueue(listOf(t0, t1, t2, t3))

        // Reorder upcoming items: move t1 (index 0 among upcoming) to position of t3 (index 2 among upcoming)
        coordinator.reorderQueue(fromUpcomingIndex = 0, toUpcomingIndex = 2, currentTrackId = "0")

        assertEquals(listOf(t0, t2, t3, t1), coordinator.queue.value)
        assertEquals(1, movedFrom)
        assertEquals(3, movedTo)
    }

    @Test
    fun testShuffleAndUnshuffleDeterministic() {
        val coordinator = QueueCoordinator()
        val current = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")
        val t3 = testTrack("3")
        val initialQueue = listOf(current, t1, t2, t3)

        coordinator.setQueue(initialQueue)
        assertFalse(coordinator.isShuffle.value)

        // Enable shuffle
        val shuffled = coordinator.toggleShuffle(currentTrack = current)
        assertTrue(shuffled)
        assertTrue(coordinator.isShuffle.value)
        assertEquals(current, coordinator.queue.value.first())
        assertEquals(4, coordinator.queue.value.size)

        // Disable shuffle: should restore original queue
        val unshuffled = coordinator.toggleShuffle(currentTrack = current)
        assertFalse(unshuffled)
        assertFalse(coordinator.isShuffle.value)
        assertEquals(initialQueue, coordinator.queue.value)
    }

    @Test
    fun testRepeatModeCycle() {
        val coordinator = QueueCoordinator()
        assertEquals(0, coordinator.repeatMode.value) // OFF

        coordinator.cycleRepeatMode()
        assertEquals(1, coordinator.repeatMode.value) // REPEAT_ALL

        coordinator.cycleRepeatMode()
        assertEquals(2, coordinator.repeatMode.value) // REPEAT_ONE

        coordinator.cycleRepeatMode()
        assertEquals(0, coordinator.repeatMode.value) // OFF
    }

    @Test
    fun testPlayNextInsertsImmediatelyAfterCurrentTrack() {
        var updatedQueue: List<Track>? = null
        val coordinator = QueueCoordinator(
            onExoPlayerQueueUpdated = { updatedQueue = it }
        )

        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")
        val tx = testTrack("X")

        coordinator.setQueue(listOf(t0, t1, t2))
        coordinator.playNext(tx, currentTrackId = "0")

        val expected = listOf(t0, tx, t1, t2)
        assertEquals(expected, coordinator.queue.value)
        assertEquals(expected, updatedQueue)
    }

    @Test
    fun testPlayNextDeduplicatesExistingUpcomingTrack() {
        var updatedQueue: List<Track>? = null
        val coordinator = QueueCoordinator(
            onExoPlayerQueueUpdated = { updatedQueue = it }
        )

        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")
        val t3 = testTrack("3")

        coordinator.setQueue(listOf(t0, t1, t2, t3))
        // Move t3 from the end to right after t0
        coordinator.playNext(t3, currentTrackId = "0")

        val expected = listOf(t0, t3, t1, t2)
        assertEquals(expected, coordinator.queue.value)
        assertEquals(expected, updatedQueue)
    }

    @Test
    fun testPlayNextWhenNoCurrentTrackInsertsAtHead() {
        val coordinator = QueueCoordinator()
        val t1 = testTrack("1")
        val t2 = testTrack("2")
        val tx = testTrack("X")

        coordinator.setQueue(listOf(t1, t2))
        coordinator.playNext(tx, currentTrackId = null)

        assertEquals(listOf(tx, t1, t2), coordinator.queue.value)
    }

    @Test
    fun testAppendTrackAddsToEndAndDeduplicates() {
        var updatedQueue: List<Track>? = null
        val coordinator = QueueCoordinator(
            onExoPlayerQueueUpdated = { updatedQueue = it }
        )

        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val tx = testTrack("X")

        coordinator.setQueue(listOf(t0, t1))
        coordinator.appendTrack(tx)

        assertEquals(listOf(t0, t1, tx), coordinator.queue.value)
        assertEquals(listOf(t0, t1, tx), updatedQueue)

        // Appending t0 when not guarded moves it to the end
        coordinator.appendTrack(t0)
        assertEquals(listOf(t1, tx, t0), coordinator.queue.value)
    }

    @Test
    fun testAddToQueueGuardsCurrentlyPlayingTrack() {
        val coordinator = QueueCoordinator()
        val t0 = testTrack("0")
        val t1 = testTrack("1")

        coordinator.setQueue(listOf(t0, t1))
        // Try adding t0 with currentTrackId="0"
        coordinator.addToQueue(t0, currentTrackId = "0")

        // Should NOT displace t0 to the end
        assertEquals(listOf(t0, t1), coordinator.queue.value)
    }

    @Test
    fun testReorderUpcomingOutOfBoundsIgnored() {
        var moveCalled = false
        val coordinator = QueueCoordinator(
            onExoPlayerItemMoved = { _, _ -> moveCalled = true }
        )

        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")

        coordinator.setQueue(listOf(t0, t1, t2))
        coordinator.reorderQueue(fromUpcomingIndex = -1, toUpcomingIndex = 5, currentTrackId = "0")

        assertEquals(listOf(t0, t1, t2), coordinator.queue.value)
        assertFalse(moveCalled)
    }

    @Test
    fun testReorderUpcomingSameIndexIgnored() {
        var moveCalled = false
        val coordinator = QueueCoordinator(
            onExoPlayerItemMoved = { _, _ -> moveCalled = true }
        )

        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")

        coordinator.setQueue(listOf(t0, t1, t2))
        coordinator.reorderQueue(fromUpcomingIndex = 1, toUpcomingIndex = 1, currentTrackId = "0")

        assertEquals(listOf(t0, t1, t2), coordinator.queue.value)
        assertFalse(moveCalled)
    }

    @Test
    fun testReorderQueueCallsQueueUpdatedCallback() {
        var updatedQueue: List<Track>? = null
        var movedFrom: Int? = null
        var movedTo: Int? = null

        val coordinator = QueueCoordinator(
            onExoPlayerQueueUpdated = { updatedQueue = it },
            onExoPlayerItemMoved = { from, to ->
                movedFrom = from
                movedTo = to
            }
        )

        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")

        coordinator.setQueue(listOf(t0, t1, t2))
        coordinator.reorderQueue(fromUpcomingIndex = 0, toUpcomingIndex = 1, currentTrackId = "0")

        val expected = listOf(t0, t2, t1)
        assertEquals(expected, coordinator.queue.value)
        assertEquals(expected, updatedQueue)
        assertEquals(1, movedFrom)
        assertEquals(2, movedTo)
    }

    @Test
    fun testReorderUpcomingWithHistoryTracksPreserved() {
        var movedFrom: Int? = null
        var movedTo: Int? = null

        val coordinator = QueueCoordinator(
            onExoPlayerItemMoved = { from, to ->
                movedFrom = from
                movedTo = to
            }
        )

        val h0 = testTrack("h0")
        val h1 = testTrack("h1")
        val current = testTrack("curr")
        val u0 = testTrack("u0")
        val u1 = testTrack("u1")
        val u2 = testTrack("u2")

        coordinator.setQueue(listOf(h0, h1, current, u0, u1, u2))
        // Upcoming items are [u0, u1, u2]. Move u0 (upcoming 0) to position of u2 (upcoming 2).
        coordinator.reorderQueue(fromUpcomingIndex = 0, toUpcomingIndex = 2, currentTrackId = "curr")

        // Absolute index of u0 is 3, absolute index of u2 is 5
        assertEquals(3, movedFrom)
        assertEquals(5, movedTo)
        assertEquals(listOf(h0, h1, current, u1, u2, u0), coordinator.queue.value)
    }

    @Test
    fun testRemoveTrackFromQueueTriggersExoPlayerItemRemoved() {
        var removedId: String? = null
        val coordinator = QueueCoordinator(
            onExoPlayerItemRemoved = { removedId = it }
        )

        val t0 = testTrack("0")
        val t1 = testTrack("1")

        coordinator.setQueue(listOf(t0, t1))
        coordinator.removeTrackFromQueue("1")

        assertEquals(listOf(t0), coordinator.queue.value)
        assertEquals("1", removedId)
    }

    @Test
    fun testRemoveTrackFromQueueNonExistentDoesNotCorrupt() {
        val coordinator = QueueCoordinator()
        val t0 = testTrack("0")
        val t1 = testTrack("1")

        coordinator.setQueue(listOf(t0, t1))
        coordinator.removeTrackFromQueue("non_existent_id")

        assertEquals(listOf(t0, t1), coordinator.queue.value)
    }

    @Test
    fun testPlayTracksShuffled_forceNewTrack_selectsDifferentTrackAndShuffles() {
        val coordinator = QueueCoordinator()
        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val t2 = testTrack("2")
        val t3 = testTrack("3")
        val tracks = listOf(t0, t1, t2, t3)

        // With t0 currently playing and forceNewTrack = true, the resulting first track MUST NOT be t0
        val shuffled = coordinator.playTracksShuffled(tracks, currentPlayingTrack = t0, forceNewTrack = true)
        assertEquals(4, shuffled.size)
        assertTrue(coordinator.isShuffle.value)
        // First track must be one of the other tracks
        assertTrue(shuffled.first().id != t0.id)
        // All tracks must be present
        assertEquals(setOf("0", "1", "2", "3"), shuffled.map { it.id }.toSet())
    }

    @Test
    fun testResetShuffle_restoresOriginalSequentialState() {
        val coordinator = QueueCoordinator()
        val t0 = testTrack("0")
        val t1 = testTrack("1")
        val tracks = listOf(t0, t1)

        coordinator.playTracksShuffled(tracks, forceNewTrack = true)
        assertTrue(coordinator.isShuffle.value)

        coordinator.resetShuffle()
        assertFalse(coordinator.isShuffle.value)
    }
}
