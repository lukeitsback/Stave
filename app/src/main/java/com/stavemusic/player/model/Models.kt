package com.stavemusic.player.model

import androidx.compose.runtime.Immutable

@Immutable
data class Track(
    // Tutti i campi sono nullable perché Gson deserializza bypassando il costruttore
    // (reflection): se un JSON salvato in SharedPreferences manca di un campo, Gson
    // lo imposta a null anche se qui dichiarato non-null, causando il crash
    // "Parameter specified as non-null is null: ... Track.copy". I default non-null
    // proteggono invece i costrutti via codice.
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverUrl: String = "",
    val durationSeconds: Int = 0,
    val isLiked: Boolean = false,
    val streamUrl: String? = null,
    val lyrics: List<LyricLine>? = emptyList(),
    val albumId: String? = null,
    val artistId: String? = null,
    val addedAt: Long = 0L
)


@Immutable
data class LyricLine(
    val timestampSeconds: Int = 0,
    val timestampMs: Long = 0L,
    val text: String = ""
) {
    val actualTimestampMs: Long get() = if (timestampMs > 0L) timestampMs else timestampSeconds * 1000L
}

@Immutable
data class Album(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val coverUrl: String = "",
    val releaseYear: String = "",
    val recordType: String = "album",
    val tracks: List<Track> = emptyList()
)

@Immutable
data class Playlist(
    val id: String = "",
    val title: String = "",
    val description: String = "",
    val coverUrl: String = "",
    val trackCount: Int = 0,
    val tracks: List<Track> = emptyList(),
    val customCoverUrl: String? = null,
    val isPublic: Boolean = true,
    val featuredArtists: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

@Immutable
data class Artist(
    val id: String = "",
    val name: String = "",
    val imageUrl: String = "",
    val monthlyListeners: String = "",
    val fanCount: Int = 0
)

@Immutable
data class Category(
    val id: String = "",
    val title: String = "",
    val colorHex: Long = 0L,
    val coverUrl: String = ""
)

@Immutable
data class CuratedPlaylist(
    val id: String = "",
    val title: String = "",
    val description: String = "",
    val coverUrl: String = "",
    val category: String = "",
    val trackCount: Int = 0,
    val source: String = "deezer",
    val featuredArtists: String = ""
)

val CuratedPlaylist.highResCoverUrl: String
    get() = coverUrl.toHighResImage()

@Immutable
data class CuratedSection(
    val id: String = "",
    val title: String = "",
    val subtitle: String = "",
    val playlists: List<CuratedPlaylist> = emptyList()
)

@Immutable
data class ChartsResponse(
    val country: String = "IT",
    val limit: Int = 50,
    val tracks: List<Track> = emptyList(),
    val total: Int = 0,
    val updatedAt: Double = 0.0
)

@Immutable
data class CuratedPlaylistsResponse(
    val sections: List<CuratedSection> = emptyList(),
    val updatedAt: Double = 0.0
)

private val DEFAULT_JPG_REGEX = Regex("""/default\.jpg$""")
private val W_H_DIMENSIONS_REGEX = Regex("""=w\d+-h\d+""")
private val S_DIMENSION_REGEX = Regex("""=s\d+""")

fun cleanThumbnailUrl(url: String?): String {
    if (url.isNullOrBlank()) return ""
    var result = url.trim()
    if (result.contains("ytimg.com") || result.contains("googleusercontent.com")) {
        result = result.substringBefore('?')
        result = result
            .replace("hqmaxresdefault.jpg", "hqdefault.jpg")
            .replace("maxresdefault.jpg", "hqdefault.jpg")
            .replace("mqdefault.jpg", "hqdefault.jpg")
            .replace("sddefault.jpg", "hqdefault.jpg")
            .replace(DEFAULT_JPG_REGEX, "/hqdefault.jpg")
    }
    return result
}

fun String.toHighResImage(): String {
    if (isBlank()) return this
    val cleaned = cleanThumbnailUrl(this)
    if (cleaned.contains("ytimg.com")) {
        return cleaned
    }
    return cleaned
        .replace("100x100bb", "1200x1200bb")
        .replace("600x600bb", "1200x1200bb")
        .replace("w=600&q=80", "w=1200&q=95")
        .replace("w=600", "w=1200")
        .replace("q=80", "q=95")
        .replace(W_H_DIMENSIONS_REGEX, "=w800-h800")
        .replace(S_DIMENSION_REGEX, "=s800")
}

val Track.displayCoverUrl: String
    get() = cleanThumbnailUrl(coverUrl)

val Track.highResCoverUrl: String
    get() = coverUrl.toHighResImage()

val Album.displayCoverUrl: String
    get() = cleanThumbnailUrl(coverUrl)

val Album.highResCoverUrl: String
    get() = coverUrl.toHighResImage()

val Playlist.displayCoverUrl: String
    get() {
        val raw = customCoverUrl?.takeIf { it.isNotBlank() }
            ?: coverUrl.takeIf { it.isNotBlank() }
            ?: tracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty()
        return com.stavemusic.player.account.AuthManager.resolveCoverUrl(cleanThumbnailUrl(raw))
    }

val Playlist.highResCoverUrl: String
    get() = displayCoverUrl.toHighResImage()

val Playlist.hasCustomCover: Boolean
    get() = !customCoverUrl.isNullOrBlank()


private val IGNORED_TRACK_SUFFIX_REGEX = Regex("""(?i)\s*[\(\[](feat\.|ft\.|official\s*(music)?\s*video|video\s*ufficiale|remastered|remaster\s*\d*).*?[\)\]]""")
private val ARTIST_SEPARATOR_REGEX = Regex("""\s*(?:,|&|;|/|\bfeat\.?\b|\bft\.?)\s*""", RegexOption.IGNORE_CASE)
private val WHITESPACE_REGEX = Regex("""\s+""")

/**
 * Calculates a canonical identity key for a track using normalized title + primary artist.
 * Distinct versions like (Live), (Remix), or (Acoustic) are deliberately preserved as separate entities.
 */
fun trackCanonicalKey(track: Track): String {
    val rawTitle = track.title.trim().lowercase()
    if (rawTitle.isBlank()) return track.id

    val cleanTitle = rawTitle
        .replace(IGNORED_TRACK_SUFFIX_REGEX, "")
        .replace(WHITESPACE_REGEX, " ")
        .trim()

    val rawArtist = track.artist.trim().lowercase()
    val primaryArtist = rawArtist.split(ARTIST_SEPARATOR_REGEX)
        .firstOrNull { it.isNotBlank() }
        ?.replace(WHITESPACE_REGEX, " ")
        ?.trim() ?: rawArtist

    return if (cleanTitle.isNotBlank() && primaryArtist.isNotBlank()) {
        "$cleanTitle|$primaryArtist"
    } else {
        track.id.ifBlank { cleanTitle }
    }
}

/**
 * Merges two versions of the same track, preserving the most complete metadata.
 * Never overwrites local offline file URIs (file:// or content://) with remote streams.
 */
fun mergeTracks(existing: Track, incoming: Track): Track {
    var merged = existing

    // 1. Cover Art: if existing lacks cover, borrow it
    if (merged.coverUrl.isBlank() && incoming.coverUrl.isNotBlank()) {
        merged = merged.copy(coverUrl = incoming.coverUrl)
    }

    // 2. Stream URL: preserve local offline URIs unconditionally
    val existingIsLocal = merged.streamUrl?.let { it.startsWith("file:") || it.startsWith("content:") } ?: false
    val incomingIsLocal = incoming.streamUrl?.let { it.startsWith("file:") || it.startsWith("content:") } ?: false

    if (incomingIsLocal) {
        merged = merged.copy(streamUrl = incoming.streamUrl)
    } else if (!existingIsLocal && merged.streamUrl.isNullOrBlank() && !incoming.streamUrl.isNullOrBlank()) {
        merged = merged.copy(streamUrl = incoming.streamUrl)
    }

    // 3. Liked state
    if (!merged.isLiked && incoming.isLiked) {
        merged = merged.copy(isLiked = true)
    }

    // 4. Album & Duration
    if (merged.album.isBlank() && incoming.album.isNotBlank()) {
        merged = merged.copy(album = incoming.album)
    }
    if (merged.durationSeconds <= 0 && incoming.durationSeconds > 0) {
        merged = merged.copy(durationSeconds = incoming.durationSeconds)
    }

    // 5. Lyrics
    if ((merged.lyrics == null || merged.lyrics.isEmpty()) && !incoming.lyrics.isNullOrEmpty()) {
        merged = merged.copy(lyrics = incoming.lyrics)
    }

    // 6. ID preference: if existing ID is an imported placeholder, adopt online ID
    if (existing.id.startsWith("imported_") && !incoming.id.startsWith("imported_") && !incoming.id.startsWith("file_") && incoming.id.isNotBlank()) {
        merged = merged.copy(id = incoming.id)
    }

    return merged
}

/**
 * Deduplicates a list of tracks in linear O(N) time preserving LIFO / insertion order
 * and merging metadata so that valid artwork, streams and like states are never lost.
 */
fun deduplicateTracks(tracks: List<Track>): List<Track> {
    if (tracks.size <= 1) return tracks
    val map = LinkedHashMap<String, Track>()
    for (track in tracks) {
        val key = trackCanonicalKey(track)
        val existing = map[key]
        if (existing == null) {
            map[key] = track
        } else {
            map[key] = mergeTracks(existing, track)
        }
    }
    return map.values.toList()
}

/**
 * Deduplicates albums preserving LIFO order and borrowing coverUrl if missing.
 */
fun deduplicateAlbums(albums: List<Album>): List<Album> {
    if (albums.size <= 1) return albums
    val map = LinkedHashMap<String, Album>()
    for (album in albums) {
        val key = if (album.id.isNotBlank() && !album.id.startsWith("album_")) {
            album.id
        } else {
            "${album.title.trim().lowercase()}|${album.artist.trim().lowercase()}"
        }
        val existing = map[key]
        if (existing == null) {
            map[key] = album
        } else {
            var merged = existing
            if (merged.coverUrl.isBlank() && album.coverUrl.isNotBlank()) {
                merged = merged.copy(coverUrl = album.coverUrl)
            }
            if (merged.tracks.isEmpty() && album.tracks.isNotEmpty()) {
                merged = merged.copy(tracks = album.tracks)
            }
            map[key] = merged
        }
    }
    return map.values.toList()
}

@Immutable
sealed class RecentSearchItem {
    abstract val id: String
    abstract val timestamp: Long
    
    data class Query(val text: String, override val timestamp: Long = System.currentTimeMillis()) : RecentSearchItem() { override val id = "query_$text" }
    data class TrackItem(val track: Track, override val timestamp: Long = System.currentTimeMillis()) : RecentSearchItem() { override val id = "track_${track.id}" }
    data class AlbumItem(val album: Album, override val timestamp: Long = System.currentTimeMillis()) : RecentSearchItem() { override val id = "album_${album.id}" }
    data class ArtistItem(val artist: Artist, override val timestamp: Long = System.currentTimeMillis()) : RecentSearchItem() { override val id = "artist_${artist.id}" }
}

@Immutable
data class RecentSearchItemWrapper(
    val type: String = "",
    val id: String = "",
    val queryText: String? = null,
    val track: Track? = null,
    val album: Album? = null,
    val artist: Artist? = null,
    val timestamp: Long = 0L
) {
    fun toDomain(): RecentSearchItem? = when (type) {
        "query" -> queryText?.let { RecentSearchItem.Query(it, timestamp) }
        "track" -> track?.let { RecentSearchItem.TrackItem(it, timestamp) }
        "album" -> album?.let { RecentSearchItem.AlbumItem(it, timestamp) }
        "artist" -> artist?.let { RecentSearchItem.ArtistItem(it, timestamp) }
        else -> null
    }
    
    companion object {
        fun fromDomain(item: RecentSearchItem): RecentSearchItemWrapper = when (item) {
            is RecentSearchItem.Query -> RecentSearchItemWrapper("query", item.id, queryText = item.text, timestamp = item.timestamp)
            is RecentSearchItem.TrackItem -> RecentSearchItemWrapper("track", item.id, track = item.track, timestamp = item.timestamp)
            is RecentSearchItem.AlbumItem -> RecentSearchItemWrapper("album", item.id, album = item.album, timestamp = item.timestamp)
            is RecentSearchItem.ArtistItem -> RecentSearchItemWrapper("artist", item.id, artist = item.artist, timestamp = item.timestamp)
        }
    }
}
