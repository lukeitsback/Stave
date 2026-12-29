package com.stavemusic.player.download

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.stavemusic.player.data.StaveDatabase
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.Track
import com.stavemusic.player.util.appGson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Tracks and drives persistent track downloads through WorkManager. Owns the download-related
 * StateFlows; completed downloads are reported through [onTrackDownloaded] so the owning
 * ViewModel can fold them into the library snapshot.
 */
class DownloadCoordinator(
    private val scope: CoroutineScope,
    private val prefsProvider: () -> SharedPreferences?,
    private val isOffline: () -> Boolean,
    private val isOnWifi: () -> Boolean,
    private val onMessage: (String) -> Unit,
    private val onTrackDownloaded: (Track) -> Unit = {},
    private val isProEntitled: () -> Boolean = { true },
) {
    private val _downloadedTracksList = MutableStateFlow<List<Track>>(emptyList())
    val downloadedTracksList: StateFlow<List<Track>> = _downloadedTracksList.asStateFlow()

    private val _downloadedTrackIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadedTrackIds: StateFlow<Set<String>> = _downloadedTrackIds.asStateFlow()

    private val _downloadingTrackIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadingTrackIds: StateFlow<Set<String>> = _downloadingTrackIds.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val downloadProgress: StateFlow<Map<String, Float>> = _downloadProgress.asStateFlow()

    private var workManager: WorkManager? = null
    private var workObserver: Observer<List<WorkInfo>>? = null
    private var workLiveData: LiveData<List<WorkInfo>>? = null
    private val pendingTracks = ConcurrentHashMap<String, Track>()
    private val handledWorkIds = ConcurrentHashMap.newKeySet<UUID>()
    private var appContext: Context? = null
    private var activeUserId: String? = null

    fun switchUser(userId: String?) {
        activeUserId = userId
        pendingTracks.clear()
        handledWorkIds.clear()
        _downloadingTrackIds.value = emptySet()
        _downloadProgress.value = emptyMap()
        loadFromStorage()
    }

    fun downloadedFile(trackId: String): File? =
        appContext?.let { DownloadStorage.findCompletedAudio(it, trackId, activeUserId) }

    fun initialize(context: Context) {
        if (workManager != null) return
        appContext = context.applicationContext
        val manager = WorkManager.getInstance(context.applicationContext)
        workManager = manager
        manager.pruneWork()

        // Background automatic cleanup of orphaned partial and corrupted files
        scope.launch(Dispatchers.IO) {
            val validIds = _downloadedTrackIds.value
            DownloadStorage.cleanOrphanAndCorruptedFiles(context.applicationContext, validIds, activeUserId)
        }

        val observer = Observer<List<WorkInfo>> { workInfos ->
            val runningIds = linkedSetOf<String>()
            val progressByTrack = linkedMapOf<String, Float>()
            workInfos.orEmpty().forEach { info ->
                val trackId = info.progress.getString(TrackDownloadWorker.KEY_TRACK_ID)
                    ?.takeIf { it.isNotBlank() }
                    ?: info.outputData.getString(TrackDownloadWorker.KEY_TRACK_ID)
                        ?.takeIf { it.isNotBlank() }
                    ?: info.tags.firstNotNullOfOrNull { tag ->
                        tag.takeIf { it.startsWith(TrackDownloadWorker.TRACK_TAG_PREFIX) }
                            ?.removePrefix(TrackDownloadWorker.TRACK_TAG_PREFIX)
                    }
                    ?: return@forEach

                when (info.state) {
                    WorkInfo.State.ENQUEUED,
                    WorkInfo.State.BLOCKED,
                    WorkInfo.State.RUNNING -> {
                        runningIds += trackId
                        progressByTrack[trackId] = info.progress.getFloat(
                            TrackDownloadWorker.KEY_PROGRESS,
                            -1f,
                        )
                    }
                    WorkInfo.State.SUCCEEDED -> if (handledWorkIds.add(info.id)) {
                        val pendingTrack = pendingTracks.remove(trackId)
                        val wasCurrentDownload = trackId in _downloadingTrackIds.value ||
                            pendingTrack != null
                        val track = pendingTrack
                            ?: context.readStoredMetadata(trackId)
                        if (track != null && track.id !in _downloadedTrackIds.value) {
                            markTrackDownloaded(track)
                        }
                        if (track != null && wasCurrentDownload) {
                            onMessage("\"${track.title}\" è disponibile offline.")
                        }
                    }
                    WorkInfo.State.FAILED -> if (handledWorkIds.add(info.id)) {
                        val pendingTrack = pendingTracks.remove(trackId)
                        val wasCurrentDownload = trackId in _downloadingTrackIds.value ||
                            pendingTrack != null
                        if (wasCurrentDownload) {
                            val errorMsg = info.outputData.getString(TrackDownloadWorker.KEY_ERROR)
                            val userMessage = when {
                                errorMsg?.contains("insufficient space", ignoreCase = true) == true -> "Spazio insufficiente per scaricare il brano."
                                errorMsg?.contains("network", ignoreCase = true) == true -> "Errore di rete. Riprova quando sei connesso."
                                errorMsg?.contains("permission", ignoreCase = true) == true -> "Permesso di scrittura negato. Verifica i permessi di archiviazione."
                                else -> errorMsg ?: "Download non riuscito. Riprova più tardi."
                            }
                            onMessage(userMessage)
                        }
                    }
                    WorkInfo.State.CANCELLED -> pendingTracks.remove(trackId)
                }
            }
            runningIds += pendingTracks.keys
            pendingTracks.keys.forEach { trackId ->
                progressByTrack.putIfAbsent(trackId, 0f)
            }
            _downloadingTrackIds.value = runningIds
            _downloadProgress.value = progressByTrack
        }
        workObserver = observer
        manager.getWorkInfosByTagLiveData(TrackDownloadWorker.TAG).also { liveData ->
            workLiveData = liveData
            liveData.observeForever(observer)
        }
    }

    /** Detaches the WorkManager observer; called from the owning ViewModel's onCleared. */
    fun shutdown() {
        val observer = workObserver
        if (observer != null) {
            workLiveData?.removeObserver(observer)
        }
        workObserver = null
        workLiveData = null
        workManager = null
    }

    /** Replaces the downloaded list after a library load/refresh, dropping entries without a file. */
    fun applyLibraryTracks(tracks: List<Track>) {
        val context = appContext
        val validTracks = tracks.filter { context == null || downloadedFile(it.id) != null }
        _downloadedTracksList.value = validTracks
        _downloadedTrackIds.value = validTracks.map { it.id }.toSet()
    }

    fun loadFromStorage() {
        try {
            val context = appContext
            val ns = context?.let { DownloadStorage.accountNamespace(it, activeUserId) } ?: "guest"
            val prefsKey = "${DOWNLOADED_PREFS_KEY}_$ns"
            val json = prefsProvider()?.getString(prefsKey, null)
                ?: prefsProvider()?.getString(DOWNLOADED_PREFS_KEY, null)
            val savedTracks = if (!json.isNullOrEmpty()) {
                val type = object : TypeToken<List<Track>>() {}.type
                appGson.fromJson<List<Track>>(json, type).orEmpty()
            } else emptyList()
            val metadataTracks = context?.let { DownloadStorage.readAllMetadata(it, activeUserId) }.orEmpty()
            val validTracks = (savedTracks + metadataTracks)
                .distinctBy { it.id }
                .filter { track -> context == null || downloadedFile(track.id) != null }
            _downloadedTracksList.value = validTracks
            _downloadedTrackIds.value = validTracks.map { it.id }.toSet()
        } catch (e: Exception) {
            Log.e("DownloadCoordinator", "Error loading downloaded tracks: ${e.message}")
        }
    }

    fun downloadTrack(track: Track) {
        // Il gate Pro vive qui, non solo nella UI: qualunque chiamata senza
        // entitlement viene rifiutata dal livello che possiede l'operazione.
        if (!isProEntitled()) {
            onMessage("Il download offline non è al momento disponibile.")
            return
        }
        val context = appContext ?: run {
            Log.e("DownloadCoordinator", "Cannot download track: context is null")
            onMessage("Inizializzazione app in corso, riprova tra un secondo.")
            return
        }
        if (_downloadingTrackIds.value.contains(track.id)) {
            onMessage("Download in corso per \"${track.title}\"...")
            return
        }
        if (isOffline()) {
            onMessage("Nessuna connessione internet. Impossibile scaricare \"${track.title}\".")
            return
        }
        if (wifiOnlyDownloads() && !isOnWifi()) {
            onMessage("Download solo su Wi-Fi attivato. Connessione cellulare rilevata.")
            return
        }
        enqueueTrackDownload(context, track)
    }

    /** Queues each track not already downloaded or in flight. */
    fun downloadTracks(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        tracks.distinctBy { it.id }.forEach { track ->
            if (track.id !in _downloadedTrackIds.value &&
                track.id !in _downloadingTrackIds.value
            ) downloadTrack(track)
        }
    }

    fun cancelDownload(trackId: String) {
        val context = appContext
        val cancellation = workManager?.cancelUniqueWork(
            TrackDownloadWorker.uniqueWorkName(trackId, activeUserId),
        )
        pendingTracks.remove(trackId)
        _downloadingTrackIds.update { it - trackId }
        _downloadProgress.update { it - trackId }
        context?.let { ctx ->
            scope.launch(Dispatchers.IO) {
                runCatching { cancellation?.result?.get() }
                DownloadStorage.discardPartial(ctx, trackId, activeUserId)
            }
        }
        onMessage("Download annullato.")
    }

    fun removeDownload(trackId: String) {
        val context = appContext ?: return
        val cancellation = workManager?.cancelUniqueWork(
            TrackDownloadWorker.uniqueWorkName(trackId, activeUserId),
        )
        val currentUid = activeUserId
        scope.launch(Dispatchers.IO) {
            runCatching { cancellation?.result?.get() }
            DownloadStorage.remove(context, trackId, currentUid)
            val trackName = _downloadedTracksList.value.find { it.id == trackId }?.title ?: ""
            _downloadedTracksList.update { list -> list.filterNot { it.id == trackId } }
            _downloadedTrackIds.update { set -> set - trackId }
            saveDownloadedTracksToStorage()

            // Update Room database directly
            runCatching {
                StaveDatabase.getInstance(context, currentUid).trackDao().setDownloaded(trackId, null, null)
            }

            onMessage(
                if (trackName.isNotBlank()) "\"$trackName\" rimosso dai download." else "Download rimosso."
            )
        }
    }

    fun cleanStorage(onResult: (Long) -> Unit = {}) {
        val context = appContext ?: return
        val currentUid = activeUserId
        scope.launch(Dispatchers.IO) {
            val freed = DownloadStorage.cleanOrphanAndCorruptedFiles(context, _downloadedTrackIds.value, currentUid)
            launch(Dispatchers.Main.immediate) {
                onResult(freed)
            }
        }
    }

    private fun enqueueTrackDownload(context: Context, track: Track) {
        if (downloadedFile(track.id) != null) {
            if (track.id !in _downloadedTrackIds.value) markTrackDownloaded(track)
            onMessage("\"${track.title}\" è già disponibile offline.")
            return
        }
        val manager = workManager ?: WorkManager.getInstance(context).also { workManager = it }
        pendingTracks[track.id] = track
        _downloadingTrackIds.update { it + track.id }
        _downloadProgress.update { it + (track.id to 0f) }

        val requiresWifi = wifiOnlyDownloads()
        val request = OneTimeWorkRequestBuilder<TrackDownloadWorker>()
            .setInputData(TrackDownloadWorker.inputData(track, activeUserId))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(
                        if (requiresWifi) NetworkType.UNMETERED else NetworkType.CONNECTED,
                    )
                    .build(),
            )
            // setExpedited is required on Android 12+ (API 31+) for Workers that call setForeground().
            // Without it, WorkManager's SystemForegroundService times out before startForeground()
            // is called, causing a repeated app crash. OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST
            // ensures graceful fallback when expedited quota is exhausted (battery saver, background).
            .setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .addTag(TrackDownloadWorker.TAG)
            .addTag("${TrackDownloadWorker.TRACK_TAG_PREFIX}${track.id}")
            .build()


        manager.enqueueUniqueWork(
            TrackDownloadWorker.uniqueWorkName(track.id, activeUserId),
            ExistingWorkPolicy.KEEP,
            request,
        )
        onMessage("Download di \"${track.title}\" aggiunto alla coda.")
    }

    private fun markTrackDownloaded(track: Track) {
        _downloadedTracksList.update { list -> if (list.any { it.id == track.id }) list else list + track }
        _downloadedTrackIds.update { it + track.id }
        val currentUid = activeUserId
        appContext?.let { context ->
            scope.launch(Dispatchers.IO) {
                runCatching { DownloadStorage.writeMetadata(context, track, currentUid) }
                    .onFailure { AppDiagnostics.log("download", "Salvataggio metadati fallito", it) }

                // Update Room database entity con il path reale .enc.sonora (F-16)
                val file = DownloadStorage.findCompletedAudio(context, track.id, currentUid)
                    ?: DownloadStorage.encryptedAudioFile(context, track.id, currentUid)
                runCatching {
                    StaveDatabase.getInstance(context, currentUid).trackDao().setDownloaded(
                        trackId = track.id,
                        filePath = file.absolutePath,
                        downloadedAt = System.currentTimeMillis(),
                    )
                }
            }
        }
        saveDownloadedTracksToStorage()
        onTrackDownloaded(track)
    }

    private fun saveDownloadedTracksToStorage() {
        try {
            val json = appGson.toJson(_downloadedTracksList.value)
            val ns = appContext?.let { DownloadStorage.accountNamespace(it, activeUserId) } ?: "guest"
            val prefsKey = "${DOWNLOADED_PREFS_KEY}_$ns"
            prefsProvider()?.edit()?.putString(prefsKey, json)?.apply()
        } catch (e: Exception) {
            Log.e("DownloadCoordinator", "Error saving downloaded tracks: ${e.message}")
        }
    }

    private fun wifiOnlyDownloads(): Boolean =
        prefsProvider()?.getBoolean("setting_wifi_only", true) ?: true

    private fun Context.readStoredMetadata(trackId: String): Track? =
        runCatching { DownloadStorage.readMetadata(this, trackId, activeUserId) }.getOrNull()

    private companion object {
        const val DOWNLOADED_PREFS_KEY = "downloaded_tracks_json"
    }
}
