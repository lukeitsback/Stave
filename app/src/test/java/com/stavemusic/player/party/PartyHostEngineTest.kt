package com.stavemusic.player.party

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.stavemusic.player.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyHostEngineTest {

    private fun trackJson(id: String, title: String, artist: String = "Artist", durationSec: Int = 180): JsonObject =
        PartyHostEngine.trackToJson(Track(id = id, title = title, artist = artist, durationSeconds = durationSec))

    @Test
    fun roomCode_hasExpectedLengthAndAllowedAlphabet() {
        repeat(20) {
            val code = PartyHostEngine.generateRoomCode()
            assertEquals(PartyHostEngine.ROOM_CODE_LENGTH, code.length)
            assertTrue("Codice non valido: $code", code.all { it in PartyHostEngine.ROOM_CODE_ALPHABET })
        }
        assertEquals("ABC234", PartyHostEngine.sanitizeRoomCode(" a0b1c-i2o34 extra "))
    }

    @Test
    fun zeroTrustDefault_blocksGuestMutationsUntilHostEnablesControls() {
        var now = 10_000L
        var nextId = 1
        val engine = PartyHostEngine(
            roomCode = "ABC234",
            hostId = "host_1",
            hostDisplayName = "Luca",
            clockMs = { now },
            itemIdGenerator = { "item_${nextId++}" }
        )

        val afterGuest = engine.registerGuest("guest_1", "Marco")
        assertFalse(afterGuest.allowGuestControls)
        assertEquals(2, afterGuest.participants.size)
        assertEquals("host_1", afterGuest.participants.first().id)

        // Ospite bloccato finché allowGuestControls == false
        assertNull(
            engine.handleCommand("guest_1", "add_track", JsonObject().apply { add("track", trackJson("t1", "Song 1")) })
        )
        assertNull(engine.handleCommand("guest_1", "play_pause", JsonObject().apply { addProperty("isPlaying", true) }))
        assertNull(engine.handleCommand("guest_1", "next", JsonObject()))
        assertNull(engine.handleCommand("guest_1", "remove_track", JsonObject().apply { addProperty("queueItemId", "item_1") }))
        assertNull(engine.handleCommand("guest_1", "move_track", JsonObject().apply {
            addProperty("queueItemId", "item_1")
            addProperty("toIndex", 0)
        }))
        assertNull(
            engine.handleCommand("guest_1", "set_permissions", JsonObject().apply { addProperty("allowGuestControls", true) })
        )
        // Host rifiuta anche valori non strettamente booleani
        val stillFalse = engine.handleCommand("host_1", "set_permissions", JsonObject().apply {
            addProperty("allowGuestControls", "true")
        })
        assertNotNull(stillFalse)
        assertFalse(stillFalse!!.allowGuestControls)

        // Host abilita controlli ospiti
        val enabled = engine.handleCommand("host_1", "set_permissions", JsonObject().apply {
            addProperty("allowGuestControls", true)
        })
        assertNotNull(enabled)
        assertTrue(enabled!!.allowGuestControls)

        // Ospite ora può aggiungere e controllare playback, ma non può cambiare permessi né usare host_set_current
        val added = engine.handleCommand("guest_1", "add_track", JsonObject().apply {
            add("track", trackJson("t1", "Song 1"))
        })
        assertNotNull(added)
        assertEquals(1, added!!.queue.size)
        assertEquals("item_1", added.currentQueueItemId)
        assertTrue(added.isPlaying)

        assertNull(
            engine.handleCommand("guest_1", "set_permissions", JsonObject().apply { addProperty("allowGuestControls", false) })
        )
        assertNull(
            engine.handleCommand("guest_1", "host_set_current", JsonObject().apply { add("track", trackJson("t2", "Song 2")) })
        )
    }

    @Test
    fun queueOperations_removeAdvances_moveWorks_andCapsEnforced() {
        var now = 20_000L
        var nextId = 1
        val engine = PartyHostEngine(
            roomCode = "XYZ789",
            hostId = "host_1",
            hostDisplayName = "Luca",
            clockMs = { now },
            itemIdGenerator = { "q${nextId++}" }
        )

        // Batch import capped at MAX_IMPORT_BATCH (50)
        val arr = JsonArray()
        repeat(65) { idx -> arr.add(trackJson("track_$idx", "Title $idx")) }
        val imported = engine.handleCommand("host_1", "import_playlist", JsonObject().apply { add("tracks", arr) })
        assertNotNull(imported)
        assertEquals(PartyHostEngine.MAX_IMPORT_BATCH, imported!!.queue.size)
        assertEquals("q1", imported.currentQueueItemId)

        // move_track by targetQueueItemId (placeAfter = true)
        val movedAfter = engine.handleCommand("host_1", "move_track", JsonObject().apply {
            addProperty("queueItemId", "q1")
            addProperty("targetQueueItemId", "q3")
            addProperty("placeAfter", true)
        })
        assertNotNull(movedAfter)
        assertEquals(listOf("q2", "q3", "q1"), movedAfter!!.queue.take(3).map { it.queueItemId })

        // move_track by toIndex
        val movedIndex = engine.handleCommand("host_1", "move_track", JsonObject().apply {
            addProperty("queueItemId", "q1")
            addProperty("toIndex", 0)
        })
        assertNotNull(movedIndex)
        assertEquals("q1", movedIndex!!.queue.first().queueItemId)

        // remove_track sul brano corrente avanza al successivo
        val removed = engine.handleCommand("host_1", "remove_track", JsonObject().apply {
            addProperty("queueItemId", "q1")
        })
        assertNotNull(removed)
        assertEquals("q2", removed!!.currentQueueItemId)
        assertEquals(49, removed.queue.size)
        assertTrue(removed.revision > imported.revision)

        // Queue cap a 500
        repeat(460) { idx ->
            engine.handleCommand("host_1", "add_track", JsonObject().apply {
                add("track", trackJson("extra_$idx", "Extra $idx"))
            })
        }
        assertEquals(PartyHostEngine.MAX_QUEUE_SIZE, engine.snapshot().queue.size)
    }

    @Test
    fun pingAndSanitization_returnValidResponsesAndClampFields() {
        var now = 50_000L
        val engine = PartyHostEngine(
            roomCode = "QWE234",
            hostId = "host_1",
            hostDisplayName = "  Luca  ",
            clockMs = { now }
        )

        val pong = engine.handlePing("guest_7", 49_950L)
        assertEquals("guest_7", pong.get("toId").asString)
        assertEquals("host_1", pong.get("hostId").asString)
        assertEquals(49_950L, pong.get("clientSendMs").asLong)
        assertEquals(50_000L, pong.get("serverRecvAtMs").asLong)
        assertEquals(50_000L, pong.get("serverSentAtMs").asLong)

        val longTitle = "A".repeat(300)
        val sanitized = PartyHostEngine.sanitizeTrack(JsonObject().apply {
            addProperty("id", "  id_1  ")
            addProperty("title", longTitle)
            addProperty("artist", "   ")
            addProperty("duration", "3:45")
        })
        assertNotNull(sanitized)
        assertEquals("id_1", sanitized!!.id)
        assertEquals(240, sanitized.title.length)
        assertEquals("Artista sconosciuto", sanitized.artist)
        assertEquals(225, sanitized.durationSeconds)

        // Impossibile sovrascrivere o rimuovere host
        assertNull(engine.removeParticipant("host_1"))
        val snapshot = engine.registerGuest("host_1", "Attacker")
        assertTrue(snapshot.participants.single { it.id == "host_1" }.isHost)
        assertEquals("Luca", snapshot.participants.single { it.id == "host_1" }.name)
    }
}
