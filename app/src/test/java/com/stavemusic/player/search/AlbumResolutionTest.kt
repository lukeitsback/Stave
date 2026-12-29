package com.stavemusic.player.search

import com.stavemusic.player.library.UserLibraryCoordinator
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumResolutionTest {

    @Test
    fun albumSearchFilterStrictlyExcludesAlienTracks() {
        val currentMeta = Album(
            id = "7577442",
            title = "Supersantos",
            artist = "Mannarino",
            coverUrl = "https://example.com/mannarino.jpg"
        )

        val searchedTracks = listOf(
            Track(id = "1", title = "Rumba Magica", artist = "Mannarino", album = "Supersantos"),
            Track(id = "2", title = "Mary Lou", artist = "Mannarino", album = "Supersantos"),
            Track(id = "3", title = "Maddalena", artist = "Mannarino", album = "Supersantos"),
            // Alien track from completely different artist that appeared due to search match on "Santos"
            Track(id = "4", title = "Super Santos Freestyle", artist = "Lazza", album = "Sirio"),
            // Another alien track
            Track(id = "5", title = "Family Dance", artist = "Dan Zanes & Rubi Theatre Co.", album = "Yo-Yo Sweet Yo-Yo")
        )

        val matchingTracks = searchedTracks.filter { tr ->
            val artistMatches = currentMeta.artist.isNotBlank() &&
                (tr.artist.contains(currentMeta.artist, ignoreCase = true) ||
                 currentMeta.artist.contains(tr.artist, ignoreCase = true))
            val albumMatches = currentMeta.title.isNotBlank() &&
                (tr.album.equals(currentMeta.title, ignoreCase = true) ||
                 tr.album.contains(currentMeta.title, ignoreCase = true) ||
                 currentMeta.title.contains(tr.album, ignoreCase = true))
            artistMatches && albumMatches
        }

        assertEquals(3, matchingTracks.size)
        assertTrue(matchingTracks.all { it.artist == "Mannarino" })
        assertTrue(matchingTracks.all { it.album == "Supersantos" })
        assertFalse(matchingTracks.any { it.artist == "Lazza" })
        assertFalse(matchingTracks.any { it.artist == "Dan Zanes & Rubi Theatre Co." })
    }

    @Test
    fun cleanArtistNameStripsCollaborationsAndGarbage() {
        assertEquals("Mannarino", SearchCoordinator.cleanArtistName("Mannarino"))
        assertEquals("Lazza", SearchCoordinator.cleanArtistName("Lazza feat. Sfera Ebbasta"))
        assertEquals("Lazza", SearchCoordinator.cleanArtistName("Lazza, Blanco"))
    }

    @Test
    fun savingAlbumWhileDetailsLoadDoesNotRemoveItFromLibrary() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val libraryCoordinator = UserLibraryCoordinator(
            scope = scope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
        )
        val fetchGate = CompletableDeferred<Album?>()
        val searchCoordinator = SearchCoordinator(
            scope = scope,
            getLocalTracks = { emptyList() },
            getLocalAlbums = { emptyList() },
            isAlbumSaved = { libraryCoordinator.isAlbumSaved(it) },
            onAlbumSavedUpdated = { libraryCoordinator.updateSavedAlbum(it) },
            prewarmTracks = { _, _ -> },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            albumDetailsFetcher = { fetchGate.await() },
        )

        val stub = Album(id = "302127", title = "Discovery", artist = "Daft Punk")
        val full = stub.copy(
            coverUrl = "https://cdn-images.dzcdn.net/images/cover/discovery.jpg",
            releaseYear = "2001",
            tracks = listOf(Track(id = "dz_1", title = "One More Time", artist = "Daft Punk", album = "Discovery")),
        )

        searchCoordinator.openSavedAlbum(stub)
        runCurrent()

        libraryCoordinator.toggleSavedAlbum(stub)
        assertTrue(libraryCoordinator.isAlbumSaved(stub))

        fetchGate.complete(full)
        advanceUntilIdle()

        assertTrue(libraryCoordinator.isAlbumSaved(full))
        assertEquals(1, libraryCoordinator.savedAlbums.value.size)
        assertEquals(1, libraryCoordinator.savedAlbums.value.first().tracks.size)
        assertEquals("2001", libraryCoordinator.savedAlbums.value.first().releaseYear)
        searchCoordinator.shutdown()
    }

    @Test
    fun openingAlreadySavedAlbumWithEmptyTracksDoesNotRemoveItFromLibrary() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val libraryCoordinator = UserLibraryCoordinator(
            scope = scope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
        )
        val stub = Album(id = "302127", title = "Discovery", artist = "Daft Punk")
        val full = stub.copy(
            coverUrl = "https://cdn-images.dzcdn.net/images/cover/discovery.jpg",
            releaseYear = "2001",
            tracks = listOf(Track(id = "dz_1", title = "One More Time", artist = "Daft Punk", album = "Discovery")),
        )
        libraryCoordinator.saveAlbum(stub)

        val searchCoordinator = SearchCoordinator(
            scope = scope,
            getLocalTracks = { emptyList() },
            getLocalAlbums = { emptyList() },
            isAlbumSaved = { libraryCoordinator.isAlbumSaved(it) },
            onAlbumSavedUpdated = { libraryCoordinator.updateSavedAlbum(it) },
            prewarmTracks = { _, _ -> },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            albumDetailsFetcher = { full },
        )

        searchCoordinator.openSavedAlbum(stub)
        advanceUntilIdle()

        assertTrue(libraryCoordinator.isAlbumSaved(full))
        assertEquals(1, libraryCoordinator.savedAlbums.value.size)
        assertEquals(1, libraryCoordinator.savedAlbums.value.first().tracks.size)
        searchCoordinator.shutdown()
    }

    @Test
    fun fetchAlbumDetailsForUnsavedAlbumDoesNotSaveIt() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val libraryCoordinator = UserLibraryCoordinator(
            scope = scope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
        )
        val full = Album(
            id = "302127",
            title = "Discovery",
            artist = "Daft Punk",
            releaseYear = "2001",
            tracks = listOf(Track(id = "dz_1", title = "One More Time", artist = "Daft Punk", album = "Discovery")),
        )
        val searchCoordinator = SearchCoordinator(
            scope = scope,
            getLocalTracks = { emptyList() },
            getLocalAlbums = { emptyList() },
            isAlbumSaved = { libraryCoordinator.isAlbumSaved(it) },
            onAlbumSavedUpdated = { libraryCoordinator.updateSavedAlbum(it) },
            prewarmTracks = { _, _ -> },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            albumDetailsFetcher = { full },
        )

        searchCoordinator.fetchAlbumDetails("302127")
        advanceUntilIdle()

        assertTrue(libraryCoordinator.savedAlbums.value.isEmpty())
        assertEquals(full, searchCoordinator.selectedAlbumDetails.value)
        searchCoordinator.shutdown()
    }

    @Test
    fun duplicateFetchAlbumDetailsForSameActiveAlbumIdIsDeduplicated() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val fetchCount = AtomicInteger(0)
        val firstGate = CompletableDeferred<Album?>()
        val full = Album(
            id = "302127",
            title = "Discovery",
            artist = "Daft Punk",
            tracks = listOf(Track(id = "dz_1", title = "One More Time", artist = "Daft Punk", album = "Discovery")),
        )
        val searchCoordinator = SearchCoordinator(
            scope = scope,
            getLocalTracks = { emptyList() },
            getLocalAlbums = { emptyList() },
            isAlbumSaved = { false },
            onAlbumSavedUpdated = {},
            prewarmTracks = { _, _ -> },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            albumDetailsFetcher = {
                val call = fetchCount.incrementAndGet()
                if (call == 1) firstGate.await() else full
            },
        )

        val stub = Album(id = "302127", title = "Discovery", artist = "Daft Punk")
        searchCoordinator.openSavedAlbum(stub)
        runCurrent()
        searchCoordinator.fetchAlbumDetails("302127")
        runCurrent()

        assertEquals(1, fetchCount.get())

        firstGate.complete(null)
        advanceUntilIdle()

        searchCoordinator.retryAlbumDetails()
        advanceUntilIdle()

        assertEquals(2, fetchCount.get())
        assertEquals(full, searchCoordinator.selectedAlbumDetails.value)
        searchCoordinator.shutdown()
    }
}
