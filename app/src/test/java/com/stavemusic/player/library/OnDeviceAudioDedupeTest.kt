package com.stavemusic.player.library

import com.stavemusic.player.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OnDeviceAudioDedupeTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private fun track(
        id: String,
        title: String = "Track $id",
        artist: String = "Artist",
        durationSeconds: Int = 200,
        streamUrl: String? = "content://media/external/audio/media/$id",
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        album = "Album",
        durationSeconds = durationSeconds,
        streamUrl = streamUrl,
    )

    @Test
    fun deduplicatesMatchingTrackIdAndMediaStoreId() {
        val safByTrackId = OnDeviceAudioItem(
            track = track(id = "local_audio_ms_10", streamUrl = "file:///data/user/0/app/files/local_audio/10.mp3"),
            source = OnDeviceAudioSource.SAF_IMPORT,
            mediaStoreId = null,
            fileSizeBytes = 1000L,
        )
        val safByMediaStoreId = OnDeviceAudioItem(
            track = track(id = "local_audio_saf_20", streamUrl = "file:///data/user/0/app/files/local_audio/20.mp3"),
            source = OnDeviceAudioSource.SAF_IMPORT,
            mediaStoreId = 20L,
            fileSizeBytes = 2000L,
        )

        val msSameTrackId = OnDeviceAudioItem(
            track = track(id = "local_audio_ms_10", streamUrl = "content://media/external/audio/media/10"),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 10L,
            fileSizeBytes = 1000L,
        )
        val msSameMediaStoreId = OnDeviceAudioItem(
            track = track(id = "local_audio_ms_20", streamUrl = "content://media/external/audio/media/20"),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 20L,
            fileSizeBytes = 2000L,
        )
        val msUnique = OnDeviceAudioItem(
            track = track(id = "local_audio_ms_30", streamUrl = "content://media/external/audio/media/30"),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 30L,
            fileSizeBytes = 3000L,
        )

        var hashCalls = 0
        val merged = mergeOnDeviceTracks(
            mediaStoreItems = listOf(msSameTrackId, msSameMediaStoreId, msUnique),
            safItems = listOf(safByTrackId, safByMediaStoreId),
            hashProvider = {
                hashCalls++
                "unused"
            }
        )

        assertEquals(
            listOf("local_audio_ms_10", "local_audio_saf_20", "local_audio_ms_30"),
            merged.map { it.track.id }
        )
        assertEquals(
            listOf(
                OnDeviceAudioSource.SAF_IMPORT,
                OnDeviceAudioSource.SAF_IMPORT,
                OnDeviceAudioSource.MEDIA_STORE
            ),
            merged.map { it.source }
        )
        assertEquals(0, hashCalls)
    }

    @Test
    fun deduplicatesMatchingNormalizedStreamUrl() {
        val safContent = OnDeviceAudioItem(
            track = track(
                id = "local_audio_saf_1",
                streamUrl = "content://media/external/audio/media/77?volume=external"
            ),
            source = OnDeviceAudioSource.SAF_IMPORT,
            fileSizeBytes = 5000L,
        )
        val safFile = OnDeviceAudioItem(
            track = track(
                id = "local_audio_saf_2",
                streamUrl = "file:///storage/emulated/0/Music/song.mp3"
            ),
            source = OnDeviceAudioSource.SAF_IMPORT,
            fileSizeBytes = 6000L,
        )

        val msContent = OnDeviceAudioItem(
            track = track(
                id = "local_audio_ms_77",
                streamUrl = "CONTENT://MEDIA/external/audio/media/77?volume=external"
            ),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 77L,
            fileSizeBytes = 5000L,
        )
        val msFile = OnDeviceAudioItem(
            track = track(
                id = "local_audio_ms_88",
                streamUrl = "FILE:/storage/emulated/0/Music/song.mp3"
            ),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 88L,
            fileSizeBytes = 6000L,
        )
        val msDifferentQuery = OnDeviceAudioItem(
            track = track(
                id = "local_audio_ms_78",
                streamUrl = "content://media/external/audio/media/77?volume=internal"
            ),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 78L,
            fileSizeBytes = 7000L,
        )

        var hashCalls = 0
        val merged = mergeOnDeviceTracks(
            mediaStoreItems = listOf(msContent, msFile, msDifferentQuery),
            safItems = listOf(safContent, safFile),
            hashProvider = {
                hashCalls++
                "unused"
            }
        )

        assertEquals(
            listOf("local_audio_saf_1", "local_audio_saf_2", "local_audio_ms_78"),
            merged.map { it.track.id }
        )
        assertEquals(0, hashCalls)
    }

    @Test
    fun deduplicatesMatchingCanonicalPath() {
        val safItem = OnDeviceAudioItem(
            track = track(id = "local_audio_saf_path", streamUrl = "file:///data/user/0/app/files/local_audio/a.flac"),
            source = OnDeviceAudioSource.SAF_IMPORT,
            canonicalPath = "/storage/emulated/0/Music/Album/track.flac",
            fileSizeBytes = 9000L,
        )
        val msDuplicate = OnDeviceAudioItem(
            track = track(id = "local_audio_ms_90", streamUrl = "content://media/external/audio/media/90"),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 90L,
            canonicalPath = "\\storage\\emulated\\0\\\\Music\\Album\\track.flac/",
            fileSizeBytes = 9000L,
        )
        val msDifferent = OnDeviceAudioItem(
            track = track(id = "local_audio_ms_91", streamUrl = "content://media/external/audio/media/91"),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 91L,
            canonicalPath = "/storage/emulated/0/Music/Album/track_2.flac",
            fileSizeBytes = 9500L,
        )

        var hashCalls = 0
        val merged = mergeOnDeviceTracks(
            mediaStoreItems = listOf(msDuplicate, msDifferent),
            safItems = listOf(safItem),
            hashProvider = {
                hashCalls++
                "unused"
            }
        )

        assertEquals(
            listOf("local_audio_saf_path", "local_audio_ms_91"),
            merged.map { it.track.id }
        )
        assertEquals(0, hashCalls)
    }

    @Test
    fun deduplicatesSameSizeAndSameSha256KeepingSafTrackId() {
        val safItem = OnDeviceAudioItem(
            track = track(id = "local_audio_saf_copy", streamUrl = "file:///app/local_audio/copy.mp3"),
            source = OnDeviceAudioSource.SAF_IMPORT,
            canonicalPath = "/app/local_audio/copy.mp3",
            fileSizeBytes = 4_096_000L,
        )
        val msItem = OnDeviceAudioItem(
            track = track(id = "local_audio_ms_501", streamUrl = "content://media/external/audio/media/501"),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 501L,
            canonicalPath = "/storage/emulated/0/Download/original.mp3",
            fileSizeBytes = 4_096_000L,
        )

        val hashedIds = mutableListOf<String>()
        val merged = mergeOnDeviceTracks(
            mediaStoreItems = listOf(msItem),
            safItems = listOf(safItem),
            hashProvider = { item ->
                hashedIds += item.track.id
                "abcdef0123456789"
            }
        )

        assertEquals(1, merged.size)
        assertEquals("local_audio_saf_copy", merged.single().track.id)
        assertEquals(OnDeviceAudioSource.SAF_IMPORT, merged.single().source)
        assertTrue(hashedIds.containsAll(listOf("local_audio_saf_copy", "local_audio_ms_501")))
    }

    @Test
    fun preservesBothWhenFileSizeMatchesButSha256Differs() {
        val safItem = OnDeviceAudioItem(
            track = track(id = "local_audio_saf_a", streamUrl = "file:///app/local_audio/a.mp3"),
            source = OnDeviceAudioSource.SAF_IMPORT,
            canonicalPath = "/app/local_audio/a.mp3",
            fileSizeBytes = 3_000_000L,
        )
        val msItem = OnDeviceAudioItem(
            track = track(id = "local_audio_ms_601", streamUrl = "content://media/external/audio/media/601"),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 601L,
            canonicalPath = "/storage/emulated/0/Music/b.mp3",
            fileSizeBytes = 3_000_000L,
        )

        val merged = mergeOnDeviceTracks(
            mediaStoreItems = listOf(msItem),
            safItems = listOf(safItem),
            hashProvider = { item ->
                if (item.source == OnDeviceAudioSource.SAF_IMPORT) "hash_aaa" else "hash_bbb"
            }
        )

        assertEquals(
            listOf("local_audio_saf_a", "local_audio_ms_601"),
            merged.map { it.track.id }
        )
    }

    @Test
    fun preservesBothWhenTitleArtistAndDurationAreIdentical() {
        val safStudio = OnDeviceAudioItem(
            track = track(
                id = "local_audio_saf_studio",
                title = "Midnight Telemetry",
                artist = "Monolith Ensemble",
                durationSeconds = 224,
                streamUrl = "file:///app/local_audio/studio.flac"
            ),
            source = OnDeviceAudioSource.SAF_IMPORT,
            canonicalPath = "/app/local_audio/studio.flac",
            fileSizeBytes = 25_000_000L,
        )
        val msLive = OnDeviceAudioItem(
            track = track(
                id = "local_audio_ms_701",
                title = "Midnight Telemetry",
                artist = "Monolith Ensemble",
                durationSeconds = 224,
                streamUrl = "content://media/external/audio/media/701"
            ),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 701L,
            canonicalPath = "/storage/emulated/0/Music/live.flac",
            fileSizeBytes = 26_000_000L,
        )

        val merged = mergeOnDeviceTracks(
            mediaStoreItems = listOf(msLive),
            safItems = listOf(safStudio),
            hashProvider = { "same_hash_should_never_even_be_called" }
        )

        assertEquals(
            listOf("local_audio_saf_studio", "local_audio_ms_701"),
            merged.map { it.track.id }
        )
    }

    @Test
    fun doesNotInvokeHashProviderWhenFileSizeHasNoMatch() {
        val safItem = OnDeviceAudioItem(
            track = track(id = "local_audio_saf_1", streamUrl = "file:///app/local_audio/1.mp3"),
            source = OnDeviceAudioSource.SAF_IMPORT,
            canonicalPath = "/app/local_audio/1.mp3",
            fileSizeBytes = 1_234_567L,
        )
        val safZeroSize = OnDeviceAudioItem(
            track = track(id = "local_audio_saf_0", streamUrl = "file:///app/local_audio/0.mp3"),
            source = OnDeviceAudioSource.SAF_IMPORT,
            canonicalPath = "/app/local_audio/0.mp3",
            fileSizeBytes = 0L,
        )
        val msDifferentSize = OnDeviceAudioItem(
            track = track(id = "local_audio_ms_1", streamUrl = "content://media/external/audio/media/1"),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 1L,
            canonicalPath = "/storage/emulated/0/Music/1.mp3",
            fileSizeBytes = 7_654_321L,
        )
        val msZeroSize = OnDeviceAudioItem(
            track = track(id = "local_audio_ms_0", streamUrl = "content://media/external/audio/media/0"),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 0L,
            canonicalPath = "/storage/emulated/0/Music/0.mp3",
            fileSizeBytes = 0L,
        )

        var hashCalls = 0
        val merged = mergeOnDeviceTracks(
            mediaStoreItems = listOf(msDifferentSize, msZeroSize),
            safItems = listOf(safItem, safZeroSize),
            hashProvider = {
                hashCalls++
                throw AssertionError("hashProvider must not be called without matching positive fileSizeBytes")
            }
        )

        assertEquals(0, hashCalls)
        assertEquals(
            listOf("local_audio_saf_1", "local_audio_saf_0", "local_audio_ms_1", "local_audio_ms_0"),
            merged.map { it.track.id }
        )
    }

    @Test
    fun filterAvailableLocalFilesPreservesContentUriAndPrunesMissingFileUri() = runBlocking {
        val coordinator = UserLibraryCoordinator(
            scope = CoroutineScope(Dispatchers.Unconfined),
            prefsProvider = { null },
            libraryStoreProvider = { null },
        )
        val existingFile = tempFolder.newFile("exists.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val missingFile = File(tempFolder.root, "missing.mp3")

        val contentTrack = track(
            id = "local_audio_ms_123",
            streamUrl = "content://media/external/audio/media/123"
        )
        val existingFileTrack = track(
            id = "local_audio_saf_ok",
            streamUrl = "file://${existingFile.absolutePath}"
        )
        val missingFileTrack = track(
            id = "local_audio_saf_gone",
            streamUrl = "file://${missingFile.absolutePath}"
        )

        val filtered = coordinator.filterAvailableLocalFiles(
            listOf(contentTrack, existingFileTrack, missingFileTrack)
        )

        assertEquals(
            listOf("local_audio_ms_123", "local_audio_saf_ok"),
            filtered.map { it.id }
        )
    }

    @Test
    fun buildSafItemsIgnoresNonFileHttpUrls() {
        val httpTrack = track(
            id = "local_audio_weird",
            streamUrl = "http://example.com/tmp/fake.mp3"
        )
        val items = buildSafItems(listOf(httpTrack))
        assertTrue(items.isEmpty())
    }
}
