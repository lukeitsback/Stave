package com.stavemusic.player.library

import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistM3uExporterTest {

    @Test
    fun formatProducesValidUtf8ExtendedM3uWithoutCrlfInjection() {
        val playlist = Playlist(
            id = "pl_1",
            title = "Mix\nEstate",
            tracks = listOf(
                Track(
                    id = "dz_10",
                    title = "Brano\rUno",
                    artist = "Artista A",
                    album = "Album",
                    coverUrl = "",
                    durationSeconds = 185,
                ),
                Track(
                    id = "local_2",
                    title = "Locale Due",
                    artist = "",
                    album = "",
                    coverUrl = "",
                    durationSeconds = -5,
                    streamUrl = "file:///music/due.mp3",
                ),
            ),
        )

        val out = PlaylistM3uExporter.format(playlist)
        assertTrue(out.startsWith("#EXTM3U"))
        assertTrue(out.contains("#PLAYLIST:Mix Estate"))
        assertTrue(out.contains("#EXTINF:185,Artista A - Brano Uno"))
        assertTrue(out.contains("stave://track/dz_10"))
        assertTrue(out.contains("#EXTINF:0,Locale Due"))
        assertTrue(out.contains("file:///music/due.mp3"))
        assertFalse(out.contains("Mix\nEstate"))
    }

    @Test
    fun sanitizeFileNameHandlesIllegalCharactersAndBlank() {
        assertEquals("My_Playlist_.m3u8", PlaylistM3uExporter.sanitizeFileName("My/Playlist:"))
        assertEquals("playlist.m3u8", PlaylistM3uExporter.sanitizeFileName("   "))
    }
}
