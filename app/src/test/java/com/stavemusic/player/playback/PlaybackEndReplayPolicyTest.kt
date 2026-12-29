package com.stavemusic.player.playback

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackEndReplayPolicyTest {

    private fun isAtPlaybackEnd(playbackState: Int, durationMs: Long, currentPositionMs: Long): Boolean {
        return playbackState == Player.STATE_ENDED || (durationMs > 0L && currentPositionMs >= durationMs)
    }

    @Test
    fun `isAtPlaybackEnd returns true when player in STATE_ENDED`() {
        assertTrue(isAtPlaybackEnd(Player.STATE_ENDED, 180_000L, 180_000L))
        assertTrue(isAtPlaybackEnd(Player.STATE_ENDED, 180_000L, 0L))
    }

    @Test
    fun `isAtPlaybackEnd returns true when position matches or exceeds duration`() {
        assertTrue(isAtPlaybackEnd(Player.STATE_READY, 180_000L, 180_000L))
        assertTrue(isAtPlaybackEnd(Player.STATE_READY, 180_000L, 180_500L))
    }

    @Test
    fun `isAtPlaybackEnd returns false during normal playback`() {
        assertFalse(isAtPlaybackEnd(Player.STATE_READY, 180_000L, 45_000L))
        assertFalse(isAtPlaybackEnd(Player.STATE_BUFFERING, 180_000L, 45_000L))
        assertFalse(isAtPlaybackEnd(Player.STATE_IDLE, 0L, 0L))
    }
}
