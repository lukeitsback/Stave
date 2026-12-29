package com.stavemusic.player.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.stavemusic.player.data.entities.ArtistAffinityEntity
import com.stavemusic.player.data.entities.ListeningEventEntity
import com.stavemusic.player.data.entities.TrackAffinityEntity
import com.stavemusic.player.data.entities.TrackEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ListeningDao {

    @Insert
    suspend fun insertEvent(event: ListeningEventEntity)

    /**
     * Retention degli eventi granulari: elimina a blocchi da 250 gli eventi più vecchi della
     * soglia, evitando la crescita illimitata della tabella e un singolo DELETE massivo bloccante.
     * Ritorna il numero di righe rimosse.
     */
    @Query("DELETE FROM listening_events WHERE id IN (SELECT id FROM listening_events WHERE timestamp < :olderThanMs ORDER BY id ASC LIMIT 250)")
    suspend fun purgeEventsBeforeChunk(olderThanMs: Long): Int

    @Query("SELECT * FROM track_affinity WHERE trackId = :trackId")
    suspend fun getTrackAffinity(trackId: String): TrackAffinityEntity?

    @Upsert
    suspend fun upsertTrackAffinity(affinity: TrackAffinityEntity)

    @Query("SELECT * FROM artist_affinity WHERE artistId = :artistId")
    suspend fun getArtistAffinity(artistId: String): ArtistAffinityEntity?

    @Upsert
    suspend fun upsertArtistAffinity(affinity: ArtistAffinityEntity)

    @Query("""
        SELECT t.* FROM tracks t
        JOIN track_affinity ta ON t.id = ta.trackId
        WHERE ta.score >= :minScore
        ORDER BY ta.score DESC, ta.lastPlayedAt DESC
        LIMIT :limit
    """)
    fun getRecommendedTracksFlow(minScore: Float = 0.5f, limit: Int = 20): Flow<List<TrackEntity>>

    @Query("""
        SELECT aa.artistName FROM artist_affinity aa
        WHERE aa.score >= :minScore
        ORDER BY aa.score DESC
        LIMIT :limit
    """)
    suspend fun getTopArtistsByAffinity(minScore: Float = 0.5f, limit: Int = 5): List<String>

    @Query("""
        SELECT * FROM tracks
        WHERE artist LIKE '%' || :artistName || '%'
        ORDER BY addedAt DESC
        LIMIT :limit
    """)
    suspend fun getTracksByArtist(artistName: String, limit: Int = 6): List<TrackEntity>

    @Query("""
        SELECT * FROM tracks
        WHERE artist = :artistName AND id != :excludeTrackId
        ORDER BY isLiked DESC, addedAt DESC
        LIMIT :limit
    """)
    suspend fun getSimilarTracksByArtist(artistName: String, excludeTrackId: String, limit: Int = 10): List<TrackEntity>
}
