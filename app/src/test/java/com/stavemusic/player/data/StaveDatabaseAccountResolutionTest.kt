package com.stavemusic.player.data

import android.content.Context
import android.content.ContextWrapper
import androidx.room.InvalidationTracker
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
import com.stavemusic.player.security.KeystoreHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * Regression test per F-04 (multi-account StaveDatabase) e F-03 (MIGRATION_9_10 FTS4).
 */
class StaveDatabaseAccountResolutionTest {

    private lateinit var fakeContext: Context
    private val createdDbNames = mutableListOf<String>()

    @Before
    fun setUp() {
        StaveDatabase.resetForTesting()
        KeystoreHelper.resetCacheForTesting()
        KeystoreHelper.testNamespaceSecretProvider = { ByteArray(32) { idx -> (idx + 3).toByte() } }
        fakeContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
        }
        createdDbNames.clear()
        StaveDatabase.isDatabaseOpenCheckForTesting = { true }
        StaveDatabase.databaseFactoryForTesting = { _, ns, dbName ->
            createdDbNames.add(dbName)
            FakeStaveDatabase(namespace = ns, dbName = dbName)
        }
    }

    @After
    fun tearDown() {
        StaveDatabase.resetForTesting()
        KeystoreHelper.resetCacheForTesting()
    }

    @Test
    fun getActiveDatabaseColdStartResolvesPersistedAccountWithoutFallingBackToAnonymous() {
        // Simula avvio a freddo (es. MusicPlaybackService da Android Auto / media button)
        // quando nessun DB è ancora stato aperto ma esiste uno userId persistito.
        StaveDatabase.userIdResolverForTesting = { "user_alpha" }

        val activeDb = StaveDatabase.getActiveDatabase(fakeContext) as FakeStaveDatabase
        val expectedNs = KeystoreHelper.accountNamespace("user_alpha", fakeContext)

        assertNotEquals("anonymous", activeDb.namespace)
        assertEquals(expectedNs, activeDb.namespace)
        assertEquals("stave-library-$expectedNs.db", activeDb.dbName)
        assertEquals(expectedNs, StaveDatabase.currentActiveNamespaceForTesting())
        assertEquals(listOf("stave-library-$expectedNs.db"), createdDbNames)
    }

    @Test
    fun getActiveDatabaseNeverDowngradesAuthenticatedSessionToAnonymous() {
        var resolvedUid: String? = "user_alpha"
        StaveDatabase.userIdResolverForTesting = { resolvedUid }

        val alphaDb = StaveDatabase.switchActiveAccount(fakeContext, "user_alpha") as FakeStaveDatabase
        val expectedAlphaNs = KeystoreHelper.accountNamespace("user_alpha", fakeContext)

        // Anche se viene richiesta un'istanza esplicita null, l'activeDatabase autenticato non viene sovrascritto
        StaveDatabase.getInstance(fakeContext, null)
        assertEquals(expectedAlphaNs, StaveDatabase.currentActiveNamespaceForTesting())

        // Anche in caso di assenza transitoria di resolvedUid prima del logout esplicito,
        // getActiveDatabase mantiene il DB attivo senza retrocedere ad anonymous
        resolvedUid = null
        val stillActive = StaveDatabase.getActiveDatabase(fakeContext)
        assertSame(alphaDb, stillActive)
        assertEquals(expectedAlphaNs, StaveDatabase.currentActiveNamespaceForTesting())
    }

    @Test
    fun switchActiveAccountIsolatesAccountAAndAccountBAndExplicitLogoutSwitchesToAnonymous() {
        var resolvedUid: String? = "user_alpha"
        StaveDatabase.userIdResolverForTesting = { resolvedUid }

        val alphaDb = StaveDatabase.switchActiveAccount(fakeContext, "user_alpha") as FakeStaveDatabase
        resolvedUid = "user_beta"
        val betaDb = StaveDatabase.switchActiveAccount(fakeContext, "user_beta") as FakeStaveDatabase

        assertNotEquals(alphaDb.namespace, betaDb.namespace)
        assertSame(betaDb, StaveDatabase.getActiveDatabase(fakeContext))

        // Logout esplicito -> transizione pulita ad anonymous
        resolvedUid = null
        val anonDb = StaveDatabase.switchActiveAccount(fakeContext, null) as FakeStaveDatabase
        assertEquals("anonymous", anonDb.namespace)
        assertSame(anonDb, StaveDatabase.getActiveDatabase(fakeContext))
    }

    @Test
    fun migration9To10RecreatesExactRoomFts4SchemaTriggersAndRebuildsIndex() {
        val executedSql = mutableListOf<String>()
        val recordingDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql.add(args[0] as String)
            }
            null
        } as SupportSQLiteDatabase

        StaveDatabase.MIGRATION_9_10.migrate(recordingDb)

        assertTrue(
            "Deve ricreare la tabella virtuale tracks_fts con colonne TEXT NOT NULL e content=`tracks`",
            executedSql.contains(
                "CREATE VIRTUAL TABLE IF NOT EXISTS `tracks_fts` USING FTS4(`title` TEXT NOT NULL, `artist` TEXT NOT NULL, `album` TEXT NOT NULL, content=`tracks`)"
            )
        )
        assertTrue(executedSql.any { it.contains("room_fts_content_sync_tracks_fts_BEFORE_UPDATE") && it.startsWith("CREATE TRIGGER") })
        assertTrue(executedSql.any { it.contains("room_fts_content_sync_tracks_fts_BEFORE_DELETE") && it.startsWith("CREATE TRIGGER") })
        assertTrue(executedSql.any { it.contains("room_fts_content_sync_tracks_fts_AFTER_UPDATE") && it.startsWith("CREATE TRIGGER") })
        assertTrue(executedSql.any { it.contains("room_fts_content_sync_tracks_fts_AFTER_INSERT") && it.startsWith("CREATE TRIGGER") })
        assertEquals(
            "INSERT INTO `tracks_fts`(`tracks_fts`) VALUES('rebuild')",
            executedSql.last()
        )
    }

    private class FakeStaveDatabase(
        val namespace: String,
        val dbName: String,
    ) : StaveDatabase() {
        override fun createInvalidationTracker(): InvalidationTracker =
            InvalidationTracker(this, emptyMap(), emptyMap(), "tracks")
        override fun clearAllTables() = Unit
        override fun libraryDao(): LibraryDao = throw UnsupportedOperationException()
        override fun trackDao(): TrackDao = throw UnsupportedOperationException()
        override fun playlistDao(): PlaylistDao = throw UnsupportedOperationException()
        override fun albumDao(): AlbumDao = throw UnsupportedOperationException()
        override fun artistDao(): ArtistDao = throw UnsupportedOperationException()
        override fun historyDao(): HistoryDao = throw UnsupportedOperationException()
        override fun searchHistoryDao(): SearchHistoryDao = throw UnsupportedOperationException()
        override fun listeningDao(): ListeningDao = throw UnsupportedOperationException()
        override fun deletedEntityDao(): DeletedEntityDao = throw UnsupportedOperationException()
        override fun dailyMixDao(): DailyMixDao = throw UnsupportedOperationException()
    }
}
