package com.stavemusic.player.library

import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track

/**
 * Pure M3U8 playlist exporter producing UTF-8 extended M3U content
 * compatible with Stave Desktop and standard media players.
 */
object PlaylistM3uExporter {

    fun sanitizeFileName(rawTitle: String): String {
        val cleaned = rawTitle
            .trim()
            .replace(Regex("[\\\\/:*?\"<>|]+"), "_")
            .replace(Regex("\\s+"), " ")
            .take(64)
            .trim()
        return (if (cleaned.isNotEmpty()) cleaned else "playlist") + ".m3u8"
    }

    fun format(playlist: Playlist): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#PLAYLIST:${sanitizeLine(playlist.title)}")
        for (track in playlist.tracks) {
            appendTrack(track)
        }
    }

    private fun StringBuilder.appendTrack(track: Track) {
        val durationSec = track.durationSeconds.coerceAtLeast(0)
        val artist = sanitizeLine(track.artist)
        val title = sanitizeLine(track.title)
        val label = if (artist.isNotEmpty()) "$artist - $title" else title
        appendLine("#EXTINF:$durationSec,$label")
        val ref = track.streamUrl?.takeIf { it.isNotBlank() } ?: "stave://track/${sanitizeLine(track.id)}"
        appendLine(sanitizeLine(ref))
    }

    private fun sanitizeLine(value: String): String =
        value.replace("\r", " ").replace("\n", " ").trim()
}
