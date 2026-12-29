package com.stavemusic.player.search

import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SearchResponseCacheTest {

    private val cache = SearchResponseCache()

    @Test
    fun storedEntryIsReturnedWhileFresh() {
        val tracks = listOf(Track(id = "v1", title = "Titolo", artist = "Artista"))
        cache.store("query", tracks, emptyList(), emptyList())
        val entry = cache.get("query")
        assertNotNull(entry)
        assertEquals(tracks, entry!!.tracks)
    }

    @Test
    fun unknownQueryReturnsNull() {
        assertNull(cache.get("mai-cercata"))
    }

    @Test
    fun storingAgainReplacesThePreviousEntry() {
        cache.store("q", listOf(Track(id = "v1")), emptyList(), emptyList())
        val replacement = listOf(Track(id = "v2"))
        cache.store("q", replacement, listOf(Album(id = "a1", title = "A", artist = "X")), listOf(Artist(id = "r1", name = "Y")))
        val entry = cache.get("q")!!
        assertEquals(replacement, entry.tracks)
        assertEquals(1, entry.albums.size)
        assertEquals(1, entry.artists.size)
    }
}
