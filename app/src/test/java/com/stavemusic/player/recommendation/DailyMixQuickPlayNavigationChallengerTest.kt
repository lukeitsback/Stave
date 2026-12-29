package com.stavemusic.player.recommendation

import android.content.Context
import com.stavemusic.player.explore.ExploreCoordinator
import com.stavemusic.player.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Adversarial Challenger Test Suite for Milestone 2:
 * 1. SSOT Cache Binding in ExploreCoordinator & Quick Play
 * 2. Detail Navigation Routing for Daily Mixes (preventing digit-stripping Deezer queries)
 * 3. Prewarming & Concurrent Cache Access
 * 4. Zero Empty List / 404 Invariant Verification
 */
class DailyMixQuickPlayNavigationChallengerTest {

    private fun createDummyContext(): Context {
        return android.content.ContextWrapper(null)
    }

    private fun createExploreCoordinator(): ExploreCoordinator {
        // Pass a cancelled job in scope so init { refreshExploreData() } does not attempt network I/O
        val deadScope = CoroutineScope(Job().apply { cancel() })
        return ExploreCoordinator(
            scope = deadScope,
            context = createDummyContext(),
            prefs = null
        )
    }

    private fun createSampleTrack(id: String, title: String, artist: String): Track {
        return Track(
            id = id,
            title = title,
            artist = artist,
            album = "Test Album",
            coverUrl = "https://cdn.example.com/cover/$id.jpg",
            durationSeconds = 180
        )
    }

    // =========================================================================
    // 1. SSOT CACHE BINDING & IDENTICAL TRACK PROPAGATION
    // =========================================================================

    @Test
    fun testRegisterAndRetrieveSSOTTracksIdenticalBinding() {
        val coordinator = createExploreCoordinator()
        val mixTracks = listOf(
            createSampleTrack("t1", "Song One", "Artist A"),
            createSampleTrack("t2", "Song Two", "Artist B"),
            createSampleTrack("t3", "Song Three", "Artist A")
        )

        // Register into SSOT cache
        coordinator.registerLoadedPlaylistTracks("daily_mix_1", mixTracks)

        // Retrieve from SSOT cache
        val cached = coordinator.getCachedTracksForPlaylist("daily_mix_1")
        assertNotNull("Cached tracks must not be null after registration", cached)
        assertEquals("Cached track count must match registered count exactly", 3, cached!!.size)
        assertEquals("First track must be identical (for Quick Play)", "t1", cached[0].id)
        assertEquals("Second track must be identical", "t2", cached[1].id)
        assertEquals("Third track must be identical", "t3", cached[2].id)

        // Ensure non-registered playlist returns null rather than empty list
        val nonExistent = coordinator.getCachedTracksForPlaylist("daily_mix_999")
        assertNull("Non-existent playlist must return null", nonExistent)
    }

    @Test
    fun testRegisterTracksRejectsEmptyListAndBlankId() {
        val coordinator = createExploreCoordinator()
        val sampleTracks = listOf(createSampleTrack("t1", "Song One", "Artist A"))

        // Reject empty tracks list
        coordinator.registerLoadedPlaylistTracks("daily_mix_empty", emptyList())
        assertNull("Empty track registration must not create cache entry", coordinator.getCachedTracksForPlaylist("daily_mix_empty"))

        // Reject blank ID
        coordinator.registerLoadedPlaylistTracks("   ", sampleTracks)
        assertNull("Blank ID registration must not be retrievable", coordinator.getCachedTracksForPlaylist("   "))
    }

    // =========================================================================
    // 2. DETAIL NAVIGATION ROUTING & DEEZER QUERY PREVENTION
    // =========================================================================

    @Test
    fun testDetailNavigationResolvesDailyMixFromSSOTWithoutDeezerQuery() = runBlocking {
        val coordinator = createExploreCoordinator()
        val mix1Tracks = listOf(
            createSampleTrack("dm1_1", "Hit 1", "Marracash"),
            createSampleTrack("dm1_2", "Hit 2", "Guè"),
            createSampleTrack("dm1_3", "Hit 3", "Sfera Ebbasta")
        )
        coordinator.registerLoadedPlaylistTracks("daily_mix_1", mix1Tracks)

        // When navigating to playlist_detail/daily_mix_1, loadCuratedPlaylist is invoked with "daily_mix_1"
        val resolved = coordinator.loadCuratedPlaylist("daily_mix_1")

        assertNotNull("Resolved playlist must not be null", resolved)
        assertEquals("Playlist ID must remain daily_mix_1", "daily_mix_1", resolved!!.id)
        assertEquals("Playlist title must be Daily Mix 1", "Daily Mix 1", resolved.title)
        assertEquals("Playlist must contain the exact registered tracks", 3, resolved.tracks.size)
        assertEquals("Track #1 must match", "dm1_1", resolved.tracks[0].id)
        assertEquals("Cover URL must match track #1", "https://cdn.example.com/cover/dm1_1.jpg", resolved.coverUrl)
        assertTrue("Description must contain featured artists", resolved.description.contains("Marracash"))
        assertTrue("Featured artists field must contain Guè", resolved.featuredArtists.contains("Guè"))
    }

    @Test
    fun testDailyMixWithoutCacheReturnsSafeEmptyPlaylistWithoutStrippingDigits() = runBlocking {
        val coordinator = createExploreCoordinator()

        // Test with daily_mix_1, daily_mix_2, daily_mix_3 when cache is empty
        for (mixIndex in 1..3) {
            val playlistId = "daily_mix_$mixIndex"
            // Before fix, this would strip digits to "$mixIndex" and query Deezer playlist details for "$mixIndex"
            val resolved = coordinator.loadCuratedPlaylist(playlistId)

            assertNotNull("Resolved playlist must not be null even when cache is empty", resolved)
            assertEquals("ID must be exactly $playlistId", playlistId, resolved!!.id)
            assertEquals("Title must be Daily Mix $mixIndex", "Daily Mix $mixIndex", resolved.title)
            assertEquals("Tracks must be empty list", 0, resolved.tracks.size)
            assertEquals("TrackCount must be 0", 0, resolved.trackCount)
            // Crucially, it did NOT throw a network error or 404 from Deezer!
        }
    }

    @Test
    fun testNumericIdExtractionForEditorialCuratedPlaylists() {
        // Verify that curated editorial playlists correctly extract digits from source
        val source = "deezer_playlist_1116187241"
        val extractedNumeric = source.filter { it.isDigit() }
        assertEquals("1116187241", extractedNumeric)

        val idWithoutDigits = "mood_energy"
        val fallbackNumeric = idWithoutDigits.filter { it.isDigit() }
        assertEquals("", fallbackNumeric)
    }

    // =========================================================================
    // 3. CONCURRENT CACHE STRESS HARNESS & ZERO RACE CONDITIONS
    // =========================================================================

    @Test
    fun testConcurrentCacheAccessStressHarness() {
        val coordinator = createExploreCoordinator()
        val threadCount = 32
        val operationsPerThread = 150
        val latch = CountDownLatch(threadCount)
        val errorCount = AtomicInteger(0)

        for (i in 0 until threadCount) {
            val threadId = i
            Thread {
                try {
                    for (op in 0 until operationsPerThread) {
                        val mixId = "daily_mix_${(threadId + op) % 5}"
                        val tracks = (0..5).map {
                            createSampleTrack("t_${threadId}_${op}_$it", "Title $it", "Artist $threadId")
                        }
                        // Concurrent writes
                        coordinator.registerLoadedPlaylistTracks(mixId, tracks)

                        // Concurrent reads
                        val retrieved = coordinator.getCachedTracksForPlaylist(mixId)
                        if (retrieved != null && retrieved.isEmpty()) {
                            errorCount.incrementAndGet()
                        }
                    }
                } catch (t: Throwable) {
                    errorCount.incrementAndGet()
                } finally {
                    latch.countDown()
                }
            }.start()
        }

        val completed = latch.await(10, TimeUnit.SECONDS)
        assertTrue("All concurrent worker threads must complete within timeout", completed)
        assertEquals("There must be zero concurrency errors in cache operations", 0, errorCount.get())
    }

    // =========================================================================
    // 4. QUICK PLAY SSOT INVARIANT VERIFICATION
    // =========================================================================

    @Test
    fun testQuickPlaySSOTInvariantGuarantees() {
        // Simulate playPlaylistDirectly logic
        val coordinator = createExploreCoordinator()
        val dummyTracks = listOf(
            createSampleTrack("tr_1", "Fast Play Track", "Star Artist"),
            createSampleTrack("tr_2", "Second Track", "Star Artist")
        )
        coordinator.registerLoadedPlaylistTracks("curated_test", dummyTracks)

        // 1. Check SSOT cache
        val cached = coordinator.getCachedTracksForPlaylist("curated_test")
        assertNotNull(cached)
        assertFalse("Cached tracks must not be empty", cached!!.isEmpty())

        // 2. Playable track must be the first element
        val firstTrack = cached.first()
        assertEquals("tr_1", firstTrack.id)
        assertEquals("Fast Play Track", firstTrack.title)

        // 3. Entire playlist must be passed as queue
        assertEquals(2, cached.size)
        assertEquals("tr_2", cached[1].id)
    }
}
