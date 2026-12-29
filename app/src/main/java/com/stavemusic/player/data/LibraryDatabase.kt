package com.stavemusic.player.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.withTransaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.stavemusic.player.data.dao.AlbumDao
import com.stavemusic.player.data.dao.ArtistDao
import com.stavemusic.player.data.dao.DailyMixDao
import com.stavemusic.player.data.dao.DeletedEntityDao
import com.stavemusic.player.data.dao.HistoryDao
import com.stavemusic.player.data.dao.ListeningDao
import com.stavemusic.player.data.dao.PlaylistDao
import com.stavemusic.player.data.dao.SearchHistoryDao
import com.stavemusic.player.data.dao.TrackDao
import com.stavemusic.player.data.entities.AlbumEntity
import com.stavemusic.player.data.entities.DailyMixEntity
import com.stavemusic.player.data.entities.ArtistAffinityEntity
import com.stavemusic.player.data.entities.ArtistEntity
import com.stavemusic.player.data.entities.DeletedEntityEntity
import com.stavemusic.player.data.entities.ListeningEventEntity
import com.stavemusic.player.data.entities.PlaylistEntity
import com.stavemusic.player.data.entities.PlaylistTrackCrossRef
import com.stavemusic.player.data.entities.RecentlyPlayedEntity
import com.stavemusic.player.data.entities.SearchHistoryEntity
import com.stavemusic.player.data.entities.TrackAffinityEntity
import com.stavemusic.player.data.entities.TrackEntity
import com.stavemusic.player.data.entities.TrackFtsEntity
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.UserProfile
import com.stavemusic.player.model.deduplicateTracks
import com.stavemusic.player.core.dispatchers.StaveDispatchers
import com.stavemusic.player.network.DeltaEventDto
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable

@OptIn(ExperimentalCoroutinesApi::class)
@Entity(
    tableName = "library_entries",
    primaryKeys = ["category", "itemId"],
    indices = [
        Index(value = ["category", "position"]),
        Index(value = ["category", "updatedAt"]),
    ]
)
data class LibraryEntryEntity(
    val category: String,
    val itemId: String,
    val position: Int,
    val payload: String,
    val updatedAt: Long,
)

@Dao
abstract class LibraryDao {
    @Query("SELECT * FROM library_entries WHERE category = :category ORDER BY position ASC")
    abstract suspend fun entries(category: String): List<LibraryEntryEntity>

    @Query("SELECT COUNT(*) FROM library_entries WHERE category != 'metadata'")
    abstract suspend fun contentCount(): Int

    @Query("SELECT MAX(updatedAt) FROM library_entries WHERE category != 'metadata'")
    abstract suspend fun latestContentUpdatedAt(): Long?

    @Query("SELECT COUNT(*) FROM library_entries WHERE category = 'metadata' AND itemId = :key")
    abstract suspend fun hasMarker(key: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(entries: List<LibraryEntryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(entry: LibraryEntryEntity)

    @Query("DELETE FROM library_entries WHERE category != 'metadata'")
    abstract suspend fun clearLibraryContent()

    @Transaction
    open suspend fun replaceLibrary(entries: List<LibraryEntryEntity>) {
        clearLibraryContent()
        if (entries.isNotEmpty()) upsert(entries)
    }
}

@Database(
    entities = [
        LibraryEntryEntity::class,
        TrackEntity::class,
        TrackFtsEntity::class,
        PlaylistEntity::class,
        PlaylistTrackCrossRef::class,
        AlbumEntity::class,
        ArtistEntity::class,
        RecentlyPlayedEntity::class,
        SearchHistoryEntity::class,
        ListeningEventEntity::class,
        TrackAffinityEntity::class,
        ArtistAffinityEntity::class,
        DeletedEntityEntity::class,
        DailyMixEntity::class,
    ],
    version = 10,
    exportSchema = true,
)
abstract class StaveDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
    abstract fun trackDao(): TrackDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun albumDao(): AlbumDao
    abstract fun artistDao(): ArtistDao
    abstract fun historyDao(): HistoryDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun listeningDao(): ListeningDao
    abstract fun deletedEntityDao(): DeletedEntityDao
    abstract fun dailyMixDao(): DailyMixDao

    companion object {
        @Volatile
        private var activeDatabase: StaveDatabase? = null
        @Volatile
        private var activeNamespace: String? = null
        private val dbInstances = java.util.concurrent.ConcurrentHashMap<String, StaveDatabase>()

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) = Unit
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_library_entries_category_position` ON `library_entries` (`category`, `position`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_library_entries_category_updatedAt` ON `library_entries` (`category`, `updatedAt`)")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Tracks table & indices
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `tracks` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `title` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `album` TEXT NOT NULL,
                        `coverUrl` TEXT NOT NULL,
                        `durationSeconds` INTEGER NOT NULL,
                        `streamUrl` TEXT,
                        `isLiked` INTEGER NOT NULL,
                        `localFilePath` TEXT,
                        `downloadedAt` INTEGER,
                        `addedAt` INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tracks_isLiked` ON `tracks` (`isLiked`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tracks_downloadedAt` ON `tracks` (`downloadedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tracks_addedAt` ON `tracks` (`addedAt`)")

                // 2. Tracks FTS virtual table
                db.execSQL("""
                    CREATE VIRTUAL TABLE IF NOT EXISTS `tracks_fts` USING FTS4(
                        content=`tracks`,
                        `title`,
                        `artist`,
                        `album`
                    )
                """.trimIndent())

                // 3. Playlists table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `playlists` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `title` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `coverUrl` TEXT NOT NULL,
                        `customCoverUrl` TEXT,
                        `trackCount` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlists_updatedAt` ON `playlists` (`updatedAt`)")

                // 4. Playlist Track CrossRef table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `playlist_track_cross_ref` (
                        `playlistId` TEXT NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        PRIMARY KEY(`playlistId`, `trackId`),
                        FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_track_cross_ref_playlistId` ON `playlist_track_cross_ref` (`playlistId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_track_cross_ref_trackId` ON `playlist_track_cross_ref` (`trackId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_track_cross_ref_playlistId_position` ON `playlist_track_cross_ref` (`playlistId`, `position`)")

                // 5. Saved Albums table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `saved_albums` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `title` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `coverUrl` TEXT NOT NULL,
                        `releaseYear` TEXT NOT NULL,
                        `savedAt` INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_saved_albums_savedAt` ON `saved_albums` (`savedAt`)")

                // 6. Followed Artists table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `followed_artists` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `name` TEXT NOT NULL,
                        `imageUrl` TEXT NOT NULL,
                        `monthlyListeners` TEXT NOT NULL,
                        `followedAt` INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_followed_artists_followedAt` ON `followed_artists` (`followedAt`)")

                // 7. Recently Played table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `recently_played` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `playedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_recently_played_trackId` ON `recently_played` (`trackId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_recently_played_playedAt` ON `recently_played` (`playedAt`)")

                // 8. Search History table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `search_history` (
                        `query` TEXT NOT NULL PRIMARY KEY,
                        `searchedAt` INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_search_history_searchedAt` ON `search_history` (`searchedAt`)")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `playlists` ADD COLUMN `isPublic` INTEGER NOT NULL DEFAULT 1")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. listening_events
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `listening_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `artistId` TEXT NOT NULL,
                        `albumId` TEXT NOT NULL,
                        `eventType` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `playbackPositionMs` INTEGER NOT NULL,
                        `trackDurationMs` INTEGER NOT NULL,
                        `context` TEXT NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_trackId` ON `listening_events` (`trackId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_artistId` ON `listening_events` (`artistId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_timestamp` ON `listening_events` (`timestamp`)")

                // 2. track_affinity
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `track_affinity` (
                        `trackId` TEXT NOT NULL PRIMARY KEY,
                        `artistId` TEXT NOT NULL,
                        `albumId` TEXT NOT NULL,
                        `score` REAL NOT NULL,
                        `playCount` INTEGER NOT NULL,
                        `skipCount` INTEGER NOT NULL,
                        `completionCount` INTEGER NOT NULL,
                        `lastPlayedAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_affinity_score` ON `track_affinity` (`score`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_affinity_lastPlayedAt` ON `track_affinity` (`lastPlayedAt`)")

                // 3. artist_affinity
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `artist_affinity` (
                        `artistId` TEXT NOT NULL PRIMARY KEY,
                        `artistName` TEXT NOT NULL,
                        `score` REAL NOT NULL,
                        `playCount` INTEGER NOT NULL,
                        `skipCount` INTEGER NOT NULL,
                        `lastPlayedAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_artist_affinity_score` ON `artist_affinity` (`score`)")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `deleted_entities` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `type` TEXT NOT NULL,
                        `deletedAt` INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_deleted_entities_deletedAt` ON `deleted_entities` (`deletedAt`)")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `daily_mixes` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `title` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `coverUrl` TEXT NOT NULL,
                        `tracksJson` TEXT NOT NULL,
                        `generatedAt` INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_daily_mixes_generatedAt` ON `daily_mixes` (`generatedAt`)")
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `search_history`")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `search_history` (
                        `trackId` TEXT NOT NULL,
                        `searchedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`trackId`),
                        FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_search_history_trackId` ON `search_history` (`trackId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_search_history_searchedAt` ON `search_history` (`searchedAt`)")
            }
        }

        internal val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Ricrea tabella virtuale FTS4 e i 4 trigger Room content-sync con SQL identico
                // allo schema generato da Room (StaveDatabase_Impl) e ricostruisce l'indice.
                db.execSQL("DROP TRIGGER IF EXISTS room_fts_content_sync_tracks_fts_BEFORE_UPDATE")
                db.execSQL("DROP TRIGGER IF EXISTS room_fts_content_sync_tracks_fts_BEFORE_DELETE")
                db.execSQL("DROP TRIGGER IF EXISTS room_fts_content_sync_tracks_fts_AFTER_UPDATE")
                db.execSQL("DROP TRIGGER IF EXISTS room_fts_content_sync_tracks_fts_AFTER_INSERT")
                db.execSQL("DROP TABLE IF EXISTS `tracks_fts`")
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS `tracks_fts` USING FTS4(`title` TEXT NOT NULL, `artist` TEXT NOT NULL, `album` TEXT NOT NULL, content=`tracks`)")
                db.execSQL("CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_tracks_fts_BEFORE_UPDATE BEFORE UPDATE ON `tracks` BEGIN DELETE FROM `tracks_fts` WHERE `docid`=OLD.`rowid`; END")
                db.execSQL("CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_tracks_fts_BEFORE_DELETE BEFORE DELETE ON `tracks` BEGIN DELETE FROM `tracks_fts` WHERE `docid`=OLD.`rowid`; END")
                db.execSQL("CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_tracks_fts_AFTER_UPDATE AFTER UPDATE ON `tracks` BEGIN INSERT INTO `tracks_fts`(`docid`, `title`, `artist`, `album`) VALUES (NEW.`rowid`, NEW.`title`, NEW.`artist`, NEW.`album`); END")
                db.execSQL("CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_tracks_fts_AFTER_INSERT AFTER INSERT ON `tracks` BEGIN INSERT INTO `tracks_fts`(`docid`, `title`, `artist`, `album`) VALUES (NEW.`rowid`, NEW.`title`, NEW.`artist`, NEW.`album`); END")
                db.execSQL("INSERT INTO `tracks_fts`(`tracks_fts`) VALUES('rebuild')")
            }
        }

        internal val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
        )

        // Hook esclusivi per test JVM (sempre null / default in produzione)
        @Volatile
        internal var userIdResolverForTesting: ((Context) -> String?)? = null
        @Volatile
        internal var databaseFactoryForTesting: ((Context, String, String) -> StaveDatabase)? = null
        @Volatile
        internal var isDatabaseOpenCheckForTesting: ((StaveDatabase) -> Boolean)? = null

        private fun isDatabaseOpen(db: StaveDatabase): Boolean =
            isDatabaseOpenCheckForTesting?.invoke(db) ?: db.isOpen

        private fun resolveAuthenticatedUserId(context: Context): String? {
            userIdResolverForTesting?.let { return it(context)?.takeIf { uid -> uid.isNotBlank() } }
            return com.stavemusic.player.account.AuthManager.currentUserId
                ?: com.stavemusic.player.account.AuthManager.resolvePersistedUserId(context)
        }

        internal fun currentActiveNamespaceForTesting(): String? = activeNamespace

        @Synchronized
        internal fun resetForTesting() {
            activeDatabase = null
            activeNamespace = null
            dbInstances.clear()
            userIdResolverForTesting = null
            databaseFactoryForTesting = null
            isDatabaseOpenCheckForTesting = null
        }

        /**
         * Ritorna il database dell'account attivo senza mai forzare un downgrade silenzioso
         * ad `"anonymous"`. Se il processo viene avviato a freddo in background (es.
         * `MusicPlaybackService` da Android Auto, media button o widget prima di `MainActivity`),
         * risolve lo `userId` dallo storage persistito di [AuthManager].
         */
        @Synchronized
        fun getActiveDatabase(context: Context): StaveDatabase {
            val resolvedUserId = resolveAuthenticatedUserId(context)
            if (!resolvedUserId.isNullOrBlank()) {
                val targetNs = com.stavemusic.player.security.KeystoreHelper.accountNamespace(resolvedUserId, context)
                val current = activeDatabase
                if (activeNamespace == targetNs && current != null && isDatabaseOpen(current)) {
                    return current
                }
                return switchActiveAccount(context, resolvedUserId)
            }
            val current = activeDatabase
            if (current != null && isDatabaseOpen(current)) {
                return current
            }
            return switchActiveAccount(context, null)
        }

        /**
         * Restituisce l'istanza database per uno `userId` esplicito (senza valore di default).
         * Non sovrascrive un account autenticato già attivo con `"anonymous"`: per cambiare
         * esplicitamente l'account attivo usare [switchActiveAccount].
         */
        @Synchronized
        fun getInstance(context: Context, userId: String?): StaveDatabase {
            val ns = com.stavemusic.player.security.KeystoreHelper.accountNamespace(userId, context)
            val db = getOrCreateDatabase(context, ns)
            val current = activeDatabase
            if (current == null || !isDatabaseOpen(current) || (!userId.isNullOrBlank() && activeNamespace == "anonymous")) {
                activeDatabase = db
                activeNamespace = ns
            }
            return db
        }

        @Synchronized
        fun switchActiveAccount(context: Context, userId: String?): StaveDatabase {
            val ns = com.stavemusic.player.security.KeystoreHelper.accountNamespace(userId, context)
            val db = getOrCreateDatabase(context, ns)
            activeDatabase = db
            activeNamespace = ns
            return db
        }

        @Synchronized
        fun switchDatabase(context: Context, userId: String?): StaveDatabase =
            switchActiveAccount(context, userId)

        private fun getOrCreateDatabase(context: Context, ns: String): StaveDatabase {
            val existing = dbInstances[ns]
            if (existing != null && isDatabaseOpen(existing)) {
                return existing
            }

            val dbName = "stave-library-$ns.db"
            databaseFactoryForTesting?.let { factory ->
                val testDb = factory(context, ns, dbName)
                dbInstances[ns] = testDb
                return testDb
            }

            performLegacyMigrationIfNeeded(context, ns, dbName)

            val newDb = Room.databaseBuilder(
                context.applicationContext,
                StaveDatabase::class.java,
                dbName,
            )
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        // Use db.query for PRAGMAs to avoid Android 16 "Queries can be performed using..." exception
                        runCatching {
                            db.query("PRAGMA journal_mode = WAL;").use { it.moveToFirst() }
                            db.query("PRAGMA synchronous = NORMAL;").use { it.moveToFirst() }
                            db.query("PRAGMA busy_timeout = 30000;").use { it.moveToFirst() }
                            db.query("PRAGMA foreign_keys = ON;").use { it.moveToFirst() }
                            db.query("PRAGMA cache_size = -4000;").use { it.moveToFirst() } // 4MB RAM per connessione
                        }
                    }
                })
                .addMigrations(*ALL_MIGRATIONS)
                .build()

            dbInstances[ns] = newDb
            return newDb
        }

        private fun performLegacyMigrationIfNeeded(context: Context, targetNs: String, targetDbName: String) {
            val prefs = context.getSharedPreferences("sonora_db_migration", Context.MODE_PRIVATE)
            val alreadyMigrated = prefs.getBoolean("legacy_db_migrated", false)
            if (alreadyMigrated) return

            val oldDbFile = context.getDatabasePath("sonora-library.db")
            val newDbFile = context.getDatabasePath(targetDbName)

            if (oldDbFile.exists() && oldDbFile.length() > 0 && !newDbFile.exists()) {
                runCatching {
                    newDbFile.parentFile?.mkdirs()
                    oldDbFile.copyTo(newDbFile, overwrite = false)
                    val oldWal = java.io.File(oldDbFile.parentFile, "sonora-library.db-wal")
                    val newWal = java.io.File(newDbFile.parentFile, "$targetDbName-wal")
                    if (oldWal.exists()) oldWal.copyTo(newWal, overwrite = false)
                    val oldShm = java.io.File(oldDbFile.parentFile, "sonora-library.db-shm")
                    val newShm = java.io.File(newDbFile.parentFile, "$targetDbName-shm")
                    if (oldShm.exists()) oldShm.copyTo(newShm, overwrite = false)
                    prefs.edit().putBoolean("legacy_db_migrated", true).putString("migrated_to_namespace", targetNs).apply()
                    android.util.Log.i("StaveDatabase", "Legacy database sonora-library.db migrated to $targetDbName")
                }.onFailure {
                    android.util.Log.e("StaveDatabase", "Failed to copy legacy database: ${it.message}")
                }
            } else {
                prefs.edit().putBoolean("legacy_db_migrated", true).apply()
            }
        }
    }
}

data class LibrarySnapshot(
    val profile: UserProfile = UserProfile(),
    val likedTracks: List<Track> = emptyList(),
    val downloadedTracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val savedAlbums: List<Album> = emptyList(),
    val followedArtists: List<Artist> = emptyList(),
    val recentlyPlayedTracks: List<Track> = emptyList(),
)

/**
 * Database boundary for the user's library. Interacts directly with typed relational DAOs
 * providing reactive Flow streams, atomic ACID mutations and idempotent safe legacy migration.
 */
class LibraryRepository(context: Context, userId: String? = null) {
    private val currentDb = MutableStateFlow(StaveDatabase.getInstance(context, userId))
    private val db get() = currentDb.value
    private val libraryDao get() = db.libraryDao()
    private val trackDao get() = db.trackDao()
    private val playlistDao get() = db.playlistDao()
    private val albumDao get() = db.albumDao()
    private val artistDao get() = db.artistDao()
    private val historyDao get() = db.historyDao()
    private val searchHistoryDao get() = db.searchHistoryDao()
    private val dailyMixDao get() = db.dailyMixDao()
    private val gson = com.stavemusic.player.util.appGson

    fun switchDatabase(context: Context, userId: String?) {
        val newDb = StaveDatabase.switchActiveAccount(context, userId)
        currentDb.value = newDb
    }

    // === Reactive Flow streams from Room ===
    val likedTracksFlow: Flow<List<Track>> = currentDb.flatMapLatest { database ->
        database.trackDao().getLikedTracksFlow()
            .map { entities -> entities.map { it.toDomainTrack() } }
    }

    val userPlaylistsFlow: Flow<List<Playlist>> = currentDb.flatMapLatest { database ->
        database.playlistDao().getAllPlaylistsWithTracksFlow()
            .map { entities -> entities.map { it.toDomainPlaylist() } }
    }

    val savedAlbumsFlow: Flow<List<Album>> = currentDb.flatMapLatest { database ->
        database.albumDao().getSavedAlbumsFlow()
            .map { entities -> entities.map { it.toDomainAlbum() } }
    }

    val followedArtistsFlow: Flow<List<Artist>> = currentDb.flatMapLatest { database ->
        database.artistDao().getFollowedArtistsFlow()
            .map { entities -> entities.map { it.toDomainArtist() } }
    }

    val recentlyPlayedTracksFlow: Flow<List<Track>> = currentDb.flatMapLatest { database ->
        database.historyDao().getRecentlyPlayedTracksFlow(30)
            .map { entities -> deduplicateTracks(entities.map { it.toDomainTrack() }) }
    }

    val recentSearchTracksFlow: Flow<List<Track>> = currentDb.flatMapLatest { database ->
        database.searchHistoryDao().getRecentSearchTracksFlow(20)
            .map { entities -> deduplicateTracks(entities.map { it.toDomainTrack() }) }
    }

    /**
     * Idempotent two-phase migration with safety verification and foreign-key ordering:
     * 1. Inserts all TrackEntity rows first (parent table).
     * 2. Inserts all PlaylistEntity rows.
     * 3. Inserts all PlaylistTrackCrossRef rows (child table).
     * 4. Inserts AlbumEntity and ArtistEntity rows.
     * 5. Verifies count and marks marker without deleting old store.
     */
    suspend fun migrateLegacyIfNeeded(legacy: LibrarySnapshot): Boolean = withContext(NonCancellable + StaveDispatchers.Database) {
        if (libraryDao.hasMarker(MIGRATION_MARKER) > 0) return@withContext false

        val now = System.currentTimeMillis()
        val allTracksMap = mutableMapOf<String, TrackEntity>()

        val legacyLikedIds = legacy.likedTracks.map { it.id }.toSet()
        legacy.likedTracks.forEach {
            allTracksMap[it.id] = TrackEntity.fromDomainTrack(it, isLiked = true, addedAt = now)
        }
        legacy.downloadedTracks.forEach {
            val existing = allTracksMap[it.id]
            allTracksMap[it.id] = TrackEntity.fromDomainTrack(
                track = it,
                isLiked = legacyLikedIds.contains(it.id),
                downloadedAt = now,
                addedAt = existing?.addedAt ?: now,
            )
        }
        legacy.playlists.forEach { playlist ->
            playlist.tracks.forEach { track ->
                if (!allTracksMap.containsKey(track.id)) {
                    allTracksMap[track.id] = TrackEntity.fromDomainTrack(
                        track = track,
                        isLiked = legacyLikedIds.contains(track.id),
                        addedAt = now
                    )
                }
            }
        }
        legacy.recentlyPlayedTracks.forEach { track ->
            if (!allTracksMap.containsKey(track.id)) {
                allTracksMap[track.id] = TrackEntity.fromDomainTrack(
                    track = track,
                    isLiked = legacyLikedIds.contains(track.id),
                    addedAt = now
                )
            }
        }

        db.withTransaction {
            // Phase 1: Insert parent tracks first in chunks of 250
            if (allTracksMap.isNotEmpty()) {
                allTracksMap.values.chunked(250).forEach { chunk ->
                    trackDao.upsertTracks(chunk)
                }
            }

            // Phase 2: Insert playlists and cross-references in chunks of 250
            val playlistEntities = legacy.playlists.map { PlaylistEntity.fromDomainPlaylist(it) }
            if (playlistEntities.isNotEmpty()) {
                playlistEntities.chunked(250).forEach { chunk ->
                    playlistDao.upsertPlaylists(chunk)
                }
                legacy.playlists.forEach { playlist ->
                    val trackEntities = playlist.tracks.map { TrackEntity.fromDomainTrack(it) }
                    playlistDao.replacePlaylistTracks(playlist.id, trackEntities)
                }
            }

            // Phase 3: Insert albums and artists in chunks of 250
            val albumEntities = legacy.savedAlbums.map { AlbumEntity.fromDomainAlbum(it) }
            if (albumEntities.isNotEmpty()) {
                albumEntities.chunked(250).forEach { chunk ->
                    albumDao.upsertAlbums(chunk)
                }
            }

            val artistEntities = legacy.followedArtists.map { ArtistEntity.fromDomainArtist(it) }
            if (artistEntities.isNotEmpty()) {
                artistEntities.chunked(250).forEach { chunk ->
                    artistDao.upsertArtists(chunk)
                }
            }

            // Phase 4: Insert recently played
            legacy.recentlyPlayedTracks.forEach { track ->
                historyDao.insertPlayedTrack(RecentlyPlayedEntity(trackId = track.id, playedAt = now))
            }

            // Verification check
            val insertedLiked = trackDao.getLikedTracks().size
            if (legacy.likedTracks.isNotEmpty() && insertedLiked == 0) {
                com.stavemusic.player.diagnostics.AppDiagnostics.log("database", "Avviso: il conteggio delle tracce migrate differisce")
            }

            // Mark migration completed
            libraryDao.upsert(
                LibraryEntryEntity(
                    category = CATEGORY_METADATA,
                    itemId = MIGRATION_MARKER,
                    position = 0,
                    payload = "true",
                    updatedAt = now,
                ),
            )
        }
        return@withContext true
    }

    suspend fun loadSnapshot(): LibrarySnapshot = withContext(StaveDispatchers.Database) {
        val profile = load(CATEGORY_PROFILE, UserProfile::class.java).firstOrNull() ?: UserProfile()
        val liked = trackDao.getLikedTracks().map { it.toDomainTrack() }
        val downloaded = trackDao.getDownloadedTracks().map { it.toDomainTrack() }
        val playlists = playlistDao.getAllPlaylistsWithTracks().map { it.toDomainPlaylist() }
        val albums = albumDao.getSavedAlbums().map { it.toDomainAlbum() }
        val artists = artistDao.getFollowedArtists().map { it.toDomainArtist() }
        val recentlyPlayed = deduplicateTracks(historyDao.getRecentlyPlayedTracks().map { it.toDomainTrack() })

        LibrarySnapshot(
            profile = profile,
            likedTracks = liked,
            downloadedTracks = downloaded,
            playlists = playlists,
            savedAlbums = albums,
            followedArtists = artists,
            recentlyPlayedTracks = recentlyPlayed,
        )
    }

    suspend fun applyCloudSnapshot(
        snapshot: LibrarySnapshot,
        tombstoneIds: List<String> = emptyList(),
        updatedAt: Long = System.currentTimeMillis()
    ) = withContext(NonCancellable + StaveDispatchers.Database) {
        try {
            db.withTransaction {
                if (tombstoneIds.isNotEmpty()) {
                    tombstoneIds.chunked(250).forEach { chunk ->
                        trackDao.setUnliked(chunk)
                        playlistDao.deletePlaylistsWithTracks(chunk)
                        albumDao.deleteAlbums(chunk)
                        artistDao.deleteArtists(chunk)
                    }
                }
                // Prevenzione Anti-Zombie: garantisce che nessuna playlist o entità presente nei tombstones
                // venga re-inserita a valle da snapshot
                val tombstoneSet = tombstoneIds.toSet()
                val sanitizedPlaylists = snapshot.playlists.filterNot { tombstoneSet.contains(it.id) }
                val sanitizedLikes = snapshot.likedTracks.filterNot { tombstoneSet.contains(it.id) }
                val sanitizedAlbums = snapshot.savedAlbums.filterNot { tombstoneSet.contains(it.id) }
                val sanitizedArtists = snapshot.followedArtists.filterNot { tombstoneSet.contains(it.id) }
                val sanitizedSnapshot = snapshot.copy(
                    playlists = sanitizedPlaylists,
                    likedTracks = sanitizedLikes,
                    savedAlbums = sanitizedAlbums,
                    followedArtists = sanitizedArtists
                )
                saveSnapshotInternal(sanitizedSnapshot, updatedAt)
            }
        } catch (e: Exception) {
            android.util.Log.e("LibraryRepository", "Error applying cloud snapshot: ${e.message}")
        }
    }

    /**
     * Applica atomicamente una sequenza di eventi di mutazione delta ricevuti dal server
     * (via REST catch-up o WebSocket push) all'interno di una singola transazione Room.
     */
    suspend fun applyDeltaEvents(events: List<DeltaEventDto>) = withContext(NonCancellable + StaveDispatchers.Database) {
        if (events.isEmpty()) return@withContext
        try {
            db.withTransaction {
                for (event in events) {
                    when (event.action) {
                        "LIKE_TRACK" -> {
                            val trackMap = event.payload["track"]
                            if (trackMap != null) {
                                val track = runCatching {
                                    gson.fromJson(gson.toJson(trackMap), Track::class.java)
                                }.getOrNull()
                                if (track != null) {
                                    val existing = trackDao.getTrackById(track.id)
                                    trackDao.upsertTrack(mergeLikedTrackPreservingLocalState(existing, track))
                                    deletedEntityDao.delete(track.id)
                                }
                            }
                        }
                        "UNLIKE_TRACK" -> {
                            val trackId = event.payload["track_id"] as? String
                            if (!trackId.isNullOrBlank()) {
                                trackDao.setLiked(trackId, false)
                                val delMs = normalizeDeltaTimestampMs(event.timestamp)
                                deletedEntityDao.upsert(DeletedEntityEntity(id = trackId, type = "track", deletedAt = delMs))
                            }
                        }
                        "CREATE_PLAYLIST" -> {
                            val plMap = event.payload["playlist"]
                            if (plMap != null) {
                                val playlist = runCatching {
                                    gson.fromJson(gson.toJson(plMap), Playlist::class.java)
                                }.getOrNull()
                                if (playlist != null) {
                                    val entity = PlaylistEntity.fromDomainPlaylist(playlist)
                                    playlistDao.upsertPlaylist(entity)
                                    if (playlist.tracks.isNotEmpty()) {
                                        playlist.tracks.forEach { track ->
                                            val existing = trackDao.getTrackById(track.id)
                                            if (existing == null) {
                                                trackDao.upsertTrack(TrackEntity.fromDomainTrack(track, isLiked = false))
                                            } else {
                                                trackDao.upsertTrack(
                                                    existing.copy(
                                                        title = track.title,
                                                        artist = track.artist,
                                                        album = track.album,
                                                        coverUrl = track.coverUrl,
                                                        durationSeconds = track.durationSeconds,
                                                        streamUrl = track.streamUrl ?: existing.streamUrl,
                                                    )
                                                )
                                            }
                                        }
                                        val trackEntities = playlist.tracks.map { TrackEntity.fromDomainTrack(it, isLiked = false) }
                                        playlistDao.replacePlaylistTracks(playlist.id, trackEntities)
                                    }
                                    deletedEntityDao.delete(playlist.id)
                                }
                            }
                        }
                        "DELETE_PLAYLIST" -> {
                            val plId = event.payload["playlist_id"] as? String
                            if (!plId.isNullOrBlank()) {
                                playlistDao.deletePlaylistWithTracks(plId)
                                val delMs = normalizeDeltaTimestampMs(event.timestamp)
                                deletedEntityDao.upsert(
                                    DeletedEntityEntity(id = plId, type = "playlist", deletedAt = delMs)
                                )
                            }
                        }
                        "UPDATE_PLAYLIST_METADATA" -> {
                            val plId = event.payload["playlist_id"] as? String
                            val name = event.payload["name"] as? String
                            val desc = event.payload["description"] as? String
                            val isPublic = event.payload["is_public"] as? Boolean
                            val hasCoverKey = event.payload.containsKey("custom_cover_url")
                            val customCover = (event.payload["custom_cover_url"] as? String)?.takeIf { it.isNotBlank() }
                            if (!plId.isNullOrBlank()) {
                                val current = playlistDao.getPlaylistWithTracks(plId)
                                if (current != null) {
                                    playlistDao.upsertPlaylist(
                                        current.playlist.copy(
                                            title = name ?: current.playlist.title,
                                            description = desc ?: current.playlist.description,
                                            isPublic = isPublic ?: current.playlist.isPublic,
                                            customCoverUrl = if (hasCoverKey) customCover else current.playlist.customCoverUrl,
                                            updatedAt = System.currentTimeMillis()
                                        )
                                    )
                                }
                            }
                        }
                        "PLAYLIST_ADD_TRACK" -> {
                            val plId = event.payload["playlist_id"] as? String
                            val trackMap = event.payload["track"]
                            if (!plId.isNullOrBlank() && trackMap != null) {
                                val track = runCatching {
                                    gson.fromJson(gson.toJson(trackMap), Track::class.java)
                                }.getOrNull()
                                if (track != null) {
                                    val existing = trackDao.getTrackById(track.id)
                                    if (existing == null) {
                                        trackDao.upsertTrack(TrackEntity.fromDomainTrack(track, isLiked = false))
                                    } else {
                                        trackDao.upsertTrack(
                                            existing.copy(
                                                title = track.title,
                                                artist = track.artist,
                                                album = track.album,
                                                coverUrl = track.coverUrl,
                                                durationSeconds = track.durationSeconds,
                                                streamUrl = track.streamUrl ?: existing.streamUrl,
                                            )
                                        )
                                    }
                                    val currentPl = playlistDao.getPlaylistWithTracks(plId)
                                    val alreadyPresent = currentPl?.crossRefs?.any { it.trackId == track.id } == true
                                    val pos = currentPl?.crossRefs?.size ?: 0
                                    if (!alreadyPresent) {
                                        playlistDao.upsertCrossRefs(
                                            listOf(PlaylistTrackCrossRef(playlistId = plId, trackId = track.id, position = pos))
                                        )
                                        if (currentPl != null) {
                                            playlistDao.upsertPlaylist(
                                                currentPl.playlist.copy(
                                                    trackCount = pos + 1,
                                                    updatedAt = System.currentTimeMillis(),
                                                )
                                            )
                                        }
                                    }
                                    val scopedTombstoneId = com.stavemusic.player.library.UserLibraryCoordinator.playlistTrackTombstoneId(plId, track.id)
                                    deletedEntityDao.delete(scopedTombstoneId)
                                }
                            }
                        }
                        "PLAYLIST_REMOVE_TRACK" -> {
                            val plId = event.payload["playlist_id"] as? String
                            val trackId = event.payload["track_id"] as? String
                            if (!plId.isNullOrBlank() && !trackId.isNullOrBlank()) {
                                playlistDao.removeTrackFromPlaylist(plId, trackId)
                                val updatedPl = playlistDao.getPlaylistWithTracks(plId)
                                if (updatedPl != null) {
                                    playlistDao.upsertPlaylist(
                                        updatedPl.playlist.copy(
                                            trackCount = updatedPl.crossRefs.size,
                                            updatedAt = System.currentTimeMillis(),
                                        )
                                    )
                                }
                                val delMs = normalizeDeltaTimestampMs(event.timestamp)
                                val scopedTombstoneId = com.stavemusic.player.library.UserLibraryCoordinator.playlistTrackTombstoneId(plId, trackId)
                                deletedEntityDao.upsert(
                                    DeletedEntityEntity(
                                        id = scopedTombstoneId,
                                        type = "playlist_track",
                                        deletedAt = delMs,
                                    )
                                )
                            }
                        }
                        "FOLLOW_ARTIST" -> {
                            val artMap = event.payload["artist"]
                            if (artMap != null) {
                                val artist = runCatching {
                                    gson.fromJson(gson.toJson(artMap), Artist::class.java)
                                }.getOrNull()
                                if (artist != null) {
                                    artistDao.upsertArtist(ArtistEntity.fromDomainArtist(artist))
                                }
                            }
                        }
                        "UNFOLLOW_ARTIST" -> {
                            val artId = event.payload["artist_id"] as? String
                            if (!artId.isNullOrBlank()) {
                                artistDao.deleteArtist(artId)
                            }
                        }
                        "SAVE_ALBUM" -> {
                            val albMap = event.payload["album"]
                            if (albMap != null) {
                                val album = runCatching {
                                    gson.fromJson(gson.toJson(albMap), Album::class.java)
                                }.getOrNull()
                                if (album != null) {
                                    albumDao.upsertAlbum(AlbumEntity.fromDomainAlbum(album))
                                }
                            }
                        }
                        "UNSAVE_ALBUM" -> {
                            val albId = event.payload["album_id"] as? String
                            if (!albId.isNullOrBlank()) {
                                albumDao.deleteAlbum(albId)
                            }
                        }
                        "REORDER_PLAYLIST_TRACKS" -> {
                            val plId = event.payload["playlist_id"] as? String
                            val trackIds = (event.payload["track_ids"] as? List<*>)?.mapNotNull { it as? String }
                            if (!plId.isNullOrBlank() && !trackIds.isNullOrEmpty()) {
                                val currentPl = playlistDao.getPlaylistWithTracks(plId)
                                if (currentPl != null) {
                                    val tracksById = currentPl.tracks.associateBy { it.id }
                                    val reordered = trackIds.mapNotNull { tracksById[it] }
                                    if (reordered.isNotEmpty()) {
                                        playlistDao.replacePlaylistTracks(plId, reordered)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("LibraryRepository", "Error applying delta events: ${e.message}")
        }
    }

    // === Tombstones (tabella deleted_entities) ===

    private val deletedEntityDao get() = db.deletedEntityDao()

    suspend fun recordTombstone(id: String, type: String = "", deletedAtEpochMs: Long = System.currentTimeMillis()) = withContext(StaveDispatchers.Database) {
        val normalizedMs = com.stavemusic.player.data.sync.DeterministicPlaylistMergeResolver.toEpochMs(deletedAtEpochMs)
        deletedEntityDao.upsert(DeletedEntityEntity(id = id, type = type, deletedAt = normalizedMs))
    }

    suspend fun removeTombstone(id: String) = withContext(StaveDispatchers.Database) {
        deletedEntityDao.delete(id)
    }

    suspend fun tombstonesSince(sinceEpoch: Long): List<DeletedEntityEntity> = withContext(StaveDispatchers.Database) {
        val sinceMs = com.stavemusic.player.data.sync.DeterministicPlaylistMergeResolver.toEpochMs(sinceEpoch)
        deletedEntityDao.getDeletedSince(sinceMs)
    }

    suspend fun purgeTombstonesOlderThan(olderThanEpoch: Long) = withContext(StaveDispatchers.Database) {
        val cutoffMs = com.stavemusic.player.data.sync.DeterministicPlaylistMergeResolver.toEpochMs(olderThanEpoch)
        // Purge a blocchi da 250 senza VACUUM bloccante (Regola 14).
        var removed: Int
        do {
            removed = deletedEntityDao.purgeOlderThanChunk(cutoffMs)
        } while (removed >= 250)
    }

    suspend fun clearTombstones() = withContext(StaveDispatchers.Database) {
        deletedEntityDao.clear()
    }

    /** Sostituisce atomicamente la tabella tombstones con la copia autoritativa del server. */
    suspend fun replaceTombstones(entities: List<DeletedEntityEntity>) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            deletedEntityDao.clear()
            if (entities.isNotEmpty()) {
                entities.chunked(250).forEach { chunk ->
                    deletedEntityDao.upsertAll(chunk)
                }
            }
        }
    }

    suspend fun saveSnapshot(snapshot: LibrarySnapshot, updatedAt: Long = System.currentTimeMillis()) = withContext(NonCancellable + StaveDispatchers.Database) {
        try {
            db.withTransaction {
                saveSnapshotInternal(snapshot, updatedAt)
            }
        } catch (e: Exception) {
            android.util.Log.e("LibraryRepository", "Error saving library snapshot: ${e.message}")
        }
    }

    private suspend fun saveSnapshotInternal(snapshot: LibrarySnapshot, updatedAt: Long) {
        // 1. Allineamento selettivo dei brani preferiti: azzera solo quelli non più presenti
        val activeLikedIds = snapshot.likedTracks.map { it.id }.toSet()
        if (activeLikedIds.isEmpty()) {
            trackDao.clearAllLikedTracks()
        } else {
            val currentlyLiked = trackDao.getLikedTracks()
            val idsToUnlike = currentlyLiked.map { it.id }.filterNot { it in activeLikedIds }
            if (idsToUnlike.isNotEmpty()) {
                idsToUnlike.chunked(250).forEach { chunk ->
                    trackDao.setUnliked(chunk)
                }
            }
        }

        // 2. Mappatura e chunking tracce
        val currentlyDownloaded = trackDao.getDownloadedTracks().associateBy { it.id }
        val existingAddedAt = trackDao.getAllTrackAddedAt().associate { it.id to it.addedAt }
        val allTracksMap = mutableMapOf<String, TrackEntity>()

        // Regola 14: addedAt è immutabile e disaccoppiato dal riordino (positionUpdatedAt).
        // Preserva il valore già persistito; solo per le tracce nuove usa il timestamp
        // autoritativo della traccia (se presente) o l'updatedAt dello snapshot.
        fun immutableAddedAt(track: Track): Long =
            existingAddedAt[track.id] ?: track.addedAt.takeIf { it > 0L } ?: updatedAt

        snapshot.likedTracks.forEach {
            val downloaded = currentlyDownloaded[it.id]
            allTracksMap[it.id] = TrackEntity.fromDomainTrack(
                track = it,
                isLiked = true,
                localFilePath = downloaded?.localFilePath,
                downloadedAt = downloaded?.downloadedAt,
                addedAt = immutableAddedAt(it)
            )
        }
        snapshot.downloadedTracks.forEach {
            val existing = allTracksMap[it.id]
            val downloaded = currentlyDownloaded[it.id]
            allTracksMap[it.id] = TrackEntity.fromDomainTrack(
                track = it,
                isLiked = activeLikedIds.contains(it.id),
                localFilePath = downloaded?.localFilePath ?: existing?.localFilePath,
                downloadedAt = downloaded?.downloadedAt ?: existing?.downloadedAt ?: updatedAt,
                addedAt = immutableAddedAt(it),
            )
        }
        snapshot.playlists.forEach { playlist ->
            playlist.tracks.forEach { track ->
                if (!allTracksMap.containsKey(track.id)) {
                    val downloaded = currentlyDownloaded[track.id]
                    allTracksMap[track.id] = TrackEntity.fromDomainTrack(
                        track = track,
                        isLiked = activeLikedIds.contains(track.id),
                        localFilePath = downloaded?.localFilePath,
                        downloadedAt = downloaded?.downloadedAt,
                        addedAt = immutableAddedAt(track)
                    )
                }
            }
        }
        snapshot.recentlyPlayedTracks.forEach { track ->
            if (!allTracksMap.containsKey(track.id)) {
                val downloaded = currentlyDownloaded[track.id]
                allTracksMap[track.id] = TrackEntity.fromDomainTrack(
                    track = track,
                    isLiked = activeLikedIds.contains(track.id),
                    localFilePath = downloaded?.localFilePath,
                    downloadedAt = downloaded?.downloadedAt,
                    addedAt = immutableAddedAt(track)
                )
            }
        }

        if (allTracksMap.isNotEmpty()) {
            allTracksMap.values.chunked(250).forEach { chunk ->
                trackDao.upsertTracks(chunk)
            }
        }

        // 3. Upsert e riordino tracce playlist a blocchi
        val existingPlaylists = playlistDao.getAllPlaylistsWithTracks().associate { it.playlist.id to it.playlist.customCoverUrl }
        val playlistEntities = snapshot.playlists.map { pl ->
            val entity = PlaylistEntity.fromDomainPlaylist(pl)
            if (entity.customCoverUrl.isNullOrBlank()) {
                val existingCover = existingPlaylists[entity.id]
                if (!existingCover.isNullOrBlank()) {
                    entity.copy(customCoverUrl = existingCover)
                } else {
                    entity
                }
            } else {
                entity
            }
        }
        if (playlistEntities.isNotEmpty()) {
            playlistEntities.chunked(250).forEach { chunk ->
                playlistDao.upsertPlaylists(chunk)
            }
        }
        snapshot.playlists.forEach { playlist ->
            val trackEntities = playlist.tracks.map { TrackEntity.fromDomainTrack(it, isLiked = false) }
            playlistDao.replacePlaylistTracks(playlist.id, trackEntities)
        }

        // 4. Album e artisti a blocchi
        val albumEntities = snapshot.savedAlbums.map { AlbumEntity.fromDomainAlbum(it) }
        if (albumEntities.isNotEmpty()) {
            albumEntities.chunked(250).forEach { chunk ->
                albumDao.upsertAlbums(chunk)
            }
        }

        val artistEntities = snapshot.followedArtists.map { ArtistEntity.fromDomainArtist(it) }
        if (artistEntities.isNotEmpty()) {
            artistEntities.chunked(250).forEach { chunk ->
                artistDao.upsertArtists(chunk)
            }
        }

        // 5. Salva lo storico brani recentemente riprodotti in recently_played
        if (snapshot.recentlyPlayedTracks.isNotEmpty()) {
            historyDao.clearHistory()
            val baseTime = updatedAt
            snapshot.recentlyPlayedTracks.forEachIndexed { index, track ->
                historyDao.insertPlayedTrack(
                    RecentlyPlayedEntity(
                        trackId = track.id,
                        playedAt = baseTime - (index * 1000L),
                    )
                )
            }
            historyDao.trimHistory(50)
        }
    }

    suspend fun upsertLocalAudioPlaylist(playlist: Playlist) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            val now = System.currentTimeMillis()
            playlist.tracks.forEach { track ->
                val existing = trackDao.getTrackById(track.id)
                if (existing == null) {
                    trackDao.upsertTrack(TrackEntity.fromDomainTrack(track, isLiked = false, addedAt = now))
                } else {
                    trackDao.upsertTrack(
                        existing.copy(
                            title = track.title,
                            artist = track.artist,
                            album = track.album,
                            coverUrl = track.coverUrl,
                            durationSeconds = track.durationSeconds,
                            streamUrl = track.streamUrl ?: existing.streamUrl,
                        )
                    )
                }
            }
            val trackEntities = playlist.tracks.map { TrackEntity.fromDomainTrack(it, isLiked = false, addedAt = now) }
            playlistDao.upsertPlaylist(PlaylistEntity.fromDomainPlaylist(playlist))
            playlistDao.replacePlaylistTracks(playlist.id, trackEntities)
        }
    }

    suspend fun setTrackLiked(trackId: String, isLiked: Boolean) = withContext(StaveDispatchers.Database) {
        trackDao.setLiked(trackId, isLiked)
    }

    suspend fun setTrackLiked(track: Track, isLiked: Boolean) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            val existing = trackDao.getTrackById(track.id)
            if (existing != null) {
                val shouldEnrichMetadata = isLiked && track.title.isNotBlank() && (
                    existing.title.isBlank() ||
                        existing.artist.isBlank() ||
                        existing.coverUrl.isBlank()
                    )
                if (shouldEnrichMetadata) {
                    trackDao.upsertTrack(
                        existing.copy(
                            title = existing.title.ifBlank { track.title },
                            artist = existing.artist.ifBlank { track.artist },
                            album = existing.album.ifBlank { track.album },
                            coverUrl = existing.coverUrl.ifBlank { track.coverUrl },
                            durationSeconds = if (existing.durationSeconds > 0) existing.durationSeconds else track.durationSeconds,
                            streamUrl = existing.streamUrl ?: track.streamUrl,
                            isLiked = true,
                        )
                    )
                } else {
                    trackDao.setLiked(track.id, isLiked)
                }
            } else {
                val entity = TrackEntity.fromDomainTrack(track, isLiked = isLiked)
                trackDao.upsertTrack(entity)
            }
        }
    }

    suspend fun createPlaylist(
        title: String,
        description: String = "",
        coverUrl: String = "",
        customCoverUrl: String? = null,
        isPublic: Boolean = true,
        initialTracks: List<Track> = emptyList(),
        id: String? = null,
    ): Playlist = withContext(StaveDispatchers.Database) {
        val playlistId = id ?: java.util.UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val entity = PlaylistEntity(
            id = playlistId,
            title = title,
            description = description,
            coverUrl = coverUrl,
            customCoverUrl = customCoverUrl,
            trackCount = initialTracks.size,
            isPublic = isPublic,
            createdAt = now,
            updatedAt = now,
        )
        db.withTransaction {
            playlistDao.upsertPlaylist(entity)
            if (initialTracks.isNotEmpty()) {
                initialTracks.forEach { track ->
                    val existing = trackDao.getTrackById(track.id)
                    if (existing == null) {
                        trackDao.upsertTrack(TrackEntity.fromDomainTrack(track, isLiked = false))
                    } else {
                        trackDao.upsertTrack(
                            existing.copy(
                                title = track.title,
                                artist = track.artist,
                                album = track.album,
                                coverUrl = track.coverUrl,
                                durationSeconds = track.durationSeconds,
                                streamUrl = track.streamUrl ?: existing.streamUrl,
                            )
                        )
                    }
                }
                val trackEntities = initialTracks.map { TrackEntity.fromDomainTrack(it, isLiked = false) }
                playlistDao.replacePlaylistTracks(playlistId, trackEntities)
            }
        }
        Playlist(
            id = playlistId,
            title = title,
            description = description,
            coverUrl = coverUrl,
            customCoverUrl = customCoverUrl,
            isPublic = isPublic,
            tracks = initialTracks,
        )
    }

    suspend fun setPlaylistPrivacy(playlistId: String, isPublic: Boolean) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            val current = playlistDao.getPlaylistWithTracks(playlistId) ?: return@withTransaction
            playlistDao.upsertPlaylist(
                current.playlist.copy(isPublic = isPublic, updatedAt = System.currentTimeMillis())
            )
        }
    }

    suspend fun updatePlaylistMetadata(playlistId: String, title: String? = null, description: String? = null) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            val current = playlistDao.getPlaylistWithTracks(playlistId) ?: return@withTransaction
            playlistDao.upsertPlaylist(
                current.playlist.copy(
                    title = title ?: current.playlist.title,
                    description = description ?: current.playlist.description,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun addTrackToPlaylist(playlistId: String, track: Track) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            val existing = trackDao.getTrackById(track.id)
            if (existing == null) {
                trackDao.upsertTrack(TrackEntity.fromDomainTrack(track, isLiked = false))
            } else {
                trackDao.upsertTrack(
                    existing.copy(
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        coverUrl = track.coverUrl,
                        durationSeconds = track.durationSeconds,
                        streamUrl = track.streamUrl ?: existing.streamUrl,
                    )
                )
            }
            val currentPlaylist = playlistDao.getPlaylistWithTracks(playlistId) ?: return@withTransaction
            val currentTracks = currentPlaylist.toDomainPlaylist().tracks.toMutableList()
            if (currentTracks.none { it.id == track.id }) {
                currentTracks.add(track)
                playlistDao.replacePlaylistTracks(playlistId, currentTracks.map { TrackEntity.fromDomainTrack(it, isLiked = false) })
                playlistDao.upsertPlaylist(currentPlaylist.playlist.copy(trackCount = currentTracks.size, updatedAt = System.currentTimeMillis()))
            }
        }
    }

    /** Aggiunge in batch più tracce a una playlist in una singola transazione. */
    suspend fun addTracksToPlaylist(playlistId: String, tracks: List<Track>) = withContext(StaveDispatchers.Database) {
        if (tracks.isEmpty()) return@withContext
        db.withTransaction {
            val currentPlaylist = playlistDao.getPlaylistWithTracks(playlistId) ?: return@withTransaction
            val currentTracks = currentPlaylist.toDomainPlaylist().tracks.toMutableList()
            val existingIds = currentTracks.map { it.id }.toSet()
            val newTracks = tracks.filterNot { it.id in existingIds }
            if (newTracks.isEmpty()) return@withTransaction
            newTracks.forEach { track ->
                val existing = trackDao.getTrackById(track.id)
                if (existing == null) {
                    trackDao.upsertTrack(TrackEntity.fromDomainTrack(track, isLiked = false))
                } else {
                    trackDao.upsertTrack(
                        existing.copy(
                            title = track.title,
                            artist = track.artist,
                            album = track.album,
                            coverUrl = track.coverUrl,
                            durationSeconds = track.durationSeconds,
                            streamUrl = track.streamUrl ?: existing.streamUrl,
                        )
                    )
                }
            }
            currentTracks.addAll(newTracks)
            playlistDao.replacePlaylistTracks(playlistId, currentTracks.map { TrackEntity.fromDomainTrack(it, isLiked = false) })
            playlistDao.upsertPlaylist(currentPlaylist.playlist.copy(trackCount = currentTracks.size, updatedAt = System.currentTimeMillis()))
        }
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            playlistDao.removeTrackFromPlaylist(playlistId, trackId)
            val currentPlaylist = playlistDao.getPlaylistWithTracks(playlistId) ?: return@withTransaction
            playlistDao.upsertPlaylist(currentPlaylist.playlist.copy(trackCount = currentPlaylist.tracks.size, updatedAt = System.currentTimeMillis()))
        }
    }

    suspend fun deletePlaylist(playlistId: String) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            playlistDao.deletePlaylistWithTracks(playlistId)
            deletedEntityDao.upsert(DeletedEntityEntity(id = playlistId, type = "playlist", deletedAt = System.currentTimeMillis()))
        }
    }

    suspend fun setAlbumSaved(album: Album, isSaved: Boolean) = withContext(StaveDispatchers.Database) {
        if (isSaved) {
            albumDao.upsertAlbum(AlbumEntity.fromDomainAlbum(album))
        } else {
            albumDao.deleteAlbum(album.id)
        }
    }

    suspend fun removeSavedAlbums(albumIds: Collection<String>) = withContext(StaveDispatchers.Database) {
        val distinctIds = albumIds.filter { it.isNotBlank() }.distinct()
        if (distinctIds.isEmpty()) return@withContext
        db.withTransaction {
            distinctIds.chunked(250).forEach { chunk ->
                albumDao.deleteAlbums(chunk)
            }
        }
    }

    suspend fun updateSavedAlbum(previousId: String?, updated: Album) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            val savedRows = albumDao.getSavedAlbums()
            val matchingRows = savedRows.filter { row ->
                (!previousId.isNullOrBlank() && row.id == previousId) ||
                    (updated.id.isNotBlank() && row.id == updated.id) ||
                    (row.title.equals(updated.title, ignoreCase = true) &&
                        row.artist.equals(updated.artist, ignoreCase = true))
            }
            val preservedSavedAt = matchingRows.minOfOrNull { it.savedAt } ?: System.currentTimeMillis()
            val idsToDelete = buildSet {
                if (!previousId.isNullOrBlank() && previousId != updated.id) {
                    add(previousId)
                }
                matchingRows.forEach { row ->
                    if (row.id.isNotBlank() && row.id != updated.id) {
                        add(row.id)
                    }
                }
            }
            if (idsToDelete.isNotEmpty()) {
                idsToDelete.toList().chunked(250).forEach { chunk ->
                    albumDao.deleteAlbums(chunk)
                }
            }
            albumDao.upsertAlbum(
                AlbumEntity.fromDomainAlbum(updated).copy(savedAt = preservedSavedAt)
            )
        }
    }

    suspend fun reorderPlaylistTracks(playlistId: String, tracks: List<Track>) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            val trackEntities = tracks.map { TrackEntity.fromDomainTrack(it, isLiked = false) }
            trackEntities.forEach { entity ->
                val existing = trackDao.getTrackById(entity.id)
                if (existing == null) {
                    trackDao.upsertTrack(entity)
                }
            }
            playlistDao.replacePlaylistTracks(playlistId, trackEntities)
            val currentPlaylist = playlistDao.getPlaylistWithTracks(playlistId)
            if (currentPlaylist != null) {
                playlistDao.upsertPlaylist(
                    currentPlaylist.playlist.copy(
                        trackCount = tracks.size,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    suspend fun setArtistFollowed(artist: Artist, isFollowed: Boolean) = withContext(StaveDispatchers.Database) {
        if (isFollowed) {
            artistDao.upsertArtist(ArtistEntity.fromDomainArtist(artist))
        } else {
            artistDao.deleteArtist(artist.id.ifBlank { artist.name })
        }
    }

    suspend fun recordRecentlyPlayed(track: Track) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            val existing = trackDao.getTrackById(track.id)
            if (existing == null) {
                trackDao.upsertTrack(TrackEntity.fromDomainTrack(track, isLiked = false))
            } else {
                trackDao.upsertTrack(
                    existing.copy(
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        coverUrl = track.coverUrl,
                        durationSeconds = track.durationSeconds,
                        streamUrl = track.streamUrl ?: existing.streamUrl,
                    )
                )
            }
            historyDao.insertPlayedTrack(
                RecentlyPlayedEntity(
                    trackId = track.id,
                    playedAt = System.currentTimeMillis(),
                )
            )
            historyDao.trimHistory(50)
        }
    }

    suspend fun recordRecentSearchTrack(track: Track) = withContext(StaveDispatchers.Database) {
        db.withTransaction {
            val existing = trackDao.getTrackById(track.id)
            if (existing == null) {
                trackDao.upsertTrack(TrackEntity.fromDomainTrack(track, isLiked = false))
            } else {
                trackDao.upsertTrack(
                    existing.copy(
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        coverUrl = track.coverUrl,
                        durationSeconds = track.durationSeconds,
                        streamUrl = track.streamUrl ?: existing.streamUrl,
                    )
                )
            }
            searchHistoryDao.recordSearch(
                SearchHistoryEntity(
                    trackId = track.id,
                    searchedAt = System.currentTimeMillis(),
                )
            )
            searchHistoryDao.trimSearchHistory(20)
        }
    }

    suspend fun getRecentSearchTracks(limit: Int = 20): List<Track> = withContext(StaveDispatchers.Database) {
        searchHistoryDao.getRecentSearchTracks(limit).map { it.toDomainTrack() }
    }

    suspend fun deleteRecentSearchTrack(trackId: String) = withContext(StaveDispatchers.Database) {
        searchHistoryDao.deleteSearch(trackId)
    }

    suspend fun clearRecentSearchTracks() = withContext(StaveDispatchers.Database) {
        searchHistoryDao.clearSearchHistory()
    }

    suspend fun saveDailyMixes(mixes: List<Playlist>, generatedAt: Long = System.currentTimeMillis()) = withContext(StaveDispatchers.Database) {
        val entities = mixes.map { DailyMixEntity.fromDomainPlaylist(it, gson, generatedAt) }
        db.withTransaction {
            dailyMixDao.clearMixes()
            dailyMixDao.upsertMixes(entities)
        }
    }

    suspend fun getCachedDailyMixes(maxAgeMs: Long = 24 * 60 * 60 * 1000L): List<Playlist> = withContext(StaveDispatchers.Database) {
        val now = System.currentTimeMillis()
        val entities = dailyMixDao.getAllMixes()
        if (entities.isEmpty()) return@withContext emptyList()
        val latest = entities.maxOfOrNull { it.generatedAt } ?: 0L
        if (now - latest > maxAgeMs) {
            return@withContext emptyList()
        }
        entities.map { it.toDomainPlaylist(gson) }
    }

    suspend fun clearUserLibraryOnLogout() = withContext(NonCancellable + StaveDispatchers.Database) {
        db.withTransaction {
            playlistDao.clearPlaylists()
            trackDao.clearTracks()
            albumDao.clearSavedAlbums()
            artistDao.clearFollowedArtists()
            historyDao.clearHistory()
            searchHistoryDao.clearSearchHistory()
            dailyMixDao.clearMixes()
            libraryDao.clearLibraryContent()
        }
        com.stavemusic.player.diagnostics.AppDiagnostics.log("database", "Libreria Room azzerata per logout utente")
    }

    suspend fun clearLocalLibraryForNewAccount() = withContext(NonCancellable + StaveDispatchers.Database) {
        db.withTransaction {
            playlistDao.clearPlaylists()
            trackDao.clearTracks()
            albumDao.clearSavedAlbums()
            artistDao.clearFollowedArtists()
            historyDao.clearHistory()
            searchHistoryDao.clearSearchHistory()
            dailyMixDao.clearMixes()
            libraryDao.clearLibraryContent()
        }
        com.stavemusic.player.diagnostics.AppDiagnostics.log("database", "Libreria Room azzerata per nuovo account pulito")
    }

    suspend fun latestUpdatedAt(): Long = withContext(StaveDispatchers.Database) {
        maxOf(
            libraryDao.latestContentUpdatedAt() ?: 0L,
            trackDao.latestTrackAddedAt() ?: 0L,
            playlistDao.latestPlaylistUpdatedAt() ?: 0L,
        )
    }

    suspend fun searchOfflineTracks(query: String): List<Track> = withContext(StaveDispatchers.Database) {
        val sanitizedQuery = FtsQuerySanitizer.sanitizeForFts4Match(query)
        if (sanitizedQuery.isEmpty()) return@withContext emptyList()
        runCatching {
            trackDao.searchTracksFts(sanitizedQuery).map { it.toDomainTrack() }
        }.getOrDefault(emptyList())
    }

    private suspend fun <T> load(category: String, type: Class<T>): List<T> =
        libraryDao.entries(category).mapNotNull { entry ->
            runCatching { gson.fromJson(entry.payload, type) }.getOrNull()
        }

    companion object {
        private const val CATEGORY_METADATA = "metadata"
        private const val CATEGORY_PROFILE = "profile"
        private const val CATEGORY_LIKED = "liked_tracks"
        private const val CATEGORY_DOWNLOADED = "downloaded_tracks"
        private const val CATEGORY_PLAYLISTS = "playlists"
        private const val CATEGORY_ALBUMS = "albums"
        private const val CATEGORY_ARTISTS = "artists"
        private const val CATEGORY_RECENTLY_PLAYED = "recently_played"
        private const val MIGRATION_MARKER = "shared_preferences_v1"

        /**
         * Merge non distruttivo per il delta `LIKE_TRACK`: preserva sempre `localFilePath`,
         * `downloadedAt`, `addedAt` e `streamUrl` locale eventualmente già presenti su Room.
         */
        internal fun mergeLikedTrackPreservingLocalState(
            existing: TrackEntity?,
            incoming: Track,
        ): TrackEntity {
            return if (existing == null) {
                TrackEntity.fromDomainTrack(incoming, isLiked = true)
            } else {
                existing.copy(
                    title = incoming.title,
                    artist = incoming.artist,
                    album = incoming.album,
                    coverUrl = incoming.coverUrl,
                    durationSeconds = incoming.durationSeconds,
                    streamUrl = incoming.streamUrl ?: existing.streamUrl,
                    isLiked = true,
                )
            }
        }

        /**
         * Normalizza i timestamp dei delta (secondi float/int o millisecondi) in epoch ms.
         */
        internal fun normalizeDeltaTimestampMs(
            ts: Double?,
            fallbackNowMs: Long = System.currentTimeMillis(),
        ): Long {
            if (ts == null || ts <= 0.0) return fallbackNowMs
            return if (ts < 10_000_000_000.0) (ts * 1000.0).toLong() else ts.toLong()
        }
    }
}
