package com.stavemusic.player.library

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.stavemusic.player.data.LibraryRepository
import com.stavemusic.player.data.LibrarySnapshot
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.FullUserDataBackup
import com.stavemusic.player.util.appGson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

internal interface LibraryStoreBackend {
    suspend fun migrateLegacyIfNeeded(legacy: LibrarySnapshot): Boolean
    suspend fun latestUpdatedAt(): Long
    suspend fun saveSnapshot(snapshot: LibrarySnapshot, updatedAt: Long)
    suspend fun loadSnapshot(): LibrarySnapshot
    fun switchDatabase(context: Context, userId: String?)
}

private class RepositoryLibraryStoreBackend(
    val repository: LibraryRepository,
) : LibraryStoreBackend {
    override suspend fun migrateLegacyIfNeeded(legacy: LibrarySnapshot): Boolean =
        repository.migrateLegacyIfNeeded(legacy)

    override suspend fun latestUpdatedAt(): Long = repository.latestUpdatedAt()

    override suspend fun saveSnapshot(snapshot: LibrarySnapshot, updatedAt: Long) {
        repository.saveSnapshot(snapshot, updatedAt)
    }

    override suspend fun loadSnapshot(): LibrarySnapshot = repository.loadSnapshot()

    override fun switchDatabase(context: Context, userId: String?) =
        repository.switchDatabase(context, userId)
}

/**
 * Owns every durable copy of the user's library: the Room snapshot (source of truth), the
 * legacy SharedPreferences compatibility snapshot cleanup, and the JSON backup file included in
 * Android's local backup. Each mutation rewrites a whole snapshot, so writes are debounced
 * through [schedulePersist]; [flush] forces pending changes out at lifecycle boundaries.
 */
class LibraryStore {
    private val appContext: Context
    private val prefs: SharedPreferences
    private val snapshotProvider: () -> LibrarySnapshot
    private val backupProvider: () -> FullUserDataBackup
    private val backend: LibraryStoreBackend
    private val scope: CoroutineScope
    private val mainDispatcher: CoroutineDispatcher
    private val debounceMs: Long
    private val backupDirProvider: () -> File?

    private val repositoryLazy: Lazy<LibraryRepository>
    val repository: LibraryRepository get() = repositoryLazy.value

    @Volatile private var activeUserId: String?
    private val libraryPersistenceMutex = Mutex()
    private val backupPersistenceMutex = Mutex()
    private val libraryWriteVersion = AtomicLong(0L)
    private val backupWriteVersion = AtomicLong(0L)

    @Volatile private var initialized = false
    @Volatile private var databaseReady = false
    @Volatile private var writePending = false
    @Volatile private var dirty = false
    @Volatile private var initializeJob: Job? = null
    @Volatile private var debounceJob: Job? = null

    constructor(
        appContext: Context,
        prefs: SharedPreferences,
        snapshotProvider: () -> LibrarySnapshot,
        backupProvider: () -> FullUserDataBackup,
        initialUserId: String? = null,
    ) {
        val ctx = appContext.applicationContext
        val repo = LibraryRepository(ctx, initialUserId)
        this.appContext = ctx
        this.prefs = prefs
        this.snapshotProvider = snapshotProvider
        this.backupProvider = backupProvider
        this.activeUserId = initialUserId
        this.repositoryLazy = lazyOf(repo)
        this.backend = RepositoryLibraryStoreBackend(repo)
        // Own scope on purpose: a pending write must survive the ViewModel's onCleared cancellation.
        this.scope = CoroutineScope(SupervisorJob() + com.stavemusic.player.core.dispatchers.StaveDispatchers.Database)
        this.mainDispatcher = Dispatchers.Main.immediate
        this.debounceMs = PERSIST_DEBOUNCE_MS
        this.backupDirProvider = {
            val backupDir = File(ctx.filesDir, "backup")
            if (!backupDir.exists() && !backupDir.mkdirs()) null else backupDir
        }
    }

    internal constructor(
        appContext: Context,
        prefs: SharedPreferences,
        snapshotProvider: () -> LibrarySnapshot,
        backupProvider: () -> FullUserDataBackup,
        initialUserId: String? = null,
        backend: LibraryStoreBackend,
        scope: CoroutineScope,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        debounceMs: Long = PERSIST_DEBOUNCE_MS,
        backupDirProvider: () -> File?,
    ) {
        this.appContext = appContext.applicationContext
        this.prefs = prefs
        this.snapshotProvider = snapshotProvider
        this.backupProvider = backupProvider
        this.activeUserId = initialUserId
        this.backend = backend
        this.scope = scope
        this.mainDispatcher = mainDispatcher
        this.debounceMs = debounceMs
        this.backupDirProvider = backupDirProvider
        this.repositoryLazy = lazy {
            (backend as? RepositoryLibraryStoreBackend)?.repository
                ?: LibraryRepository(this.appContext, initialUserId)
        }
    }

    private fun snapshotKey(): String {
        val ns = com.stavemusic.player.security.KeystoreHelper.accountNamespace(activeUserId, appContext)
        return "${LIBRARY_COMPATIBILITY_SNAPSHOT_KEY}_$ns"
    }

    private fun updatedAtKey(): String {
        val ns = com.stavemusic.player.security.KeystoreHelper.accountNamespace(activeUserId, appContext)
        return "${LIBRARY_COMPATIBILITY_UPDATED_AT_KEY}_$ns"
    }

    private fun hasPersistableContent(snapshot: LibrarySnapshot): Boolean =
        snapshot.likedTracks.isNotEmpty() ||
            snapshot.downloadedTracks.isNotEmpty() ||
            snapshot.playlists.isNotEmpty() ||
            snapshot.savedAlbums.isNotEmpty() ||
            snapshot.followedArtists.isNotEmpty() ||
            snapshot.recentlyPlayedTracks.isNotEmpty()

    /**
     * Loads (or migrates) the Room snapshot once.
     *
     * Never reconciles an empty in-memory fallback snapshot over Room, always hydrates
     * [applySnapshot] before flushing any pending write, and writes the safety backup only
     * after Room hydration completes so cold starts cannot wipe liked songs or backups.
     */
    fun initialize(applySnapshot: (LibrarySnapshot) -> Unit) {
        if (initialized) return
        initialized = true
        initializeJob = scope.launch {
            var shouldBackupAfterInit = false
            try {
                libraryPersistenceMutex.withLock {
                    val rawLegacyJson = prefs.getString(snapshotKey(), null)
                        ?: prefs.getString(LIBRARY_COMPATIBILITY_SNAPSHOT_KEY, null)
                    val legacyPrefsSnapshot = rawLegacyJson?.let { json ->
                        runCatching { appGson.fromJson(json, LibrarySnapshot::class.java) }.getOrNull()
                    }
                    val preferencesUpdatedAt = prefs.getLong(updatedAtKey(), 0L).takeIf { it > 0L }
                        ?: prefs.getLong(LIBRARY_COMPATIBILITY_UPDATED_AT_KEY, 0L)

                    val migrated = backend.migrateLegacyIfNeeded(legacyPrefsSnapshot ?: snapshotProvider())
                    val databaseUpdatedAt = backend.latestUpdatedAt()
                    if (
                        legacyPrefsSnapshot != null &&
                        hasPersistableContent(legacyPrefsSnapshot) &&
                        !migrated &&
                        preferencesUpdatedAt > databaseUpdatedAt
                    ) {
                        backend.saveSnapshot(legacyPrefsSnapshot, preferencesUpdatedAt)
                        AppDiagnostics.log("database", "Istantanea compatibile più recente riconciliata con Room")
                    }

                    // Rimuove tutte le chiavi legacy di snapshot/timestamp: Room è la SSOT.
                    prefs.edit()
                        .remove(snapshotKey())
                        .remove(LIBRARY_COMPATIBILITY_SNAPSHOT_KEY)
                        .remove(updatedAtKey())
                        .remove(LIBRARY_COMPATIBILITY_UPDATED_AT_KEY)
                        .apply()

                    val databaseSnapshot = backend.loadSnapshot()
                    val shouldFlushPending = withContext(mainDispatcher) {
                        applySnapshot(databaseSnapshot)
                        databaseReady = true
                        AppDiagnostics.log(
                            "database",
                            if (migrated) "Libreria esistente migrata nel database" else "Libreria caricata dal database",
                        )
                        writePending
                    }
                    if (shouldFlushPending) {
                        persistSnapshotLocked()
                    }
                    shouldBackupAfterInit = true
                }
                if (shouldBackupAfterInit) {
                    backupNow()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (error: Exception) {
                databaseReady = true
                AppDiagnostics.log("database", "Inizializzazione database fallita; uso il salvataggio compatibile", error)
            }
        }
    }

    /**
     * Transiziona atomicamente la persistenza al nuovo account utente:
     * cancella initialize/debounce in volo, chiude il database precedente, apre il database
     * dedicato al namespace e restituisce lo snapshot del nuovo utente.
     */
    suspend fun switchUser(newUserId: String?): LibrarySnapshot {
        initializeJob?.cancel()
        initializeJob = null
        debounceJob?.cancel()
        debounceJob = null
        dirty = false
        writePending = false
        databaseReady = false
        activeUserId = newUserId
        return libraryPersistenceMutex.withLock {
            backend.switchDatabase(appContext, newUserId)
            val dbSnapshot = backend.loadSnapshot()
            databaseReady = true
            AppDiagnostics.log("database", "Libreria caricata dal database per nuovo account")
            dbSnapshot
        }
    }

    /** Coalesces bursts of library edits (likes, playlist changes) into one write. */
    fun schedulePersist() {
        dirty = true
        if (!databaseReady) {
            writePending = true
        }
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(debounceMs)
            persistSnapshotNow()
            backupNow()
            dirty = false
        }
    }

    /** Immediate write of pending changes; no-op when nothing changed since the last one. */
    fun flush() {
        if (!dirty) return
        if (!databaseReady) {
            writePending = true
            return
        }
        debounceJob?.cancel()
        scope.launch {
            persistSnapshotNow()
            backupNow()
            dirty = false
        }
    }

    /** Snapshot re-read for pull-to-refresh; null before [initialize] has run. */
    suspend fun loadSnapshotForRefresh(): LibrarySnapshot? {
        if (!initialized) return null
        return libraryPersistenceMutex.withLock { backend.loadSnapshot() }
    }

    /** Reads the backup file under the same lock that guards backup writes. */
    suspend fun readBackup(): FullUserDataBackup? = backupPersistenceMutex.withLock {
        val file = backupFile() ?: return@withLock null
        if (!file.exists() || file.length() == 0L) return@withLock null
        runCatching { appGson.fromJson(file.readText(), FullUserDataBackup::class.java) }.getOrNull()
    }

    private suspend fun persistSnapshotNow() {
        writePending = true
        if (!databaseReady) return
        libraryPersistenceMutex.withLock {
            if (!databaseReady) return@withLock
            persistSnapshotLocked()
        }
    }

    private suspend fun persistSnapshotLocked() {
        val snapshot = snapshotProvider()
        val snapshotUpdatedAt = System.currentTimeMillis()
        val writeVersion = libraryWriteVersion.incrementAndGet()
        runCatching { backend.saveSnapshot(snapshot, snapshotUpdatedAt) }
            .onSuccess {
                if (writeVersion == libraryWriteVersion.get()) writePending = false
            }
            .onFailure { AppDiagnostics.log("database", "Salvataggio libreria fallito", it) }
    }

    private suspend fun backupNow() {
        if (!databaseReady) return
        val writeVersion = backupWriteVersion.incrementAndGet()
        backupPersistenceMutex.withLock {
            if (!databaseReady || writeVersion != backupWriteVersion.get()) return@withLock
            try {
                val backupFile = backupFile() ?: return@withLock
                val backupData = backupProvider()
                val temporaryFile = File(backupFile.parentFile, "${backupFile.name}.part")
                val previousFile = File(backupFile.parentFile, "${backupFile.name}.previous")
                temporaryFile.writeText(appGson.toJson(backupData))
                previousFile.delete()
                if (backupFile.exists() && !backupFile.renameTo(previousFile)) {
                    temporaryFile.delete()
                    throw IllegalStateException("Impossibile preparare il backup precedente")
                }
                if (!temporaryFile.renameTo(backupFile)) {
                    previousFile.renameTo(backupFile)
                    temporaryFile.delete()
                    throw IllegalStateException("Impossibile finalizzare il backup")
                }
                previousFile.delete()
                AppDiagnostics.log("backup", "Backup locale salvato")
            } catch (e: Exception) {
                Log.e("LibraryStore", "Error saving local backup: ${e.message}")
            }
        }
    }

    private fun backupFile(): File? {
        val backupDir = backupDirProvider() ?: return null
        val ns = com.stavemusic.player.security.KeystoreHelper.accountNamespace(activeUserId, appContext)
        return File(backupDir, "stave_user_backup_$ns.json")
    }

    private companion object {
        const val LIBRARY_COMPATIBILITY_SNAPSHOT_KEY = "library_snapshot_v2"
        const val LIBRARY_COMPATIBILITY_UPDATED_AT_KEY = "library_snapshot_updated_at_v2"
        const val PERSIST_DEBOUNCE_MS = 800L
    }
}
