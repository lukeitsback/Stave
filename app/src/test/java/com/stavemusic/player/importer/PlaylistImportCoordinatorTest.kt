package com.stavemusic.player.importer

import com.stavemusic.player.model.Playlist
import com.stavemusic.player.network.PlaylistImportTrackDto
import com.stavemusic.player.network.PlaylistImportUrlResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistImportCoordinatorTest {

    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun testServiceSelection() {
        val coordinator = PlaylistImportCoordinator(
            scope = testScope,
            getUserPlaylists = { emptyList() },
            onSaveUserPlaylists = {}
        )

        val initialService = coordinator.playlistImportState.value.service
        assertEquals(MusicService.TIDAL, initialService)
    }

    @Test
    fun testPlaylistSelectionToggle() {
        val coordinator = PlaylistImportCoordinator(
            scope = testScope,
            getUserPlaylists = { emptyList() },
            onSaveUserPlaylists = {}
        )

        coordinator.setImportPlaylistSelected("p1", true)
        assertTrue(coordinator.playlistImportState.value.selectedPlaylistIds.contains("p1"))

        coordinator.setImportPlaylistSelected("p2", true)
        assertEquals(setOf("p1", "p2"), coordinator.playlistImportState.value.selectedPlaylistIds)

        coordinator.setImportPlaylistSelected("p1", false)
        assertEquals(setOf("p2"), coordinator.playlistImportState.value.selectedPlaylistIds)
    }

    @Test
    fun testAnalyzeEmptyUrlSetsError() {
        val coordinator = PlaylistImportCoordinator(
            scope = testScope,
            getUserPlaylists = { emptyList() },
            onSaveUserPlaylists = {}
        )

        coordinator.analyzePlaylistUrl("   ")
        assertNotNull(coordinator.playlistImportState.value.error)
        assertFalse(coordinator.playlistImportState.value.urlLoading)
    }

    @Test
    fun testConfirmImportPlaylistLazyStreamResolution() {
        var savedPlaylists: List<Playlist>? = null
        val coordinator = PlaylistImportCoordinator(
            scope = testScope,
            getUserPlaylists = { emptyList() },
            onSaveUserPlaylists = { savedPlaylists = it }
        )

        val fakeTracks = listOf(
            PlaylistImportTrackDto(
                id = "sp_1",
                title = "Espresso",
                artist = "Sabrina Carpenter",
                album = "Short n' Sweet",
                durationSeconds = 175,
                coverUrl = "https://example.com/espresso.jpg"
            ),
            PlaylistImportTrackDto(
                id = "sp_2",
                title = "Taste",
                artist = "Sabrina Carpenter",
                album = "Short n' Sweet",
                durationSeconds = 157,
                coverUrl = "https://example.com/taste.jpg"
            )
        )

        // Set state with simulated urlPreview
        val stateField = PlaylistImportCoordinator::class.java.getDeclaredField("_playlistImportState")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val stateFlow = stateField.get(coordinator) as kotlinx.coroutines.flow.MutableStateFlow<PlaylistImportUiState>
        stateFlow.value = stateFlow.value.copy(
            urlPreview = PlaylistImportUrlResponse(
                title = "My Pop Hits",
                coverUrl = "https://example.com/cover.jpg",
                trackCount = 2,
                tracks = fakeTracks
            ),
            detectedProvider = "Spotify"
        )

        // Confirm import
        coordinator.confirmImportPlaylist()

        assertNotNull(savedPlaylists)
        val saved = savedPlaylists!!.first()
        assertEquals("My Pop Hits", saved.title)
        assertEquals(2, saved.trackCount)
        assertEquals(2, saved.tracks.size)
        assertEquals("https://example.com/cover.jpg", saved.coverUrl)

        // VERIFY CRITICAL ARCHITECTURAL REQUIREMENT: ZERO STREAM RESOLUTION AT IMPORT
        // Every single track must have streamUrl == null, deferring resolution to playback time!
        for (track in saved.tracks) {
            assertNull("Stream URL must be null for lazy resolution", track.streamUrl)
            assertTrue("Track ID must be generated", track.id.isNotBlank())
            assertTrue("Track title must not be blank", track.title.isNotBlank())
            assertTrue("Track artist must not be blank", track.artist.isNotBlank())
        }

        // Verify state is reset
        assertNull(coordinator.playlistImportState.value.urlPreview)
        assertNotNull(coordinator.playlistImportState.value.message)
        assertTrue(coordinator.playlistImportState.value.message!!.contains("importata con successo"))
    }

    @Test
    fun testClearUrlPreview() {
        val coordinator = PlaylistImportCoordinator(
            scope = testScope,
            getUserPlaylists = { emptyList() },
            onSaveUserPlaylists = {}
        )

        val stateField = PlaylistImportCoordinator::class.java.getDeclaredField("_playlistImportState")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val stateFlow = stateField.get(coordinator) as kotlinx.coroutines.flow.MutableStateFlow<PlaylistImportUiState>
        stateFlow.value = stateFlow.value.copy(
            urlPreview = PlaylistImportUrlResponse(title = "Test", trackCount = 1),
            detectedProvider = "Deezer",
            error = "some error"
        )

        coordinator.clearUrlPreview()
        assertNull(coordinator.playlistImportState.value.urlPreview)
        assertNull(coordinator.playlistImportState.value.detectedProvider)
        assertNull(coordinator.playlistImportState.value.error)
    }
}
