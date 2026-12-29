package com.stavemusic.player.stats

import com.stavemusic.player.model.DailyListeningStat
import com.stavemusic.player.model.ListeningStatsSnapshot
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.TrackListeningStat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningStatsManagerTest {

    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun testMergeWithIdempotencyAndSumConsistency() {
        var updateTriggered = false
        var activeTrack: Track? = null
        val manager = ListeningStatsManager(
            scope = testScope,
            context = null,
            prefsProvider = { null },
            currentTrack = { activeTrack },
            isPlaying = { false },
            onTrackStarted = {},
            onStatsUpdated = { updateTriggered = true }
        )

        // Local initial state
        val localTrack1 = Track(id = "tr_1", title = "Song 1", artist = "Artist A")
        val localSnapshot = ListeningStatsSnapshot(
            totalListeningSeconds = 500,
            totalPlays = 5,
            tracks = mapOf(
                "tr_1" to TrackListeningStat(
                    track = localTrack1,
                    playCount = 5,
                    listenedSeconds = 500L,
                    lastPlayedAt = 1000L
                )
            ),
            days = mapOf(
                "2026-09-12" to DailyListeningStat(
                    day = "2026-09-12",
                    listenedSeconds = 500L,
                    playCount = 5
                )
            )
        )
        manager.restore(localSnapshot)
        assertTrue("onStatsUpdated should be triggered on restore", updateTriggered)
        updateTriggered = false

        // Incoming cloud stats from a second device:
        // - tr_1: 2 plays, 200s (lower -> should keep local max 5, 500s)
        // - tr_2: 3 plays, 300s (new track)
        val cloudTrack1 = Track(id = "tr_1", title = "Song 1 (HD)", artist = "Artist A")
        val cloudTrack2 = Track(id = "tr_2", title = "Song 2", artist = "Artist B")
        val cloudSnapshot = ListeningStatsSnapshot(
            totalListeningSeconds = 500,
            totalPlays = 5,
            tracks = mapOf(
                "tr_1" to TrackListeningStat(
                    track = cloudTrack1,
                    playCount = 2,
                    listenedSeconds = 200L,
                    lastPlayedAt = 800L
                ),
                "tr_2" to TrackListeningStat(
                    track = cloudTrack2,
                    playCount = 3,
                    listenedSeconds = 300L,
                    lastPlayedAt = 1200L
                )
            ),
            days = mapOf(
                "2026-09-12" to DailyListeningStat(
                    day = "2026-09-12",
                    listenedSeconds = 200L,
                    playCount = 2
                ),
                "2026-09-11" to DailyListeningStat(
                    day = "2026-09-11",
                    listenedSeconds = 300L,
                    playCount = 3
                )
            )
        )

        manager.mergeWith(cloudSnapshot)

        val merged = manager.state.value

        // 1. Tracks verification
        assertEquals(2, merged.tracks.size)
        val mergedT1 = merged.tracks["tr_1"]!!
        assertEquals(5, mergedT1.playCount)
        assertEquals(500L, mergedT1.listenedSeconds)
        assertEquals(1000L, mergedT1.lastPlayedAt)

        val mergedT2 = merged.tracks["tr_2"]!!
        assertEquals(3, mergedT2.playCount)
        assertEquals(300L, mergedT2.listenedSeconds)
        assertEquals(1200L, mergedT2.lastPlayedAt)

        // 2. Days verification
        assertEquals(2, merged.days.size)
        val dayToday = merged.days["2026-09-12"]!!
        assertEquals(5, dayToday.playCount)
        assertEquals(500L, dayToday.listenedSeconds)

        val dayYesterday = merged.days["2026-09-11"]!!
        assertEquals(3, dayYesterday.playCount)
        assertEquals(300L, dayYesterday.listenedSeconds)

        // 3. Totals and sum consistency verification:
        // Sum of track plays = 5 + 3 = 8
        // Sum of day plays = 5 + 3 = 8
        // Total plays must be max(5, 5, 8, 8) = 8
        assertEquals(8, merged.totalPlays)

        // Sum of track seconds = 500 + 300 = 800
        // Sum of day seconds = 500 + 300 = 800
        // Total seconds must be max(500, 500, 800, 800) = 800
        assertEquals(800L, merged.totalListeningSeconds)
    }

    @Test
    fun testOnTrackChangedTriggersCallback() {
        var updateTriggered = false
        val activeTrack: Track = Track(id = "tr_end", title = "Ending song", durationSeconds = 180)
        val manager = ListeningStatsManager(
            scope = testScope,
            context = null,
            prefsProvider = { null },
            currentTrack = { activeTrack },
            isPlaying = { false },
            onTrackStarted = {},
            onStatsUpdated = { updateTriggered = true }
        )

        manager.onTrackChanged()
        assertTrue("onTrackChanged should notify onStatsUpdated callback", updateTriggered)
    }

    @Test
    fun testOnPlaybackPausedTriggersCallback() {
        var updateTriggered = false
        val activeTrack: Track = Track(id = "tr_paused", title = "Paused song", durationSeconds = 180)
        val manager = ListeningStatsManager(
            scope = testScope,
            context = null,
            prefsProvider = { null },
            currentTrack = { activeTrack },
            isPlaying = { false },
            onTrackStarted = {},
            onStatsUpdated = { updateTriggered = true }
        )

        manager.onPlaybackPaused()
        assertTrue("onPlaybackPaused should notify onStatsUpdated callback", updateTriggered)
    }
}
