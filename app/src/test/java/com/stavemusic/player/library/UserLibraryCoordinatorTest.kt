package com.stavemusic.player.library

import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule
import java.io.File

class UserLibraryCoordinatorTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    private fun localAudioFile(name: String): File =
        tempFolder.newFile(name).apply { writeBytes(byteArrayOf(1, 2, 3)) }

    private fun testLocalTrack(id: String, title: String, file: File): Track = Track(
        id = id,
        title = title,
        artist = "Artist $id",
        streamUrl = "file://${file.absolutePath}",
    )

    private fun testTrack(id: String, title: String = "Title $id") = Track(
        id = id,
        title = title,
        artist = "Artist $id",
    )

    private fun testAlbum(id: String, title: String = "Album $id") = Album(
        id = id,
        title = title,
        artist = "Artist",
    )

    private fun testArtist(id: String, name: String = "Artist $id") = Artist(
        id = id,
        name = name,
    )

    @Test
    fun testToggleTrackLike() {
        var notifiedTrackId: String? = null
        var notifiedIsLiked: Boolean? = null
        val coordinator = UserLibraryCoordinator(
            scope = testScope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
            onTrackLikeStateChangedInPlayer = { id, liked ->
                notifiedTrackId = id
                notifiedIsLiked = liked
            }
        )

        val track = testTrack("101")
        assertFalse(coordinator.isLiked("101"))

        // Like track
        coordinator.toggleLike(track)
        assertTrue(coordinator.isLiked("101"))
        assertTrue(coordinator.likedTracksList.value.any { it.id == "101" })
        assertEquals("101", notifiedTrackId)
        assertEquals(true, notifiedIsLiked)

        // Unlike track
        coordinator.toggleLike(track)
        assertFalse(coordinator.isLiked("101"))
        assertFalse(coordinator.likedTracksList.value.any { it.id == "101" })
        assertEquals("101", notifiedTrackId)
        assertEquals(false, notifiedIsLiked)
    }

    @Test
    fun testPlaylistCrudAndTrackManagement() {
        val coordinator = UserLibraryCoordinator(
            scope = testScope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {}
        )

        // 1. Create playlist
        coordinator.createPlaylist("Mie Preferite", "Descrizione test")
        val playlist = coordinator.userPlaylists.value.firstOrNull()
        assertNotNull(playlist)
        assertEquals("Mie Preferite", playlist?.title)
        assertEquals("Descrizione test", playlist?.description)

        val playlistId = playlist!!.id

        // 2. Add tracks
        val t1 = testTrack("1")
        val t2 = testTrack("2")
        val t3 = testTrack("3")
        coordinator.addTrackToPlaylist(playlistId, t1)
        coordinator.addTrackToPlaylist(playlistId, t2)
        coordinator.addTrackToPlaylist(playlistId, t3)

        val updatedPlaylist = coordinator.userPlaylists.value.first { it.id == playlistId }
        assertEquals(3, updatedPlaylist.tracks.size)
        assertEquals(listOf(t1, t2, t3), updatedPlaylist.tracks)

        // 3. Reorder tracks
        coordinator.reorderPlaylistTracks(playlistId, fromIndex = 0, toIndex = 2)
        val reorderedPlaylist = coordinator.userPlaylists.value.first { it.id == playlistId }
        assertEquals(listOf(t2, t3, t1), reorderedPlaylist.tracks)

        // 4. Remove track
        coordinator.removeTrackFromPlaylist(playlistId, "2")
        val afterRemoval = coordinator.userPlaylists.value.first { it.id == playlistId }
        assertEquals(listOf(t3, t1), afterRemoval.tracks)

        // 5. Rename playlist
        coordinator.renamePlaylist(playlistId, "Nuovo Nome")
        assertEquals("Nuovo Nome", coordinator.userPlaylists.value.first { it.id == playlistId }.title)

        // 6. Duplicate playlist
        coordinator.duplicatePlaylist(playlistId)
        assertEquals(2, coordinator.userPlaylists.value.size)
        assertTrue(coordinator.userPlaylists.value.any { it.title.contains("Copia") || it.title.contains("Nuovo Nome") })

        // 7. Delete playlist
        coordinator.deletePlaylist(playlistId)
        assertEquals(1, coordinator.userPlaylists.value.size)
    }

    @Test
    fun testSavedAlbumsAndFollowedArtists() {
        val coordinator = UserLibraryCoordinator(
            scope = testScope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {}
        )

        val album = testAlbum("a1")
        assertFalse(coordinator.isAlbumSaved(album))
        coordinator.toggleSavedAlbum(album)
        assertTrue(coordinator.isAlbumSaved(album))
        coordinator.toggleSavedAlbum(album)
        assertFalse(coordinator.isAlbumSaved(album))

        val artist = testArtist("art1")
        assertFalse(coordinator.isArtistFollowed(artist))
        coordinator.toggleFollowArtist(artist)
        assertTrue(coordinator.isArtistFollowed(artist))
        coordinator.toggleFollowArtist(artist)
        assertFalse(coordinator.isArtistFollowed(artist))
    }

    @Test
    fun testUserProfileUpdate() {
        val coordinator = UserLibraryCoordinator(
            scope = testScope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {}
        )

        coordinator.updateUserProfile(name = "Luca Sonora", avatarUrl = "https://example.com/avatar.jpg")
        val profile = coordinator.userProfile.value
        assertEquals("Luca Sonora", profile.name)
        assertEquals("https://example.com/avatar.jpg", profile.avatarUrl)
    }

    @Test
    fun testRapidLikeTogglesConsistency() {
        val coordinator = UserLibraryCoordinator(
            scope = testScope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {}
        )
        val track = testTrack("rapid_1")
        repeat(10) {
            coordinator.toggleLike(track)
        }
        // Even number of toggles -> unliked
        assertFalse(coordinator.isLiked("rapid_1"))
        assertFalse(coordinator.likedTracksList.value.any { it.id == "rapid_1" })

        coordinator.toggleLike(track)
        // Odd number of toggles -> liked
        assertTrue(coordinator.isLiked("rapid_1"))
        assertTrue(coordinator.likedTracksList.value.any { it.id == "rapid_1" })
    }

    @Test
    fun testApplySnapshotPreservesAndUpdatesLocalAudioTracks() {
        var updatedTracks: List<Track> = emptyList()
        val coordinator = UserLibraryCoordinator(
            scope = testScope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
            onAllTracksUpdated = { imported ->
                updatedTracks = imported
            }
        )

        val localFile = localAudioFile("local_123.mp3")
        val localTrack = testLocalTrack("local_audio_123", "Brano Locale", localFile)
        val localPlaylist = com.stavemusic.player.model.Playlist(
            id = UserLibraryCoordinator.LOCAL_AUDIO_PLAYLIST_ID,
            title = "File locali",
            tracks = listOf(localTrack),
            trackCount = 1,
        )
        val snapshot = com.stavemusic.player.data.LibrarySnapshot(
            playlists = listOf(localPlaylist)
        )

        coordinator.applySnapshot(snapshot)

        // Forza il filtraggio sincrono: aggira la race con scope.launch / Dispatchers.IO
        val available = runBlocking { coordinator.filterAvailableLocalFiles(listOf(localTrack)) }
        updatedTracks = available

        assertEquals(1, coordinator.userPlaylists.value.size)
        assertEquals(UserLibraryCoordinator.LOCAL_AUDIO_PLAYLIST_ID, coordinator.userPlaylists.value[0].id)
        assertEquals(listOf(localTrack), updatedTracks)
    }

    @Test
    fun testFilterAvailableLocalFilesKeepsTracksWithRealFile() {
        val coordinator = UserLibraryCoordinator(
            scope = testScope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
        )
        val realFile = localAudioFile("real.mp3")
        val trackWithFile = testLocalTrack("local_audio_real", "Real", realFile)
        val trackWithoutFile = testLocalTrack("local_audio_ghost", "Ghost", File(tempFolder.root, "missing.mp3"))
        val result = runBlocking { coordinator.filterAvailableLocalFiles(listOf(trackWithFile, trackWithoutFile)) }
        assertEquals(listOf(trackWithFile), result)
    }

    @Test
    fun testLegacyLocalAudioPlaylistIdNormalized() {
        var updatedTracks: List<Track> = emptyList()
        val coordinator = UserLibraryCoordinator(
            scope = testScope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
            onAllTracksUpdated = { imported ->
                updatedTracks = imported
            }
        )

        val localFile = localAudioFile("local_456.mp3")
        val localTrack = testLocalTrack("local_audio_456", "Brano Locale Legacy", localFile)
        val legacyPlaylist = com.stavemusic.player.model.Playlist(
            id = "user_local_audio_playlist",
            title = "File locali",
            tracks = listOf(localTrack),
            trackCount = 1,
        )
        val snapshot = com.stavemusic.player.data.LibrarySnapshot(
            playlists = listOf(legacyPlaylist)
        )

        coordinator.applySnapshot(snapshot)

        val available = runBlocking { coordinator.filterAvailableLocalFiles(listOf(localTrack)) }
        updatedTracks = available

        assertEquals(1, coordinator.userPlaylists.value.size)
        assertEquals(UserLibraryCoordinator.LOCAL_AUDIO_PLAYLIST_ID, coordinator.userPlaylists.value[0].id)
        assertEquals(listOf(localTrack), updatedTracks)
    }

    @Test
    fun testTrackEntityFromDomainTrackDefaultsToNotLiked() {
        val domainTrackWithLikedTrue = Track(id = "trk1", title = "Title", artist = "Artist", isLiked = true)
        val entity = com.stavemusic.player.data.entities.TrackEntity.fromDomainTrack(domainTrackWithLikedTrue)
        assertFalse("TrackEntity.fromDomainTrack must default isLiked to false to avoid resurrection", entity.isLiked)

        val explicitEntity = com.stavemusic.player.data.entities.TrackEntity.fromDomainTrack(domainTrackWithLikedTrue, isLiked = true)
        assertTrue("Explicit isLiked = true must be respected", explicitEntity.isLiked)
    }

    @Test
    fun testUpdateSavedAlbumEnrichesMetadataWithoutRemovingAlbum() {
        val coordinator = UserLibraryCoordinator(
            scope = testScope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
        )

        val stubAlbum = Album(
            id = "album_12345",
            title = "Discovery",
            artist = "Daft Punk",
            coverUrl = "",
            releaseYear = "",
            tracks = emptyList(),
        )
        coordinator.saveAlbum(stubAlbum)
        assertEquals(1, coordinator.savedAlbums.value.size)

        val enrichedAlbum = Album(
            id = "302127",
            title = "Discovery",
            artist = "Daft Punk",
            coverUrl = "https://cdn-images.dzcdn.net/images/cover/discovery.jpg",
            releaseYear = "2001",
            recordType = "album",
            tracks = listOf(
                testTrack("dz_1", "One More Time"),
                testTrack("dz_2", "Aerodynamic"),
            ),
        )
        coordinator.updateSavedAlbum(enrichedAlbum)

        assertEquals(1, coordinator.savedAlbums.value.size)
        val saved = coordinator.savedAlbums.value.first()
        assertEquals("302127", saved.id)
        assertEquals("https://cdn-images.dzcdn.net/images/cover/discovery.jpg", saved.coverUrl)
        assertEquals("2001", saved.releaseYear)
        assertEquals(2, saved.tracks.size)
        assertTrue(coordinator.isAlbumSaved(enrichedAlbum))
    }

    @Test
    fun testUpdateSavedAlbumIsNoOpWhenAlbumNotSaved() {
        val coordinator = UserLibraryCoordinator(
            scope = testScope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
        )

        val album = Album(
            id = "302127",
            title = "Discovery",
            artist = "Daft Punk",
            coverUrl = "https://cdn-images.dzcdn.net/images/cover/discovery.jpg",
            releaseYear = "2001",
            tracks = listOf(testTrack("dz_1", "One More Time")),
        )
        coordinator.updateSavedAlbum(album)

        assertTrue(coordinator.savedAlbums.value.isEmpty())
        assertFalse(coordinator.isAlbumSaved(album))
    }

    @Test
    fun testToggleSavedAlbumWithSyntheticIdAndResolvedIdRemovesCleanly() {
        val coordinator = UserLibraryCoordinator(
            scope = testScope,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
        )

        val syntheticAlbum = Album(
            id = "album_12345",
            title = "Discovery",
            artist = "Daft Punk",
        )
        val resolvedAlbum = Album(
            id = "302127",
            title = "Discovery",
            artist = "Daft Punk",
        )

        coordinator.toggleSavedAlbum(syntheticAlbum)
        assertEquals(1, coordinator.savedAlbums.value.size)
        assertTrue(coordinator.isAlbumSaved(resolvedAlbum))

        coordinator.toggleSavedAlbum(resolvedAlbum)
        assertTrue(coordinator.savedAlbums.value.isEmpty())
        assertFalse(coordinator.isAlbumSaved(syntheticAlbum))
        assertFalse(coordinator.isAlbumSaved(resolvedAlbum))
    }

    @Test
    fun testOverlayPendingLikesPreservesInFlightLikeAndUnlikeAgainstStaleEmissions() = kotlinx.coroutines.test.runTest {
        val dbDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val coordinator = UserLibraryCoordinator(
            scope = this,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
        ).apply {
            likeDbDispatcherForTesting = dbDispatcher
            mainDispatcherForTesting = dbDispatcher
            ioDispatcherForTesting = dbDispatcher
        }
        val t1 = testTrack("t1", "Song 1")
        val t2 = testTrack("t2", "Song 2")

        // Stale snapshot has t1, does not have t2
        coordinator.applySnapshot(
            com.stavemusic.player.data.LibrarySnapshot(likedTracks = listOf(t1))
        )
        assertTrue(coordinator.isLiked("t1"))

        // Optimistic unlike t1 and like t2 (DB writes held pending on StandardTestDispatcher)
        coordinator.toggleLike(t1)
        coordinator.toggleLike(t2)

        // While DB writes are in flight, stale Room emission containing only t1 must preserve both ops
        val merged = coordinator.overlayPendingLikes(listOf(t1))
        assertTrue("t1 should be hidden while unlike is pending", merged.none { it.id == "t1" })
        assertTrue("t2 should be present while like is pending", merged.any { it.id == "t2" })

        testScheduler.advanceUntilIdle()
        assertFalse(coordinator.isLiked("t1"))
        assertTrue(coordinator.isLiked("t2"))
        assertEquals("Pending ops must clear after DB completion", listOf(t1), coordinator.overlayPendingLikes(listOf(t1)))
    }

    @Test
    fun testApplySnapshotAsyncLocalFileFilterDoesNotClobberConcurrentLike() = kotlinx.coroutines.test.runTest {
        val testDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val coordinator = UserLibraryCoordinator(
            scope = this,
            prefsProvider = { null },
            libraryStoreProvider = { null },
            onNotificationMessage = {},
        ).apply {
            likeDbDispatcherForTesting = testDispatcher
            mainDispatcherForTesting = testDispatcher
            ioDispatcherForTesting = testDispatcher
        }
        val liveFile = localAudioFile("live.mp3")
        val liveLocal = testLocalTrack("local_audio_live", "Live Local", liveFile)
        val ghostLocal = testLocalTrack("local_audio_ghost", "Ghost Local", File(tempFolder.root, "missing.mp3"))
        val newOnlineLike = testTrack("dz_new_999", "New Online Like")

        coordinator.applySnapshot(
            com.stavemusic.player.data.LibrarySnapshot(likedTracks = listOf(liveLocal, ghostLocal))
        )
        // User likes a new online track while async local file pruning is still pending
        coordinator.toggleLike(newOnlineLike)
        testScheduler.advanceUntilIdle()

        // Both liveLocal and newOnlineLike must remain liked; ghostLocal removed
        assertTrue(coordinator.isLiked("local_audio_live"))
        assertTrue(coordinator.isLiked("dz_new_999"))
        assertFalse(coordinator.isLiked("local_audio_ghost"))
    }
}
