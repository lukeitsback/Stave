package com.stavemusic.player.data

import androidx.sqlite.db.SupportSQLiteDatabase
import com.stavemusic.player.util.appGson
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * Contratto strutturale su Room Migrations (v1 -> v10), schema esportato FTS4 (`10.json`)
 * e sanitizzazione query FTS4 `MATCH`.
 */
class RoomMigrationAndFtsContractTest {

    @Test
    fun allMigrationsFormUnbrokenChainFromVersion1To10AndExecuteValidSql() {
        val migrations = StaveDatabase.ALL_MIGRATIONS
        assertEquals(9, migrations.size)

        for (i in migrations.indices) {
            val expectedStart = i + 1
            val expectedEnd = i + 2
            val migration = migrations[i]
            assertEquals(expectedStart, migration.startVersion)
            assertEquals(expectedEnd, migration.endVersion)

            val statements = mutableListOf<String>()
            val dbProxy = Proxy.newProxyInstance(
                SupportSQLiteDatabase::class.java.classLoader,
                arrayOf(SupportSQLiteDatabase::class.java),
            ) { _, method, args ->
                if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                    statements.add((args[0] as String).trim())
                }
                null
            } as SupportSQLiteDatabase

            migration.migrate(dbProxy)
            if (expectedStart >= 2) {
                assertTrue(
                    "Migration ${expectedStart}->${expectedEnd} must emit at least one SQL statement",
                    statements.isNotEmpty()
                )
            }
            assertTrue(
                "Migration ${expectedStart}->${expectedEnd} emitted blank SQL",
                statements.none { it.isBlank() }
            )
        }
    }

    @Test
    fun migration9To10MatchesExportedRoomSchema10JsonForFts4AndTriggers() {
        val schemaFile = locateSchema10Json()
        val root = appGson.fromJson(schemaFile.readText(), JsonObject::class.java)
        val entities = root.getAsJsonObject("database").getAsJsonArray("entities")
        val ftsEntity = entities
            .map { it.asJsonObject }
            .first { it.get("tableName").asString == "tracks_fts" }

        val expectedCreateSql = ftsEntity.get("createSql").asString
            .replace("\${TABLE_NAME}", "tracks_fts")
        val expectedTriggers = ftsEntity.getAsJsonArray("contentSyncTriggers")
            .map { it.asString }

        assertEquals(4, expectedTriggers.size)

        val executedSql = mutableListOf<String>()
        val dbProxy = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql.add(args[0] as String)
            }
            null
        } as SupportSQLiteDatabase

        StaveDatabase.MIGRATION_9_10.migrate(dbProxy)

        assertTrue(
            "MIGRATION_9_10 must execute exact tracks_fts DDL from 10.json",
            executedSql.contains(expectedCreateSql)
        )
        expectedTriggers.forEach { triggerSql ->
            assertTrue(
                "MIGRATION_9_10 missing exact contentSyncTrigger: $triggerSql",
                executedSql.contains(triggerSql)
            )
        }
        assertEquals(
            "INSERT INTO `tracks_fts`(`tracks_fts`) VALUES('rebuild')",
            executedSql.last()
        )
    }

    @Test
    fun sanitizeForFts4MatchNeutralizesOperatorsAndSqlInjectionPayloads() {
        val adversarialInputs = listOf(
            "title:hack OR 1=1; DROP TABLE tracks;--",
            "\"unbalanced quote (group ^caret *",
            "NOT NEAR/5 AND",
            "blink-182 // what's my age again?",
            "***:::\"\"\"^^^((()))",
        )

        adversarialInputs.forEach { input ->
            val sanitized = FtsQuerySanitizer.sanitizeForFts4Match(input)
            val quoteCount = sanitized.count { it == '"' }
            assertEquals("Quotes must always be balanced for: $input", 0, quoteCount % 2)
            assertFalse("Unquoted colon operator left in: $sanitized", sanitized.contains(" :"))
        }

        assertEquals("\"blink*\" \"182*\" \"what*\" \"s*\"", FtsQuerySanitizer.sanitizeForFts4Match("blink-182 what's"))
        assertEquals("", FtsQuerySanitizer.sanitizeForFts4Match("***:::\"\"\"^^^((()))"))
    }

    private fun locateSchema10Json(): File {
        val candidates = listOf(
            File("app/schemas/com.stavemusic.player.data.StaveDatabase/10.json"),
            File("schemas/com.stavemusic.player.data.StaveDatabase/10.json"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Unable to locate Room schema 10.json in ${candidates.map { it.absolutePath }}")
    }
}
