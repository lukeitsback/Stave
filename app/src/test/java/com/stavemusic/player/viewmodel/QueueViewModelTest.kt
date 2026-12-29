package com.stavemusic.player.viewmodel

import com.stavemusic.player.model.Track
import com.stavemusic.player.queue.QueueCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueViewModelTest {

    @Test
    fun `test queue viewModel reflects coordinator state and mutations`() {
        val coordinator = QueueCoordinator()
        val viewModel = QueueViewModel(coordinator)

        val track1 = Track(id = "t1", title = "Track 1", artist = "Artist 1")
        val track2 = Track(id = "t2", title = "Track 2", artist = "Artist 2")
        val track3 = Track(id = "t3", title = "Track 3", artist = "Artist 3")

        viewModel.setQueue(listOf(track1, track2))
        assertEquals(2, viewModel.queue.value.size)
        assertEquals("t1", viewModel.queue.value[0].id)

        viewModel.addToQueue(track3)
        assertEquals(3, viewModel.queue.value.size)
        assertEquals("t3", viewModel.queue.value[2].id)

        viewModel.removeTrackFromQueue("t2")
        assertEquals(2, viewModel.queue.value.size)
        assertTrue(viewModel.queue.value.none { it.id == "t2" })

        viewModel.setRepeatMode(1)
        assertEquals(1, viewModel.repeatMode.value)

        viewModel.cycleRepeatMode()
        assertEquals(2, viewModel.repeatMode.value)

        viewModel.cycleRepeatMode()
        assertEquals(0, viewModel.repeatMode.value)
    }

    @Test
    fun `test queue viewModel playNext and appendTrack delegation`() {
        val coordinator = QueueCoordinator()
        val viewModel = QueueViewModel(coordinator)

        val t1 = Track(id = "t1", title = "Track 1", artist = "Artist 1")
        val t2 = Track(id = "t2", title = "Track 2", artist = "Artist 2")
        val tx = Track(id = "tx", title = "Track X", artist = "Artist X")
        val ty = Track(id = "ty", title = "Track Y", artist = "Artist Y")

        viewModel.setQueue(listOf(t1, t2))
        viewModel.setCurrentTrack(t1)

        // playNext should insert tx directly after t1
        viewModel.playNext(tx)
        assertEquals(listOf(t1, tx, t2), viewModel.queue.value)

        // appendTrack should add ty to the end
        viewModel.appendTrack(ty)
        assertEquals(listOf(t1, tx, t2, ty), viewModel.queue.value)
    }

    @Test
    fun `test queue viewModel reorderUpcoming and removeFromQueue delegation`() {
        val coordinator = QueueCoordinator()
        val viewModel = QueueViewModel(coordinator)

        val t0 = Track(id = "t0", title = "Track 0", artist = "Artist 0")
        val t1 = Track(id = "t1", title = "Track 1", artist = "Artist 1")
        val t2 = Track(id = "t2", title = "Track 2", artist = "Artist 2")

        viewModel.setQueue(listOf(t0, t1, t2))
        viewModel.setCurrentTrack(t0)

        // Upcoming is [t1, t2]. Reorder upcoming from 0 to 1.
        viewModel.reorderUpcoming(from = 0, to = 1)
        assertEquals(listOf(t0, t2, t1), viewModel.queue.value)

        // removeFromQueue should alias removeTrackFromQueue
        viewModel.removeFromQueue("t2")
        assertEquals(listOf(t0, t1), viewModel.queue.value)
    }

    @Test
    fun `test queue viewModel currentTrack reactive binding`() {
        val coordinator = QueueCoordinator()
        val currentTrackFlow = kotlinx.coroutines.flow.MutableStateFlow<Track?>(null)
        val viewModel = QueueViewModel(coordinator, currentTrackFlow)

        val track = Track(id = "t1", title = "Track 1", artist = "Artist 1")
        assertEquals(null, viewModel.currentTrack.value)

        currentTrackFlow.value = track
        assertEquals(track, viewModel.currentTrack.value)
    }
}
