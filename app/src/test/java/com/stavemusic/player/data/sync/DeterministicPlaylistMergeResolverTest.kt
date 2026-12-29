package com.stavemusic.player.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeterministicPlaylistMergeResolverTest {

    @Test
    fun testAntiZombieRule_reorderDoesNotResuscitateDeletedTrack() {
        val playlistId = "pl_synth"

        // Baseline: X, Y, Z added at t = 1000
        val trackX = SynchronizedPlaylistTrack(playlistId, "X", positionKey = 100.0, positionUpdatedAt = 1000L, addedAt = 1000L)
        val trackY = SynchronizedPlaylistTrack(playlistId, "Y", positionKey = 200.0, positionUpdatedAt = 1000L, addedAt = 1000L)
        val trackZ = SynchronizedPlaylistTrack(playlistId, "Z", positionKey = 300.0, positionUpdatedAt = 1000L, addedAt = 1000L)

        // Branch A: Reorders [X, Y, Z] -> [Z, X, Y] at t_A = 2500L
        // Track Z moves to head (pos 50.0), track Y moves to tail (pos 400.0). Note addedAt remains 1000L!
        val branchA = listOf(
            trackZ.copy(positionKey = 50.0, positionUpdatedAt = 2500L),
            trackX.copy(positionKey = 100.0, positionUpdatedAt = 1000L),
            trackY.copy(positionKey = 400.0, positionUpdatedAt = 2500L),
        )

        // Branch B: Client B removes track Y at t_B = 1800L
        val branchB = listOf(trackX, trackZ)
        val tombstones = mapOf("plrem:pl_synth:Y" to 1800L)

        // Merge: even though reorder on Branch A happened at t_A (2500L) > t_B (1800L),
        // track Y's addedAt is 1000L <= 1800L. Anti-Zombie Rule guarantees Y is removed!
        val result = DeterministicPlaylistMergeResolver.mergeTracks(
            playlistId = playlistId,
            branchA = branchA,
            branchB = branchB,
            tombstones = tombstones
        )

        val resultTrackIds = result.map { it.trackId }
        assertFalse("Zombie track Y must not be resurrected by concurrent reorder", resultTrackIds.contains("Y"))
        assertEquals(listOf("Z", "X"), resultTrackIds)
        assertEquals(0, result[0].position)
        assertEquals(1, result[1].position)
    }

    @Test
    fun testAntiZombieRule_explicitReAddResuscitatesTrack() {
        val playlistId = "pl_synth"

        // Track Y was deleted at t = 1500L
        val tombstones = mapOf("plrem:pl_synth:Y" to 1500L)

        // Client explicitly re-adds track Y at t = 2000L (addedAt = 2000L > 1500L)
        val branchA = listOf(
            SynchronizedPlaylistTrack(playlistId, "X", positionKey = 100.0, positionUpdatedAt = 1000L, addedAt = 1000L),
            SynchronizedPlaylistTrack(playlistId, "Y", positionKey = 200.0, positionUpdatedAt = 2000L, addedAt = 2000L)
        )

        val result = DeterministicPlaylistMergeResolver.mergeTracks(
            playlistId = playlistId,
            branchA = branchA,
            branchB = emptyList(),
            tombstones = tombstones
        )

        val resultTrackIds = result.map { it.trackId }
        assertTrue("Track Y re-added AFTER deletion must survive", resultTrackIds.contains("Y"))
        assertEquals(listOf("X", "Y"), resultTrackIds)
    }

    @Test
    fun testCommutativeConvergence_sameResultRegardlessOfBranchOrder() {
        val playlistId = "pl_synth"

        val trackX = SynchronizedPlaylistTrack(playlistId, "X", positionKey = 10.0, positionUpdatedAt = 1000L, addedAt = 1000L)
        val trackZ = SynchronizedPlaylistTrack(playlistId, "Z", positionKey = 5.0, positionUpdatedAt = 1500L, addedAt = 1000L)
        val trackW = SynchronizedPlaylistTrack(playlistId, "W", positionKey = 20.0, positionUpdatedAt = 1800L, addedAt = 1800L)

        val branchA = listOf(trackZ, trackX)
        val branchB = listOf(trackX, trackW)

        val mergeAB = DeterministicPlaylistMergeResolver.mergeTracks(playlistId, branchA, branchB)
        val mergeBA = DeterministicPlaylistMergeResolver.mergeTracks(playlistId, branchB, branchA)

        assertEquals(mergeAB.map { it.trackId }, mergeBA.map { it.trackId })
        assertEquals(listOf("Z", "X", "W"), mergeAB.map { it.trackId })
        assertEquals(listOf(0, 1, 2), mergeAB.map { it.position })
    }

    @Test
    fun testTieBreaking_deterministicOnTrackId() {
        val playlistId = "pl_synth"

        // Two tracks with identical positionKey and positionUpdatedAt
        val trackB = SynchronizedPlaylistTrack(playlistId, "track_B", positionKey = 100.0, positionUpdatedAt = 1000L, addedAt = 1000L)
        val trackA = SynchronizedPlaylistTrack(playlistId, "track_A", positionKey = 100.0, positionUpdatedAt = 1000L, addedAt = 1000L)

        val result = DeterministicPlaylistMergeResolver.mergeTracks(
            playlistId = playlistId,
            branchA = listOf(trackB, trackA),
            branchB = emptyList()
        )

        // Must tie-break lexicographically: track_A before track_B
        assertEquals(listOf("track_A", "track_B"), result.map { it.trackId })
        assertEquals(0, result[0].position)
        assertEquals(1, result[1].position)
    }

    @Test
    fun testAntiZombieRule_subSecondReAddPreserved() {
        val playlistId = "pl_synth"

        // Deletion at 1720000000200ms
        val tombstones = mapOf("plrem:pl_synth:Y" to 1720000000200L)

        // Re-added 400ms later in the exact same second: 1720000000600ms
        val branchA = listOf(
            SynchronizedPlaylistTrack(playlistId, "Y", positionKey = 100.0, positionUpdatedAt = 1720000000600L, addedAt = 1720000000600L)
        )

        val result = DeterministicPlaylistMergeResolver.mergeTracks(
            playlistId = playlistId,
            branchA = branchA,
            branchB = emptyList(),
            tombstones = tombstones
        )

        val resultTrackIds = result.map { it.trackId }
        assertTrue("Sub-second re-add in the same calendar second must survive", resultTrackIds.contains("Y"))
    }

    @Test
    fun testAntiZombieRule_reAddSurvivesMergeWithStaleOfflineBranch() {
        val playlistId = "pl_synth"

        // Track Y deleted at t = 1500L
        val tombstones = mapOf("plrem:pl_synth:Y" to 1500L)

        // Branch A explicitly re-adds Y at t = 2000L (addedAt = 2000L)
        val branchA = listOf(
            SynchronizedPlaylistTrack(playlistId, "Y", positionKey = 100.0, positionUpdatedAt = 2000L, addedAt = 2000L)
        )

        // Branch B is a stale offline branch that still holds Y from before deletion (addedAt = 1000L)
        val branchB = listOf(
            SynchronizedPlaylistTrack(playlistId, "Y", positionKey = 100.0, positionUpdatedAt = 1000L, addedAt = 1000L)
        )

        // Merge: maxOf(2000L, 1000L) guarantees the re-added track survives even when merged with stale offline replica!
        val result = DeterministicPlaylistMergeResolver.mergeTracks(
            playlistId = playlistId,
            branchA = branchA,
            branchB = branchB,
            tombstones = tombstones
        )

        val resultTrackIds = result.map { it.trackId }
        assertTrue("Re-added track must survive merge with stale offline peer", resultTrackIds.contains("Y"))
    }

    @Test
    fun testAntiZombieRule_heterogeneousTimestampEpochNormalizer() {
        // Test toEpochMs directly
        assertEquals(1720000000000L, DeterministicPlaylistMergeResolver.toEpochMs(1720000000L))
        assertEquals(1720000000123L, DeterministicPlaylistMergeResolver.toEpochMs(1720000000123L))
        assertEquals(0L, DeterministicPlaylistMergeResolver.toEpochMs(0L))

        // Deletion in 10-digit seconds (1720000000s = 1720000000000ms)
        val tombstones = mapOf("plrem:pl_synth:Y" to 1720000000L)

        // Added in 13-digit milliseconds (1720000001000ms = 1s later)
        val branchA = listOf(
            SynchronizedPlaylistTrack("pl_synth", "Y", positionKey = 100.0, positionUpdatedAt = 1720000001000L, addedAt = 1720000001000L)
        )

        val result = DeterministicPlaylistMergeResolver.mergeTracks(
            playlistId = "pl_synth",
            branchA = branchA,
            branchB = emptyList(),
            tombstones = tombstones
        )
        assertTrue(result.map { it.trackId }.contains("Y"))
    }

    @Test
    fun testUnlikingTrackDoesNotRemoveItFromPlaylists() {
        val playlistId = "pl_favorites_decouple"

        // Track Y was unliked from "Liked Songs" (tombstone key is simply trackId "Y", NOT "plrem:...")
        val tombstones = mapOf("Y" to 2000L)

        // The playlist still contains tracks X and Y (both added at 1000L <= 2000L)
        val branchA = listOf(
            SynchronizedPlaylistTrack(playlistId, "X", positionKey = 0.0, positionUpdatedAt = 1000L, addedAt = 1000L),
            SynchronizedPlaylistTrack(playlistId, "Y", positionKey = 1.0, positionUpdatedAt = 1000L, addedAt = 1000L),
        )

        val result = DeterministicPlaylistMergeResolver.mergeTracks(
            playlistId = playlistId,
            branchA = branchA,
            branchB = emptyList(),
            tombstones = tombstones
        )

        val trackIds = result.map { it.trackId }
        assertTrue("Track Y must NOT be removed from playlist just because it was unliked from favorites", trackIds.contains("Y"))
        assertEquals(listOf("X", "Y"), trackIds)
    }

    @Test
    fun testLocalReorderWinsWhenLocalIsNewer() {
        val playlistId = "pl_reorder"

        // Server branch has original order [A, B, C] at t = 1000L
        val serverBranch = listOf(
            SynchronizedPlaylistTrack(playlistId, "A", positionKey = 0.0, positionUpdatedAt = 1000L, addedAt = 1000L),
            SynchronizedPlaylistTrack(playlistId, "B", positionKey = 1.0, positionUpdatedAt = 1000L, addedAt = 1000L),
            SynchronizedPlaylistTrack(playlistId, "C", positionKey = 2.0, positionUpdatedAt = 1000L, addedAt = 1000L),
        )

        // Local branch reordered tracks to [C, A, B] at t = 2000L (> 1000L)
        val localBranch = listOf(
            SynchronizedPlaylistTrack(playlistId, "C", positionKey = 0.0, positionUpdatedAt = 2000L, addedAt = 1000L),
            SynchronizedPlaylistTrack(playlistId, "A", positionKey = 1.0, positionUpdatedAt = 2000L, addedAt = 1000L),
            SynchronizedPlaylistTrack(playlistId, "B", positionKey = 2.0, positionUpdatedAt = 2000L, addedAt = 1000L),
        )

        // Merge where local is branchA (newer)
        val result = DeterministicPlaylistMergeResolver.mergeTracks(
            playlistId = playlistId,
            branchA = localBranch,
            branchB = serverBranch
        )

        assertEquals(listOf("C", "A", "B"), result.map { it.trackId })
        assertEquals(listOf(0, 1, 2), result.map { it.position })
    }

    @Test
    fun testAntiZombieRule_identicalTimestampAddedAtEqualsDeletedAtDeletesTrack() {
        val playlistId = "pl_identical_ts"

        // Both addedAt and deletedAt are exactly 1720000000500L (sub-second identical timestamp)
        val tombstones = mapOf("plrem:pl_identical_ts:Y" to 1720000000500L)

        val branchA = listOf(
            SynchronizedPlaylistTrack(
                playlistId = playlistId,
                trackId = "Y",
                positionKey = 100.0,
                positionUpdatedAt = 1720000000500L,
                addedAt = 1720000000500L
            )
        )

        val result = DeterministicPlaylistMergeResolver.mergeTracks(
            playlistId = playlistId,
            branchA = branchA,
            branchB = emptyList(),
            tombstones = tombstones
        )

        // Regola 14 & parità backend (sync.py): sul tie (deletedAt >= addedAt) prevale la cancellazione.
        val resultTrackIds = result.map { it.trackId }
        assertFalse("Track Y with addedAt == deletedAt must be deleted under delMs >= addMs Anti-Zombie rule", resultTrackIds.contains("Y"))
    }

    @Test
    fun testAntiZombieRule_mixedSecondsAndMillisTieDeletesTrackAndPlusOneMsSurvives() {
        val playlistId = "pl_mixed_units"
        // Tombstone legacy salvato in secondi (10 cifre) -> normalizzato a 1720000000000ms
        val tombstones = mapOf(
            "plrem:pl_mixed_units:tie_track" to 1720000000L,
            "plrem:pl_mixed_units:readded_track" to 1720000000L,
        )
        val branchA = listOf(
            SynchronizedPlaylistTrack(
                playlistId = playlistId,
                trackId = "tie_track",
                positionKey = 0.0,
                positionUpdatedAt = 1720000000000L,
                addedAt = 1720000000000L, // esattamente uguale al tombstone in secondi
            ),
            SynchronizedPlaylistTrack(
                playlistId = playlistId,
                trackId = "readded_track",
                positionKey = 1.0,
                positionUpdatedAt = 1720000000001L,
                addedAt = 1720000000001L, // 1ms dopo -> ri-aggiunta esplicita sopravvive
            ),
        )

        val result = DeterministicPlaylistMergeResolver.mergeTracks(
            playlistId = playlistId,
            branchA = branchA,
            branchB = emptyList(),
            tombstones = tombstones,
        )

        val ids = result.map { it.trackId }
        assertFalse("Tie tra ms e secondi legacy deve eliminare la traccia", ids.contains("tie_track"))
        assertTrue("Ri-aggiunta +1ms rispetto al tombstone in secondi deve sopravvivere", ids.contains("readded_track"))
    }

    @Test
    fun testToEpochMsBoundaryTenDigits() {
        assertEquals(9_999_999_999_000L, DeterministicPlaylistMergeResolver.toEpochMs(9_999_999_999L))
        assertEquals(10_000_000_000L, DeterministicPlaylistMergeResolver.toEpochMs(10_000_000_000L))
        assertEquals(0L, DeterministicPlaylistMergeResolver.toEpochMs(0L))
    }
}

