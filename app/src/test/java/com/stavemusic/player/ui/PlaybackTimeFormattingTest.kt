package com.stavemusic.player.ui

import com.stavemusic.player.ui.screens.formatPlaybackTime
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackTimeFormattingTest {

    @Test
    fun testZeroAndNegativeSeconds() {
        assertEquals("0:00", formatPlaybackTime(0))
        assertEquals("0:00", formatPlaybackTime(-1))
        assertEquals("0:00", formatPlaybackTime(-100))
    }

    @Test
    fun testSingleDigitSeconds() {
        assertEquals("0:01", formatPlaybackTime(1))
        assertEquals("0:09", formatPlaybackTime(9))
    }

    @Test
    fun testTwoDigitSeconds() {
        assertEquals("0:10", formatPlaybackTime(10))
        assertEquals("0:59", formatPlaybackTime(59))
    }

    @Test
    fun testMinutesAndSeconds() {
        assertEquals("1:00", formatPlaybackTime(60))
        assertEquals("1:05", formatPlaybackTime(65))
        assertEquals("3:45", formatPlaybackTime(225))
        assertEquals("10:00", formatPlaybackTime(600))
        assertEquals("60:00", formatPlaybackTime(3600))
    }
}
