package com.stavemusic.player.playback

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.network.NetworkClient
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
object SmartCacheManager {
    private const val PREFS_NAME = "sonora_smart_cache_prefs"
    private const val KEY_SMART_CACHE_ENABLED = "smart_cache_enabled"
    private const val KEY_MAX_CACHE_SIZE_MB = "max_cache_size_mb"

    const val DEFAULT_MAX_CACHE_MB = 512L // 512 MB default cache (coerente con Blueprint Sonora v1.0)
    const val FIRST_CHUNK_SIZE_BYTES = 262_144L // 256 KB (contiene interamente moov atom Faststart fino a 8 min + ~16s di audio AAC)
    private const val CACHE_SUBDIR = "smart_audio_cache"

    @Volatile
    private var simpleCache: SimpleCache? = null
    private val lock = Any()

    private fun getPrefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isSmartCacheEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SMART_CACHE_ENABLED, true)

    fun setSmartCacheEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SMART_CACHE_ENABLED, enabled).apply()
    }

    fun getMaxCacheSizeMb(context: Context): Long =
        getPrefs(context).getLong(KEY_MAX_CACHE_SIZE_MB, DEFAULT_MAX_CACHE_MB)

    fun setMaxCacheSizeMb(context: Context, sizeMb: Long) {
        getPrefs(context).edit().putLong(KEY_MAX_CACHE_SIZE_MB, sizeMb).apply()
    }

    private fun getCacheDir(context: Context): File {
        return File(context.applicationContext.cacheDir, CACHE_SUBDIR).apply {
            if (!exists()) mkdirs()
        }
    }

    fun getSimpleCache(context: Context): SimpleCache {
        simpleCache?.let { return it }
        synchronized(lock) {
            simpleCache?.let { return it }
            val dir = getCacheDir(context)
            val maxBytes = getMaxCacheSizeMb(context) * 1024L * 1024L
            val evictor = LeastRecentlyUsedCacheEvictor(maxBytes)
            val databaseProvider = StandaloneDatabaseProvider(context.applicationContext)
            val cache = try {
                SimpleCache(dir, evictor, databaseProvider)
            } catch (e: Exception) {
                AppDiagnostics.log("cache", "SimpleCache index lock/corruption detected post-SIGKILL, performing self-healing recovery: ${e.message}")
                File(dir, "exoplayer_internal.db").delete()
                File(dir, "exoplayer_internal.db-wal").delete()
                File(dir, "exoplayer_internal.db-shm").delete()
                File(dir, ".uid").delete()
                // Secondo tentativo pulito
                SimpleCache(dir, evictor, databaseProvider)
            }
            cache.addListener(dir.name, object : Cache.Listener {
                override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
                    AppDiagnostics.log("cache", "Evizione LRU SmartCache: rimossi ${span.length / 1024} KB (${span.key})")
                }
                override fun onSpanAdded(cache: Cache, span: CacheSpan) {}
                override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {}
            })
            simpleCache = cache
            return cache
        }
    }

    /**
     * Wraps the provided upstream DataSource.Factory with CacheDataSource.Factory.
     */
    fun createCacheDataSourceFactory(
        context: Context,
        upstreamFactory: DataSource.Factory
    ): DataSource.Factory {
        if (!isSmartCacheEnabled(context)) {
            return upstreamFactory
        }
        return try {
            val cache = getSimpleCache(context)
            val cacheKeyFactory = CacheKeyFactory { dataSpec ->
                resolveCacheKey(dataSpec.key, dataSpec.uri.toString())
            }
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstreamFactory)
                .setCacheKeyFactory(cacheKeyFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } catch (e: Exception) {
            AppDiagnostics.log("cache", "Impossibile inizializzare CacheDataSource, fallback su upstream", e)
            upstreamFactory
        }
    }

    /**
     * Builds a structured, deterministic cache key according to the Sonora v1 specification:
     * sonora-v1:{trackId}:{quality}:{codec}:{container}
     */
    fun buildCacheKey(
        trackId: String,
        quality: String = "high",
        codec: String = "aac",
        container: String = "mp4"
    ): String {
        val cleanId = trackId.trim()
        val cleanQuality = quality.trim().lowercase()
        val cleanCodec = codec.trim().lowercase()
        val cleanContainer = container.trim().lowercase()
        return "stave-v1:$cleanId:$cleanQuality:$cleanCodec:$cleanContainer"
    }

    /**
     * Checks if the initial audio chunk is already present on disk in SimpleCache.
     */
    @OptIn(UnstableApi::class)
    fun isFirstChunkCached(
        context: Context,
        trackId: String,
        quality: String = "high",
        codec: String = "aac",
        container: String = "mp4",
        chunkSizeBytes: Long = FIRST_CHUNK_SIZE_BYTES
    ): Boolean {
        if (!isSmartCacheEnabled(context) || trackId.isBlank()) return false
        return try {
            val cacheKey = buildCacheKey(trackId, quality, codec, container)
            val cache = getSimpleCache(context)
            cache.isCached(cacheKey, 0L, chunkSizeBytes)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Resolves a deterministic cache key from explicit DataSpec key, query parameters (track_id, id),
     * or stripped URI to prevent signed URL query parameters (expires, sig) from causing cache misses.
     */
    fun resolveCacheKey(dataSpecKey: String?, uriString: String): String {
        if (!dataSpecKey.isNullOrBlank()) return dataSpecKey
        val queryIndex = uriString.indexOf('?')
        if (queryIndex != -1 && queryIndex < uriString.length - 1) {
            val query = uriString.substring(queryIndex + 1)
            for (param in query.split('&')) {
                val parts = param.split('=', limit = 2)
                if (parts.size == 2) {
                    val key = parts[0]
                    val value = parts[1]
                    if ((key == "track_id" || key == "id") && value.isNotBlank()) {
                        return value
                    }
                }
            }
        }
        return uriString.substringBefore("?expires=")
    }

    /**
     * Pre-caches the initial chunk (128 KB) of a track directly into SimpleCache.
     * Uses CacheWriter to execute a ranged HTTP fetch and stores it under the sonora-v1 cache key.
     */
    @OptIn(UnstableApi::class)
    suspend fun prefetchFirstChunk(
        context: Context,
        trackId: String,
        quality: String = "high",
        codec: String = "aac",
        container: String = "mp4",
        audioUrl: String,
        chunkSizeBytes: Long = FIRST_CHUNK_SIZE_BYTES
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isSmartCacheEnabled(context) || trackId.isBlank() || audioUrl.isBlank()) {
            return@withContext false
        }
        // Matrice compatibilità: faststart MP4 supportato nativamente
        if (!container.equals("mp4", ignoreCase = true) && !container.equals("m4a", ignoreCase = true)) {
            AppDiagnostics.log("cache", "First-chunk pre-cache saltato: container non-MP4 ($container)")
            return@withContext false
        }
        val cacheKey = buildCacheKey(trackId, quality, codec, container)
        val cache = getSimpleCache(context)
        if (cache.isCached(cacheKey, 0L, chunkSizeBytes)) {
            AppDiagnostics.log("cache", "First-chunk già in cache per $cacheKey ($chunkSizeBytes B)")
            return@withContext true
        }

        runCatching {
            val upstream = DefaultDataSource.Factory(
                context.applicationContext,
                OkHttpDataSource.Factory(NetworkClient.playbackOkHttpClient)
            )
            val cacheKeyFactory = CacheKeyFactory { cacheKey }
            val cacheDataSource = CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstream)
                .setCacheKeyFactory(cacheKeyFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource()

            val dataSpec = DataSpec.Builder()
                .setUri(Uri.parse(audioUrl))
                .setKey(cacheKey)
                .setPosition(0L)
                .setLength(chunkSizeBytes)
                .build()

            val writer = CacheWriter(cacheDataSource, dataSpec, null, null)
            writer.cache()
            AppDiagnostics.log("cache", "First-chunk pre-cache completato ($chunkSizeBytes B) per $cacheKey")
            true
        }.getOrElse { e ->
            AppDiagnostics.log("cache", "First-chunk pre-cache fallito per $cacheKey: ${e.message}")
            false
        }
    }

    /**
     * Calculates the total size in bytes of the Smart Audio Cache.
     */
    fun getCacheSizeBytes(context: Context): Long {
        return try {
            val dir = getCacheDir(context)
            calculateFolderSize(dir)
        } catch (e: Exception) {
            0L
        }
    }

    /**
     * Evicts any cached spans for the given trackId from SimpleCache.
     * Useful when a track encounters a container parse or stream error so bad chunks are purged.
     */
    fun evictTrack(context: Context, trackId: String) {
        if (trackId.isBlank()) return
        try {
            synchronized(lock) {
                simpleCache?.let { cache ->
                    runCatching {
                        val prefix = "stave-v1:$trackId:"
                        val matchingKeys = cache.keys.filter { it.startsWith(prefix) || it == trackId }
                        for (key in matchingKeys) {
                            cache.removeResource(key)
                            AppDiagnostics.log("cache", "Evizione forzata span cache per $key")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            AppDiagnostics.log("cache", "Errore evizione cache traccia $trackId", e)
        }
    }

    /**
     * Svuota tutte le risorse audio in cache tramite l'API ufficiale `SimpleCache.removeResource()`
     * su uno snapshot immutabile delle chiavi, senza mai invocare `deleteRecursively()` su una
     * directory montata da `SimpleCache` (F-16).
     */
    fun clearCache(context: Context): Boolean {
        return try {
            val removedCount = synchronized(lock) {
                val cache = simpleCache ?: runCatching { getSimpleCache(context) }.getOrNull()
                if (cache != null) {
                    clearCacheResources(cache)
                } else {
                    // Solo se SimpleCache non è montato né apribile, pulisce i file residui a freddo
                    val dir = getCacheDir(context)
                    var deleted = 0
                    if (dir.exists()) {
                        dir.listFiles()?.forEach { child ->
                            if (child.deleteRecursively()) deleted++
                        }
                    }
                    deleted
                }
            }
            AppDiagnostics.log("cache", "Smart Cache audio svuotata in sicurezza ($removedCount risorse rimosse)")
            true
        } catch (e: Exception) {
            AppDiagnostics.log("cache", "Errore nello svuotamento della Smart Cache", e)
            false
        }
    }

    internal fun clearCacheResources(cache: Cache): Int {
        val keysSnapshot = cache.keys.toList()
        var removed = 0
        for (key in keysSnapshot) {
            runCatching {
                cache.removeResource(key)
                removed++
            }.onFailure { err ->
                AppDiagnostics.log("cache", "Impossibile rimuovere risorsa cache '$key': ${err.message}")
            }
        }
        return removed
    }

    /**
     * Calculates the total size in bytes of the Smart Audio Cache asynchronously.
     */
    suspend fun getCacheSizeBytesAsync(context: Context): Long =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            getCacheSizeBytes(context)
        }

    /**
     * Clears all cached audio files on disk asynchronously.
     */
    suspend fun clearCacheAsync(context: Context): Boolean =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            clearCache(context)
        }

    private fun calculateFolderSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        var size = 0L
        file.listFiles()?.forEach { child ->
            size += calculateFolderSize(child)
        }
        return size
    }
}
