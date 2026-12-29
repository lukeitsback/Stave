package com.stavemusic.player.viewmodel

import com.stavemusic.player.party.PartyCoordinator
import com.stavemusic.player.playback.StreamUrlCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PartyViewModelTest {

    private val testScope = CoroutineScope(Dispatchers.Unconfined)
    private val streamCache = StreamUrlCache(prefsProvider = { null }, isOnWifi = { true })

    @Test
    fun `test party viewModel reflects coordinator state and search`() {
        val coordinator = PartyCoordinator(
            scope = testScope,
            streamCache = streamCache,
            getPlayer = { null },
            getCurrentTrack = { null },
            isLiked = { false },
            isPlaying = { false },
            getProgressSeconds = { 0 },
            playTrackFromParty = { _, _ -> },
            togglePlayPauseAction = {},
            resolveAudioUrl = { null },
            buildMediaItem = { _, _ -> androidx.media3.common.MediaItem.Builder().build() },
            onPlaybackError = {},
            onTrackChanged = {},
            onQueueChanged = {},
            onProgressChanged = {}
        )

        val viewModel = PartyViewModel(coordinator)

        val state = viewModel.partyState.value
        assertFalse(state.isConnected)
        assertFalse(state.isHost)
        assertNull(viewModel.partyInviteCode.value)

        viewModel.updatePartySearch("Queen")
        assertEquals("Queen", viewModel.partySearchQuery.value)

        viewModel.updatePartySearch("")
        assertEquals("", viewModel.partySearchQuery.value)
    }

    @Test
    fun `test party viewModel room operations and state delegation`() {
        val coordinator = PartyCoordinator(
            scope = testScope,
            streamCache = streamCache,
            getPlayer = { null },
            getCurrentTrack = { null },
            isLiked = { false },
            isPlaying = { false },
            getProgressSeconds = { 0 },
            playTrackFromParty = { _, _ -> },
            togglePlayPauseAction = {},
            resolveAudioUrl = { null },
            buildMediaItem = { _, _ -> androidx.media3.common.MediaItem.Builder().build() },
            onPlaybackError = {},
            onTrackChanged = {},
            onQueueChanged = {},
            onProgressChanged = {}
        )

        val viewModel = PartyViewModel(coordinator)

        // Reactive StateFlows
        assertFalse(viewModel.isHost.value)
        assertNull(viewModel.roomCode.value)

        // Room operation methods should not crash
        viewModel.createRoom("HostUser")
        viewModel.joinRoom("ABC123", "GuestUser")
        viewModel.toggleGuestControls(true)
        viewModel.togglePlayback()
        viewModel.leaveRoom()
        viewModel.release()
    }
}
