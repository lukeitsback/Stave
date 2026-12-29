package com.stavemusic.player.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRestorePolicyTest {

    @Test
    fun restoresQueueWhenTheFreshPlayerIsEmpty() {
        assertTrue(shouldRestorePersistedPlayback(mediaItemCount = 0))
    }

    @Test
    fun neverOverwritesATrackSelectedDuringServiceStartup() {
        assertFalse(shouldRestorePersistedPlayback(mediaItemCount = 1))
    }
}
