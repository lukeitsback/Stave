package com.stavemusic.player.ui

import com.stavemusic.player.ui.screens.isAlbumTrackActivelyPlaying
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumPlaybackIndicatorTest {

    @Test
    fun verifyAlbumTrackPlayingState_stopsIndicatorWhenPaused() {
        assertTrue(
            isAlbumTrackActivelyPlaying(
                currentTrackId = "t2",
                trackId = "t2",
                isPlaying = true
            )
        )
        assertFalse(
            isAlbumTrackActivelyPlaying(
                currentTrackId = "t2",
                trackId = "t2",
                isPlaying = false
            )
        )
        assertFalse(
            isAlbumTrackActivelyPlaying(
                currentTrackId = "t1",
                trackId = "t2",
                isPlaying = true
            )
        )
        assertFalse(
            isAlbumTrackActivelyPlaying(
                currentTrackId = null,
                trackId = "t2",
                isPlaying = true
            )
        )
    }
}
