package com.stavemusic.player.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {

    @Test
    fun playlistPrefersItsCustomCover() {
        val playlist = Playlist(
            coverUrl = "https://example.test/automatic.jpg",
            customCoverUrl = "file:///private/custom.cover",
        )

        assertEquals("file:///private/custom.cover", playlist.displayCoverUrl)
    }

    @Test
    fun emptyModelsProvideSafeDefaults() {
        val track = Track()
        val stats = ListeningStatsSnapshot()

        assertTrue(track.id.isBlank())
        assertEquals(0, stats.totalPlays)
        assertTrue(stats.tracks.isEmpty())
    }

    @Test
    fun cleanThumbnailUrlReplacesDefaultJpgAndQueryParams() {
        val input = "https://i.ytimg.com/vi/abc/default.jpg"
        assertEquals("https://i.ytimg.com/vi/abc/hqdefault.jpg", cleanThumbnailUrl(input))

        val inputWithQuery = "https://i.ytimg.com/vi/abc/mqdefault.jpg?sqp=test"
        assertEquals("https://i.ytimg.com/vi/abc/hqdefault.jpg", cleanThumbnailUrl(inputWithQuery))
    }

    @Test
    fun toHighResImageReplacesDimensionsCorrectly() {
        val inputWh = "https://lh3.googleusercontent.com/xyz=w120-h120"
        assertEquals("https://lh3.googleusercontent.com/xyz=w800-h800", inputWh.toHighResImage())

        val inputS = "https://lh3.googleusercontent.com/xyz=s60"
        assertEquals("https://lh3.googleusercontent.com/xyz=s800", inputS.toHighResImage())

        val inputBb = "https://example.com/cover-600x600bb.jpg"
        assertEquals("https://example.com/cover-1200x1200bb.jpg", inputBb.toHighResImage())
    }
}
