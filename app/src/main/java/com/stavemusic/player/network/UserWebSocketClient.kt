package com.stavemusic.player.network

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.util.appGson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.random.Random

/**
 * UserWebSocketClient: Gestisce la connessione WebSocket persistente verso `/api/user/ws`
 * per la ricezione in tempo reale (< 100ms) delle mutazioni della libreria utente (Delta Sync Push).
 *
 * Supporta:
 * - Riconnessione esponenziale automatica con jitter (1s .. 30s)
 * - Heartbeat e rilevamento caduta connessione
 * - Filtraggio e dispatch dei frame `DELTA_UPDATE`
 */
class UserWebSocketClient(
    private val scope: CoroutineScope,
    private val context: android.content.Context? = null
) {
    companion object {
        private const val TAG = "UserWebSocketClient"
        internal const val MIN_RECONNECT_DELAY_MS = 1000L
        internal const val MAX_RECONNECT_DELAY_MS = 30000L
        // C-DRX Adaptive Ping: 120s su Wi-Fi, 75s su Rete Mobile per consentire RRC_IDLE / C-DRX sleep
        const val PING_WIFI_SECONDS = 120L
        const val PING_CELLULAR_SECONDS = 75L

        /**
         * Backoff esponenziale con full jitter `[minDelay/2 .. expCap]` per evitare
         * reconnessioni sincronizzate (thundering herd) dopo un'interruzione di rete.
         */
        internal fun computeReconnectDelayMs(
            attempt: Int,
            randomFraction: Double = Random.nextDouble()
        ): Long {
            val safeAttempt = attempt.coerceIn(0, 6)
            val expCap = min(MIN_RECONNECT_DELAY_MS * (1L shl safeAttempt), MAX_RECONNECT_DELAY_MS)
            val floorMs = MIN_RECONNECT_DELAY_MS / 2L
            val fraction = randomFraction.coerceIn(0.0, 1.0)
            return floorMs + ((expCap - floorMs) * fraction).toLong()
        }
    }

    private val gson = appGson
    private val mainHandler = Handler(Looper.getMainLooper())
    private val socketLock = Any()

    // Client OkHttp riutilizzati per transport (condividono pool & dispatcher di StaveHttpClient)
    private val wifiClient: OkHttpClient by lazy { buildClient(isCellular = false) }
    private val cellularClient: OkHttpClient by lazy { buildClient(isCellular = true) }

    private fun buildClient(isCellular: Boolean): OkHttpClient {
        val pingSec = if (isCellular) PING_CELLULAR_SECONDS else PING_WIFI_SECONDS
        return StaveHttpClient.newClientBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(pingSec * 2, TimeUnit.SECONDS)
            .pingInterval(pingSec, TimeUnit.SECONDS)
            .build()
    }

    @Volatile private var activeSocket: WebSocket? = null
    @Volatile private var pendingSocket: WebSocket? = null
    private val isExplicitlyClosed = AtomicBoolean(false)
    private val connectionGeneration = AtomicLong(0L)
    private var reconnectJob: Job? = null
    @Volatile private var reconnectAttempt = 0

    @Volatile private var currentBaseUrl: String? = null
    @Volatile private var currentAuthToken: String? = null
    @Volatile private var currentDeviceId: String? = null
    private var onConnectedListener: (() -> Unit)? = null
    private var onDeltaListener: ((DeltaPushFrame) -> Unit)? = null
    private var onErrorListener: ((String) -> Unit)? = null

    val isConnected: Boolean get() = activeSocket != null || pendingSocket != null
    val isOpen: Boolean get() = activeSocket != null

    fun connect(
        baseUrl: String,
        authToken: String,
        deviceId: String,
        onConnected: () -> Unit,
        onDeltaUpdate: (DeltaPushFrame) -> Unit,
        onError: (String) -> Unit
    ) {
        if (authToken.isBlank()) return
        currentBaseUrl = if (baseUrl.endsWith('/')) baseUrl else "$baseUrl/"
        currentAuthToken = authToken
        currentDeviceId = deviceId
        onConnectedListener = onConnected
        onDeltaListener = onDeltaUpdate
        onErrorListener = onError
        isExplicitlyClosed.set(false)
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectAttempt = 0
        openSocket()
    }

    private fun openSocket() {
        if (isExplicitlyClosed.get()) return
        val url = currentBaseUrl ?: return
        val freshToken = runCatching {
            com.stavemusic.player.account.AuthManager.authToken.value
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: currentAuthToken
        if (freshToken.isNullOrBlank()) return
        currentAuthToken = freshToken
        val deviceId = currentDeviceId ?: "android_device"

        val socketsToClose: List<WebSocket>
        val generation: Long
        synchronized(socketLock) {
            generation = connectionGeneration.incrementAndGet()
            socketsToClose = listOfNotNull(activeSocket, pendingSocket).distinct()
            activeSocket = null
            pendingSocket = null
        }
        socketsToClose.forEach { runCatching { it.close(1000, "Nuova connessione richiesta") } }

        val wsUrl = "${url}api/user/ws".toHttpUrl()
        // Su Android OkHttp invia gli header di upgrade nativamente (`Authorization`, `X-Device-Id`,
        // più `X-API-Key` gestito da `StaveHttpClient.staveHeadersInterceptor` solo in debug).
        // Evitiamo l'envelope `Sec-WebSocket-Protocol` (riservato ai browser) per non esporre JWT nei log proxy.
        val request = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $freshToken")
            .header("X-Device-Id", deviceId)
            .build()

        AppDiagnostics.log("user_ws", "Apertura connessione WebSocket verso $wsUrl (gen=$generation)")

        val isCellular = context?.let { com.stavemusic.player.playback.AdaptiveLoadControlBuilder.isCellularConnection(it) } ?: false
        val activeClient = if (isCellular) cellularClient else wifiClient
        val terminated = AtomicBoolean(false)
        val newSocket = activeClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val accepted = synchronized(socketLock) {
                    if (generation != connectionGeneration.get() || isExplicitlyClosed.get() || terminated.get()) {
                        false
                    } else {
                        activeSocket = webSocket
                        pendingSocket = null
                        true
                    }
                }
                if (!accepted) {
                    webSocket.close(1000, "Connessione obsoleta")
                    return
                }
                reconnectAttempt = 0
                AppDiagnostics.log("user_ws", "WebSocket connesso con successo")
                mainHandler.post { onConnectedListener?.invoke() }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (generation != connectionGeneration.get()) return
                runCatching {
                    val frame = gson.fromJson(text, DeltaPushFrame::class.java)
                    if (frame.type == "DELTA_UPDATE") {
                        AppDiagnostics.log("user_ws", "Ricevuto DELTA_UPDATE (rev ${frame.from_revision} -> ${frame.to_revision}, ${frame.events.size} eventi)")
                        mainHandler.post { onDeltaListener?.invoke(frame) }
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Formato frame WebSocket non riconosciuto", err)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                terminated.set(true)
                val isCurrent = synchronized(socketLock) {
                    if (generation != connectionGeneration.get()) {
                        false
                    } else {
                        if (activeSocket === webSocket) activeSocket = null
                        if (pendingSocket === webSocket) pendingSocket = null
                        true
                    }
                }
                if (!isCurrent) return
                val httpCode = response?.code
                AppDiagnostics.log("user_ws", "Errore WebSocket: ${t.message} (HTTP $httpCode)")
                mainHandler.post { onErrorListener?.invoke(t.message ?: "Connessione interrotta") }
                if (httpCode == 401 || httpCode == 403) {
                    val failedToken = currentAuthToken
                    scope.launch {
                        when (com.stavemusic.player.account.AuthManager.refreshSessionDetailed(failedToken)) {
                            is com.stavemusic.player.account.AuthManager.RefreshResult.Success -> {
                                AppDiagnostics.log("user_ws", "Token rinnovato dopo HTTP $httpCode, riconnessione WebSocket in corso")
                                scheduleReconnect()
                            }
                            is com.stavemusic.player.account.AuthManager.RefreshResult.Expired -> {
                                AppDiagnostics.log("user_ws", "Token definitivamente scaduto: arresto loop riconnessione WebSocket")
                            }
                            else -> {
                                scheduleReconnect()
                            }
                        }
                    }
                    return
                }
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                terminated.set(true)
                val isCurrent = synchronized(socketLock) {
                    if (generation != connectionGeneration.get()) {
                        false
                    } else {
                        if (activeSocket === webSocket) activeSocket = null
                        if (pendingSocket === webSocket) pendingSocket = null
                        true
                    }
                }
                if (!isCurrent) return
                AppDiagnostics.log("user_ws", "WebSocket chiuso ($code): $reason")
                if (!isExplicitlyClosed.get() && code != 1000) {
                    scheduleReconnect()
                }
            }
        })

        val shouldCloseNewSocket = synchronized(socketLock) {
            if (generation != connectionGeneration.get() || isExplicitlyClosed.get() || terminated.get()) {
                true
            } else {
                if (activeSocket == null) {
                    pendingSocket = newSocket
                }
                false
            }
        }
        if (shouldCloseNewSocket) {
            runCatching { newSocket.close(1000, "Connessione superata") }
        }
    }

    private fun scheduleReconnect() {
        if (isExplicitlyClosed.get()) return
        reconnectJob?.cancel()
        val attempt = reconnectAttempt++
        reconnectJob = scope.launch(Dispatchers.IO) {
            val delayMs = computeReconnectDelayMs(attempt)
            AppDiagnostics.log("user_ws", "Pianificata riconnessione WebSocket tra ${delayMs}ms (tentativo ${attempt + 1})")
            delay(delayMs)
            if (isActive && !isExplicitlyClosed.get()) {
                openSocket()
            }
        }
    }

    fun disconnect() {
        isExplicitlyClosed.set(true)
        reconnectJob?.cancel()
        reconnectJob = null
        val socketsToClose = synchronized(socketLock) {
            connectionGeneration.incrementAndGet()
            val list = listOfNotNull(activeSocket, pendingSocket).distinct()
            activeSocket = null
            pendingSocket = null
            list
        }
        socketsToClose.forEach { runCatching { it.close(1000, "Disconnessione esplicita client") } }
    }
}
