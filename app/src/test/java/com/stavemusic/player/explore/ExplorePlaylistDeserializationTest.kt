package com.stavemusic.player.explore

import com.stavemusic.player.model.CuratedPlaylist
import com.stavemusic.player.model.CuratedPlaylistsResponse
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplorePlaylistDeserializationTest {

    @Test
    fun verifyDefaultCuratedSectionsCompleteness() {
        val sections = ExploreCoordinator.DEFAULT_CURATED_SECTIONS
        assertEquals(4, sections.size)

        val allPlaylists = sections.flatMap { it.playlists }
        assertEquals(25, allPlaylists.size)

        val uniqueIds = allPlaylists.map { it.id }.toSet()
        assertEquals(25, uniqueIds.size)

        val uniqueSources = allPlaylists.map { it.source }.toSet()
        assertEquals(25, uniqueSources.size)

        for (pl in allPlaylists) {
            assertTrue("ID must not be blank: ${pl.id}", pl.id.isNotBlank())
            assertTrue("Title must not be blank: ${pl.title}", pl.title.isNotBlank())
            assertTrue("Description must not be blank: ${pl.description}", pl.description.isNotBlank())
            assertTrue("Cover URL must start with https: ${pl.coverUrl}", pl.coverUrl.startsWith("https://"))
            assertTrue("Category must not be blank: ${pl.category}", pl.category.isNotBlank())
            assertTrue("Track count must be >= 25: ${pl.trackCount}", pl.trackCount >= 25)
            assertTrue("Source must start with deezer_playlist_: ${pl.source}", pl.source.startsWith("deezer_playlist_"))
            assertTrue("Featured artists must not be blank: ${pl.featuredArtists}", pl.featuredArtists.isNotBlank())
        }
    }

    @Test
    fun verifyGsonSerializationDeserializationCycle() {
        val gson = Gson()
        val original = ExploreCoordinator.DEFAULT_CURATED_SECTIONS
        val json = gson.toJson(mapOf("sections" to original, "updatedAt" to System.currentTimeMillis() / 1000.0))

        val response = gson.fromJson(json, CuratedPlaylistsResponse::class.java)
        assertNotNull(response)
        assertEquals(4, response.sections.size)
        assertEquals(25, response.sections.flatMap { it.playlists }.size)

        val first = response.sections[0].playlists[0]
        assertEquals("chart_it", first.id)
        assertEquals("Top 50 Italia", first.title)
        assertEquals(50, first.trackCount)
    }
}
