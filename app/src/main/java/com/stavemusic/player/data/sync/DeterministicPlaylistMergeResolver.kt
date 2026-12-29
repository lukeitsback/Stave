package com.stavemusic.player.data.sync

import com.stavemusic.player.data.entities.PlaylistTrackCrossRef

/**
 * Metadata-rich representation of a track in a synchronized playlist.
 *
 * Decoupling principle:
 * - [positionKey]: Fractional or relative index (e.g. 1000.0, 2000.0, or sorted index)
 * - [positionUpdatedAt]: Timestamp when position/reordering changed
 * - [addedAt]: Timestamp when track was added to playlist (IMMUTABLE on reorder)
 */
data class SynchronizedPlaylistTrack(
    val playlistId: String,
    val trackId: String,
    val positionKey: Double,
    val positionUpdatedAt: Long,
    val addedAt: Long
)

/**
 * Commutative, deterministic conflict resolver for playlist track order and deletion convergence.
 *
 * Implements:
 * 1. Anti-Zombie Rule:
 *    A concurrent reorder at t_A does NOT resuscitate a track deleted at t_del,
 *    because the reorder only updates positionKey and positionUpdatedAt, leaving addedAt <= t_del.
 *    The track is resurrected ONLY if addedAt > t_del (explicit re-add).
 * 2. Last-Write-Wins on Position:
 *    When merging the same track from two branches, the version with the newer positionUpdatedAt wins.
 * 3. Commutative convergence:
 *    Regardless of arrival order, the merged playlist produces the exact same ordering.
 * 4. Room CrossRef projection:
 *    Remaps final sorted order to continuous 0..N integer positions for [PlaylistTrackCrossRef].
 */
object DeterministicPlaylistMergeResolver {

    fun toEpochMs(ts: Long): Long = if (ts in 1..9_999_999_999L) ts * 1000L else ts

    /**
     * Regola Anti-Zombie canonica (Regola 14, allineata a backend/app/routers/sync.py):
     * normalizza secondi -> millisecondi e decide se un tombstone elimina la traccia.
     * In caso di tie (`delMs >= addMs`) prevale la cancellazione; la traccia sopravvive
     * solo se aggiunta strettamente dopo (`addMs > delMs`).
     */
    fun isTrackDeletedByTombstone(addedAt: Long, deletedAt: Long): Boolean {
        if (deletedAt <= 0L) return false
        val delMs = toEpochMs(deletedAt)
        val addMs = toEpochMs(addedAt)
        return addMs <= delMs
    }

    fun mergeTracks(
        playlistId: String,
        branchA: List<SynchronizedPlaylistTrack>,
        branchB: List<SynchronizedPlaylistTrack>,
        tombstones: Map<String, Long> = emptyMap() // entityId -> deletedAt in seconds or ms
    ): List<PlaylistTrackCrossRef> {
        val candidates = mutableMapOf<String, SynchronizedPlaylistTrack>()

        // 1. Union of tracks with Last-Write-Wins on position
        for (item in (branchA + branchB)) {
            val current = candidates[item.trackId]
            if (current == null) {
                candidates[item.trackId] = item
            } else {
                // Select position with most recent update, preserving the latest explicit addition (re-add protection)
                val mostRecentPos = if (item.positionUpdatedAt > current.positionUpdatedAt) item else current
                val latestAdd = maxOf(item.addedAt, current.addedAt)
                candidates[item.trackId] = mostRecentPos.copy(addedAt = latestAdd)
            }
        }

        // 2. Strict Tombstone application (Anti-Zombie Rule)
        // Disaccoppiamento preferiti vs tracce playlist: le rimozioni di un brano dai preferiti
        // (tombstone su singolo trackId) NON devono mai eliminare la traccia da una playlist.
        // Solo un tombstone con prefisso mirato `plrem:{playlistId}:{trackId}` rimuove la traccia dalla playlist.
        val activeTracks = candidates.values.filter { track ->
            val scopedTombstone = tombstones["plrem:${track.playlistId}:${track.trackId}"] ?: 0L
            !isTrackDeletedByTombstone(addedAt = track.addedAt, deletedAt = scopedTombstone)
        }

        // 3. Deterministic sort with tie-breaking
        val sortedTracks = activeTracks.sortedWith(
            compareBy<SynchronizedPlaylistTrack> { it.positionKey }
                .thenBy { it.positionUpdatedAt }
                .thenBy { it.trackId }
        )

        // 4. Continuous remapping to 0..N indices for Room
        return sortedTracks.mapIndexed { index, track ->
            PlaylistTrackCrossRef(
                playlistId = playlistId,
                trackId = track.trackId,
                position = index
            )
        }
    }
}
