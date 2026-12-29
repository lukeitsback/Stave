package com.stavemusic.player.search

import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.Track
import java.util.concurrent.ConcurrentHashMap

/** Recent search responses, served while fresh and capped by oldest-first eviction. */
class SearchResponseCache {
    data class Entry(
        val tracks: List<Track>,
        val albums: List<Album>,
        val artists: List<Artist>,
        val cachedAt: Long,
    )

    fun get(query: String): Entry? = cache[query]
        ?.takeIf { System.currentTimeMillis() - it.cachedAt < TTL_MS }

    fun store(query: String, tracks: List<Track>, albums: List<Album>, artists: List<Artist>) {
        cache[query] = Entry(tracks, albums, artists, System.currentTimeMillis())
        if (cache.size > MAX_ENTRIES) {
            cache.entries.minByOrNull { it.value.cachedAt }?.let { cache.remove(it.key) }
        }
    }

    private val cache = ConcurrentHashMap<String, Entry>()

    private companion object {
        const val TTL_MS = 10 * 60 * 1000L
        const val MAX_ENTRIES = 30
    }
}
