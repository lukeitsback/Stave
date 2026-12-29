package com.stavemusic.player

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.network.Ipv4FirstDns
import com.google.android.gms.cast.framework.CastContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch

/**
 * Application class for Sonora.
 *
 * Lazily initializes the Google Cast [CastContext] (required once per process) and creates the
 * notification channel used by the media session for the lock-screen / background playback
 * notification.
 */
class StaveApp : Application(), ImageLoaderFactory {

    @Volatile
    var castContext: CastContext? = null
        private set

    private val appExceptionHandler = kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
        AppDiagnostics.log("app_scope", "Eccezione non gestita in applicationScope: ${throwable.message}", throwable)
    }
    val applicationScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default + appExceptionHandler
    )

    override fun onCreate() {
        super.onCreate()
        instance = this
        AppDiagnostics.initialize(this)
        com.stavemusic.player.network.NetworkClient.initialize(this)
        createMediaNotificationChannel()
        applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val legacyPrefs = getSharedPreferences("stave_prefs", Context.MODE_PRIVATE)
                val keysToRemove = legacyPrefs.all.keys.filter { key ->
                    key == "user_playlists_v1" ||
                        key.startsWith("library_snapshot_v2") ||
                        key.startsWith("explore_charts_") ||
                        key.startsWith("explore_curated_")
                }
                if (keysToRemove.isNotEmpty()) {
                    val editor = legacyPrefs.edit()
                    for (k in keysToRemove) {
                        editor.remove(k)
                    }
                    editor.apply()
                    AppDiagnostics.log(
                        "storage",
                        "Bonifica SharedPreferences legacy completata: rimosse ${keysToRemove.size} chiavi sovradimensionate (${keysToRemove.joinToString(", ")})"
                    )
                }

                // Bonifica SharedPreferences orfane di AdManager / pass VIP
                val monetizationPrefs = getSharedPreferences("stave_monetization_prefs", Context.MODE_PRIVATE)
                if (monetizationPrefs.all.isNotEmpty()) {
                    monetizationPrefs.edit().clear().apply()
                    AppDiagnostics.log("storage", "Bonifica SharedPreferences sonora_monetization_prefs completata.")
                }
            }
            kotlinx.coroutines.delay(2500L)
            AppDiagnostics.uploadPendingCrashReport(this@StaveApp)
        }
        // Best-effort async init: offload Play Services Cast module resolution off Main Thread
        // and handle devices without Google Play Services (AOSP/de-googled) without crashing.
        val castExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "stave-cast-init").apply { isDaemon = true }
        }
        runCatching {
            CastContext.getSharedInstance(this, castExecutor)
                .addOnSuccessListener { ctx ->
                    castContext = ctx
                    Log.i(TAG, "CastContext initialized asynchronously")
                }
                .addOnFailureListener { err ->
                    Log.w(TAG, "CastContext unavailable on this device: ${err.message}")
                }
                .addOnCompleteListener {
                    castExecutor.shutdown()
                }
        }.onFailure { err ->
            castExecutor.shutdown()
            Log.w(TAG, "CastContext async init skipped: ${err.message}")
        }
    }

    override fun newImageLoader(): ImageLoader {
        val imageDispatcher = Dispatcher().apply {
            maxRequests = 24
            maxRequestsPerHost = 12
        }
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(150L * 1024L * 1024L)
                    .build()
            }
            .okHttpClient {
                OkHttpClient.Builder()
                    .dns(Ipv4FirstDns)
                    .dispatcher(imageDispatcher)
                    .connectionPool(com.stavemusic.player.network.StaveHttpClient.pool)
                    .build()
            }
            .respectCacheHeaders(false)
            .crossfade(120)
            .build()
    }

    /**
     * Creates the low-importance notification channel used by the media session's playback
     * notification (the one shown on the lock screen and in the status bar). Must exist before
     * the media session posts its notification.
     */
    private fun createMediaNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                MEDIA_CHANNEL_ID,
                "Riproduzione media",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Notifica di riproduzione musicale Stave"
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        lateinit var instance: StaveApp
            private set
        private const val TAG = "StaveApp"
        const val MEDIA_CHANNEL_ID = "stave_media_playback"
    }
}
