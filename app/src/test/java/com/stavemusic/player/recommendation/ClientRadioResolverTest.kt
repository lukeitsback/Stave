package com.stavemusic.player.recommendation

import com.stavemusic.player.model.Track
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientRadioResolverTest {

    private fun track(id: String, title: String, artist: String) = Track(
        id = id,
        title = title,
        artist = artist,
        album = "Album",
        coverUrl = "",
        durationSeconds = 180
    )

    @Test
    fun radioExcludesSeedDeduplicatesAndInterleavesRelatedArtists() = runBlocking {
        val seed = track("t0", "Seed Song", "Artist A")
        val dataSource = object : ClientRadioResolver.DataSource {
            override suspend fun searchArtistId(name: String): Long? = 1L
            override suspend fun getRelatedArtistIds(artistId: Long, limit: Int): List<Long> = listOf(2L, 3L)
            override suspend fun getArtistTopTracks(artistId: Long, limit: Int): List<Track> = when (artistId) {
                1L -> listOf(
                    track("dup", "Seed Song", "Artist A"), // must be excluded
                    track("a1", "Hit A1", "Artist A"),
                    track("a2", "Hit A2", "Artist A")
                )
                2L -> listOf(
                    track("b1", "Hit B1", "Artist B"),
                    track("b1_dup", "hit b1", "artist b") // case-insensitive duplicate
                )
                3L -> listOf(
                    track("c1", "Hit C1", "Artist C")
                )
                else -> emptyList()
            }
            override suspend fun searchTracks(query: String, limit: Int): List<Track> = listOf(
                track("s1", "Extra 1", "Artist D"),
                track("s2", "Extra 2", "Artist E")
            )
            override suspend fun getFallbackChartTracks(limit: Int): List<Track> = emptyList()
        }

        val results = ClientRadioResolver.fetchTrackRadio(seed, limit = 10, dataSource = dataSource)

        assertFalse(results.any { it.title.equals("Seed Song", ignoreCase = true) })
        assertEquals(1, results.count { it.title.equals("Hit B1", ignoreCase = true) })
        // Round-robin interleaving puts A1, B1, C1 before A2
        assertEquals("Hit A1", results[0].title)
        assertEquals("Hit B1", results[1].title)
        assertEquals("Hit C1", results[2].title)
        assertEquals("Hit A2", results[3].title)
        // Enriched with search because < 15 tracks
        assertTrue(results.any { it.title == "Extra 1" })
        assertTrue(results.any { it.title == "Extra 2" })
    }

    @Test
    fun radioUsesChartFallbackWhenSeedIsBlank() = runBlocking {
        val dataSource = object : ClientRadioResolver.DataSource {
            override suspend fun searchArtistId(name: String): Long? = null
            override suspend fun getRelatedArtistIds(artistId: Long, limit: Int): List<Long> = emptyList()
            override suspend fun getArtistTopTracks(artistId: Long, limit: Int): List<Track> = emptyList()
            override suspend fun searchTracks(query: String, limit: Int): List<Track> = emptyList()
            override suspend fun getFallbackChartTracks(limit: Int): List<Track> = listOf(
                track("chart1", "Top 1", "Chart Artist")
            )
        }

        val results = ClientRadioResolver.fetchTrackRadio(track("", "", ""), limit = 5, dataSource = dataSource)
        assertEquals(1, results.size)
        assertEquals("Top 1", results[0].title)
    }
}
