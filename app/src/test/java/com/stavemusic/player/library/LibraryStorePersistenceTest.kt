package com.stavemusic.player.library

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.stavemusic.player.data.LibrarySnapshot
import com.stavemusic.player.model.FullUserDataBackup
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.UserProfile
import com.stavemusic.player.security.KeystoreHelper
import com.stavemusic.player.util.appGson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryStorePersistenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var fakeContext: Context
    private lateinit var backupDir: File

    @Before
    fun setUp() {
        KeystoreHelper.resetCacheForTesting()
        KeystoreHelper.testNamespaceSecretProvider = { ByteArray(32) { idx -> (idx + 7).toByte() } }
        fakeContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = tempFolder.root
        }
        backupDir = tempFolder.newFolder("backup")
    }

    @After
    fun tearDown() {
        KeystoreHelper.resetCacheForTesting()
    }

    private fun testTracks(count: Int): List<Track> = (1..count).map { i ->
        Track(
            id = "dz_$i",
            title = "Track $i",
            artist = "Artist $i",
            album = "Album $i",
            durationSeconds = 180 + i,
            isLiked = true,
        )
    }

    private class FakeBackend(
        initialSnapshot: LibrarySnapshot = LibrarySnapshot(),
        initialMigrated: Boolean = true,
        initialUpdatedAt: Long = 0L,
    ) : LibraryStoreBackend {
        var migrated: Boolean = initialMigrated
        var storedSnapshot: LibrarySnapshot = initialSnapshot
        var storedUpdatedAt: Long = initialUpdatedAt
        var saveSnapshotCalls: Int = 0
        var beforeLoadHook: (suspend () -> Unit)? = null
        val userSnapshots = mutableMapOf<String?, LibrarySnapshot>()

        override suspend fun migrateLegacyIfNeeded(legacy: LibrarySnapshot): Boolean {
            if (migrated) return false
            migrated = true
            storedSnapshot = legacy
            storedUpdatedAt = System.currentTimeMillis()
            return true
        }

        override suspend fun latestUpdatedAt(): Long = storedUpdatedAt

        override suspend fun saveSnapshot(snapshot: LibrarySnapshot, updatedAt: Long) {
            saveSnapshotCalls++
            storedSnapshot = snapshot
            storedUpdatedAt = maxOf(storedUpdatedAt, updatedAt)
        }

        override suspend fun loadSnapshot(): LibrarySnapshot {
            beforeLoadHook?.invoke()
            return storedSnapshot
        }

        override fun switchDatabase(context: Context, userId: String?) {
            storedSnapshot = userSnapshots[userId] ?: LibrarySnapshot()
            storedUpdatedAt = 0L
        }
    }

    private class InMemoryPrefs : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) updates[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                updates.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }

    private fun buildBackup(snapshot: LibrarySnapshot): FullUserDataBackup = FullUserDataBackup(
        profile = snapshot.profile,
        likedTracks = snapshot.likedTracks,
        playlists = snapshot.playlists,
        recentSearches = emptyList(),
        audioQuality = "Automatica",
        crossfadeEnabled = true,
        volumeNormalization = true,
        wifiOnlyDownload = true,
        dataSaver = false,
        savedAlbums = snapshot.savedAlbums,
        followedArtists = snapshot.followedArtists,
        recentlyPlayedTracks = snapshot.recentlyPlayedTracks,
    )

    @Test
    fun coldStartWithStaleUpdatedAtAndNoLegacyJsonDoesNotWipeLikedTracksOrBackup() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = InMemoryPrefs()
        val ns = KeystoreHelper.accountNamespace("local_default", fakeContext)
        // Reproduces exact production state written by older LibraryStore:
        // updatedAt exists (> 0), JSON key is absent, and repository.latestUpdatedAt() returned 0L.
        prefs.edit().putLong("library_snapshot_updated_at_v2_$ns", 1_766_000_000_000L).apply()

        val existingLikes = testTracks(10)
        val backend = FakeBackend(
            initialSnapshot = LibrarySnapshot(likedTracks = existingLikes),
            initialMigrated = true,
            initialUpdatedAt = 0L,
        )

        var currentMemory = LibrarySnapshot()
        var appliedSnapshot: LibrarySnapshot? = null
        val store = LibraryStore(
            appContext = fakeContext,
            prefs = prefs,
            snapshotProvider = { currentMemory },
            backupProvider = { buildBackup(currentMemory) },
            initialUserId = "local_default",
            backend = backend,
            scope = CoroutineScope(dispatcher),
            mainDispatcher = dispatcher,
            debounceMs = 800L,
            backupDirProvider = { backupDir },
        )

        store.initialize { snapshot ->
            currentMemory = snapshot
            appliedSnapshot = snapshot
        }
        advanceUntilIdle()

        assertEquals("Room likes must survive cold start", existingLikes.map { it.id }, backend.storedSnapshot.likedTracks.map { it.id })
        assertEquals("UI must receive all 10 liked tracks", existingLikes.map { it.id }, appliedSnapshot?.likedTracks?.map { it.id })
        assertEquals("Empty fallback snapshotProvider must never be reconciled into Room", 0, backend.saveSnapshotCalls)
        assertFalse(prefs.contains("library_snapshot_updated_at_v2_$ns"))

        val backupFile = File(backupDir, "stave_user_backup_$ns.json")
        assertTrue("Safety backup should be written after hydration", backupFile.isFile)
        val backupParsed = appGson.fromJson(backupFile.readText(), FullUserDataBackup::class.java)
        assertEquals(existingLikes.map { it.id }, backupParsed.likedTracks.map { it.id })
    }

    @Test
    fun writePendingBeforeInitializeCompletesStillHydratesRoomWithoutWipingLikes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = InMemoryPrefs()
        val existingLikes = testTracks(3)
        val backend = FakeBackend(
            initialSnapshot = LibrarySnapshot(
                profile = UserProfile(name = "Luca"),
                likedTracks = existingLikes,
            ),
            initialMigrated = true,
            initialUpdatedAt = 500L,
        )

        var currentMemory = LibrarySnapshot()
        var appliedSnapshot: LibrarySnapshot? = null
        val store = LibraryStore(
            appContext = fakeContext,
            prefs = prefs,
            snapshotProvider = { currentMemory },
            backupProvider = { buildBackup(currentMemory) },
            initialUserId = "local_default",
            backend = backend,
            scope = CoroutineScope(dispatcher),
            mainDispatcher = dispatcher,
            debounceMs = 800L,
            backupDirProvider = { backupDir },
        )

        // Simulates initAuth updating userProfile / flushing before Room finishes initializing
        store.schedulePersist()
        store.flush()
        store.initialize { snapshot ->
            currentMemory = snapshot
            appliedSnapshot = snapshot
        }
        advanceUntilIdle()

        assertEquals(existingLikes.map { it.id }, appliedSnapshot?.likedTracks?.map { it.id })
        assertEquals(existingLikes.map { it.id }, backend.storedSnapshot.likedTracks.map { it.id })
    }

    @Test
    fun likeAndUnlikePersistSymmetricallyAcrossRestarts() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = InMemoryPrefs()
        val tracks = testTracks(2)
        val backend = FakeBackend(initialSnapshot = LibrarySnapshot(), initialMigrated = true)

        // Session 1: like 2 tracks
        var mem1 = LibrarySnapshot(likedTracks = tracks)
        val store1 = LibraryStore(
            appContext = fakeContext,
            prefs = prefs,
            snapshotProvider = { mem1 },
            backupProvider = { buildBackup(mem1) },
            initialUserId = "local_default",
            backend = backend,
            scope = CoroutineScope(dispatcher),
            mainDispatcher = dispatcher,
            debounceMs = 100L,
            backupDirProvider = { backupDir },
        )
        store1.initialize { mem1 = it }
        advanceUntilIdle()
        mem1 = LibrarySnapshot(likedTracks = tracks)
        store1.schedulePersist()
        advanceUntilIdle()
        assertEquals(listOf("dz_1", "dz_2"), backend.storedSnapshot.likedTracks.map { it.id })

        // Session 2: cold restart -> 2 liked, unlike dz_1 -> persist
        var mem2 = LibrarySnapshot()
        val store2 = LibraryStore(
            appContext = fakeContext,
            prefs = prefs,
            snapshotProvider = { mem2 },
            backupProvider = { buildBackup(mem2) },
            initialUserId = "local_default",
            backend = backend,
            scope = CoroutineScope(dispatcher),
            mainDispatcher = dispatcher,
            debounceMs = 100L,
            backupDirProvider = { backupDir },
        )
        store2.initialize { mem2 = it }
        advanceUntilIdle()
        assertEquals(listOf("dz_1", "dz_2"), mem2.likedTracks.map { it.id })
        mem2 = mem2.copy(likedTracks = mem2.likedTracks.filterNot { it.id == "dz_1" })
        store2.schedulePersist()
        advanceUntilIdle()

        // Session 3: cold restart -> 1 liked, unlike dz_2 -> persist
        var mem3 = LibrarySnapshot()
        val store3 = LibraryStore(
            appContext = fakeContext,
            prefs = prefs,
            snapshotProvider = { mem3 },
            backupProvider = { buildBackup(mem3) },
            initialUserId = "local_default",
            backend = backend,
            scope = CoroutineScope(dispatcher),
            mainDispatcher = dispatcher,
            debounceMs = 100L,
            backupDirProvider = { backupDir },
        )
        store3.initialize { mem3 = it }
        advanceUntilIdle()
        assertEquals(listOf("dz_2"), mem3.likedTracks.map { it.id })
        mem3 = mem3.copy(likedTracks = emptyList())
        store3.schedulePersist()
        advanceUntilIdle()

        // Session 4: cold restart -> 0 liked
        var mem4 = LibrarySnapshot()
        val store4 = LibraryStore(
            appContext = fakeContext,
            prefs = prefs,
            snapshotProvider = { mem4 },
            backupProvider = { buildBackup(mem4) },
            initialUserId = "local_default",
            backend = backend,
            scope = CoroutineScope(dispatcher),
            mainDispatcher = dispatcher,
            debounceMs = 100L,
            backupDirProvider = { backupDir },
        )
        store4.initialize { mem4 = it }
        advanceUntilIdle()
        assertTrue(mem4.likedTracks.isEmpty())
    }

    @Test
    fun legacySharedPreferencesJsonStillReconcilesOnceAndClearsLegacyKeys() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = InMemoryPrefs()
        val ns = KeystoreHelper.accountNamespace("local_default", fakeContext)
        val legacyLikes = testTracks(4)
        val legacySnapshot = LibrarySnapshot(likedTracks = legacyLikes)
        prefs.edit()
            .putString("library_snapshot_v2_$ns", appGson.toJson(legacySnapshot))
            .putLong("library_snapshot_updated_at_v2_$ns", 2_000L)
            .apply()

        val backend = FakeBackend(
            initialSnapshot = LibrarySnapshot(),
            initialMigrated = true,
            initialUpdatedAt = 1_000L,
        )

        var applied: LibrarySnapshot? = null
        val store = LibraryStore(
            appContext = fakeContext,
            prefs = prefs,
            snapshotProvider = { LibrarySnapshot() },
            backupProvider = { buildBackup(applied ?: LibrarySnapshot()) },
            initialUserId = "local_default",
            backend = backend,
            scope = CoroutineScope(dispatcher),
            mainDispatcher = dispatcher,
            debounceMs = 100L,
            backupDirProvider = { backupDir },
        )

        store.initialize { applied = it }
        advanceUntilIdle()

        assertEquals(legacyLikes.map { it.id }, backend.storedSnapshot.likedTracks.map { it.id })
        assertEquals(legacyLikes.map { it.id }, applied?.likedTracks?.map { it.id })
        assertFalse(prefs.contains("library_snapshot_v2_$ns"))
        assertFalse(prefs.contains("library_snapshot_updated_at_v2_$ns"))
    }

    @Test
    fun switchUserCancelsInFlightInitializeWithoutClobberingTargetUserLikes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = InMemoryPrefs()
        val gate = CompletableDeferred<Unit>()
        val targetLikes = testTracks(3)

        val backend = FakeBackend(
            initialSnapshot = LibrarySnapshot(),
            initialMigrated = true,
        ).apply {
            userSnapshots["local_default"] = LibrarySnapshot(likedTracks = targetLikes)
            beforeLoadHook = {
                gate.await()
            }
        }

        var currentMemory = LibrarySnapshot()
        var initAppliedCount = 0
        val store = LibraryStore(
            appContext = fakeContext,
            prefs = prefs,
            snapshotProvider = { currentMemory },
            backupProvider = { buildBackup(currentMemory) },
            initialUserId = null,
            backend = backend,
            scope = CoroutineScope(dispatcher),
            mainDispatcher = dispatcher,
            debounceMs = 100L,
            backupDirProvider = { backupDir },
        )

        store.initialize { snapshot ->
            initAppliedCount++
            currentMemory = snapshot
        }
        // Let initialize start and suspend at beforeLoadHook
        dispatcher.scheduler.runCurrent()

        // Now switch to local_default while initialize is suspended
        backend.beforeLoadHook = null
        val switched = store.switchUser("local_default")
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(targetLikes.map { it.id }, switched.likedTracks.map { it.id })
        assertEquals("Cancelled initialize must never invoke applySnapshot", 0, initAppliedCount)
    }
}
