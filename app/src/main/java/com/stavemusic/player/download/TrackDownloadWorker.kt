package com.stavemusic.player.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.stavemusic.player.MainActivity
import android.util.Log
import com.stavemusic.player.model.Track
import com.stavemusic.player.network.NetworkClient
import com.stavemusic.player.security.KeystoreHelper
import com.stavemusic.player.util.appGson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream

/**
 * Worker WorkManager per il download offline persistente e cifrato (AES-256-CTR).
 * Cifra lo stream audio al volo con chiave hardware AndroidKeyStore e gestisce
 * la notifica di avanzamento in foreground e l'evizione automatica LRU.
 */
class TrackDownloadWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {

    private val client = com.stavemusic.player.network.StaveHttpClient.downloadClient

    /**
     * Required by WorkManager to run as expedited work and to satisfy
     * Android 12+ (API 31) constraints on foreground service startup timing.
     * Without this override, WorkManager cannot call startForeground() in time
     * for the SystemForegroundService, causing a ForegroundServiceDidNotStartInTimeException crash.
     */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        createChannelIfNeeded()
        val title = inputData.getString(KEY_TRACK_JSON)?.let {
            runCatching { appGson.fromJson(it, Track::class.java).title }.getOrNull()
        } ?: "Download in corso…"
        return buildForegroundInfo(title, -1f)
    }

    override suspend fun doWork(): Result = withContext(com.stavemusic.player.core.dispatchers.StaveDispatchers.NetworkDownload) {
        val trackJson = inputData.getString(KEY_TRACK_JSON)
            ?: return@withContext failure("Dati del brano mancanti")
        val track = runCatching { appGson.fromJson(trackJson, Track::class.java) }
            .getOrNull()
            ?.takeIf { it.id.isNotBlank() }
            ?: return@withContext failure("Dati del brano non validi")

        val userId = inputData.getString(KEY_USER_ID)?.takeIf { it.isNotBlank() }
            ?: com.stavemusic.player.account.AuthManager.currentUserId

        downloadSlots.acquire()
        val workerKey = id.toString()
        activeDownloads[workerKey] = track.title to -1f
        try {
            promoteOrNotifyDownload()
            setProgress(progressData(track.id, 0f))
            val completedFile = DownloadStorage.encryptedAudioFile(applicationContext, track.id, userId)
            if (completedFile.isFile && completedFile.length() > DownloadStorage.MIN_DOWNLOAD_BYTES) {
                DownloadStorage.writeMetadata(applicationContext, track, userId)
                DownloadStorage.enforceEvictionPolicy(applicationContext, userId = userId)
                return@withContext success(track.id)
            }

            try {
                val failedClients = mutableSetOf<String>()
                var lastError = "La sorgente ha rifiutato il download"
                var sawRetryableFailure = false
                var succeeded = false

                for (round in 0 until MAX_RESOLUTION_ROUNDS) {
                    val source = if (round == 0) {
                        NetworkClient.resolveAudioSource(track)
                    } else {
                        NetworkClient.resolveAudioSource(
                            track = track,
                            forceBackendProxy = true,
                            excludeClients = failedClients.toSet(),
                        )
                    }
                    if (source == null) {
                        if (round == 0) {
                            return@withContext if (runAttemptCount < MAX_RETRIES) {
                                Result.retry()
                            } else {
                                failure("Sorgente audio non disponibile", track.id)
                            }
                        }
                        break
                    }

                    val candidates = listOfNotNull(source.primaryUrl, source.fallbackUrl).distinct()
                    var sawForbiddenInRound = false
                    for ((index, url) in candidates.withIndex()) {
                        if (index > 0 || round > 0) {
                            DownloadStorage.discardPartial(applicationContext, track.id, userId)
                        }
                        when (val outcome = download(url, track, userId, workerKey)) {
                            is DownloadOutcome.Success -> {
                                DownloadStorage.writeMetadata(applicationContext, track, userId)
                                DownloadStorage.enforceEvictionPolicy(applicationContext, userId = userId)
                                succeeded = true
                                return@withContext success(track.id)
                            }
                            is DownloadOutcome.ForbiddenOrExpired -> {
                                lastError = outcome.message
                                sawForbiddenInRound = true
                                sawRetryableFailure = true
                                com.stavemusic.player.playback.ClientStreamResolver
                                    .reportStreamFailure(trackId = track.id, failedUrl = url)
                                    ?.let { failedClients.add(it) }
                                DownloadStorage.discardPartial(applicationContext, track.id, userId)
                            }
                            is DownloadOutcome.Retryable -> {
                                lastError = outcome.message
                                sawRetryableFailure = true
                            }
                            is DownloadOutcome.PermanentFailure -> lastError = outcome.message
                        }
                        if (isStopped) {
                            val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason else -1
                            throw CancellationException("Download interrotto (stopReason=$reason)")
                        }
                    }

                    if (!sawForbiddenInRound) {
                        break
                    }
                }

                if (!succeeded && sawRetryableFailure && runAttemptCount < MAX_RETRIES) Result.retry()
                else failure(lastError, track.id)
            } catch (error: CancellationException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                    stopReason == STOP_REASON_FOREGROUND_SERVICE_TIMEOUT_COMPAT
                ) {
                    markDataSyncFgsBlocked("Timeout quota dataSync Android 15/16 (stopReason=$stopReason)")
                }
                throw error
            } catch (error: Exception) {
                if (runAttemptCount < MAX_RETRIES) Result.retry()
                else failure(error.message ?: "Download non riuscito", track.id)
            }
        } finally {
            activeDownloads.remove(workerKey)
            runCatching {
                val manager = androidx.core.app.NotificationManagerCompat.from(applicationContext)
                if (activeDownloads.isEmpty()) {
                    manager.cancel(NOTIFICATION_ID)
                } else if (manager.areNotificationsEnabled()) {
                    manager.notify(NOTIFICATION_ID, buildAggregatedNotification())
                }
            }
            downloadSlots.release()
        }
    }

    private fun download(
        url: String,
        track: Track,
        userId: String?,
        workerKey: String,
    ): DownloadOutcome {
        val trackId = track.id
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Android) Stave/1.1")
        if (url.contains("googlevideo.com", ignoreCase = true)) {
            // Avoids YouTube GVS throttling on plain GET requests without Range header.
            requestBuilder.header("Range", "bytes=0-")
        }
        val request = requestBuilder.build()

        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return when {
                        response.code in setOf(401, 403, 410) -> {
                            DownloadOutcome.ForbiddenOrExpired(
                                code = response.code,
                                message = "Sorgente rifiutata (${response.code})",
                            )
                        }
                        response.code == 429 || response.code >= 500 -> {
                            DownloadOutcome.Retryable("Server temporaneamente occupato (${response.code})")
                        }
                        else -> {
                            DownloadOutcome.PermanentFailure("Sorgente non disponibile (${response.code})")
                        }
                    }
                }

                val contentType = response.header("Content-Type").orEmpty().lowercase()
                if ("text/html" in contentType || "application/json" in contentType) {
                    return DownloadOutcome.PermanentFailure("La sorgente non ha restituito audio")
                }
                val body = response.body
                    ?: return DownloadOutcome.Retryable("Risposta audio vuota")

                val totalBytes = body.contentLength().takeIf { it > 0L } ?: -1L
                var lastProgressUpdate = 0L

                body.byteStream().use { input ->
                    DownloadStorage.writeEncryptedStream(
                        context = applicationContext,
                        trackId = track.id,
                        inputStream = input,
                        totalBytes = totalBytes,
                        userId = userId,
                        onProgress = { fraction ->
                            if (isStopped) throw CancellationException("Download annullato")
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastProgressUpdate >= PROGRESS_INTERVAL_MS) {
                                lastProgressUpdate = now
                                activeDownloads[workerKey] = track.title to fraction
                                setProgressAsync(progressData(trackId, fraction))
                                postRegularNotification()
                            }
                        }
                    )
                }
                DownloadStorage.clearPartialSourceMarker(applicationContext, trackId, userId)
                DownloadOutcome.Success
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            DownloadOutcome.Retryable(error.message ?: "Errore di rete durante il download")
        }
    }

    private fun postRegularNotification() {
        runCatching {
            val manager = androidx.core.app.NotificationManagerCompat.from(applicationContext)
            if (manager.areNotificationsEnabled()) {
                manager.notify(NOTIFICATION_ID, buildAggregatedNotification())
            }
        }
    }

    private fun markDataSyncFgsBlocked(reason: String) {
        fgsDataSyncBlockedUntilMs = android.os.SystemClock.elapsedRealtime() + FGS_COOLDOWN_MS
        Log.w(TAG, "$reason — degradazione pulita a esecuzione WorkManager non-FGS")
    }

    private suspend fun promoteOrNotifyDownload() {
        createChannelIfNeeded()
        val fgInfo = buildAggregatedForegroundInfo()
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < fgsDataSyncBlockedUntilMs) {
            // Quota dataSync Android 15/16 esaurita o FGS non consentito in background:
            // prosegue direttamente come WorkManager regolare con notifica standard.
            postRegularNotification()
            return
        }
        try {
            setForeground(fgInfo)
        } catch (e: Exception) {
            val isFgQuotaOrBgBlocked =
                e.javaClass.name.contains("ForegroundServiceStartNotAllowed") ||
                    (e.message?.contains("dataSync", ignoreCase = true) == true) ||
                    (e.message?.contains("Time limit", ignoreCase = true) == true) ||
                    e is IllegalStateException
            if (isFgQuotaOrBgBlocked) {
                markDataSyncFgsBlocked("setForeground() rifiutato (${e.javaClass.simpleName}: ${e.message})")
            } else {
                Log.w(TAG, "setForeground() failed: ${e.message}")
            }
            postRegularNotification()
        }
    }

    private fun buildAggregatedNotification(): android.app.Notification {
        val snapshot = activeDownloads.values.toList()
        val primary = snapshot.firstOrNull()
        val title = primary?.first ?: "Download in corso…"
        val fraction = primary?.second ?: -1f
        val extraCount = (snapshot.size - 1).coerceAtLeast(0)
        return buildNotification(
            title = if (extraCount > 0) "$title (+$extraCount altri)" else title,
            fraction = fraction,
        )
    }

    private fun buildAggregatedForegroundInfo(): ForegroundInfo {
        val notification = buildAggregatedNotification()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(title: String, fraction: Float): android.app.Notification {
        val percent = (fraction.coerceIn(0f, 1f) * 100).toInt()
        val indeterminate = fraction < 0f
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pendingIntent = PendingIntent.getActivity(applicationContext, NOTIFICATION_ID, intent, flags)

        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("Download di $title")
            .setContentText(if (indeterminate) "Download in corso…" else "$percent%")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setProgress(100, if (indeterminate) 0 else percent, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    /** Builds a [ForegroundInfo] for the given [title] and progress [fraction]. */
    private fun buildForegroundInfo(title: String, fraction: Float): ForegroundInfo {
        val notification = buildNotification(title, fraction)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannelIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Download brani",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Avanzamento del download dei brani offline"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private sealed interface DownloadOutcome {
        object Success : DownloadOutcome
        data class ForbiddenOrExpired(val code: Int, val message: String) : DownloadOutcome
        data class Retryable(val message: String) : DownloadOutcome
        data class PermanentFailure(val message: String) : DownloadOutcome
    }

    companion object {
        const val TAG = "track_download"
        const val KEY_TRACK_JSON = "key_track_json"
        const val KEY_TRACK_ID = "key_track_id"
        const val KEY_USER_ID = "key_user_id"
        const val KEY_PROGRESS = "key_progress"
        const val KEY_PROGRESS_FRACTION = "key_progress_fraction"
        const val KEY_ERROR = "key_error"
        const val KEY_ERROR_MESSAGE = "key_error_message"
        const val TRACK_TAG_PREFIX = "track_download_"
        private const val CHANNEL_ID = "stave_downloads"
        private const val NOTIFICATION_ID = 4201
        private const val MAX_RETRIES = 3
        private const val MAX_RESOLUTION_ROUNDS = 2
        private const val PROGRESS_INTERVAL_MS = 250L
        private const val FGS_COOLDOWN_MS = 5 * 60 * 1000L // 5 min cooldown dopo rifiuto/timeout quota dataSync
        private const val STOP_REASON_FOREGROUND_SERVICE_TIMEOUT_COMPAT = 13 // WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT (API 35+)
        private val downloadSlots = Semaphore(1)
        private val activeDownloads = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Float>>()
        @Volatile
        private var fgsDataSyncBlockedUntilMs: Long = 0L

        fun uniqueWorkName(trackId: String, userId: String? = null): String =
            "download_track_${DownloadStorage.fileStem(trackId)}" + (if (!userId.isNullOrBlank()) "_$userId" else "")

        fun inputData(track: Track, userId: String? = null): Data =
            workDataOf(
                KEY_TRACK_JSON to appGson.toJson(track),
                KEY_TRACK_ID to track.id,
                KEY_USER_ID to (userId ?: ""),
            )

        fun progressData(trackId: String, fraction: Float): Data =
            workDataOf(
                KEY_TRACK_ID to trackId,
                KEY_PROGRESS to fraction,
                KEY_PROGRESS_FRACTION to fraction,
            )

        fun success(trackId: String): Result =
            Result.success(workDataOf(KEY_TRACK_ID to trackId))

        fun failure(message: String, trackId: String? = null): Result =
            Result.failure(
                workDataOf(
                    KEY_ERROR to message,
                    KEY_ERROR_MESSAGE to message,
                    KEY_TRACK_ID to (trackId ?: ""),
                )
            )
    }
}
