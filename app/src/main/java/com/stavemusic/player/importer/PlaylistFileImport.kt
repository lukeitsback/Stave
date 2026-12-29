package com.stavemusic.player.importer

data class PlaylistFileTrack(
    val title: String,
    val artist: String,
    val album: String = "",
    val isrc: String = "",
    val tidalId: String = "",
    val durationSeconds: Int = 0
)

const val MAX_IMPORT_TRACKS = 5_000

fun parsePlaylistText(text: String, maxItems: Int = MAX_IMPORT_TRACKS): List<PlaylistFileTrack> {
    if (text.isBlank()) return emptyList()

    val rawSequence = text.removePrefix("\uFEFF")
        .lineSequence()
        .map(String::trim)
        .filter(String::isNotBlank)

    val firstLine = rawSequence.firstOrNull() ?: return emptyList()
    val delimiter = detectDelimiter(firstLine)

    if (delimiter == null) {
        return rawSequence.take(maxItems)
            .mapNotNull(::parsePlainTrack)
            .toList()
    }

    val firstRow = parseDelimitedLine(firstLine, delimiter)
    val normalizedHeaders = firstRow.map(::normalizeHeader)
    val titleIndex = normalizedHeaders.indexOfFirst { it in TITLE_HEADERS }
    val artistIndex = normalizedHeaders.indexOfFirst { it in ARTIST_HEADERS }
    val albumIndex = normalizedHeaders.indexOfFirst { it in ALBUM_HEADERS }
    val isrcIndex = normalizedHeaders.indexOfFirst { it in ISRC_HEADERS }
    val tidalIdIndex = normalizedHeaders.indexOfFirst { it in TIDAL_ID_HEADERS }
    val durationIndex = normalizedHeaders.indexOfFirst { it in DURATION_HEADERS }
    val hasHeader = titleIndex >= 0 || artistIndex >= 0 || albumIndex >= 0 || isrcIndex >= 0 || tidalIdIndex >= 0 || durationIndex >= 0

    val dataLines = if (hasHeader) rawSequence.drop(1) else rawSequence

    return dataLines.take(maxItems).mapNotNull { line ->
        val cells = parseDelimitedLine(line, delimiter)
        if (!hasHeader) {
            when {
                cells.size >= 2 -> PlaylistFileTrack(cells[0].trim(), cells[1].trim(), cells.getOrNull(2).orEmpty().trim())
                    .takeIf { it.title.isNotBlank() }
                else -> parsePlainTrack(line)
            }
        } else {
            val title = cells.getOrNull(titleIndex).orEmpty().trim()
            val artist = cells.getOrNull(artistIndex).orEmpty().trim()
            val album = cells.getOrNull(albumIndex).orEmpty().trim()
            val isrc = cells.getOrNull(isrcIndex).orEmpty().trim()
            val tidalId = cells.getOrNull(tidalIdIndex).orEmpty().trim()
            val durationRaw = cells.getOrNull(durationIndex).orEmpty().trim()
            val durationSec = parseDurationSeconds(durationRaw)
            if (title.isBlank()) null else PlaylistFileTrack(title, artist, album, isrc, tidalId, durationSec)
        }
    }.toList()
}

private fun parsePlainTrack(line: String): PlaylistFileTrack? {
    val separators = listOf(" - ", " – ", " — ", " | ", "\t")
    val separator = separators.firstOrNull(line::contains) ?: return PlaylistFileTrack(line.trim(), "")
    val parts = line.split(separator, limit = 2)
    val artist = parts.getOrNull(0).orEmpty().trim()
    val title = parts.getOrNull(1).orEmpty().trim()
    return PlaylistFileTrack(title, artist).takeIf { it.title.isNotBlank() }
}

private fun detectDelimiter(line: String): Char? = listOf(';', '\t', ',')
    .map { delimiter -> delimiter to countOutsideQuotes(line, delimiter) }
    .maxByOrNull { it.second }
    ?.takeIf { it.second > 0 }
    ?.first

private fun countOutsideQuotes(line: String, delimiter: Char): Int {
    var quoted = false
    var count = 0
    line.forEach { char ->
        when {
            char == '"' -> quoted = !quoted
            char == delimiter && !quoted -> count++
        }
    }
    return count
}

private fun parseDelimitedLine(line: String, delimiter: Char): List<String> {
    val cells = mutableListOf<String>()
    val current = StringBuilder()
    var quoted = false
    var index = 0
    while (index < line.length) {
        val char = line[index]
        when {
            char == '"' && quoted && index + 1 < line.length && line[index + 1] == '"' -> {
                current.append('"')
                index++
            }
            char == '"' -> quoted = !quoted
            char == delimiter && !quoted -> {
                cells += current.toString()
                current.clear()
            }
            else -> current.append(char)
        }
        index++
    }
    cells += current.toString()
    return cells
}

private fun normalizeHeader(value: String): String = value.lowercase()
    .filter(Char::isLetterOrDigit)

private val TITLE_HEADERS = setOf(
    "title", "track", "tracktitle", "trackname", "song", "songtitle", "name", "titolo", "brano"
)
private val ARTIST_HEADERS = setOf(
    "artist", "artists", "artistname", "performer", "interprete", "artista"
)
private val ALBUM_HEADERS = setOf(
    "album", "albumtitle", "albumname", "release", "disco"
)
private val ISRC_HEADERS = setOf("isrc")
private val TIDAL_ID_HEADERS = setOf("tidalid", "tidaltrackid")
private val DURATION_HEADERS = setOf(
    "duration", "durationms", "trackdurationms", "durationsec", "durationseconds",
    "length", "tracklength", "time", "durata", "tempo"
)

private fun parseDurationSeconds(raw: String): Int {
    val clean = raw.trim()
    if (clean.isBlank()) return 0
    if (clean.contains(':')) {
        val parts = clean.split(':').mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
    }
    val num = clean.toDoubleOrNull()?.toInt() ?: return 0
    return if (num > 10_000) num / 1000 else num
}

