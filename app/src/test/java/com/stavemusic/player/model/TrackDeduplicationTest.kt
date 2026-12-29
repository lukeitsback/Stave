package com.stavemusic.player.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackDeduplicationTest {

    @Test
    fun `canonical key normalizes title and primary artist correctly`() {
        val t1 = Track(id = "s-98aXMUJwk", title = "SWAG MUSIC", artist = "Artie 5ive")
        val t2 = Track(id = "imported_18", title = "SWAG MUSIC (feat. Rondodasosa)", artist = "Artie 5ive")
        val t3 = Track(id = "yt_123", title = "SWAG MUSIC", artist = "Artie 5ive, Astro")
        val t4 = Track(id = "file_99", title = "SWAG MUSIC [Official Video]", artist = "Artie 5ive & Friends")

        val key1 = trackCanonicalKey(t1)
        val key2 = trackCanonicalKey(t2)
        val key3 = trackCanonicalKey(t3)
        val key4 = trackCanonicalKey(t4)

        assertEquals("swag music|artie 5ive", key1)
        assertEquals(key1, key2)
        assertEquals(key1, key3)
        assertEquals(key1, key4)
    }

    @Test
    fun `canonical key preserves distinct versions like Remix, Live, Acoustic`() {
        val original = Track(title = "Blinding Lights", artist = "The Weeknd")
        val remix = Track(title = "Blinding Lights (Remix)", artist = "The Weeknd")
        val live = Track(title = "Blinding Lights (Live)", artist = "The Weeknd")
        val acoustic = Track(title = "Blinding Lights [Acoustic Version]", artist = "The Weeknd")

        val keyOrig = trackCanonicalKey(original)
        val keyRemix = trackCanonicalKey(remix)
        val keyLive = trackCanonicalKey(live)
        val keyAcoustic = trackCanonicalKey(acoustic)

        assertNotEquals(keyOrig, keyRemix)
        assertNotEquals(keyOrig, keyLive)
        assertNotEquals(keyOrig, keyAcoustic)
    }

    @Test
    fun `deduplicateTracks preserves LIFO order and borrows missing cover`() {
        // First track: imported with empty coverUrl
        val importedTrack = Track(
            id = "imported_1789154232336_89386887_18",
            title = "SWAG MUSIC",
            artist = "Artie 5ive",
            coverUrl = "",
            isLiked = false
        )
        // Second track: online search with high-res cover and liked
        val onlineTrack = Track(
            id = "s-98aXMUJwk",
            title = "SWAG MUSIC",
            artist = "Artie 5ive",
            coverUrl = "https://yt3.googleusercontent.com/swag_cover.jpg",
            isLiked = true
        )

        val list = listOf(importedTrack, onlineTrack)
        val result = deduplicateTracks(list)

        assertEquals(1, result.size)
        val merged = result[0]
        // Preserves first entry position in LIFO order
        assertEquals("https://yt3.googleusercontent.com/swag_cover.jpg", merged.coverUrl)
        assertTrue(merged.isLiked)
        assertEquals("s-98aXMUJwk", merged.id)
    }

    @Test
    fun `mergeTracks never overwrites local offline stream URIs with remote URLs`() {
        val localTrack = Track(
            id = "file_123",
            title = "Track A",
            artist = "Artist A",
            streamUrl = "file:///storage/emulated/0/Music/trackA.mp3"
        )
        val remoteTrack = Track(
            id = "s_abc",
            title = "Track A",
            artist = "Artist A",
            streamUrl = "https://server.com/api/audio?id=s_abc"
        )

        val merged = mergeTracks(localTrack, remoteTrack)
        assertEquals("file:///storage/emulated/0/Music/trackA.mp3", merged.streamUrl)

        // And vice versa: if incoming has local stream, it takes precedence for offline capability
        val mergedReverse = mergeTracks(remoteTrack, localTrack)
        assertEquals("file:///storage/emulated/0/Music/trackA.mp3", mergedReverse.streamUrl)
    }

    @Test
    fun `deduplicateAlbums borrows cover and tracks`() {
        val a1 = Album(id = "album_1", title = "Album X", artist = "Artist Y", coverUrl = "")
        val a2 = Album(id = "album_1", title = "Album X", artist = "Artist Y", coverUrl = "https://cover.jpg")

        val result = deduplicateAlbums(listOf(a1, a2))
        assertEquals(1, result.size)
        assertEquals("https://cover.jpg", result[0].coverUrl)
    }
}
