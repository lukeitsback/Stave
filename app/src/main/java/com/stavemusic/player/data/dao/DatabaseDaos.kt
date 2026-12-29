package com.stavemusic.player.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.stavemusic.player.data.entities.AlbumEntity
import com.stavemusic.player.data.entities.ArtistEntity
import com.stavemusic.player.data.entities.DailyMixEntity
import com.stavemusic.player.data.entities.DeletedEntityEntity
import com.stavemusic.player.data.entities.PlaylistEntity
import com.stavemusic.player.data.entities.PlaylistTrackCrossRef
import com.stavemusic.player.data.entities.PlaylistWithTracks
import com.stavemusic.player.data.entities.RecentlyPlayedEntity
import com.stavemusic.player.data.entities.SearchHistoryEntity
import com.stavemusic.player.data.entities.TrackEntity
import kotlinx.coroutines.flow.Flow

/**
 * Proiezione leggera per preservare l'immutabilità di `addedAt` durante i persist snapshot
 * (Regola 14: `addedAt` viene valorizzato solo alla prima inserzione della traccia).
 */
data class TrackAddedAtRow(
    val id: String,
    val addedAt: Long
)

@Dao
interface TrackDao {
    @Upsert
    suspend fun upsertTrack(track: TrackEntity)

    @Upsert
    suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Query("SELECT * FROM tracks WHERE isLiked = 1 ORDER BY addedAt DESC")
    fun getLikedTracksFlow(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE isLiked = 1 ORDER BY addedAt DESC")
    suspend fun getLikedTracks(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE localFilePath IS NOT NULL OR downloadedAt IS NOT NULL ORDER BY downloadedAt DESC")
    suspend fun getDownloadedTracks(): List<TrackEntity>

    @Query("SELECT id, addedAt FROM tracks")
    suspend fun getAllTrackAddedAt(): List<TrackAddedAtRow>

    @Query("SELECT MAX(addedAt) FROM tracks")
    suspend fun latestTrackAddedAt(): Long?

    @Query("SELECT * FROM tracks WHERE id = :id")
    suspend fun getTrackById(id: String): TrackEntity?

    @Query("UPDATE tracks SET isLiked = :isLiked WHERE id = :trackId")
    suspend fun setLiked(trackId: String, isLiked: Boolean)

    @Query("UPDATE tracks SET localFilePath = :filePath, downloadedAt = :downloadedAt WHERE id = :trackId")
    suspend fun setDownloaded(trackId: String, filePath: String?, downloadedAt: Long?)

    @Query("""
        SELECT t.* FROM tracks t
        JOIN tracks_fts f ON t.rowid = f.rowid
        WHERE tracks_fts MATCH :query
    """)
    suspend fun searchTracksFts(query: String): List<TrackEntity>

    @Query("DELETE FROM tracks WHERE id = :id")
    suspend fun deleteTrack(id: String)

    @Query("UPDATE tracks SET isLiked = 0 WHERE id IN (:trackIds)")
    suspend fun setUnliked(trackIds: List<String>)

    @Query("UPDATE tracks SET isLiked = 0 WHERE isLiked = 1 AND id NOT IN (:activeLikedIds)")
    suspend fun clearUnlikedTracksExcept(activeLikedIds: List<String>)

    @Query("UPDATE tracks SET isLiked = 0 WHERE isLiked = 1")
    suspend fun clearAllLikedTracks()

    @Query("DELETE FROM tracks")
    suspend fun clearTracks()
}

@Dao
interface PlaylistDao {
    @Upsert
    suspend fun upsertPlaylist(playlist: PlaylistEntity)

    @Upsert
    suspend fun upsertPlaylists(playlists: List<PlaylistEntity>)

    @Upsert
    suspend fun upsertCrossRefs(crossRefs: List<PlaylistTrackCrossRef>)

    @Query("SELECT * FROM playlists ORDER BY updatedAt DESC")
    suspend fun getAllPlaylists(): List<PlaylistEntity>

    @Query("SELECT MAX(updatedAt) FROM playlists")
    suspend fun latestPlaylistUpdatedAt(): Long?

    @Transaction
    @Query("SELECT * FROM playlists WHERE id = :playlistId")
    suspend fun getPlaylistWithTracks(playlistId: String): PlaylistWithTracks?

    @Transaction
    @Query("SELECT * FROM playlists ORDER BY updatedAt DESC")
    suspend fun getAllPlaylistsWithTracks(): List<PlaylistWithTracks>

    @Transaction
    @Query("SELECT * FROM playlists ORDER BY updatedAt DESC")
    fun getAllPlaylistsWithTracksFlow(): Flow<List<PlaylistWithTracks>>

    @Transaction
    @Query("SELECT * FROM playlists WHERE id = :playlistId")
    fun getPlaylistWithTracksFlow(playlistId: String): Flow<PlaylistWithTracks?>

    @Transaction
    suspend fun replacePlaylistTracks(playlistId: String, tracks: List<TrackEntity>) {
        clearPlaylistTracks(playlistId)
        val crossRefs = tracks.mapIndexed { index, track ->
            PlaylistTrackCrossRef(playlistId = playlistId, trackId = track.id, position = index)
        }
        if (crossRefs.isNotEmpty()) {
            crossRefs.chunked(250).forEach { chunk ->
                upsertCrossRefs(chunk)
            }
        }
    }

    @Query("DELETE FROM playlist_track_cross_ref WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String)

    @Query("DELETE FROM playlist_track_cross_ref WHERE playlistId = :playlistId")
    suspend fun clearPlaylistTracks(playlistId: String)

    @Query("DELETE FROM playlist_track_cross_ref WHERE playlistId IN (:playlistIds)")
    suspend fun clearPlaylistsTracks(playlistIds: List<String>)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: String)

    @Query("DELETE FROM playlists WHERE id IN (:playlistIds)")
    suspend fun deletePlaylists(playlistIds: List<String>)

    @androidx.room.Transaction
    suspend fun deletePlaylistWithTracks(playlistId: String) {
        clearPlaylistTracks(playlistId)
        deletePlaylist(playlistId)
    }

    @androidx.room.Transaction
    suspend fun deletePlaylistsWithTracks(playlistIds: List<String>) {
        clearPlaylistsTracks(playlistIds)
        deletePlaylists(playlistIds)
    }

    @Query("DELETE FROM playlists")
    suspend fun clearPlaylists()
}

@Dao
interface AlbumDao {
    @Upsert
    suspend fun upsertAlbum(album: AlbumEntity)

    @Upsert
    suspend fun upsertAlbums(albums: List<AlbumEntity>)

    @Query("SELECT * FROM saved_albums ORDER BY savedAt DESC")
    suspend fun getSavedAlbums(): List<AlbumEntity>

    @Query("SELECT * FROM saved_albums ORDER BY savedAt DESC")
    fun getSavedAlbumsFlow(): Flow<List<AlbumEntity>>

    @Query("DELETE FROM saved_albums WHERE id = :albumId")
    suspend fun deleteAlbum(albumId: String)

    @Query("DELETE FROM saved_albums WHERE id IN (:albumIds)")
    suspend fun deleteAlbums(albumIds: List<String>)

    @Query("DELETE FROM saved_albums")
    suspend fun clearSavedAlbums()
}

@Dao
interface ArtistDao {
    @Upsert
    suspend fun upsertArtist(artist: ArtistEntity)

    @Upsert
    suspend fun upsertArtists(artists: List<ArtistEntity>)

    @Query("SELECT * FROM followed_artists ORDER BY followedAt DESC")
    suspend fun getFollowedArtists(): List<ArtistEntity>

    @Query("SELECT * FROM followed_artists ORDER BY followedAt DESC")
    fun getFollowedArtistsFlow(): Flow<List<ArtistEntity>>

    @Query("DELETE FROM followed_artists WHERE id = :artistId")
    suspend fun deleteArtist(artistId: String)

    @Query("DELETE FROM followed_artists WHERE id IN (:artistIds)")
    suspend fun deleteArtists(artistIds: List<String>)

    @Query("DELETE FROM followed_artists")
    suspend fun clearFollowedArtists()
}

@Dao
interface HistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlayedTrack(entry: RecentlyPlayedEntity)

    @Query("""
        SELECT t.* FROM tracks t
        JOIN recently_played r ON t.id = r.trackId
        GROUP BY t.id
        ORDER BY MAX(r.playedAt) DESC
        LIMIT :limit
    """)
    suspend fun getRecentlyPlayedTracks(limit: Int = 30): List<TrackEntity>

    @Query("""
        SELECT t.* FROM tracks t
        JOIN recently_played r ON t.id = r.trackId
        GROUP BY t.id
        ORDER BY MAX(r.playedAt) DESC
        LIMIT :limit
    """)
    fun getRecentlyPlayedTracksFlow(limit: Int = 30): Flow<List<TrackEntity>>

    @Query("DELETE FROM recently_played WHERE id NOT IN (SELECT id FROM recently_played ORDER BY playedAt DESC LIMIT :maxItems)")
    suspend fun trimHistory(maxItems: Int = 50)

    @Query("DELETE FROM recently_played")
    suspend fun clearHistory()
}

@Dao
interface DeletedEntityDao {
    @Upsert
    suspend fun upsert(entity: DeletedEntityEntity)

    @Upsert
    suspend fun upsertAll(entities: List<DeletedEntityEntity>)

    @Query("DELETE FROM deleted_entities WHERE id = :id")
    suspend fun delete(id: String)

    @Query("""
        SELECT * FROM deleted_entities
        WHERE (CASE WHEN deletedAt > 0 AND deletedAt <= 9999999999 THEN deletedAt * 1000 ELSE deletedAt END) > :sinceEpochMs
        ORDER BY (CASE WHEN deletedAt > 0 AND deletedAt <= 9999999999 THEN deletedAt * 1000 ELSE deletedAt END) ASC
    """)
    suspend fun getDeletedSince(sinceEpochMs: Long): List<DeletedEntityEntity>

    /**
     * Purge a blocchi da 250 righe (Regola 14): evita un singolo DELETE massivo che
     * bloccherebbe il writer SQLite su librerie grandi. Normalizza sia i record legacy in
     * secondi (<= 9_999_999_999) sia i nuovi timestamp in millisecondi.
     * Ritorna il numero di righe rimosse.
     */
    @Query("""
        DELETE FROM deleted_entities
        WHERE id IN (
            SELECT id FROM deleted_entities
            WHERE (CASE WHEN deletedAt > 0 AND deletedAt <= 9999999999 THEN deletedAt * 1000 ELSE deletedAt END) < :olderThanEpochMs
            ORDER BY (CASE WHEN deletedAt > 0 AND deletedAt <= 9999999999 THEN deletedAt * 1000 ELSE deletedAt END) ASC
            LIMIT 250
        )
    """)
    suspend fun purgeOlderThanChunk(olderThanEpochMs: Long): Int

    @Query("DELETE FROM deleted_entities")
    suspend fun clear()
}

@Dao
interface SearchHistoryDao {
    @Upsert
    suspend fun recordSearch(entry: SearchHistoryEntity)

    @Query("""
        SELECT t.* FROM tracks t
        JOIN search_history s ON t.id = s.trackId
        ORDER BY s.searchedAt DESC
        LIMIT :limit
    """)
    suspend fun getRecentSearchTracks(limit: Int = 20): List<TrackEntity>

    @Query("""
        SELECT t.* FROM tracks t
        JOIN search_history s ON t.id = s.trackId
        ORDER BY s.searchedAt DESC
        LIMIT :limit
    """)
    fun getRecentSearchTracksFlow(limit: Int = 20): Flow<List<TrackEntity>>

    @Query("DELETE FROM search_history WHERE trackId = :trackId")
    suspend fun deleteSearch(trackId: String)

    @Query("DELETE FROM search_history WHERE trackId NOT IN (SELECT trackId FROM search_history ORDER BY searchedAt DESC LIMIT :maxItems)")
    suspend fun trimSearchHistory(maxItems: Int = 20)

    @Query("DELETE FROM search_history")
    suspend fun clearSearchHistory()
}

@Dao
interface DailyMixDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMixes(mixes: List<DailyMixEntity>)

    @Query("SELECT * FROM daily_mixes ORDER BY id ASC")
    suspend fun getAllMixes(): List<DailyMixEntity>

    @Query("DELETE FROM daily_mixes")
    suspend fun clearMixes()

    @Query("DELETE FROM daily_mixes WHERE generatedAt < :threshold")
    suspend fun purgeOlderThan(threshold: Long)
}

