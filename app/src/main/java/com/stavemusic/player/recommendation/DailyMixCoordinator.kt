package com.stavemusic.player.recommendation

import android.content.Context
import android.util.Log
import com.stavemusic.player.data.StaveDatabase
import com.stavemusic.player.data.dao.ListeningDao
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.network.DeezerApiService
import com.stavemusic.player.network.DeezerArtistSummary
import com.stavemusic.player.onboarding.OnboardingCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ln

/**
 * Pure mathematical scoring engine for deterministic ranking of candidate artists
 * based on listening telemetry, engagement frequency, and recency decay.
 */
object DailyMixScoringEngine {

    /**
     * Compute a deterministic affinity score for an artist.
     *
     * Formulation:
     * Score(A) = [FrequencySignals(A) * RecencyDecay(delta_t)] + IntentBonus(A) - Penalty(A)
     *
     * Clamped to a minimum of 0.1f.
     */
    fun computeArtistScore(
        playCount: Int,
        completionCount: Int,
        skipCount: Int,
        affinityScore: Float,
        recentCount: Int,
        lastPlayedTimestamp: Long,
        isFollowed: Boolean,
        likedCount: Int,
        nowTimestamp: Long = System.currentTimeMillis()
    ): Float {
        val clampedAffinity = affinityScore.coerceIn(-10f, 10f)

        // 1. Frequency signals
        val baseFrequency = (1.0f +
            (1.5f * ln(1.0 + playCount.coerceAtLeast(0)).toFloat()) +
            (2.0f * completionCount.coerceAtLeast(0)) +
            (1.2f * recentCount.coerceAtLeast(0)) +
            clampedAffinity.coerceAtLeast(0f) -
            (0.5f * skipCount.coerceAtLeast(0))).coerceAtLeast(0.0f)

        // 2. Half-life recency decay: 7 days half-life
        val recencyMultiplier = if (lastPlayedTimestamp > 0L) {
            val deltaDays = ((nowTimestamp - lastPlayedTimestamp).coerceAtLeast(0L) / (1000.0 * 86400.0)).toFloat()
            1.0f / (1.0f + (deltaDays / 7.0f))
        } else if (recentCount > 0) {
            0.8f
        } else {
            0.5f
        }

        // 3. User intent bonus
        val followBonus = if (isFollowed) 3.5f else 0.0f
        val likedBonus = likedCount.coerceAtLeast(0) * 2.0f

        // 4. Repeated skip penalty
        val skipPenalty = if (clampedAffinity < -2.0f) 1.5f else 0.0f

        val total = (baseFrequency * recencyMultiplier) + followBonus + likedBonus - skipPenalty
        return total.coerceAtLeast(0.1f)
    }
}

/**
 * Coordinator responsible for generating personalized Sonora Daily Mixes (Mix 1, Mix 2, Mix 3).
 *
 * Guarantees:
 * - Deterministic artist scoring with half-life recency decay.
 * - Strict 0% track overlap across all 3 mixes.
 * - Dynamic visual parity (card cover from track #1, subtitle from top 3 distinct artists).
 * - Full fallback for new users or empty library (using Onboarding Curated Artists & Deezer Top Italy).
 */
class DailyMixCoordinator(
    private val context: Context,
    private val listeningDaoProvider: () -> ListeningDao = {
        StaveDatabase.getActiveDatabase(context.applicationContext).listeningDao()
    }
) {
    companion object {
        private const val TAG = "DailyMixCoordinator"
        const val MIX_TARGET_SIZE = 25
        const val FALLBACK_ITALIAN_PLAYLIST_ID = "1116187241"
    }

    private data class ScoredArtist(
        val name: String,
        val score: Float,
        val isFollowed: Boolean,
        val likedTracks: List<Track>
    )

    /**
     * Resolve authentic numeric Deezer artist ID from:
     * 1. Followed artist models (if populated)
     * 2. OnboardingCoordinator.DEFAULT_CURATED_ARTISTS
     * 3. Live Deezer API search
     */
    private suspend fun resolveDeezerArtistId(
        artistName: String,
        followedArtists: List<Artist>
    ): Long? {
        // 1. Check followed artists
        val followed = followedArtists.find { it.name.equals(artistName, ignoreCase = true) }
        val followedId = followed?.id?.toLongOrNull()
        if (followedId != null && followedId > 0L) return followedId

        // 2. Check curated default artists
        val curated = OnboardingCoordinator.DEFAULT_CURATED_ARTISTS.find {
            it.name.equals(artistName, ignoreCase = true)
        }
        val curatedId = curated?.id?.toLongOrNull()
        if (curatedId != null && curatedId > 0L) return curatedId

        // 3. Query Deezer API search
        return DeezerApiService.searchArtistId(artistName)
    }

    private suspend fun getArtistHits(artistName: String, artistId: Long?): List<Track> {
        if (artistId != null && artistId > 0L) {
            val res = DeezerApiService.getArtistTopTracks(artistId, limit = 15)
            if (res.isSuccess) {
                val list = res.getOrNull()
                if (!list.isNullOrEmpty()) return list
            }
        }
        return DeezerApiService.searchTracks(artistName, limit = 15)
    }

    private suspend fun getRelatedArtists(artistId: Long): List<DeezerArtistSummary> {
        val res = DeezerApiService.getRelatedArtists(artistId, limit = 6)
        return res.getOrDefault(emptyList())
    }

    /**
     * Generate the 3 personalized Daily Mixes.
     */
    suspend fun generateDailyMixes(
        userPlaylists: List<Playlist> = emptyList(),
        recentlyPlayedTracks: List<Track> = emptyList(),
        likedTracksList: List<Track> = emptyList(),
        followedArtists: List<Artist> = emptyList(),
        topChartsItalia: List<Track> = emptyList()
    ): List<Playlist> = withContext(Dispatchers.IO) {
        val listeningDao = listeningDaoProvider()

        // 1. Raccoglie tutte le tracce presenti nella libreria dell'utente (playlist, preferiti, cronologia)
        val userLibraryTracks = (
            userPlaylists.flatMap { it.tracks } +
            likedTracksList +
            recentlyPlayedTracks
        ).filter { it.artist.isNotBlank() && !it.artist.equals("Artista sconosciuto", ignoreCase = true) }
         .distinctBy { it.id.ifBlank { "${it.title}_${it.artist}" } }

        val userTracksByArtist = mutableMapOf<String, MutableList<Track>>()
        for (track in userLibraryTracks) {
            val normArtist = track.artist.lowercase().trim()
            userTracksByArtist.getOrPut(normArtist) { mutableListOf() }.add(track)
        }

        // 2. Raccoglie gli artisti da affinità Room, artisti seguiti e tracce della libreria
        val topAffinityNames = try {
            listeningDao.getTopArtistsByAffinity(minScore = -5.0f, limit = 30)
        } catch (e: Exception) {
            Log.w(TAG, "Error fetching top affinity artists: ${e.message}")
            emptyList()
        }

        val candidateNames = (
            userTracksByArtist.keys.toList() +
            followedArtists.map { it.name } +
            topAffinityNames
        ).filter { it.isNotBlank() && !it.equals("Artista sconosciuto", ignoreCase = true) }
         .distinctBy { it.lowercase().trim() }

        val isNewUserWithoutHistory = candidateNames.isEmpty()
        val effectiveCandidateNames = if (isNewUserWithoutHistory) {
            OnboardingCoordinator.DEFAULT_CURATED_ARTISTS.map { it.name }
        } else {
            candidateNames
        }

        // 3. Score deterministico con DailyMixScoringEngine
        val now = System.currentTimeMillis()
        val scoredArtists = effectiveCandidateNames.map { artistName ->
            val normName = artistName.lowercase().trim()
            val affinity = try {
                listeningDao.getArtistAffinity(normName)
            } catch (e: Exception) {
                null
            }

            val isFollowed = followedArtists.any { it.name.equals(artistName, ignoreCase = true) }
            val artistLiked = likedTracksList.filter { it.artist.equals(artistName, ignoreCase = true) }
            val recentMatches = recentlyPlayedTracks.filter { it.artist.equals(artistName, ignoreCase = true) }
            val playlistMatches = userTracksByArtist[normName].orEmpty()

            val playCount = affinity?.playCount ?: (recentMatches.size + playlistMatches.size)
            val completionCount = affinity?.let { (it.playCount - it.skipCount).coerceAtLeast(0) } ?: 0
            val skipCount = affinity?.skipCount ?: 0
            val affinityScore = affinity?.score ?: 0f
            val recentCount = recentMatches.size
            val lastPlayedTimestamp = affinity?.lastPlayedAt ?: 0L

            val score = DailyMixScoringEngine.computeArtistScore(
                playCount = playCount,
                completionCount = completionCount,
                skipCount = skipCount,
                affinityScore = affinityScore,
                recentCount = recentCount,
                lastPlayedTimestamp = lastPlayedTimestamp,
                isFollowed = isFollowed,
                likedCount = (artistLiked.size + playlistMatches.size),
                nowTimestamp = now
            )

            ScoredArtist(
                name = artistName,
                score = score,
                isFollowed = isFollowed,
                likedTracks = (artistLiked + playlistMatches).distinctBy { it.id }
            )
        }.sortedByDescending { it.score }

        // 4. Deduplicazione globale delle tracce tra tutti i 3 mix (Strict 0% Overlap)
        val usedTrackIds = mutableSetOf<String>()
        val usedNormKeys = mutableSetOf<String>()

        fun isTrackUnique(track: Track): Boolean {
            if (track.id.isBlank()) return false
            if (track.id in usedTrackIds) return false
            val normKey = "${track.title.lowercase().trim()}::${track.artist.lowercase().trim()}"
            if (normKey in usedNormKeys) return false
            return true
        }

        fun markTrackUsed(track: Track) {
            usedTrackIds.add(track.id)
            val normKey = "${track.title.lowercase().trim()}::${track.artist.lowercase().trim()}"
            usedNormKeys.add(normKey)
        }

        // 5. Clusterizzazione personalizzata in 3 stili/gruppi di artisti
        val cluster1Artists = mutableListOf<ScoredArtist>()
        val cluster2Artists = mutableListOf<ScoredArtist>()
        val cluster3Artists = mutableListOf<ScoredArtist>()

        if (scoredArtists.size >= 3) {
            scoredArtists.forEachIndexed { idx, artist ->
                when (idx % 3) {
                    0 -> cluster1Artists.add(artist)
                    1 -> cluster2Artists.add(artist)
                    2 -> cluster3Artists.add(artist)
                }
            }
        } else if (scoredArtists.size == 2) {
            cluster1Artists.add(scoredArtists[0])
            cluster2Artists.add(scoredArtists[1])
            cluster3Artists.addAll(scoredArtists)
        } else if (scoredArtists.isNotEmpty()) {
            cluster1Artists.add(scoredArtists[0])
            cluster2Artists.add(scoredArtists[0])
            cluster3Artists.add(scoredArtists[0])
        }

        suspend fun buildMixTracks(
            clusterArtists: List<ScoredArtist>,
            allowDiscoveries: Boolean = true,
            fallbackToCharts: Boolean = false
        ): List<Track> {
            val mixCandidates = mutableListOf<Track>()

            // A. Inserisci prima i brani già noti e amati dall'utente (dalle sue playlist / preferiti)
            for (artist in clusterArtists) {
                for (knownTrack in artist.likedTracks) {
                    if (isTrackUnique(knownTrack)) {
                        mixCandidates.add(knownTrack)
                        markTrackUsed(knownTrack)
                        if (mixCandidates.size >= MIX_TARGET_SIZE) break
                    }
                }
                if (mixCandidates.size >= MIX_TARGET_SIZE) break
            }

            // B. Arricchisci con le migliori hit degli stessi artisti da Deezer
            if (mixCandidates.size < MIX_TARGET_SIZE) {
                for (artist in clusterArtists.take(4)) {
                    val deezerId = resolveDeezerArtistId(artist.name, followedArtists)
                    val hits = getArtistHits(artist.name, deezerId)
                    for (hit in hits) {
                        if (isTrackUnique(hit)) {
                            mixCandidates.add(hit)
                            markTrackUsed(hit)
                            if (mixCandidates.size >= MIX_TARGET_SIZE) break
                        }
                    }
                    if (mixCandidates.size >= MIX_TARGET_SIZE) break
                }
            }

            // C. Se necessario, arricchisci con artisti correlati (scoperte affini)
            if (mixCandidates.size < MIX_TARGET_SIZE && allowDiscoveries) {
                val userFavNames = scoredArtists.map { it.name.lowercase().trim() }.toSet()
                for (artist in clusterArtists.take(2)) {
                    val deezerId = resolveDeezerArtistId(artist.name, followedArtists)
                    if (deezerId != null && deezerId > 0L) {
                        val related = getRelatedArtists(deezerId)
                        for (rel in related) {
                            if (rel.name.lowercase().trim() in userFavNames) continue
                            val relHits = getArtistHits(rel.name, rel.id)
                            for (hit in relHits) {
                                if (isTrackUnique(hit)) {
                                    mixCandidates.add(hit)
                                    markTrackUsed(hit)
                                    if (mixCandidates.size >= MIX_TARGET_SIZE) break
                                }
                            }
                            if (mixCandidates.size >= MIX_TARGET_SIZE) break
                        }
                    }
                    if (mixCandidates.size >= MIX_TARGET_SIZE) break
                }
            }

            // D. Fallback difensivo SOLO per nuovi utenti o catalogo insufficiente
            if (mixCandidates.size < 12 && fallbackToCharts) {
                val chartTracks = if (topChartsItalia.isNotEmpty()) {
                    topChartsItalia
                } else {
                    val itChart = DeezerApiService.getPlaylistDetails(FALLBACK_ITALIAN_PLAYLIST_ID)?.tracks.orEmpty()
                    if (itChart.isNotEmpty()) itChart else DeezerApiService.getTopChartTracks(chartId = 0, limit = 50)
                }
                for (track in chartTracks) {
                    if (isTrackUnique(track)) {
                        mixCandidates.add(track)
                        markTrackUsed(track)
                        if (mixCandidates.size >= MIX_TARGET_SIZE) break
                    }
                }
            } else if (mixCandidates.size < 12 && isNewUserWithoutHistory) {
                for (defArtist in OnboardingCoordinator.DEFAULT_CURATED_ARTISTS) {
                    val defId = defArtist.id.toLongOrNull()
                    val hits = getArtistHits(defArtist.name, defId)
                    for (hit in hits) {
                        if (isTrackUnique(hit)) {
                            mixCandidates.add(hit)
                            markTrackUsed(hit)
                            if (mixCandidates.size >= MIX_TARGET_SIZE) break
                        }
                    }
                    if (mixCandidates.size >= MIX_TARGET_SIZE) break
                }
            }

            return mixCandidates.take(MIX_TARGET_SIZE)
        }

        val mix1Tracks = buildMixTracks(cluster1Artists, allowDiscoveries = true, fallbackToCharts = isNewUserWithoutHistory)
        val mix2Tracks = buildMixTracks(cluster2Artists, allowDiscoveries = true, fallbackToCharts = isNewUserWithoutHistory)
        val mix3Tracks = buildMixTracks(cluster3Artists, allowDiscoveries = true, fallbackToCharts = isNewUserWithoutHistory)

        // -------------------------------------------------------------
        // Visual Parity & Model Assembly
        // -------------------------------------------------------------
        fun createPlaylist(
            id: String,
            title: String,
            tracks: List<Track>,
            defaultDesc: String,
            fallbackCover: String
        ): Playlist {
            val cover = tracks.firstOrNull()?.coverUrl.orEmpty().ifBlank { fallbackCover }
            val topDistinctArtists = tracks.map { it.artist }.filter { it.isNotBlank() }.distinct().take(3)
            val featuredArtists = topDistinctArtists.joinToString(", ")
            val description = if (featuredArtists.isNotBlank()) "Con $featuredArtists" else defaultDesc

            return Playlist(
                id = id,
                title = title,
                description = description,
                coverUrl = cover,
                trackCount = tracks.size,
                tracks = tracks,
                featuredArtists = featuredArtists
            )
        }

        val mix1 = createPlaylist(
            id = "daily_mix_1",
            title = "Daily Mix 1",
            tracks = mix1Tracks,
            defaultDesc = "I tuoi brani e artisti preferiti sempre aggiornati",
            fallbackCover = "https://images.unsplash.com/photo-1514525253161-7a46d19cd819?w=800&q=90"
        )
        val mix2 = createPlaylist(
            id = "daily_mix_2",
            title = "Daily Mix 2",
            tracks = mix2Tracks,
            defaultDesc = "Il mix perfetto tra i tuoi preferiti e nuove scoperte",
            fallbackCover = "https://images.unsplash.com/photo-1493225457124-a3eb161ffa5f?w=800&q=90"
        )
        val mix3 = createPlaylist(
            id = "daily_mix_3",
            title = "Daily Mix 3",
            tracks = mix3Tracks,
            defaultDesc = "Vibes & scoperte musicali personalizzate",
            fallbackCover = "https://images.unsplash.com/photo-1459749411175-04bf5292ceea?w=800&q=90"
        )

        listOf(mix1, mix2, mix3)
    }
}
