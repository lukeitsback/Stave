package com.stavemusic.player.playback

import android.content.SharedPreferences
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.network.NetworkClient
import com.stavemusic.player.util.appGson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Resolved audio stream URLs with TTL freshness, per-track resolution locks, a proxy-fallback
 * side cache and LAN route-epoch invalidation: private proxy URLs only stay valid while the
 * Android route that resolved them is still the active one. Entries persist to SharedPrefences
 * in the historical `{"url": ..., "cachedAt": ...}` JSON shape.
 */
class StreamUrlCache(
    private val prefsProvider: () -> SharedPreferences?,
    private val isOnWifi: () -> Boolean,
) {
    // Own scope: a trailing persistence write must survive the ViewModel's cancellation.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val entries = ConcurrentHashMap<String, Entry>()
    private val proxyFallbacks = ConcurrentHashMap<String, String>()
    private val routeBoundEpochs = ConcurrentHashMap<String, Long>()
    private val resolutionLocks = ConcurrentHashMap<String, Mutex>()
    private val networkRouteEpoch = AtomicLong(0L)

    /** Field names are part of the persisted JSON format; do not rename. */
    private data class Entry(val url: String, val cachedAt: Long)

    /** Runs [block] while holding this track's resolution lock, creating and removing it around the call. */
    suspend fun <T> withResolutionLock(trackId: String, block: suspend () -> T): T {
        val lock = resolutionLocks.getOrPut(trackId) { Mutex() }
        return lock.withLock { block() }.also {
            // Locks are only needed while resolving one item; retaining one per searched track
            // makes a long session grow without bounds.
            resolutionLocks.remove(trackId, lock)
        }
    }

    /** Fresh, network-compatible URL for [trackId], or null (evicting a stale entry). */
    fun cachedUrl(trackId: String): String? {
        val now = System.currentTimeMillis()
        val entry = entries[trackId] ?: return null
        val fresh = (now - entry.cachedAt < ttlMs(entry.url)) && !isExpiredSignedUrl(entry.url)
        val routeBound = NetworkClient.isRouteBoundLocalStreamUrl(entry.url)
        val compatible = NetworkClient.isStreamUrlCompatibleWithNetwork(
            entry.url,
            isOnWifi = isOnWifi(),
        ) && (!routeBound || routeBoundEpochs[trackId] == networkRouteEpoch.get())
        val hasRequiredParams = !entry.url.contains("/api/audio") || entry.url.contains("&title=")
        if (fresh && compatible && hasRequiredParams) return entry.url

        if (entries.remove(trackId, entry)) {
            proxyFallbacks.remove(trackId)
            routeBoundEpochs.remove(trackId)
            persistAsync()
            if (!compatible) {
                AppDiagnostics.log("network", "Sorgente in cache scartata dopo il cambio di rete")
            } else if (!hasRequiredParams) {
                AppDiagnostics.log("cache", "Sorgente in cache scartata per parametri obsoleti senza titolo esplicito")
            }
        }
        return null
    }

    /** When [trackId] was cached, for prefetch planning; null when absent. */
    fun cachedAt(trackId: String): Long? = entries[trackId]?.cachedAt

    fun store(trackId: String, url: String) {
        entries[trackId] = Entry(url, System.currentTimeMillis())
        if (NetworkClient.isRouteBoundLocalStreamUrl(url)) {
            routeBoundEpochs[trackId] = networkRouteEpoch.get()
        } else {
            routeBoundEpochs.remove(trackId)
        }
        persistAsync()
    }

    fun storeFallback(trackId: String, url: String) {
        proxyFallbacks[trackId] = url
    }

    fun popFallback(trackId: String): String? =
        proxyFallbacks.remove(trackId)?.takeIf { it.isNotBlank() }

    /** Drops every cached artifact for [trackId]; [persistNow] writes synchronously on IO first. */
    fun evict(trackId: String, persistNow: Boolean = false) {
        entries.remove(trackId)
        routeBoundEpochs.remove(trackId)
        if (persistNow) persist() else persistAsync()
    }

    fun discardIncompatibleWithCurrentNetwork() {
        val onWifi = isOnWifi()
        val removedTrackIds = entries.entries
            .filterNot { (trackId, entry) ->
                NetworkClient.isStreamUrlCompatibleWithNetwork(entry.url, onWifi) &&
                    (!NetworkClient.isRouteBoundLocalStreamUrl(entry.url) ||
                        routeBoundEpochs[trackId] == networkRouteEpoch.get())
            }
            .mapNotNull { (trackId, entry) ->
                trackId.takeIf { entries.remove(trackId, entry) }
            }
        if (removedTrackIds.isEmpty()) return

        removedTrackIds.forEach(proxyFallbacks::remove)
        removedTrackIds.forEach(routeBoundEpochs::remove)
        persistAsync()
        AppDiagnostics.log(
            "network",
            "Scartate ${removedTrackIds.size} sorgenti locali non raggiungibili sulla rete attiva",
        )
    }

    /** Private proxy URLs are valid only for the exact Android route that resolved them. */
    fun discardRouteBound() {
        val removedTrackIds = entries.entries
            .filter { NetworkClient.isRouteBoundLocalStreamUrl(it.value.url) }
            .mapNotNull { (trackId, entry) ->
                trackId.takeIf { entries.remove(trackId, entry) }
            }
        if (removedTrackIds.isEmpty()) return

        removedTrackIds.forEach(proxyFallbacks::remove)
        removedTrackIds.forEach(routeBoundEpochs::remove)
        persistAsync()
        AppDiagnostics.log(
            "network",
            "Scartate ${removedTrackIds.size} sorgenti legate alla rete precedente",
        )
    }

    /**
     * Direct Google Video URLs are bound to the client's current public IP.
     * When the network route changes (e.g. Wi-Fi <-> mobile data), discard all cached
     * direct googlevideo.com streams to avoid HTTP 403 Forbidden.
     */
    fun discardDirectGoogleVideoUrls() {
        val removedTrackIds = entries.entries
            .filter { it.value.url.contains("googlevideo.com", ignoreCase = true) }
            .mapNotNull { (trackId, entry) ->
                trackId.takeIf { entries.remove(trackId, entry) }
            }
        if (removedTrackIds.isEmpty()) return

        removedTrackIds.forEach(proxyFallbacks::remove)
        removedTrackIds.forEach(routeBoundEpochs::remove)
        persistAsync()
        AppDiagnostics.log(
            "network",
            "Scartate ${removedTrackIds.size} sorgenti dirette Google Video per cambio rete",
        )
    }

    /** Bumps the route epoch so entries bound to the previous network stop being served and discards IP-pinned Google Video URLs. */
    fun onNetworkRouteChanged() {
        networkRouteEpoch.incrementAndGet()
        discardDirectGoogleVideoUrls()
    }

    fun clearAll() {
        entries.clear()
        proxyFallbacks.clear()
        routeBoundEpochs.clear()
        prefsProvider()?.edit()?.remove(PREFS_KEY)?.apply()
    }

    fun loadFromStorage() {
        // Clean legacy v2 cache if present
        prefsProvider()?.edit()?.remove("stream_url_cache_v2")?.apply()
        val json = prefsProvider()?.getString(PREFS_KEY, null) ?: return
        runCatching {
            val type = object : TypeToken<Map<String, Entry>>() {}.type
            val saved: Map<String, Entry> = appGson.fromJson(json, type)
            val now = System.currentTimeMillis()
            val reusable = saved.filterValues { entry ->
                now - entry.cachedAt < ttlMs(entry.url) &&
                    !isExpiredSignedUrl(entry.url) &&
                    !NetworkClient.isRouteBoundLocalStreamUrl(entry.url) &&
                    !entry.url.contains("googlevideo.com", ignoreCase = true) &&
                    (!entry.url.contains("/api/audio") || entry.url.contains("&title="))
            }
            entries.putAll(reusable)
            if (reusable.size != saved.size) {
                prefsProvider()?.edit()?.putString(PREFS_KEY, appGson.toJson(reusable))?.apply()
                AppDiagnostics.log(
                    "cache",
                    "Rimosse ${saved.size - reusable.size} sorgenti locali persistenti non sicure o scadute",
                )
            }
        }.onFailure { AppDiagnostics.log("cache", "Lettura cache stream fallita", it) }
    }

    private fun persist() {
        val now = System.currentTimeMillis()
        entries.entries
            .filter { now - it.value.cachedAt >= ttlMs(it.value.url) || isExpiredSignedUrl(it.value.url) }
            .mapNotNull { (trackId, entry) ->
                trackId.takeIf { entries.remove(trackId, entry) }
            }
            .forEach(routeBoundEpochs::remove)
        val validEntries = entries.entries
            .filter { entry ->
                now - entry.value.cachedAt < ttlMs(entry.value.url) &&
                    !isExpiredSignedUrl(entry.value.url) &&
                    !NetworkClient.isRouteBoundLocalStreamUrl(entry.value.url) &&
                    !entry.value.url.contains("googlevideo.com", ignoreCase = true)
            }
            .sortedByDescending { it.value.cachedAt }
            .take(MAX_PERSISTED_STREAMS)
            .associate { it.key to it.value }
        prefsProvider()?.edit()?.putString(PREFS_KEY, appGson.toJson(validEntries))?.apply()
    }

    private var persistJob: Job? = null

    fun flush() {
        persistJob?.cancel()
        persist()
    }

    private fun persistAsync() {
        persistJob?.cancel()
        persistJob = scope.launch {
            delay(500L)
            persist()
        }
    }

    companion object {
        const val STREAM_CACHE_TTL_MS = 4 * 60 * 60 * 1000L
        const val MAX_PERSISTED_STREAMS = 150
        private const val DIRECT_STREAM_CACHE_TTL_MS = 20 * 60 * 1000L
        private const val PREFS_KEY = "stream_url_cache_v3"
        private val EXPIRE_PARAM_REGEX = Regex("[?&](?:expire|expires|exp)=(\\d+)")
        private val EXPIRE_SEGMENT_REGEX = Regex("/expire/(\\d+)")

        fun isExpiredSignedUrl(url: String): Boolean {
            val expiresMatch = EXPIRE_PARAM_REGEX.find(url) ?: EXPIRE_SEGMENT_REGEX.find(url)
            val expiresSec = expiresMatch?.groupValues?.get(1)?.toLongOrNull()
            if (expiresSec != null) {
                val nowSec = System.currentTimeMillis() / 1000L
                if (nowSec >= (expiresSec - 30L)) return true
            }
            return false
        }

        /** Signed googlevideo URLs die far sooner than proxied backend URLs. */
        fun ttlMs(url: String): Long =
            if (url.contains("googlevideo.com", ignoreCase = true)) {
                DIRECT_STREAM_CACHE_TTL_MS
            } else {
                STREAM_CACHE_TTL_MS
            }
    }
}
