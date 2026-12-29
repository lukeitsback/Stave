package com.stavemusic.player.party

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupabasePartyTransportTest {

    private class FakeWebSocket(
        private val originalRequest: Request
    ) : WebSocket {
        val sentMessages = mutableListOf<String>()
        var closedCode: Int? = null
        var closedReason: String? = null
        var cancelled = false

        override fun request(): Request = originalRequest
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean {
            sentMessages.add(text)
            return true
        }
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean {
            closedCode = code
            closedReason = reason
            return true
        }
        override fun cancel() { cancelled = true }
    }

    private fun fakeResponse(request: Request): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(101)
        .message("Switching Protocols")
        .build()

    @Test
    fun relayConfig_normalizesHttpsAndRejectsInsecureUrls() {
        val config = PartyRelayConfig(
            supabaseUrl = "https://demo-project.supabase.co/",
            anonKey = "pub_anon_test_value"
        )
        val wsUrl = config.buildRealtimeWebSocketUrl()
        assertEquals(
            "wss://demo-project.supabase.co/realtime/v1/websocket?apikey=pub_anon_test_value&vsn=1.0.0",
            wsUrl
        )
        assertEquals("wss://demo-project.supabase.co/realtime/v1/websocket", config.redactedEndpoint())

        val insecure = PartyRelayConfig("http://evil.example.com", "key")
        val failed = runCatching { insecure.buildRealtimeWebSocketUrl() }
        assertTrue(failed.isFailure)

        val wsInsecure = PartyRelayConfig("ws://evil.example.com", "key")
        assertTrue(runCatching { wsInsecure.buildRealtimeWebSocketUrl() }.isFailure)

        val loopbackAllowed = PartyRelayConfig("http://127.0.0.1:54321", "key")
        assertTrue(loopbackAllowed.buildRealtimeWebSocketUrl(allowInsecureLoopbackForTesting = true).startsWith("ws://127.0.0.1:54321/"))
    }

    @Test
    fun redactSecrets_stripsKeysAndTokens() {
        val raw = "Failed wss://x.supabase.co/realtime/v1/websocket?apikey=SECRET123&vsn=1.0.0 " +
            "Bearer abc.def.ghi access_token=TOK999 sig=SIG456 {\"apikey\":\"JSONKEY\"}"
        val redacted = SupabasePartyTransport.redactSecrets(raw)
        assertFalse(redacted.contains("SECRET123"))
        assertFalse(redacted.contains("abc.def.ghi"))
        assertFalse(redacted.contains("TOK999"))
        assertFalse(redacted.contains("SIG456"))
        assertFalse(redacted.contains("JSONKEY"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun phoenixLifecycle_joinBroadcastPresenceAndReject() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var capturedSocket: FakeWebSocket? = null
        var capturedListener: WebSocketListener? = null

        var channelJoined = false
        val receivedBroadcasts = mutableListOf<Pair<String, JsonObject>>()
        var lastPresence: Triple<Set<String>, Set<String>, Boolean>? = null
        var fatalError: String? = null

        val config = PartyRelayConfig("https://demo.supabase.co", "anon_demo_key_123")
        val transport = SupabasePartyTransport(
            scope = scope,
            relayConfig = config,
            roomCode = "ABC234",
            participantId = "guest_1",
            displayName = "Marco",
            isHost = false,
            isOnWifi = { true },
            listener = object : PartyTransportListener {
                override fun onChannelJoined() { channelJoined = true }
                override fun onBroadcast(event: String, payload: JsonObject) {
                    receivedBroadcasts.add(event to payload)
                }
                override fun onPresenceDiff(joinedIds: Set<String>, leftIds: Set<String>, hostLeft: Boolean) {
                    lastPresence = Triple(joinedIds, leftIds, hostLeft)
                }
                override fun onDisconnected(code: Int, reason: String, expected: Boolean) {}
                override fun onError(message: String, fatal: Boolean) {
                    if (fatal) fatalError = message
                }
            },
            webSocketFactoryProvider = {
                WebSocket.Factory { request, listener ->
                    val ws = FakeWebSocket(request)
                    capturedSocket = ws
                    capturedListener = listener
                    ws
                }
            }
        )

        transport.connect()
        val ws = capturedSocket!!
        val wsListener = capturedListener!!
        wsListener.onOpen(ws, fakeResponse(ws.request()))

        // Verifica frame phx_join
        val joinFrame = JsonParser.parseString(ws.sentMessages.single()).asJsonObject
        assertEquals("realtime:stave-party-ABC234", joinFrame.get("topic").asString)
        assertEquals("phx_join", joinFrame.get("event").asString)
        val cfg = joinFrame.getAsJsonObject("payload").getAsJsonObject("config")
        assertFalse(cfg.getAsJsonObject("broadcast").get("self").asBoolean)
        assertTrue(cfg.getAsJsonObject("presence").get("enabled").asBoolean)
        assertEquals("guest_1", cfg.getAsJsonObject("presence").get("key").asString)
        assertFalse(cfg.get("private").asBoolean)
        assertFalse(joinFrame.getAsJsonObject("payload").has("access_token"))

        // Prima del join ok, sendBroadcast deve restituire false
        assertFalse(transport.sendBroadcast("guest_hello", JsonObject()))

        // Simula phx_reply ok
        val joinRef = joinFrame.get("ref").asString
        wsListener.onMessage(
            ws,
            """{"topic":"realtime:stave-party-ABC234","event":"phx_reply","ref":"$joinRef","payload":{"status":"ok","response":{}}}"""
        )
        assertTrue(channelJoined)
        assertEquals(2, ws.sentMessages.size) // phx_join + presence track
        val presenceTrack = JsonParser.parseString(ws.sentMessages[1]).asJsonObject
        assertEquals("presence", presenceTrack.get("event").asString)

        // Invia broadcast
        val pingPayload = JsonObject().apply { addProperty("clientSendMs", 1234L) }
        assertTrue(transport.sendBroadcast("party_ping", pingPayload))
        val sentBroadcast = JsonParser.parseString(ws.sentMessages[2]).asJsonObject
        assertEquals("broadcast", sentBroadcast.get("event").asString)
        assertEquals("party_ping", sentBroadcast.getAsJsonObject("payload").get("event").asString)

        // Riceve broadcast
        wsListener.onMessage(
            ws,
            """{"topic":"realtime:stave-party-ABC234","event":"broadcast","payload":{"type":"broadcast","event":"state","payload":{"roomCode":"ABC234","revision":2}}}"""
        )
        assertEquals(1, receivedBroadcasts.size)
        assertEquals("state", receivedBroadcasts.first().first)
        assertEquals("ABC234", receivedBroadcasts.first().second.get("roomCode").asString)

        // Riceve presence_diff con uscita dell'host
        wsListener.onMessage(
            ws,
            """{"topic":"realtime:stave-party-ABC234","event":"presence_diff","payload":{"joins":{},"leaves":{"host_1":{"metas":[{"isHost":true}]}}}}"""
        )
        assertEquals(Triple(emptySet<String>(), setOf("host_1"), true), lastPresence)

        // Verifica errore fatale su join rifiutato con redazione apikey
        var errListener: WebSocketListener? = null
        var errWs: FakeWebSocket? = null
        val rejectedTransport = SupabasePartyTransport(
            scope = scope,
            relayConfig = config,
            roomCode = "DEF567",
            participantId = "g2",
            displayName = "Elena",
            isHost = false,
            isOnWifi = { false },
            listener = object : PartyTransportListener {
                override fun onChannelJoined() {}
                override fun onBroadcast(event: String, payload: JsonObject) {}
                override fun onPresenceDiff(joinedIds: Set<String>, leftIds: Set<String>, hostLeft: Boolean) {}
                override fun onDisconnected(code: Int, reason: String, expected: Boolean) {}
                override fun onError(message: String, fatal: Boolean) {
                    if (fatal) fatalError = message
                }
            },
            webSocketFactoryProvider = {
                WebSocket.Factory { req, l ->
                    FakeWebSocket(req).also {
                        errWs = it
                        errListener = l
                    }
                }
            }
        )
        rejectedTransport.connect()
        errListener!!.onOpen(errWs!!, fakeResponse(errWs!!.request()))
        val errJoinRef = JsonParser.parseString(errWs!!.sentMessages.single()).asJsonObject.get("ref").asString
        errListener!!.onMessage(
            errWs!!,
            """{"topic":"realtime:stave-party-DEF567","event":"phx_reply","ref":"$errJoinRef","payload":{"status":"error","response":{"reason":"apikey=anon_demo_key_123 invalid"}}}"""
        )
        assertTrue(fatalError != null)
        assertFalse(fatalError!!.contains("anon_demo_key_123"))
        assertEquals(1000, errWs!!.closedCode)
    }

    @Test
    fun listenerExceptionInOnMessage_doesNotEscapeToOkHttp() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var capturedSocket: FakeWebSocket? = null
        var capturedListener: WebSocketListener? = null
        val config = PartyRelayConfig("https://demo.supabase.co", "anon_demo_key_123")

        val transport = SupabasePartyTransport(
            scope = scope,
            relayConfig = config,
            roomCode = "ABC234",
            participantId = "guest_1",
            displayName = "Luca",
            isHost = false,
            isOnWifi = { true },
            listener = object : PartyTransportListener {
                override fun onChannelJoined() {}
                override fun onBroadcast(event: String, payload: JsonObject) {
                    throw IllegalStateException("Player is accessed on the wrong thread")
                }
                override fun onPresenceDiff(joinedIds: Set<String>, leftIds: Set<String>, hostLeft: Boolean) {}
                override fun onDisconnected(code: Int, reason: String, expected: Boolean) {}
                override fun onError(message: String, fatal: Boolean) {}
            },
            webSocketFactoryProvider = {
                WebSocket.Factory { request, listener ->
                    FakeWebSocket(request).also {
                        capturedSocket = it
                        capturedListener = listener
                    }
                }
            }
        )

        transport.connect()
        val ws = capturedSocket!!
        val wsListener = capturedListener!!
        wsListener.onOpen(ws, fakeResponse(ws.request()))

        // Must swallow listener exceptions so OkHttp does not failWebSocket() and drop the connection.
        wsListener.onMessage(
            ws,
            """{"topic":"realtime:stave-party-ABC234","event":"broadcast","payload":{"type":"broadcast","event":"state","payload":{"roomCode":"ABC234","revision":1}}}"""
        )
        assertFalse(ws.cancelled)
        assertEquals(null, ws.closedCode)
    }

    @Test
    fun synchronousOnOpenInsideNewWebSocket_stillSendsPhxJoin() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var capturedSocket: FakeWebSocket? = null
        val config = PartyRelayConfig("https://demo.supabase.co", "anon_demo_key_123")

        val transport = SupabasePartyTransport(
            scope = scope,
            relayConfig = config,
            roomCode = "XYZ789",
            participantId = "guest_sync",
            displayName = "Luca",
            isHost = false,
            isOnWifi = { true },
            listener = object : PartyTransportListener {
                override fun onChannelJoined() {}
                override fun onBroadcast(event: String, payload: JsonObject) {}
                override fun onPresenceDiff(joinedIds: Set<String>, leftIds: Set<String>, hostLeft: Boolean) {}
                override fun onDisconnected(code: Int, reason: String, expected: Boolean) {}
                override fun onError(message: String, fatal: Boolean) {}
            },
            webSocketFactoryProvider = {
                WebSocket.Factory { request, listener ->
                    val ws = FakeWebSocket(request)
                    capturedSocket = ws
                    // Fire onOpen synchronously before returning ws from newWebSocket().
                    listener.onOpen(ws, fakeResponse(request))
                    ws
                }
            }
        )

        transport.connect()
        val ws = capturedSocket!!
        assertEquals("phx_join must be sent even when onOpen fires synchronously", 1, ws.sentMessages.size)
        val joinFrame = JsonParser.parseString(ws.sentMessages.single()).asJsonObject
        assertEquals("phx_join", joinFrame.get("event").asString)
        assertEquals("realtime:stave-party-XYZ789", joinFrame.get("topic").asString)
    }
}
