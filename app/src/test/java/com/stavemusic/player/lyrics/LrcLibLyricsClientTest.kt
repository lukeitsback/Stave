package com.stavemusic.player.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcLibLyricsClientTest {

    @Test
    fun cleanTrackTitleAndArtistStripNoiseTags() {
        assertEquals("Blinding Lights", LrcLibLyricsClient.cleanTrackTitle("Blinding Lights (Official Video)"))
        assertEquals("Song Title", LrcLibLyricsClient.cleanTrackTitle("Song Title [Official Audio]"))
        assertEquals("Daft Punk", LrcLibLyricsClient.cleanArtist("Daft Punk - Topic"))
    }

    @Test
    fun parseLrcParsesMillisecondsAndMultiTimestampLinesSorted() {
        val raw = """
            [01:02.50]Second chorus
            [00:10.05][00:45.125]Repeated line
            [00:05.0]Intro line
            [00:20.00]
        """.trimIndent()

        val lines = LrcLibLyricsClient.parseLrc(raw)
        assertEquals(4, lines.size)
        assertEquals(5_000L, lines[0].timestampMs)
        assertEquals("Intro line", lines[0].text)
        assertEquals(10_050L, lines[1].timestampMs)
        assertEquals("Repeated line", lines[1].text)
        assertEquals(45_125L, lines[2].timestampMs)
        assertEquals("Repeated line", lines[2].text)
        assertEquals(62_500L, lines[3].timestampMs)
        assertEquals("Second chorus", lines[3].text)
    }

    @Test
    fun parsePlainLyricsDropsBlankLines() {
        val lines = LrcLibLyricsClient.parsePlainLyrics("Line 1\n\n  Line 2  \n")
        assertEquals(2, lines.size)
        assertEquals(0L, lines[0].timestampMs)
        assertEquals("Line 1", lines[0].text)
        assertEquals("Line 2", lines[1].text)
    }

    @Test
    fun selectBestCandidatePrefersExactSyncedMatchingDuration() {
        val candidates = listOf(
            LrcLibLyricsClient.LrcCandidate(
                trackName = "Song Name",
                artistName = "Artist A",
                albumName = "Other Album",
                durationSeconds = 240,
                syncedLyrics = null,
                plainLyrics = "plain text",
                instrumental = false
            ),
            LrcLibLyricsClient.LrcCandidate(
                trackName = "Song Name",
                artistName = "Artist A",
                albumName = "Target Album",
                durationSeconds = 200,
                syncedLyrics = "[00:01.00]Synced",
                plainLyrics = null,
                instrumental = false
            ),
            LrcLibLyricsClient.LrcCandidate(
                trackName = "Completely Different",
                artistName = "Random",
                albumName = "Random",
                durationSeconds = 200,
                syncedLyrics = "[00:01.00]Wrong",
                plainLyrics = null,
                instrumental = false
            )
        )

        val selected = LrcLibLyricsClient.selectBestCandidate(
            candidates = candidates,
            queryTitle = "Song Name",
            queryArtist = "Artist A",
            album = "Target Album",
            durationSeconds = 201
        )
        assertNotNull(selected)
        assertEquals("Target Album", selected?.albumName)
        assertTrue(!selected?.syncedLyrics.isNullOrBlank())
    }

    @Test
    fun selectBestCandidateRejectsUnrelatedResults() {
        val unrelated = listOf(
            LrcLibLyricsClient.LrcCandidate(
                trackName = "Completely Unrelated",
                artistName = "Someone Else",
                albumName = "None",
                durationSeconds = 180,
                syncedLyrics = "[00:01.00]Wrong",
                plainLyrics = null,
                instrumental = false
            )
        )
        assertNull(
            LrcLibLyricsClient.selectBestCandidate(unrelated, "My Song", "My Artist", "", 180)
        )
    }
}
