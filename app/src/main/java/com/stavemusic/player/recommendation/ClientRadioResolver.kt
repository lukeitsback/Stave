package com.stavemusic.player.recommendation

import com.stavemusic.player.model.Track
import com.stavemusic.player.network.DeezerApiService
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Direct on-device radio & autoplay resolver using public Deezer APIs.
 * Ports the backend `/api/radio` algorithm so endless radio and autoplay work
 * with zero dependency on any Stave backend server.
 */
object ClientRadioResolver {

    internal interface DataSource {
        suspend fun searchArtistId(name: String): Long?
        suspend fun getRelatedArtistIds(artistId: Long, limit: Int): List<Long>
        suspend fun getArtistTopTracks(artistId: Long, limit: Int): List<Track>
        suspend fun searchTracks(query: String, limit: Int): List<Track>
        suspend fun getFallbackChartTracks(limit: Int): List<Track>
    }

    private val defaultDataSource = object : DataSource {
        override suspend fun searchArtistId(name: String): Long? =
            runCatching { DeezerApiService.searchArtistId(name) }.getOrNull()

        override suspend fun getRelatedArtistIds(artistId: Long, limit: Int): List<Long> =
            runCatching {
                DeezerApiService.getRelatedArtists(artistId, limit = limit)
                    .getOrDefault(emptyList())
                    .mapNotNull { it.id.takeIf { id -> id > 0L } }
            }.getOrDefault(emptyList())

        override suspend fun getArtistTopTracks(artistId: Long, limit: Int): List<Track> =
            runCatching {
                DeezerApiService.getArtistTopTracks(artistId, limit = limit)
                    .getOrDefault(emptyList())
            }.getOrDefault(emptyList())

        override suspend fun searchTracks(query: String, limit: Int): List<Track> =
            runCatching { DeezerApiService.searchTracks(query, limit = limit) }.getOrDefault(emptyList())

        override suspend fun getFallbackChartTracks(limit: Int): List<Track> =
            runCatching {
                DeezerApiService.getPlaylistDetails("1116187241")?.tracks.orEmpty()
                    .ifEmpty { DeezerApiService.getTopChartTracks(chartId = 0, limit = limit) }
            }.getOrDefault(emptyList())
    }

    suspend fun fetchTrackRadio(track: Track, limit: Int = 25): List<Track> =
        fetchTrackRadio(track, limit, defaultDataSource)

    internal suspend fun fetchTrackRadio(
        track: Track,
        limit: Int,
        dataSource: DataSource,
    ): List<Track> {
        val safeLimit = limit.coerceIn(1, 50)
        val artistQuery = track.artist.trim()
        val titleQuery = track.title.trim()

        if (artistQuery.isBlank() && titleQuery.isBlank()) {
            return dataSource.getFallbackChartTracks(safeLimit).take(safeLimit)
        }

        val seedKey = trackDedupeKey(track)
        val seenKeys = mutableSetOf<String>()
        if (titleQuery.isNotBlank()) {
            seenKeys.add(seedKey)
        }

        // 1. Resolve primary artist and up to 6 related artists
        val primaryArtistId = if (artistQuery.isNotBlank()) dataSource.searchArtistId(artistQuery) else null
        val relatedArtistIds = if (primaryArtistId != null && primaryArtistId > 0L) {
            dataSource.getRelatedArtistIds(primaryArtistId, limit = 6)
        } else {
            emptyList()
        }

        val candidateArtistIds = buildList {
            if (primaryArtistId != null && primaryArtistId > 0L) add(primaryArtistId)
            relatedArtistIds.forEach { if (it !in this) add(it) }
        }.take(7)

        // 2. Fetch top tracks for each artist in parallel and interleave round-robin for variety
        val perArtistLists = coroutineScope {
            candidateArtistIds.map { id ->
                async { dataSource.getArtistTopTracks(id, limit = 6) }
            }.awaitAll()
        }

        val tracks = mutableListOf<Track>()
        val queues = perArtistLists.map { list ->
            ArrayDeque(list.filter { trackDedupeKey(it) != seedKey })
        }
        var progressed = true
        while (progressed && tracks.size < safeLimit) {
            progressed = false
            for (queue in queues) {
                while (queue.isNotEmpty()) {
                    val candidate = queue.removeFirst()
                    val key = trackDedupeKey(candidate)
                    if (seenKeys.add(key)) {
                        tracks.add(candidate)
                        progressed = true
                        if (tracks.size >= safeLimit) return tracks
                        break
                    }
                }
            }
        }

        // 3. Enrich with search if fewer than 15 tracks were gathered
        if (tracks.size < 15) {
            val query = "$artistQuery $titleQuery".trim()
            val searchResults = dataSource.searchTracks(query, limit = 25)
            for (candidate in searchResults) {
                val key = trackDedupeKey(candidate)
                if (seenKeys.add(key)) {
                    tracks.add(candidate)
                    if (tracks.size >= safeLimit) return tracks
                }
            }
        }

        return tracks.take(safeLimit)
    }

    private fun trackDedupeKey(track: Track): String =
        "${track.title.trim().lowercase()}|${track.artist.trim().lowercase()}"
}
