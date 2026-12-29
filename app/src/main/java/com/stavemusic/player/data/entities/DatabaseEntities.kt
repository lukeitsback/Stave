package com.stavemusic.player.data.entities

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.ForeignKey.Companion.CASCADE
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.Junction
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track

/**
 * Tabella relazionale per i brani audio (tracce preferite, scaricate, o in cache).
 */
@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["isLiked"]),
        Index(value = ["downloadedAt"]),
        Index(value = ["addedAt"]),
    ]
)
data class TrackEntity(
    @PrimaryKey
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUrl: String = "",
    val durationSeconds: Int = 0,
    val streamUrl: String? = null,
    val isLiked: Boolean = false,
    val localFilePath: String? = null,
    val downloadedAt: Long? = null,
    val addedAt: Long = System.currentTimeMillis(),
) {
    fun toDomainTrack(): Track = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        coverUrl = coverUrl,
        durationSeconds = durationSeconds,
        streamUrl = streamUrl,
        isLiked = isLiked,
        addedAt = addedAt,
    )

    companion object {
        fun fromDomainTrack(
            track: Track,
            isLiked: Boolean = false,
            localFilePath: String? = null,
            downloadedAt: Long? = null,
            addedAt: Long = if (track.addedAt > 0L) track.addedAt else System.currentTimeMillis(),
        ): TrackEntity = TrackEntity(
            id = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            coverUrl = track.coverUrl,
            durationSeconds = track.durationSeconds,
            streamUrl = track.streamUrl,
            isLiked = isLiked,
            localFilePath = localFilePath,
            downloadedAt = downloadedAt,
            addedAt = addedAt,
        )
    }
}

/**
 * Tabella virtuale FTS4 per ricerca istantanea full-text offline su titolo, artista e album.
 */
@Entity(tableName = "tracks_fts")
@Fts4(contentEntity = TrackEntity::class)
data class TrackFtsEntity(
    @PrimaryKey
    @ColumnInfo(name = "rowid")
    val rowid: Int = 0,
    val title: String,
    val artist: String,
    val album: String,
)

/**
 * Tabella relazionale per le playlist create dall'utente.
 */
@Entity(
    tableName = "playlists",
    indices = [
        Index(value = ["updatedAt"]),
    ]
)
data class PlaylistEntity(
    @PrimaryKey
    val id: String,
    val title: String,
    val description: String = "",
    val coverUrl: String = "",
    val customCoverUrl: String? = null,
    val trackCount: Int = 0,
    val isPublic: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun toDomainPlaylist(tracks: List<Track> = emptyList()): Playlist = Playlist(
        id = id,
        title = title,
        description = description,
        coverUrl = coverUrl,
        customCoverUrl = customCoverUrl,
        isPublic = isPublic,
        tracks = tracks,
        trackCount = tracks.size.coerceAtLeast(trackCount),
        updatedAt = updatedAt
    )

    companion object {
        fun fromDomainPlaylist(playlist: Playlist): PlaylistEntity = PlaylistEntity(
            id = playlist.id,
            title = playlist.title,
            description = playlist.description,
            coverUrl = playlist.coverUrl,
            customCoverUrl = playlist.customCoverUrl,
            isPublic = playlist.isPublic,
            trackCount = playlist.tracks.size,
            createdAt = playlist.updatedAt,
            updatedAt = playlist.updatedAt,
        )
    }
}

/**
 * Tabella cross-reference per la relazione molti-a-molti tra Playlist e Tracce.
 */
@Entity(
    tableName = "playlist_track_cross_ref",
    primaryKeys = ["playlistId", "trackId"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = CASCADE,
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = CASCADE,
        ),
    ],
    indices = [
        Index(value = ["playlistId"]),
        Index(value = ["trackId"]),
        Index(value = ["playlistId", "position"]),
    ]
)
data class PlaylistTrackCrossRef(
    val playlistId: String,
    val trackId: String,
    val position: Int = 0,
)

/**
 * POJO per query relazionale Room @Relation che unisce Playlist e relative Tracce
 * preservando l'ordine rigoroso per posizione (0..N).
 */
data class PlaylistWithTracks(
    @Embedded
    val playlist: PlaylistEntity,

    @Relation(
        parentColumn = "id",
        entityColumn = "playlistId",
    )
    val crossRefs: List<PlaylistTrackCrossRef> = emptyList(),

    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = PlaylistTrackCrossRef::class,
            parentColumn = "playlistId",
            entityColumn = "trackId"
        )
    )
    val tracks: List<TrackEntity>,
) {
    fun toDomainPlaylist(): Playlist {
        val tracksMap = tracks.associateBy { it.id }
        val orderedTracks = if (crossRefs.isNotEmpty()) {
            crossRefs
                .sortedBy { it.position }
                .mapNotNull { ref -> tracksMap[ref.trackId]?.toDomainTrack() }
        } else {
            tracks.map { it.toDomainTrack() }
        }
        return playlist.toDomainPlaylist(orderedTracks)
    }
}

/**
 * Tabella relazionale per gli Album salvati nella libreria dell'utente.
 */
@Entity(
    tableName = "saved_albums",
    indices = [
        Index(value = ["savedAt"]),
    ]
)
data class AlbumEntity(
    @PrimaryKey
    val id: String,
    val title: String,
    val artist: String,
    val coverUrl: String = "",
    val releaseYear: String = "",
    val savedAt: Long = System.currentTimeMillis(),
) {
    fun toDomainAlbum(): Album = Album(
        id = id,
        title = title,
        artist = artist,
        coverUrl = coverUrl,
        releaseYear = releaseYear,
    )

    companion object {
        fun fromDomainAlbum(album: Album): AlbumEntity = AlbumEntity(
            id = album.id,
            title = album.title,
            artist = album.artist,
            coverUrl = album.coverUrl,
            releaseYear = album.releaseYear,
            savedAt = System.currentTimeMillis(),
        )
    }
}

/**
 * Tabella relazionale per gli Artisti seguiti dall'utente.
 */
@Entity(
    tableName = "followed_artists",
    indices = [
        Index(value = ["followedAt"]),
    ]
)
data class ArtistEntity(
    @PrimaryKey
    val id: String,
    val name: String,
    val imageUrl: String = "",
    val monthlyListeners: String = "",
    val followedAt: Long = System.currentTimeMillis(),
) {
    fun toDomainArtist(): Artist = Artist(
        id = id,
        name = name,
        imageUrl = imageUrl,
        monthlyListeners = monthlyListeners,
    )

    companion object {
        fun fromDomainArtist(artist: Artist): ArtistEntity = ArtistEntity(
            id = artist.id.ifBlank { artist.name.lowercase().replace(" ", "_") },
            name = artist.name,
            imageUrl = artist.imageUrl,
            monthlyListeners = artist.monthlyListeners,
            followedAt = System.currentTimeMillis(),
        )
    }
}

/**
 * Tabella per la cronologia brani recentemente riprodotti.
 */
@Entity(
    tableName = "recently_played",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = CASCADE,
        ),
    ],
    indices = [
        Index(value = ["trackId"]),
        Index(value = ["playedAt"]),
    ]
)
data class RecentlyPlayedEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val trackId: String,
    val playedAt: Long = System.currentTimeMillis(),
)

/**
 * Tabella per la cronologia dei brani cercati e riprodotti dall'utente.
 */
@Entity(
    tableName = "search_history",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = CASCADE,
        ),
    ],
    indices = [
        Index(value = ["trackId"]),
        Index(value = ["searchedAt"]),
    ]
)
data class SearchHistoryEntity(
    @PrimaryKey
    val trackId: String,
    val searchedAt: Long = System.currentTimeMillis(),
)

/**
 * Tombstone durevole per le eliminazioni della libreria: è l'unica fonte da cui
 * derivare il payload `deleted_items_json` durante la sync cloud.
 */
@Entity(
    tableName = "deleted_entities",
    indices = [
        Index(value = ["deletedAt"]),
    ]
)
data class DeletedEntityEntity(
    @PrimaryKey
    val id: String,
    val type: String = "",
    val deletedAt: Long = System.currentTimeMillis(),
)
