package com.stavemusic.player.recommendation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyMixEngineTest {

    @Test
    fun verifyScoreClampedToMinimum() {
        // High skips and highly negative affinity
        val score = DailyMixScoringEngine.computeArtistScore(
            playCount = 1,
            completionCount = 0,
            skipCount = 20,
            affinityScore = -10.0f,
            recentCount = 0,
            lastPlayedTimestamp = 0L,
            isFollowed = false,
            likedCount = 0
        )
        assertEquals(0.1f, score, 0.001f)
    }

    @Test
    fun verifyRecencyDecayHalfLife() {
        val now = 1000000000000L
        val oneDayAgo = now - (86400L * 1000L)
        val sevenDaysAgo = now - (7L * 86400L * 1000L)
        val fourteenDaysAgo = now - (14L * 86400L * 1000L)

        val scoreFresh = DailyMixScoringEngine.computeArtistScore(
            playCount = 10,
            completionCount = 8,
            skipCount = 0,
            affinityScore = 5.0f,
            recentCount = 3,
            lastPlayedTimestamp = oneDayAgo,
            isFollowed = false,
            likedCount = 0,
            nowTimestamp = now
        )

        val scoreSevenDays = DailyMixScoringEngine.computeArtistScore(
            playCount = 10,
            completionCount = 8,
            skipCount = 0,
            affinityScore = 5.0f,
            recentCount = 3,
            lastPlayedTimestamp = sevenDaysAgo,
            isFollowed = false,
            likedCount = 0,
            nowTimestamp = now
        )

        val scoreFourteenDays = DailyMixScoringEngine.computeArtistScore(
            playCount = 10,
            completionCount = 8,
            skipCount = 0,
            affinityScore = 5.0f,
            recentCount = 3,
            lastPlayedTimestamp = fourteenDaysAgo,
            isFollowed = false,
            likedCount = 0,
            nowTimestamp = now
        )

        assertTrue("Fresh score must be greater than 7 days ago", scoreFresh > scoreSevenDays)
        assertTrue("7-day score must be greater than 14 days ago", scoreSevenDays > scoreFourteenDays)
    }

    @Test
    fun verifyFollowAndLikedBonuses() {
        val baseScore = DailyMixScoringEngine.computeArtistScore(
            playCount = 5,
            completionCount = 4,
            skipCount = 1,
            affinityScore = 2.0f,
            recentCount = 1,
            lastPlayedTimestamp = 0L,
            isFollowed = false,
            likedCount = 0
        )

        val followedScore = DailyMixScoringEngine.computeArtistScore(
            playCount = 5,
            completionCount = 4,
            skipCount = 1,
            affinityScore = 2.0f,
            recentCount = 1,
            lastPlayedTimestamp = 0L,
            isFollowed = true,
            likedCount = 0
        )

        val likedScore = DailyMixScoringEngine.computeArtistScore(
            playCount = 5,
            completionCount = 4,
            skipCount = 1,
            affinityScore = 2.0f,
            recentCount = 1,
            lastPlayedTimestamp = 0L,
            isFollowed = false,
            likedCount = 3
        )

        assertEquals(3.5f, followedScore - baseScore, 0.001f)
        assertEquals(6.0f, likedScore - baseScore, 0.001f)
    }

    @Test
    fun verifySkipUnderflowDoesNotCauseRecencyInversion() {
        val now = 1000000000000L
        val oneHourAgo = now - (3600L * 1000L)
        val thirtyDaysAgo = now - (30L * 86400L * 1000L)

        // Heavily skipped artist: playCount=1, skipCount=10, isFollowed=true
        val scoreOneHour = DailyMixScoringEngine.computeArtistScore(
            playCount = 1,
            completionCount = 0,
            skipCount = 10,
            affinityScore = 0.0f,
            recentCount = 0,
            lastPlayedTimestamp = oneHourAgo,
            isFollowed = true,
            likedCount = 0,
            nowTimestamp = now
        )

        val scoreThirtyDays = DailyMixScoringEngine.computeArtistScore(
            playCount = 1,
            completionCount = 0,
            skipCount = 10,
            affinityScore = 0.0f,
            recentCount = 0,
            lastPlayedTimestamp = thirtyDaysAgo,
            isFollowed = true,
            likedCount = 0,
            nowTimestamp = now
        )

        assertTrue(
            "Heavily skipped artist score at 1 hour ago ($scoreOneHour) must be >= score at 30 days ago ($scoreThirtyDays) to prevent recency inversion",
            scoreOneHour >= scoreThirtyDays
        )
    }

    @Test
    fun verifyFallbackChartSourcePointsToOfficialItalianPlaylist() {
        assertEquals("1116187241", DailyMixCoordinator.FALLBACK_ITALIAN_PLAYLIST_ID)
    }
}

