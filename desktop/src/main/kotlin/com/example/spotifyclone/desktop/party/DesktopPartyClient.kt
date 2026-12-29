package com.example.spotifyclone.desktop.party

import com.example.spotifyclone.desktop.player.DesktopPlayerEngine
import com.example.spotifyclone.desktop.model.DesktopTrack
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

class DesktopPartyClient(private val playerEngine: DesktopPlayerEngine) {

    private val gson = Gson()
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var socket: WebSocket? = null
    @Volatile private var connectionGeneration: Long = 0L

    val participantId: String = "pc_" + UUID.randomUUID().toString().substring(0, 8)
    var displayName: String = "Utente PC"

    private val _uiState = MutableStateFlow(PartyUiState())
    val uiState: StateFlow<PartyUiState> = _uiState.asStateFlow()

    private val backendUrls = listOf(
        "https://api.example.com/",
        "http://192.168.1.100:8000/",
        "http://127.0.0.1:8000/"
    )

    private var currentHostToken: String? = null
    private var currentBaseUrl: String? = null
    // Read/written from both the OkHttp message thread and the Default dispatcher coroutine;
    // must be @Volatile to guarantee visibility across threads (prevents double-seek loops).
    @Volatile private var applyingState = false
    private var syncJob: Job? = null
    private var serverClockOffsetMs: Long? = null
    @Volatile private var latestWireState: PartyWireState? = null

    // Millisecond interpolation for smooth acoustic sync without jitter
    private var lastProgressSec = 0
    private var lastProgressUpdateMs = 0L

    private fun getInterpolatedPosMs(): Long {
        val currentSec = playerEngine.progressSeconds.value
        val now = System.currentTimeMillis()
        if (currentSec != lastProgressSec) {
            lastProgressSec = currentSec
            lastProgressUpdateMs = now
        }
        val elapsedSinceUpdate = if (playerEngine.isPlaying.value) (now - lastProgressUpdateMs).coerceIn(0L, 999L) else 0L
        return (currentSec * 1000L) + elapsedSinceUpdate
    }

    init {
        // Observe local track transitions to automatically announce to the party when hosting
        scope.launch {
            playerEngine.currentTrack.collect { track ->
                val state = _uiState.value
                if (state.isConnected && state.isHost && track != null && !applyingState) {
                    val rawPosMs = getInterpolatedPosMs()
                    val reportedPosMs = (rawPosMs - state.audioTrimOffsetMs).coerceAtLeast(0L)
                    publishHostPlayback(track, playerEngine.isPlaying.value, reportedPosMs)
                }
            }
        }
    }

    fun setAudioTrimOffset(offsetMs: Long) {
        _uiState.update { it.copy(audioTrimOffsetMs = offsetMs) }
        val state = _uiState.value
        if (state.isConnected) {
            if (state.isHost && state.currentQueueItemId != null) {
                val rawPosMs = getInterpolatedPosMs()
                val reportedPosMs = (rawPosMs - offsetMs).coerceAtLeast(0L)
                syncPlayback(state.currentQueueItemId, playerEngine.isPlaying.value, reportedPosMs)
            } else if (!state.isHost && latestWireState != null) {
                applyPartyWireState(latestWireState!!, forceSeek = true)
            }
        }
    }

    private fun updateServerClock(wire: PartyWireState) {
        if (wire.serverSentAtMs <= 0L) return
        val sample = System.currentTimeMillis() - wire.serverSentAtMs
        val current = serverClockOffsetMs
        if (current == null || sample < current) {
            serverClockOffsetMs = sample
        }
    }

    private fun startHostSyncLoop() {
        syncJob?.cancel()
        syncJob = scope.launch {
            while (isActive) {
                delay(500) // High-frequency 500ms sync updates to match Android client specification
                val state = _uiState.value
                if (state.isConnected && state.isHost && state.currentQueueItemId != null) {
                    val rawPosMs = getInterpolatedPosMs()
                    // Apply trim compensation so mobile stream buffering aligns perfectly with native PC playback
                    val reportedPosMs = (rawPosMs - state.audioTrimOffsetMs).coerceAtLeast(0L)
                    syncPlayback(state.currentQueueItemId, playerEngine.isPlaying.value, reportedPosMs)
                }
            }
        }
    }

    private fun stopHostSyncLoop() {
        syncJob?.cancel()
        syncJob = null
    }

    suspend fun createRoom(name: String = "PC Desktop") {
        displayName = name
        _uiState.update { it.copy(isConnecting = true, error = null) }
        withContext(Dispatchers.IO) {
            var lastError: Throwable? = null
            for (baseUrl in backendUrls) {
                try {
                    val request = Request.Builder()
                        .url("${baseUrl}api/party/rooms")
                        .header("X-API-Key", System.getenv("SONORA_API_KEY").orEmpty())
                        .post("{}".toRequestBody("application/json".toMediaType()))
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw IOException("Il server ha risposto col codice ${response.code}")
                        val json = gson.fromJson(response.body?.string(), JsonObject::class.java)
                        val code = json.get("roomCode")?.asString.orEmpty()
                        val token = json.get("hostToken")?.asString.orEmpty()
                        if (code.isBlank() || token.isBlank()) throw IOException("Risposta del server non valida")
                        
                        currentBaseUrl = baseUrl
                        currentHostToken = token
                        connectToRoom(baseUrl, code, true, token)
                        return@withContext
                    }
                } catch (e: Throwable) {
                    lastError = e
                }
            }
            _uiState.update { it.copy(isConnecting = false, error = lastError?.message ?: "Server Sala Party non raggiungibile") }
        }
    }

    suspend fun joinRoom(code: String, name: String = "Ospite PC") {
        displayName = name
        val cleanCode = code.trim().uppercase()
        _uiState.update { it.copy(isConnecting = true, error = null, roomCode = cleanCode) }
        withContext(Dispatchers.IO) {
            var lastError: Throwable? = null
            for (baseUrl in backendUrls) {
                try {
                    val request = Request.Builder()
                        .url("${baseUrl}api/party/rooms/$cleanCode")
                        .header("X-API-Key", System.getenv("SONORA_API_KEY").orEmpty())
                        .get()
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (response.isSuccessful) {
                            currentBaseUrl = baseUrl
                            currentHostToken = null
                            connectToRoom(baseUrl, cleanCode, false, null)
                            return@withContext
                        } else {
                            lastError = IOException(if (response.code == 404) "Stanza non trovata o terminata" else "Errore ${response.code}")
                        }
                    }
                } catch (e: Throwable) {
                    lastError = e
                }
            }
            _uiState.update { it.copy(isConnecting = false, error = lastError?.message ?: "Server Sala Party non raggiungibile o codice errato") }
        }
    }

    private fun connectToRoom(baseUrl: String, roomCode: String, isHost: Boolean, hostToken: String?) {
        val generation = ++connectionGeneration
        socket?.close(1000, "Connessione sostituita")
        socket = null
        serverClockOffsetMs = null
        latestWireState = null

        val name = displayName.ifBlank { "Utente PC" }
        val apiKey = System.getenv("SONORA_API_KEY").orEmpty()
        val envelopeJson = gson.toJson(
            mapOf(
                "apiKey" to apiKey,
                "participantId" to participantId,
                "displayName" to name,
                "hostToken" to (hostToken ?: "")
            )
        )
        val envelopeBase64 = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
            envelopeJson.toByteArray(Charsets.UTF_8)
        )

        val httpUrl = "${baseUrl}api/party/ws/${roomCode.uppercase()}".toHttpUrl()
        val request = Request.Builder()
            .url(httpUrl)
            .header("X-API-Key", apiKey)
            .header("X-Party-Participant-Id", participantId)
            .header("X-Party-Display-Name", name)
            .header("Sec-WebSocket-Protocol", "sonora-auth.$envelopeBase64")
            .apply { hostToken?.takeIf { it.isNotBlank() }?.let { header("X-Party-Host-Token", it) } }
            .build()
        val newSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (generation != connectionGeneration) {
                    webSocket.close(1000, "Superata")
                    return
                }
                _uiState.update { 
                    it.copy(
                        isConnecting = false,
                        isConnected = true,
                        isReconnecting = false,
                        roomCode = roomCode,
                        isHost = isHost,
                        error = null
                    )
                }
                if (isHost) {
                    startHostSyncLoop()
                    playerEngine.currentTrack.value?.let { track ->
                        val rawPosMs = getInterpolatedPosMs()
                        val reportedPosMs = (rawPosMs - _uiState.value.audioTrimOffsetMs).coerceAtLeast(0L)
                        publishHostPlayback(track, playerEngine.isPlaying.value, reportedPosMs)
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (generation != connectionGeneration) return
                runCatching { gson.fromJson(text, PartyWireState::class.java) }
                    .onSuccess { state ->
                        if (state.type == "state") {
                            latestWireState = state
                            applyPartyWireState(state)
                        }
                    }
                    .onFailure {
                        System.err.println("Errore nel parse PartyWireState: ${it.message}")
                    }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (generation != connectionGeneration) return
                socket = null
                stopHostSyncLoop()
                _uiState.update { it.copy(isConnected = false, isConnecting = false, error = t.message ?: "Connessione caduta") }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (generation != connectionGeneration) return
                socket = null
                stopHostSyncLoop()
                if (code != 1000) {
                    _uiState.update { it.copy(isConnected = false, isConnecting = false, error = reason.ifBlank { "Stanza terminata" }) }
                } else {
                    _uiState.update { PartyUiState() }
                }
            }
        })

        if (generation == connectionGeneration) {
            socket = newSocket
        } else {
            newSocket.close(1000, "Superata")
        }
    }

    private fun applyPartyWireState(wire: PartyWireState, forceSeek: Boolean = false) {
        updateServerClock(wire)
        val oldState = _uiState.value
        val newState = oldState.copy(
            roomCode = wire.roomCode.ifBlank { oldState.roomCode },
            participants = wire.participants,
            queue = wire.queue,
            currentQueueItemId = wire.currentQueueItemId,
            remoteIsPlaying = wire.isPlaying,
            positionSeconds = wire.positionSeconds,
            positionMs = wire.positionMs,
            playbackUpdatedAtMs = wire.playbackUpdatedAtMs,
            allowGuestControls = wire.allowGuestControls
        )
        _uiState.value = newState

        if (applyingState && !forceSeek) return
        applyingState = true
        try {
            val activeItem = wire.queue.firstOrNull { it.queueItemId == wire.currentQueueItemId }
            if (newState.isHost) {
                // Host receives commands from Guests (if a guest changed track or paused/played)
                if (activeItem != null && wire.isPlaying) {
                    val targetTrack = activeItem.track.toDesktopTrack()
                    val current = playerEngine.currentTrack.value
                    if (current == null || current.id != targetTrack.id && (current.title != targetTrack.title || current.artist != targetTrack.artist)) {
                        val fullQueue = wire.queue.map { it.track.toDesktopTrack() }
                        val idx = wire.queue.indexOf(activeItem).coerceAtLeast(0)
                        playerEngine.setQueueAndPlay(fullQueue, idx)
                    } else if (!playerEngine.isPlaying.value && wire.isPlaying) {
                        playerEngine.togglePlayPause()
                    }
                } else if (!wire.isPlaying && playerEngine.isPlaying.value) {
                    playerEngine.togglePlayPause()
                }
            } else if (newState.listenAlongEnabled) {
                // Guest / Ospite playback with precision acoustic trim alignment
                if (activeItem == null) {
                    if (playerEngine.isPlaying.value) playerEngine.togglePlayPause()
                } else {
                    val targetTrack = activeItem.track.toDesktopTrack()
                    val current = playerEngine.currentTrack.value
                    
                    // Exact acoustic position estimation applying server clock offset and audio Trim calibration
                    val baseMs = if (wire.positionMs > 0L) wire.positionMs else (wire.positionSeconds * 1000L)
                    val elapsedMs = if (wire.isPlaying && wire.playbackUpdatedAtMs > 0L && wire.serverSentAtMs > 0L) {
                        val estServerNow = serverClockOffsetMs?.let { System.currentTimeMillis() - it } ?: System.currentTimeMillis()
                        (estServerNow - wire.playbackUpdatedAtMs).coerceIn(0L, 15000L)
                    } else 0L
                    
                    // audioTrimOffsetMs offsets PC start time backwards (-2500ms) to allow mobile streams to buffer and align acoustically
                    val targetMs = (baseMs + elapsedMs + newState.audioTrimOffsetMs).coerceAtLeast(0L)
                    val targetSec = (targetMs / 1000L).toInt()

                    if (current == null || current.id != targetTrack.id && (current.title != targetTrack.title || current.artist != targetTrack.artist)) {
                        val queueTracks = wire.queue.map { it.track.toDesktopTrack() }
                        val idx = wire.queue.indexOf(activeItem).coerceAtLeast(0)
                        playerEngine.setQueueAndPlay(queueTracks, idx)
                        scope.launch {
                            delay(400) // brief allowance for audio buffer start
                            playerEngine.seekTo(targetSec)
                        }
                    } else {
                        // Use interpolated time to avoid whole-second truncation errors!
                        // And a relaxed 2000ms acoustic tolerance so the audio doesn't artificially stutter
                        val currentMs = getInterpolatedPosMs()
                        if (forceSeek || kotlin.math.abs(currentMs - targetMs) > 2000L) {
                            playerEngine.seekTo(targetSec)
                        }
                        if (wire.isPlaying && !playerEngine.isPlaying.value) {
                            playerEngine.togglePlayPause()
                        } else if (!wire.isPlaying && playerEngine.isPlaying.value) {
                            playerEngine.togglePlayPause()
                        }
                    }
                }
            }
        } finally {
            applyingState = false
        }
    }

    // Player action intercepts for synchronized group control
    fun handlePlayPause(currentPlaying: Boolean) {
        val state = _uiState.value
        if (state.isConnected) {
            if (state.isHost) {
                val target = !currentPlaying
                playerEngine.togglePlayPause()
                playPause(target)
                val rawPosMs = getInterpolatedPosMs()
                val reportedPosMs = (rawPosMs - state.audioTrimOffsetMs).coerceAtLeast(0L)
                syncPlayback(state.currentQueueItemId, target, reportedPosMs)
            } else if (state.allowGuestControls) {
                playPause(!state.remoteIsPlaying)
            } else {
                playerEngine.togglePlayPause()
            }
        } else {
            playerEngine.togglePlayPause()
        }
    }

    fun handleNext() {
        val state = _uiState.value
        if (state.isConnected) {
            if (state.isHost || state.allowGuestControls) {
                next()
            }
        } else {
            playerEngine.nextTrack()
        }
    }

    fun handlePrevious() {
        val state = _uiState.value
        if (state.isConnected) {
            if (state.isHost || state.allowGuestControls) {
                previous()
            }
        } else {
            playerEngine.previousTrack()
        }
    }

    fun handleSeek(seconds: Int) {
        playerEngine.seekTo(seconds)
        val state = _uiState.value
        if (state.isConnected && state.isHost) {
            val rawPosMs = (seconds * 1000).toLong()
            val reportedPosMs = (rawPosMs - state.audioTrimOffsetMs).coerceAtLeast(0L)
            syncPlayback(state.currentQueueItemId, playerEngine.isPlaying.value, reportedPosMs)
        }
    }

    fun addTrack(track: DesktopTrack) = send("add_track") { add("track", gson.toJsonTree(track.toDto())) }
    fun hostPlayTrack(track: DesktopTrack) = send("host_play_track") { add("track", gson.toJsonTree(track.toDto())) }
    fun publishHostPlayback(track: DesktopTrack, isPlaying: Boolean, positionMs: Long) = send("host_set_current") {
        add("track", gson.toJsonTree(track.toDto()))
        addProperty("isPlaying", isPlaying)
        addProperty("positionMs", positionMs.coerceAtLeast(0L))
    }
    fun playTrack(queueItemId: String) = send("play_track") { addProperty("queueItemId", queueItemId) }
    fun removeTrack(queueItemId: String) = send("remove_track") { addProperty("queueItemId", queueItemId) }
    fun moveTrack(queueItemId: String, toIndex: Int) = send("move_track") {
        addProperty("queueItemId", queueItemId)
        addProperty("toIndex", toIndex)
    }
    fun playPause(isPlaying: Boolean) = send("play_pause") { addProperty("isPlaying", isPlaying) }
    fun next() = send("next")
    fun previous() = send("previous")
    fun setGuestControls(allowed: Boolean) = send("set_permissions") { addProperty("allowGuestControls", allowed) }
    fun syncPlayback(queueItemId: String?, isPlaying: Boolean, positionMs: Long) = send("sync_playback") {
        queueItemId?.let { addProperty("queueItemId", it) }
        addProperty("isPlaying", isPlaying)
        addProperty("positionMs", positionMs)
        addProperty("positionSeconds", (positionMs / 1000L).toInt())
    }

    private fun send(action: String, fill: JsonObject.() -> Unit = {}) {
        val payload = JsonObject().apply {
            addProperty("action", action)
            fill()
        }
        socket?.send(gson.toJson(payload))
    }

    fun leaveRoom() = disconnect()

    fun disconnect() {
        connectionGeneration++
        stopHostSyncLoop()
        socket?.close(1000, "Uscita dal Party")
        socket = null
        _uiState.value = PartyUiState()
    }
}
