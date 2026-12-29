package com.stavemusic.player.ui.screens

import com.stavemusic.player.model.Track
import com.stavemusic.player.playback.AudioQuality
import org.junit.Assert.assertEquals
import org.junit.Test

class Blocco4UiHelpersTest {

    @Test
    fun buildUniquePlaylistTrackEntries_generatesUniqueDeterministicKeysForDuplicateTracks() {
        val tracks = listOf(
            Track(id = "trk_1", title = "Song A", artist = "Artist", album = "Alb", durationSeconds = 180, coverUrl = ""),
            Track(id = "trk_2", title = "Song B", artist = "Artist", album = "Alb", durationSeconds = 200, coverUrl = ""),
            Track(id = "trk_1", title = "Song A", artist = "Artist", album = "Alb", durationSeconds = 180, coverUrl = ""),
            Track(id = "trk_1", title = "Song A", artist = "Artist", album = "Alb", durationSeconds = 180, coverUrl = "")
        )

        val entries = buildUniquePlaylistTrackEntries(tracks)

        assertEquals(4, entries.size)
        assertEquals(
            listOf("pl_track_trk_1_0", "pl_track_trk_2_0", "pl_track_trk_1_1", "pl_track_trk_1_2"),
            entries.map { it.key }
        )
        assertEquals(entries.size, entries.map { it.key }.distinct().size)
        assertEquals(tracks, entries.map { it.track })
    }

    @Test
    fun audioQualityBadgeLabel_reflectsActualAudioQualityWithoutHardcodedStudioMaster() {
        assertEquals("HI-RES 24-BIT", audioQualityBadgeLabel(AudioQuality.HI_RES))
        assertEquals("LOSSLESS FLAC", audioQualityBadgeLabel(AudioQuality.LOSSLESS))
        assertEquals("320 KBPS", audioQualityBadgeLabel(AudioQuality.ULTRA_HQ))
        assertEquals("256 KBPS", audioQualityBadgeLabel(AudioQuality.HIGH))
        assertEquals("128 KBPS", audioQualityBadgeLabel(AudioQuality.NORMAL))
        assertEquals("ADAPTIVE HQ", audioQualityBadgeLabel(AudioQuality.AUTO))
    }
}
