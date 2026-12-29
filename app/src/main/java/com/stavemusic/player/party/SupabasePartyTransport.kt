package com.stavemusic.player.party

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.stavemusic.player.diagnostics.AppDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Interfaccia astratta del trasporto realtime per consentire test JVM deterministici
 * senza aprire socket di rete reali.
 */
interface PartyTransport {
    fun connect()
    fun sendBroadcast(event: String, payload: JsonObject): Boolean
    fun updateBackgroundMode(isBackground: Boolean)
    fun disconnect(code: Int = 1000, reason: String = "bye")
}

interface PartyTransportListener {
    fun onChannelJoined()
    fun onBroadcast(event: String, payload: JsonObject)
    fun onPresenceDiff(joinedIds: Set<String>, leftIds: Set<String>, hostLeft: Boolean)
    fun onDisconnected(code: Int, reason: String, expected: Boolean)
    fun onError(message: String, fatal: Boolean)
}

/**
 * Trasporto WebSocket su Supabase Realtime Broadcast + Presence usando il protocollo
 * Phoenix Channels v1 direttamente sopra OkHttp (zero dipendenze Gradle aggiuntive).
 *
 * Invarianti:
 * - Nessun audio transita dal relay: solo JSON di controllo e sync NTP.
 * - Chiavi e token (`apikey`, `access_token`, `token`, `Bearer`, `sig`) vengono sempre redatti nei log/errori.
 * - Ping adattivo C-DRX (120s Wi-Fi / 75s Cellulare) + heartbeat Phoenix 25s foreground / 45s background.
 */
class SupabasePartyTransport(
    private val scope: CoroutineScope,
    private val relayConfig: PartyRelayConfig,
    private val roomCode: String,
    private val participantId: String,
    private val displayName: String,
    private val isHost: Boolean,
    private val isOnWifi: () -> Boolean,
    private val listener: PartyTransportListener,
    private val allowInsecureLoopbackForTesting: Boolean = false,
    private val webSocketFactoryProvider: (isWifi: Boolean) -> WebSocket.Factory = ::defaultWebSocketFactory,
) : PartyTransport {

    private val topic = "realtime:stave-party-$roomCode"
    private val refCounter = AtomicLong(1L)
    private val connectionGeneration = AtomicLong(0L)
    private val closedByClient = AtomicBoolean(false)
    private val joined = AtomicBoolean(false)
    @Volatile private var activeSocket: WebSocket? = null
    @Volatile private var activeJoinRef: String? = null
    @Volatile private var heartbeatIntervalMs: Long = FOREGROUND_HEARTBEAT_INTERVAL_MS
    private var heartbeatJob: Job? = null

    private inline fun notifyListener(op: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            val safeMsg = redactSecrets(t.message ?: t.javaClass.simpleName)
            AppDiagnostics.log("party", "Transport listener $op failed: $safeMsg")
        }
    }

    override fun connect() {
        val connGeneration = connectionGeneration.incrementAndGet()
        closedByClient.set(false)
        joined.set(false)
        val wsUrl = try {
            relayConfig.buildRealtimeWebSocketUrl(allowInsecureLoopbackForTesting)
        } catch (error: IllegalArgumentException) {
            notifyListener("onError") {
                listener.onError(redactSecrets(error.message ?: "Configurazione relay non valida."), fatal = true)
            }
            return
        }
        val request = Request.Builder().url(wsUrl).build()
        val factory = webSocketFactoryProvider(isOnWifi())
        val socket = factory.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (connGeneration != connectionGeneration.get() || closedByClient.get()) return
                activeSocket = webSocket
                val joinRef = nextRef()
                activeJoinRef = joinRef
                val joinFrame = JsonObject().apply {
                    addProperty("topic", topic)
                    addProperty("event", "phx_join")
                    add("payload", JsonObject().apply {
                        add("config", JsonObject().apply {
                            add("broadcast", JsonObject().apply {
                                addProperty("self", false)
                                addProperty("ack", false)
                            })
                            add("presence", JsonObject().apply {
                                addProperty("enabled", true)
                                addProperty("key", participantId)
                            })
                            addProperty("private", false)
                        })
                        if (relayConfig.anonKey.startsWith("eyJ")) {
                            addProperty("access_token", relayConfig.anonKey)
                        }
                    })
                    addProperty("ref", joinRef)
                    addProperty("join_ref", joinRef)
                }
                webSocket.send(joinFrame.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (connGeneration != connectionGeneration.get() || closedByClient.get()) return
                activeSocket = webSocket
                handleFrame(webSocket, connGeneration, text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (connGeneration != connectionGeneration.get()) return
                stopHeartbeat()
                activeSocket = null
                joined.set(false)
                val expected = closedByClient.get()
                notifyListener("onDisconnected") {
                    listener.onDisconnected(code, redactSecrets(reason), expected)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (connGeneration != connectionGeneration.get()) return
                stopHeartbeat()
                activeSocket = null
                joined.set(false)
                if (closedByClient.get()) return
                val statusHint = response?.code?.let { "HTTP $it" }.orEmpty()
                val safeMsg = redactSecrets(t.message ?: statusHint.ifBlank { "Errore di connessione al relay Party." })
                AppDiagnostics.log("party", "Relay WS failure (${relayConfig.redactedEndpoint(allowInsecureLoopbackForTesting)}): $safeMsg")
                val isFatal = response?.code == 401 || response?.code == 403
                if (isFatal) {
                    notifyListener("onError") {
                        listener.onError(safeMsg, fatal = true)
                    }
                } else {
                    notifyListener("onDisconnected") {
                        listener.onDisconnected(response?.code ?: -1, safeMsg, expected = false)
                    }
                }
            }
        })
        if (connGeneration == connectionGeneration.get()) {
            activeSocket = socket
        }
    }

    override fun sendBroadcast(event: String, payload: JsonObject): Boolean {
        val socket = activeSocket ?: return false
        if (!joined.get() || closedByClient.get()) return false
        val frame = JsonObject().apply {
            addProperty("topic", topic)
            addProperty("event", "broadcast")
            add("payload", JsonObject().apply {
                addProperty("type", "broadcast")
                addProperty("event", event)
                add("payload", payload)
            })
            addProperty("ref", nextRef())
        }
        return socket.send(frame.toString())
    }

    override fun updateBackgroundMode(isBackground: Boolean) {
        heartbeatIntervalMs = if (isBackground) {
            BACKGROUND_HEARTBEAT_INTERVAL_MS
        } else {
            FOREGROUND_HEARTBEAT_INTERVAL_MS
        }
    }

    override fun disconnect(code: Int, reason: String) {
        closedByClient.set(true)
        joined.set(false)
        stopHeartbeat()
        val socket = activeSocket
        activeSocket = null
        socket?.let {
            runCatching {
                val leaveFrame = JsonObject().apply {
                    addProperty("topic", topic)
                    addProperty("event", "phx_leave")
                    add("payload", JsonObject())
                    addProperty("ref", nextRef())
                }
                it.send(leaveFrame.toString())
            }
            runCatching { it.close(code, reason) }
        }
    }

    private fun handleFrame(webSocket: WebSocket, connGeneration: Long, text: String) {
        val root = try {
            JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject ?: return
        } catch (_: Exception) {
            return
        }
        val event = root.get("event")?.takeIf { it.isJsonPrimitive }?.asString ?: return
        val frameTopic = root.get("topic")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        val payload = root.get("payload")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        val ref = root.get("ref")?.takeIf { it.isJsonPrimitive }?.asString

        when (event) {
            "phx_reply" -> {
                if (frameTopic != topic) return
                if (ref != null && ref == activeJoinRef) {
                    val status = payload.get("status")?.takeIf { it.isJsonPrimitive }?.asString
                    if (status == "ok") {
                        joined.set(true)
                        sendPresenceTrack(webSocket)
                        startHeartbeat(webSocket, connGeneration)
                        notifyListener("onChannelJoined") {
                            listener.onChannelJoined()
                        }
                    } else {
                        val reason = redactSecrets(
                            payload.get("response")?.toString() ?: "Accesso al canale Party rifiutato dal relay."
                        )
                        notifyListener("onError") {
                            listener.onError(reason, fatal = true)
                        }
                        disconnect(1000, "join_rejected")
                    }
                }
            }

            "broadcast" -> {
                if (frameTopic != topic) return
                val broadcastEvent = payload.get("event")?.takeIf { it.isJsonPrimitive }?.asString ?: return
                val innerPayload = payload.get("payload")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
                notifyListener("onBroadcast") {
                    listener.onBroadcast(broadcastEvent, innerPayload)
                }
            }

            "presence_diff" -> {
                if (frameTopic != topic) return
                val joinsObj = payload.get("joins")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
                val leavesObj = payload.get("leaves")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
                val joinedIds = joinsObj.keySet().toSet()
                val realLeaves = leavesObj.keySet().filterNot { it in joinedIds }.toSet()
                val hostLeft = realLeaves.any { key -> metasContainsHost(leavesObj.get(key)) }
                if (joinedIds.isNotEmpty() || realLeaves.isNotEmpty()) {
                    notifyListener("onPresenceDiff") {
                        listener.onPresenceDiff(joinedIds, realLeaves, hostLeft)
                    }
                }
            }

            "phx_close", "phx_error" -> {
                if (frameTopic != topic) return
                stopHeartbeat()
                joined.set(false)
                val safeMsg = redactSecrets(payload.toString().take(160))
                if (event == "phx_error") {
                    AppDiagnostics.log("party", "Relay phx_error (${relayConfig.redactedEndpoint(allowInsecureLoopbackForTesting)}): $safeMsg")
                }
                notifyListener("onDisconnected") {
                    listener.onDisconnected(1006, safeMsg, expected = closedByClient.get())
                }
            }
        }
    }

    private fun sendPresenceTrack(webSocket: WebSocket) {
        val frame = JsonObject().apply {
            addProperty("topic", topic)
            addProperty("event", "presence")
            add("payload", JsonObject().apply {
                addProperty("type", "presence")
                addProperty("event", "track")
                add("payload", JsonObject().apply {
                    addProperty("participantId", participantId)
                    addProperty("name", displayName)
                    addProperty("isHost", isHost)
                })
            })
            addProperty("ref", nextRef())
        }
        webSocket.send(frame.toString())
    }

    private fun startHeartbeat(webSocket: WebSocket, connGeneration: Long) {
        stopHeartbeat()
        heartbeatJob = scope.launch(Dispatchers.IO) {
            while (isActive && !closedByClient.get() && connGeneration == connectionGeneration.get()) {
                delay(heartbeatIntervalMs)
                if (closedByClient.get() || connGeneration != connectionGeneration.get()) break
                val heartbeat = JsonObject().apply {
                    addProperty("topic", "phoenix")
                    addProperty("event", "heartbeat")
                    add("payload", JsonObject())
                    addProperty("ref", nextRef())
                }
                if (!webSocket.send(heartbeat.toString())) break
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun metasContainsHost(entry: JsonElement?): Boolean {
        if (entry == null || !entry.isJsonObject) return false
        val metas = entry.asJsonObject.get("metas")?.takeIf { it.isJsonArray }?.asJsonArray ?: return false
        return metas.any { metaEl ->
            val meta = metaEl.takeIf { it.isJsonObject }?.asJsonObject ?: return@any false
            val flag = meta.get("isHost") ?: return@any false
            flag.isJsonPrimitive && flag.asJsonPrimitive.isBoolean && flag.asJsonPrimitive.asBoolean
        }
    }

    private fun nextRef(): String = refCounter.getAndIncrement().toString()

    companion object {
        const val FOREGROUND_HEARTBEAT_INTERVAL_MS = 25_000L
        const val BACKGROUND_HEARTBEAT_INTERVAL_MS = 25_000L
        const val WIFI_PING_INTERVAL_SECONDS = 120L
        const val CELLULAR_PING_INTERVAL_SECONDS = 75L

        private val baseOkHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }

        private val wifiOkHttpClient: OkHttpClient by lazy {
            baseOkHttpClient.newBuilder()
                .pingInterval(WIFI_PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
                .build()
        }

        private val cellularOkHttpClient: OkHttpClient by lazy {
            baseOkHttpClient.newBuilder()
                .pingInterval(CELLULAR_PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
                .build()
        }

        fun defaultWebSocketFactory(isWifi: Boolean): WebSocket.Factory =
            if (isWifi) wifiOkHttpClient else cellularOkHttpClient

        private val secretPatterns = listOf(
            Regex("""(?i)(apikey=)[^&\s"']+"""),
            Regex("""(?i)(access_token=)[^&\s"']+"""),
            Regex("""(?i)(token=)[^&\s"']+"""),
            Regex("""(?i)(sig=)[^&\s"']+"""),
            Regex("""(?i)(lsig=)[^&\s"']+"""),
            Regex("""(?i)(Bearer\s+)\S+"""),
            Regex("""(?i)("access_token"\s*:\s*")[^"]+(")"""),
            Regex("""(?i)("apikey"\s*:\s*")[^"]+(")"""),
        )

        fun redactSecrets(raw: String): String {
            var sanitized = raw
            for (pattern in secretPatterns) {
                sanitized = pattern.replace(sanitized) { match ->
                    if (match.groupValues.size >= 3 && match.groupValues[2].isNotEmpty()) {
                        "${match.groupValues[1]}[REDACTED]${match.groupValues[2]}"
                    } else {
                        "${match.groupValues[1]}[REDACTED]"
                    }
                }
            }
            return sanitized
        }
    }
}
