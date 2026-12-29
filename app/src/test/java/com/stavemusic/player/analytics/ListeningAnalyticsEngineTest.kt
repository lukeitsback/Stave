package com.stavemusic.player.analytics

import com.stavemusic.player.data.analytics.ListeningMetricsTracker
import com.stavemusic.player.data.dao.ListeningDao
import com.stavemusic.player.data.entities.ArtistAffinityEntity
import com.stavemusic.player.data.entities.ListeningEventEntity
import com.stavemusic.player.data.entities.TrackAffinityEntity
import com.stavemusic.player.data.entities.TrackEntity
import com.stavemusic.player.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class ListeningAnalyticsEngineTest {

    @Test
    fun `test skip delta calculation for short playback`() {
        val durationMs = 200_000L // 3:20 min
        val positionMs = 15_000L  // Skip a 15s

        val ratio = positionMs.toFloat() / durationMs.toFloat()
        val isSkip = positionMs < ListeningMetricsTracker.SKIP_THRESHOLD_MS || ratio < 0.2f
        assertTrue(isSkip)

        val scoreDelta = if (isSkip) ListeningMetricsTracker.WEIGHT_SKIP else 0f
        assertEquals(-0.5f, scoreDelta, 0.001f)
    }

    @Test
    fun `test complete delta calculation for full playback`() {
        val durationMs = 180_000L // 3:00 min
        val positionMs = 160_000L // Ascolto fino a 2:40 (88%)

        val ratio = positionMs.toFloat() / durationMs.toFloat()
        val isComplete = ratio >= ListeningMetricsTracker.COMPLETE_THRESHOLD_RATIO
        assertTrue(isComplete)

        val scoreDelta = if (isComplete) ListeningMetricsTracker.WEIGHT_COMPLETE else 0f
        assertEquals(1.0f, scoreDelta, 0.001f)
    }

    @Test
    fun `test partial playback score`() {
        val durationMs = 200_000L
        val positionMs = 100_000L // 50%

        val ratio = positionMs.toFloat() / durationMs.toFloat()
        val isSkip = positionMs < ListeningMetricsTracker.SKIP_THRESHOLD_MS || ratio < 0.2f
        val isComplete = ratio >= ListeningMetricsTracker.COMPLETE_THRESHOLD_RATIO
        val isPartial = !isSkip && !isComplete

        assertTrue(isPartial)
        val scoreDelta = if (isPartial) ListeningMetricsTracker.WEIGHT_PARTIAL else 0f
        assertEquals(0.3f, scoreDelta, 0.001f)
    }

    @Test
    fun `test score clamping within boundaries`() {
        var score = 9.8f
        score = (score + ListeningMetricsTracker.WEIGHT_COMPLETE).coerceIn(-10f, 10f)
        assertEquals(10.0f, score, 0.001f)

        var negativeScore = -9.7f
        negativeScore = (negativeScore + ListeningMetricsTracker.WEIGHT_SKIP).coerceIn(-10f, 10f)
        assertEquals(-10.0f, negativeScore, 0.001f)
    }

    private class FakeListeningDao(private val simulatedReadDelayMs: Long = 0L) : ListeningDao {
        val trackAffinities = ConcurrentHashMap<String, TrackAffinityEntity>()
        val artistAffinities = ConcurrentHashMap<String, ArtistAffinityEntity>()

        override suspend fun insertEvent(event: ListeningEventEntity) = Unit
        override suspend fun purgeEventsBeforeChunk(olderThanMs: Long): Int = 0
        override suspend fun getTrackAffinity(trackId: String): TrackAffinityEntity? {
            if (simulatedReadDelayMs > 0L) delay(simulatedReadDelayMs)
            return trackAffinities[trackId]
        }
        override suspend fun upsertTrackAffinity(affinity: TrackAffinityEntity) {
            trackAffinities[affinity.trackId] = affinity
        }
        override suspend fun getArtistAffinity(artistId: String): ArtistAffinityEntity? {
            if (simulatedReadDelayMs > 0L) delay(simulatedReadDelayMs)
            return artistAffinities[artistId]
        }
        override suspend fun upsertArtistAffinity(affinity: ArtistAffinityEntity) {
            artistAffinities[affinity.artistId] = affinity
        }
        override fun getRecommendedTracksFlow(minScore: Float, limit: Int): Flow<List<TrackEntity>> = flowOf(emptyList())
        override suspend fun getTopArtistsByAffinity(minScore: Float, limit: Int): List<String> = emptyList()
        override suspend fun getTracksByArtist(artistName: String, limit: Int): List<TrackEntity> = emptyList()
        override suspend fun getSimilarTracksByArtist(artistName: String, excludeTrackId: String, limit: Int): List<TrackEntity> = emptyList()
    }

    @Test
    fun `reset cancels previous tracker coroutine scope`() {
        val trackerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val tracker = ListeningMetricsTracker(listeningDao = FakeListeningDao(), scope = trackerScope)
        ListeningMetricsTracker.setInstanceForTesting(tracker)
        assertTrue(trackerScope.isActive)

        ListeningMetricsTracker.reset()
        assertFalse("ListeningMetricsTracker.reset() deve cancellare lo scope dell'istanza precedente", trackerScope.isActive)
    }

    @Test
    fun `concurrent updateAffinity serializes read-modify-write without lost updates`() = runBlocking {
        val dao = FakeListeningDao(simulatedReadDelayMs = 15L)
        val job = SupervisorJob()
        val trackerScope = CoroutineScope(job + Dispatchers.Default)
        val tracker = ListeningMetricsTracker(listeningDao = dao, scope = trackerScope)
        val track = Track(
            id = "track_race_1",
            title = "Race Track",
            artist = "Atomic Artist",
            album = "Atomic Album",
            durationSeconds = 200,
            coverUrl = ""
        )

        repeat(6) {
            tracker.onPlaybackEnd(track, positionMs = 190_000L, durationMs = 200_000L)
        }
        // Attende il completamento di tutti i child jobs lanciati sullo scope
        job.children.forEach { it.join() }

        val finalTrackAffinity = dao.trackAffinities["track_race_1"]
        assertEquals(6, finalTrackAffinity?.completionCount)
        assertEquals(6.0f, finalTrackAffinity?.score ?: 0f, 0.01f)
        tracker.shutdown()
    }
}
