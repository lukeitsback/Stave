package com.stavemusic.player.party

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.playback.StreamUrlCache
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordina Stave Party in architettura phone-hosted su relay stateless Supabase Realtime Broadcast:
 * - L'Host esegue localmente [PartyHostEngine] come unica fonte di verità (nessun server centrale).
 * - Tutti i device risolvono l'audio localmente (zero audio sul relay).
 * - Gli Ospiti si sincronizzano contro il clock del telefono Host tramite NTP IQR + clickless seek.
 * - Mantiene lifecycle Two-Tier C-DRX (con finestra di grazia di 2 min per l'Host che condivide il codice).
 */
class PartyCoordinator(
    private val scope: CoroutineScope,
    private val streamCache: StreamUrlCache,
    private val getPlayer: () -> Player?,
    private val getCurrentTrack: () -> Track?,
    private val isLiked: (String) -> Boolean,
    private val isPlaying: () -> Boolean,
    private val getProgressSeconds: () -> Int,
    private val playTrackFromParty: (Track, List<Track>) -> Unit,
    private val togglePlayPauseAction: () -> Unit,
    private val resolveAudioUrl: suspend (Track) -> String?,
    private val buildMediaItem: (String, Track) -> MediaItem,
    private val onPlaybackError: (String) -> Unit,
    private val onTrackChanged: (Track) -> Unit,
    private val onQueueChanged: (List<Track>) -> Unit,
    private val onProgressChanged: (Int) -> Unit,
    private val canUseParty: () -> Boolean = { true },
    private val getSuggestedTracks: (() -> List<Track>)? = null,
    private val searchTracks: suspend (String) -> List<Track> = { emptyList() },
    private val relayConfigProvider: () -> PartyRelayConfig = { PartyRelayConfig.fromBuildConfig() },
    private val isOnWifi: () -> Boolean = { true },
    private val transportFactory: ((
        roomCode: String,
        participantId: String,
        displayName: String,
        isHost: Boolean,
        listener: PartyTransportListener
    ) -> PartyTransport)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val elapsedRealtimeMs: () -> Long = { runCatching { SystemClock.elapsedRealtime() }.getOrDefault(System.currentTimeMillis()) },
    internal val hostBackgroundGraceMs: Long = HOST_BACKGROUND_GRACE_MS,
    internal val discoveryTimeoutMs: Long = GUEST_DISCOVERY_TIMEOUT_MS,
    internal val hostDepartureGraceMs: Long = HOST_DEPARTURE_GRACE_MS,
    internal val localParticipantId: String = UUID.randomUUID().toString(),
) {
    private val gson = Gson()
    private val connectionSeq = AtomicLong(0L)
    @Volatile private var hostEngine: PartyHostEngine? = null
    @Volatile private var transport: PartyTransport? = null
    @Volatile private var knownHostId: String? = null
    @Volatile private var lastAcceptedRevision: Int = -1
    @Volatile private var reHelloSentForMissingSelf: Boolean = false

    private var partySearchJob: Job? = null
    private var partySyncJob: Job? = null
    private var partyTimelineTickerJob: Job? = null
    private var partyGuestPlaybackJob: Job? = null
    private var partyGuestPlaybackTrackId: String? = null
    private var partyPrefetchJob: Job? = null
    private var partyReconnectJob: Job? = null
    private var discoveryTimeoutJob: Job? = null
    private var hostDepartureGraceJob: Job? = null
    private var hostBackgroundGraceJob: Job? = null
    private var partyReconnectAttempt: Int = 0
    private var partyHadConnected: Boolean = false
    @Volatile private var partyServerClockOffsetMs: Long? = null
    @Volatile private var partyHostCommandAtElapsedMs: Long = 0L
    @Volatile private var partyHostPublishAtElapsedMs: Long = 0L
    @Volatile private var partyLastHardSeekElapsedMs: Long = 0L
    @Volatile private var partyLeaving: Boolean = false
    private var partyNtpSynchronizer: PartyNtpSynchronizer? = null
    private var partyNtpJob: Job? = null
    @Volatile private var isClicklessSeeking: Boolean = false
    @Volatile private var lastSpeedAdjustmentElapsedMs: Long = 0L
    @Volatile private var isUiVisible: Boolean = true
    @Volatile private var partySuspendedForBackground: Boolean = false
    @Volatile private var lastRouteChangeAtMs: Long = 0L
    @Volatile private var lastSeekSentMs: Long = 0L

    private data class PartyConnectionInfo(
        val roomCode: String,
        val displayName: String,
        val isHost: Boolean,
    )

    private var partyConnectionInfo: PartyConnectionInfo? = null
    private var partyPrefetchSignature: String = ""
    @Volatile private var latestPartyWireState: PartyWireState? = null
    @Volatile var isApplyingPartyState = false
        private set

    private val _partyState = MutableStateFlow(PartyUiState())
    val partyState: StateFlow<PartyUiState> = _partyState.asStateFlow()

    private val _partySearchQuery = MutableStateFlow("")
    val partySearchQuery: StateFlow<String> = _partySearchQuery.asStateFlow()

    private val _partySearchResults = MutableStateFlow<List<Track>>(emptyList())
    val partySearchResults: StateFlow<List<Track>> = _partySearchResults.asStateFlow()

    private val _partyInviteCode = MutableStateFlow<String?>(null)
    val partyInviteCode: StateFlow<String?> = _partyInviteCode.asStateFlow()

    private val _isImportingPlaylist = MutableStateFlow(false)
    val isImportingPlaylist: StateFlow<Boolean> = _isImportingPlaylist.asStateFlow()

    private val _suggestedPartyTracks = MutableStateFlow<List<Track>>(emptyList())
    val suggestedPartyTracks: StateFlow<List<Track>> = _suggestedPartyTracks.asStateFlow()

    fun refreshSuggestedPartyTracks() {
        getSuggestedTracks?.let { supplier ->
            val tracks = supplier()
            if (tracks.isNotEmpty()) {
                _suggestedPartyTracks.value = tracks
            }
        }
    }

    fun createParty(displayName: String) {
        if (_partyState.value.isConnecting) return
        if (!canUseParty()) {
            _partyState.value = PartyUiState(
                error = "Stave Party richiede un account Stave Pro o una licenza a vita."
            )
            return
        }
        val relayConfig = relayConfigProvider()
        if (transportFactory == null && !relayConfig.isConfigured) {
            _partyState.value = PartyUiState(
                error = MISSING_RELAY_CONFIG_ERROR
            )
            return
        }

        val safeName = PartyHostEngine.sanitizeDisplayName(displayName)
        teardownConnectionOnly()
        partyLeaving = false
        partyHadConnected = false
        partySuspendedForBackground = false
        partyReconnectAttempt = 0
        partyServerClockOffsetMs = null
        partyHostPublishAtElapsedMs = 0L
        knownHostId = localParticipantId
        lastAcceptedRevision = -1
        reHelloSentForMissingSelf = false

        val engine = PartyHostEngine(
            hostId = localParticipantId,
            hostDisplayName = safeName
        )
        getCurrentTrack()?.let { track ->
            val posMs = getPlayer()?.currentPosition?.coerceAtLeast(0L)
                ?: (getProgressSeconds() * 1000L)
            engine.handleCommand(
                fromId = localParticipantId,
                action = "host_set_current",
                payload = JsonObject().apply {
                    add("track", PartyHostEngine.trackToJson(track))
                    addProperty("positionMs", posMs)
                    addProperty("isPlaying", isPlaying())
                }
            )
        }
        hostEngine = engine
        connectToRoom(
            roomCode = engine.roomCode,
            displayName = safeName,
            isHost = true,
            reconnecting = false
        )
    }

    fun handlePartyInvite(uri: Uri?) {
        if (uri?.scheme?.lowercase() !in setOf("stave", "sonora") || uri?.host?.lowercase() != "party") return
        val code = PartyHostEngine.sanitizeRoomCode(uri.getQueryParameter("code"))
        if (code.length == PartyHostEngine.ROOM_CODE_LENGTH) {
            _partyState.update { current ->
                if (current.isConnected) current else PartyUiState(roomCode = code)
            }
            _partyInviteCode.value = code
        }
    }

    fun consumePartyInvite() {
        _partyInviteCode.value = null
    }

    fun joinParty(roomCode: String, displayName: String) {
        val normalized = PartyHostEngine.sanitizeRoomCode(roomCode)
        if (normalized.length != PartyHostEngine.ROOM_CODE_LENGTH || _partyState.value.isConnecting) {
            if (normalized.length != PartyHostEngine.ROOM_CODE_LENGTH) {
                _partyState.value = PartyUiState(
                    error = "Inserisci un codice Party valido di 6 caratteri."
                )
            }
            return
        }
        if (!canUseParty()) {
            _partyState.value = PartyUiState(
                roomCode = normalized,
                error = "Stave Party richiede un account Stave Pro o una licenza a vita."
            )
            return
        }
        val relayConfig = relayConfigProvider()
        if (transportFactory == null && !relayConfig.isConfigured) {
            _partyState.value = PartyUiState(
                roomCode = normalized,
                error = MISSING_RELAY_CONFIG_ERROR
            )
            return
        }

        teardownConnectionOnly()
        hostEngine = null
        partyLeaving = false
        partyHadConnected = false
        partySuspendedForBackground = false
        partyReconnectAttempt = 0
        partyServerClockOffsetMs = null
        partyHostPublishAtElapsedMs = 0L
        knownHostId = null
        lastAcceptedRevision = -1
        reHelloSentForMissingSelf = false

        connectToRoom(
            roomCode = normalized,
            displayName = PartyHostEngine.sanitizeDisplayName(displayName),
            isHost = false,
            reconnecting = false
        )
    }

    private fun connectToRoom(
        roomCode: String,
        displayName: String,
        isHost: Boolean,
        reconnecting: Boolean
    ) {
        val connectionToken = connectionSeq.incrementAndGet()
        val connection = PartyConnectionInfo(
            roomCode = roomCode,
            displayName = displayName,
            isHost = isHost
        )
        partyConnectionInfo = connection
        if (reconnecting) {
            _partyState.update {
                it.copy(
                    isConnecting = false,
                    isConnected = true,
                    isReconnecting = true,
                    roomCode = roomCode,
                    isHost = isHost,
                    error = null
                )
            }
        } else {
            if (!isHost) {
                getPlayer()?.pause()
            }
            _partyState.value = PartyUiState(
                isConnecting = true,
                roomCode = roomCode,
                isHost = isHost,
                listenAlongEnabled = true
            )
        }

        val listener = createTransportListener(connection, connectionToken)
        val created = transportFactory?.invoke(
            roomCode,
            localParticipantId,
            displayName,
            isHost,
            listener
        ) ?: SupabasePartyTransport(
            scope = scope,
            relayConfig = relayConfigProvider(),
            roomCode = roomCode,
            participantId = localParticipantId,
            displayName = displayName,
            isHost = isHost,
            isOnWifi = isOnWifi,
            listener = listener
        )
        created.updateBackgroundMode(!isUiVisible)
        transport = created
        created.connect()
    }

    private fun createTransportListener(
        connection: PartyConnectionInfo,
        connectionToken: Long
    ): PartyTransportListener =
        object : PartyTransportListener {
            override fun onChannelJoined() {
                scope.launch {
                    if (connectionToken != connectionSeq.get() || partyLeaving || partyConnectionInfo?.roomCode != connection.roomCode) return@launch
                    val wasReconnect = partyHadConnected
                    partyHadConnected = true
                    partyReconnectAttempt = 0
                    partyReconnectJob?.cancel()
                    partyReconnectJob = null
                    hostDepartureGraceJob?.cancel()
                    hostDepartureGraceJob = null

                    if (wasReconnect) {
                        partyServerClockOffsetMs = null
                        partyNtpSynchronizer?.reset()
                    }

                    if (connection.isHost) {
                        val engine = hostEngine ?: return@launch
                        val snapshot = engine.snapshot()
                        _partyState.update {
                            it.copy(
                                isConnecting = false,
                                isConnected = true,
                                isReconnecting = false,
                                roomCode = connection.roomCode,
                                isHost = true,
                                error = null,
                                listenAlongEnabled = if (wasReconnect) it.listenAlongEnabled else true
                            )
                        }
                        broadcastState(snapshot)
                        applyPartyState(snapshot, isHost = true)
                        startPartyTimelineTicker()
                        startPartyPlaybackSync()
                        AppDiagnostics.log(
                            "party",
                            if (wasReconnect) "Stanza Party host riconnessa (${connection.roomCode})"
                            else "Stanza Party host creata (${connection.roomCode})"
                        )
                    } else {
                        reHelloSentForMissingSelf = false
                        sendGuestHello(connection.displayName)
                        if (!wasReconnect) {
                            startGuestDiscoveryTimeout(connection.roomCode)
                        } else {
                            startGuestNtpLoop()
                            startGuestDiscoveryTimeout(connection.roomCode)
                        }
                        AppDiagnostics.log("party", "Canale Party join ok, in attesa stato host (${connection.roomCode})")
                    }
                }
            }

            override fun onBroadcast(event: String, payload: JsonObject) {
                scope.launch {
                    if (connectionToken != connectionSeq.get() || partyLeaving || partyConnectionInfo?.roomCode != connection.roomCode) return@launch
                    if (connection.isHost) {
                        handleHostIncomingBroadcast(event, payload)
                    } else {
                        handleGuestIncomingBroadcast(event, payload, connection)
                    }
                }
            }

            override fun onPresenceDiff(
                joinedIds: Set<String>,
                leftIds: Set<String>,
                hostLeft: Boolean
            ) {
                scope.launch {
                    if (connectionToken != connectionSeq.get() || partyLeaving || partyConnectionInfo?.roomCode != connection.roomCode) return@launch
                    if (connection.isHost) {
                        val engine = hostEngine ?: return@launch
                        var updated: PartyWireState? = null
                        for (leftId in leftIds) {
                            val candidate = engine.removeParticipant(leftId)
                            if (candidate != null) updated = candidate
                        }
                        if (updated != null) {
                            broadcastState(updated)
                            applyPartyState(updated, isHost = true)
                        }
                    } else {
                        val pinnedHost = knownHostId
                        val hostBack = pinnedHost != null && pinnedHost in joinedIds
                        if (hostBack) {
                            hostDepartureGraceJob?.cancel()
                            hostDepartureGraceJob = null
                            return@launch
                        }
                        val detectedHostLeave = hostLeft || (pinnedHost != null && pinnedHost in leftIds)
                        if (detectedHostLeave && !partySuspendedForBackground) {
                            startHostDepartureGraceTimer(connection.roomCode)
                        }
                    }
                }
            }

            override fun onDisconnected(code: Int, reason: String, expected: Boolean) {
                scope.launch {
                    if (connectionToken != connectionSeq.get() || partyLeaving || expected || partySuspendedForBackground) return@launch
                    if (partyConnectionInfo?.roomCode != connection.roomCode) return@launch
                    handlePartyConnectionLost(reason.ifBlank { "Connessione al relay interrotta." })
                }
            }

            override fun onError(message: String, fatal: Boolean) {
                scope.launch {
                    if (connectionToken != connectionSeq.get() || partyLeaving || partyConnectionInfo?.roomCode != connection.roomCode) return@launch
                    val safeMessage = SupabasePartyTransport.redactSecrets(message)
                    if (fatal) {
                        teardownConnectionOnly()
                        partyLeaving = true
                        partyConnectionInfo = null
                        hostEngine = null
                        _partyState.value = PartyUiState(
                            roomCode = connection.roomCode,
                            error = safeMessage.ifBlank { "Errore fatale dal relay Supabase." }
                        )
                    } else {
                        handlePartyConnectionLost(safeMessage)
                    }
                }
            }
        }

    private fun handleHostIncomingBroadcast(event: String, payload: JsonObject) {
        val engine = hostEngine ?: return
        when (event) {
            "guest_hello" -> {
                val participantId = payload.get("participantId")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val displayName = payload.get("displayName")?.takeIf { it.isJsonPrimitive }?.asString ?: "Ospite"
                if (participantId.isBlank()) return
                val updated = engine.registerGuest(participantId, displayName)
                broadcastState(updated)
                applyPartyState(updated, isHost = true)
            }

            "guest_bye" -> {
                val participantId = payload.get("participantId")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                if (participantId.isBlank()) return
                val updated = engine.removeParticipant(participantId) ?: return
                broadcastState(updated)
                applyPartyState(updated, isHost = true)
            }

            "party_ping" -> {
                val fromId = payload.get("fromId")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val clientSendMs = payload.get("clientSendMs")?.takeIf { it.isJsonPrimitive }?.asLong ?: return
                if (fromId.isBlank() || fromId == localParticipantId) return
                val pong = engine.handlePing(fromId, clientSendMs)
                transport?.sendBroadcast("party_pong", pong)
            }

            "cmd" -> {
                val fromId = payload.get("fromId")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val action = payload.get("action")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                if (fromId.isBlank() || action.isBlank() || fromId == localParticipantId) return
                val updated = engine.handleCommand(fromId, action, payload) ?: return
                broadcastState(updated)
                applyPartyState(updated, isHost = true)
            }
        }
    }

    private fun handleGuestIncomingBroadcast(
        event: String,
        payload: JsonObject,
        connection: PartyConnectionInfo
    ) {
        when (event) {
            "state" -> {
                val parsed = runCatching { gson.fromJson(payload, PartyWireState::class.java) }.getOrNull() ?: return
                val strictAllowGuest = payload.get("allowGuestControls")
                    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                    ?.asBoolean == true
                val wire = parsed.copy(allowGuestControls = strictAllowGuest)

                val pinnedHost = knownHostId
                if (pinnedHost == null && wire.hostId.isNotBlank()) {
                    knownHostId = wire.hostId
                } else if (pinnedHost != null && wire.hostId.isNotBlank() && wire.hostId != pinnedHost) {
                    return
                }

                if (wire.roomCode.isNotBlank() && wire.roomCode != connection.roomCode) {
                    return
                }
                if (wire.revision < lastAcceptedRevision && wire.roomCode == _partyState.value.roomCode) {
                    return
                }
                lastAcceptedRevision = wire.revision

                discoveryTimeoutJob?.cancel()
                discoveryTimeoutJob = null
                hostDepartureGraceJob?.cancel()
                hostDepartureGraceJob = null

                val wasConnected = _partyState.value.isConnected && !_partyState.value.isReconnecting
                if (partyNtpJob?.isActive != true) {
                    startGuestNtpLoop()
                }
                if (!wasConnected) {
                    _partyState.update {
                        it.copy(
                            isConnecting = false,
                            isConnected = true,
                            isReconnecting = false,
                            error = null
                        )
                    }
                    AppDiagnostics.log("party", "Ospite connesso al Party (${connection.roomCode})")
                }
                if (wire.participants.none { it.id == localParticipantId } && !reHelloSentForMissingSelf) {
                    reHelloSentForMissingSelf = true
                    sendGuestHello(connection.displayName)
                }
                applyPartyState(wire, isHost = false)
            }

            "party_pong" -> {
                val toId = payload.get("toId")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                if (toId != localParticipantId) return
                val hostId = payload.get("hostId")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val pinnedHost = knownHostId
                if (pinnedHost != null && hostId.isNotBlank() && hostId != pinnedHost) return
                val t1 = payload.get("clientSendMs")?.takeIf { it.isJsonPrimitive }?.asLong ?: return
                val t2 = payload.get("serverRecvAtMs")?.takeIf { it.isJsonPrimitive }?.asLong ?: return
                val t3 = payload.get("serverSentAtMs")?.takeIf { it.isJsonPrimitive }?.asLong ?: return
                partyNtpSynchronizer?.onPong(t1, t2, t3)
                partyNtpSynchronizer?.let { ntp ->
                    if (ntp.isSynchronized) {
                        _partyState.update { current ->
                            current.copy(
                                ntpOffsetMs = ntp.estimatedOffsetMs,
                                ntpRttMs = ntp.lastRttMs,
                                isClockSynced = true
                            )
                        }
                    }
                }
            }

            "party_terminated" -> {
                val hostId = payload.get("hostId")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val pinnedHost = knownHostId
                if (pinnedHost != null && hostId.isNotBlank() && hostId != pinnedHost) return
                val reason = payload.get("reason")?.takeIf { it.isJsonPrimitive }?.asString
                    ?.ifBlank { null }
                    ?: "L'host ha terminato la sessione Party."
                handlePartyTerminated(reason)
            }
        }
    }

    private fun startGuestDiscoveryTimeout(roomCode: String) {
        discoveryTimeoutJob?.cancel()
        discoveryTimeoutJob = scope.launch {
            delay(discoveryTimeoutMs)
            if (partyLeaving || partyConnectionInfo?.roomCode != roomCode) return@launch
            if (!_partyState.value.isConnected || _partyState.value.isReconnecting) {
                teardownConnectionOnly()
                partyLeaving = true
                partyConnectionInfo = null
                _partyState.value = PartyUiState(
                    roomCode = roomCode,
                    error = "Party non trovato o host offline."
                )
            }
        }
    }

    private fun startHostDepartureGraceTimer(roomCode: String) {
        if (hostDepartureGraceJob?.isActive == true) return
        hostDepartureGraceJob = scope.launch {
            delay(hostDepartureGraceMs)
            if (partyLeaving || partySuspendedForBackground || partyConnectionInfo?.roomCode != roomCode) return@launch
            handlePartyTerminated("L'host si è disconnesso dal Party.")
        }
    }

    private fun startGuestNtpLoop() {
        val sync = partyNtpSynchronizer ?: PartyNtpSynchronizer(scope) { clientSendMs ->
            val pingPayload = JsonObject().apply {
                addProperty("fromId", localParticipantId)
                addProperty("clientSendMs", clientSendMs)
            }
            transport?.sendBroadcast("party_ping", pingPayload)
        }.also { partyNtpSynchronizer = it }
        partyNtpJob?.cancel()
        val initialSteadyMs = if (isUiVisible) {
            PartyNtpSynchronizer.FOREGROUND_STEADY_INTERVAL_MS
        } else {
            PartyNtpSynchronizer.BACKGROUND_STEADY_INTERVAL_MS
        }
        partyNtpJob = sync.startSyncLoop(steadyIntervalMs = initialSteadyMs)
    }

    private fun sendGuestHello(displayName: String) {
        val payload = JsonObject().apply {
            addProperty("participantId", localParticipantId)
            addProperty("displayName", displayName)
        }
        transport?.sendBroadcast("guest_hello", payload)
    }

    private fun broadcastState(wire: PartyWireState) {
        val payload = gson.toJsonTree(wire).asJsonObject
        transport?.sendBroadcast("state", payload)
    }

    private fun dispatchRoomAction(action: String, payload: JsonObject) {
        val state = _partyState.value
        if (state.isReconnecting) return
        val engine = hostEngine
        if (state.isHost && engine != null) {
            val updated = engine.handleCommand(localParticipantId, action, payload) ?: return
            broadcastState(updated)
            applyPartyState(updated, isHost = true)
        } else if (state.isConnected) {
            val envelope = payload.deepCopy()
            envelope.addProperty("fromId", localParticipantId)
            envelope.addProperty("action", action)
            transport?.sendBroadcast("cmd", envelope)
        }
    }

    private fun handlePartyTerminated(reason: String = "L'host ha terminato la sessione Party.") {
        if (partyLeaving) return
        partyLeaving = true
        suspendActiveLoopsForBackground()
        partyGuestPlaybackJob?.cancel()
        partyGuestPlaybackJob = null
        partyGuestPlaybackTrackId = null
        partyConnectionInfo = null
        latestPartyWireState = null
        knownHostId = null
        lastAcceptedRevision = -1
        hostEngine = null
        if (_partyState.value.listenAlongEnabled && !_partyState.value.isHost) {
            getPlayer()?.pause()
        }
        transport?.disconnect(1000, "host_terminated")
        transport = null
        _partyState.value = PartyUiState(error = reason)
        AppDiagnostics.log("party", "Sessione Party terminata: $reason")
    }

    private fun handlePartyConnectionLost(message: String) {
        if (partyLeaving || partyConnectionInfo == null) return
        partyNtpJob?.cancel()
        partyNtpJob = null
        partyNtpSynchronizer?.reset()
        partySyncJob?.cancel()
        partySyncJob = null
        partyTimelineTickerJob?.cancel()
        partyTimelineTickerJob = null
        discoveryTimeoutJob?.cancel()
        discoveryTimeoutJob = null

        if (!partyHadConnected) {
            _partyState.update {
                it.copy(
                    isConnecting = false,
                    isConnected = false,
                    isReconnecting = false,
                    error = SupabasePartyTransport.redactSecrets(message)
                )
            }
            return
        }

        _partyState.update {
            it.copy(
                isConnecting = false,
                isConnected = true,
                isReconnecting = true,
                error = null
            )
        }
        AppDiagnostics.log("party", "Connessione interrotta; avvio riconnessione: ${SupabasePartyTransport.redactSecrets(message)}")
        schedulePartyReconnect()
    }

    private fun suspendActiveLoopsForBackground() {
        partyReconnectJob?.cancel()
        partyReconnectJob = null
        discoveryTimeoutJob?.cancel()
        discoveryTimeoutJob = null
        hostDepartureGraceJob?.cancel()
        hostDepartureGraceJob = null
        partyNtpJob?.cancel()
        partyNtpJob = null
        partySyncJob?.cancel()
        partySyncJob = null
        partyTimelineTickerJob?.cancel()
        partyTimelineTickerJob = null
        partyPrefetchJob?.cancel()
        partyPrefetchJob = null
    }

    private fun teardownConnectionOnly() {
        connectionSeq.incrementAndGet()
        suspendActiveLoopsForBackground()
        hostBackgroundGraceJob?.cancel()
        hostBackgroundGraceJob = null
        transport?.disconnect(1000, "reset")
        transport = null
    }

    private fun schedulePartyReconnect(immediate: Boolean = false) {
        if (partyLeaving || partyConnectionInfo == null || partyReconnectJob?.isActive == true) return
        if (!immediate && partyReconnectAttempt >= PARTY_MAX_RECONNECT_ATTEMPTS) {
            _partyState.update {
                it.copy(
                    isConnected = false,
                    isReconnecting = false,
                    error = "Connessione al Party non riuscita. Tocca per riprovare."
                )
            }
            return
        }
        val attempt = partyReconnectAttempt++
        val delayMs = if (immediate) 0L else computeReconnectDelayMs(attempt)
        partyReconnectJob = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            val connection = partyConnectionInfo ?: return@launch
            partyReconnectJob = null
            if (partyLeaving || partySuspendedForBackground) return@launch
            transport?.disconnect(1000, "reconnect")
            transport = null
            connectToRoom(
                roomCode = connection.roomCode,
                displayName = connection.displayName,
                isHost = connection.isHost,
                reconnecting = true
            )
        }
    }

    fun retryPartyConnectionNow() {
        scope.launch {
            if (partyLeaving || partyConnectionInfo == null || !_partyState.value.isReconnecting) return@launch
            partyReconnectJob?.cancel()
            partyReconnectJob = null
            schedulePartyReconnect(immediate = true)
        }
    }

    internal fun applyPartyState(wire: PartyWireState, isHost: Boolean) {
        updatePartyServerClock(wire)
        latestPartyWireState = wire
        val previousState = _partyState.value
        val ntp = partyNtpSynchronizer
        val preservedClockSynced = previousState.isClockSynced || (ntp?.isSynchronized == true)
        val preservedOffsetMs = if (ntp?.isSynchronized == true) ntp.estimatedOffsetMs else previousState.ntpOffsetMs
        val preservedRttMs = if (ntp?.isSynchronized == true) ntp.lastRttMs else previousState.ntpRttMs
        _partyState.value = PartyUiState(
            isConnected = true,
            isReconnecting = false,
            roomCode = wire.roomCode,
            isHost = isHost,
            participants = wire.participants,
            queue = wire.queue,
            currentQueueItemId = wire.currentQueueItemId,
            remoteIsPlaying = wire.isPlaying,
            positionSeconds = wire.positionSeconds,
            positionMs = wire.positionMs,
            playbackUpdatedAtMs = wire.playbackUpdatedAtMs,
            listenAlongEnabled = previousState.listenAlongEnabled,
            allowGuestControls = wire.allowGuestControls,
            ntpOffsetMs = preservedOffsetMs,
            ntpRttMs = preservedRttMs,
            isClockSynced = preservedClockSynced
        )
        if (isHost || previousState.listenAlongEnabled) {
            prefetchPartyQueue(wire)
        }
        if (partyTimelineTickerJob?.isActive != true) {
            startPartyTimelineTicker()
        }
        if (isHost) {
            if (wire.queue.isEmpty()) publishCurrentHostPlayback()
            val active = wire.queue.firstOrNull { it.queueItemId == wire.currentQueueItemId }
            scope.launch {
                isApplyingPartyState = true
                try {
                    val current = getCurrentTrack()
                    if (wire.isPlaying && active != null && current?.id != active.track.id) {
                        playTrackFromParty(active.track, wire.queue.map { it.track })
                        if (!previousState.listenAlongEnabled) {
                            getPlayer()?.volume = 0f
                        }
                    } else if (active != null && current?.id == active.track.id && wire.isPlaying != isPlaying()) {
                        togglePlayPauseAction()
                    }
                } finally {
                    isApplyingPartyState = false
                }
            }
        } else if (previousState.listenAlongEnabled) {
            synchronizeGuestPartyPlayback(wire)
        }
    }

    private fun synchronizeGuestPartyPlayback(wire: PartyWireState) {
        val active = wire.queue.firstOrNull { it.queueItemId == wire.currentQueueItemId }
        val player = getPlayer() ?: return
        if (active == null) {
            partyGuestPlaybackJob?.cancel()
            partyGuestPlaybackJob = null
            partyGuestPlaybackTrackId = null
            player.pause()
            player.setPlaybackSpeed(1.0f)
            return
        }

        val track = active.track
        val alreadyLoaded = player.currentMediaItem?.mediaId == track.id
        if (!alreadyLoaded) {
            if (partyGuestPlaybackJob?.isActive == true && partyGuestPlaybackTrackId == track.id) {
                return
            }
            partyGuestPlaybackJob?.cancel()
            partyGuestPlaybackTrackId = track.id
            partyGuestPlaybackJob = scope.launch {
                val url = resolveAudioUrl(track) ?: run {
                    onPlaybackError("${track.title}: impossibile sincronizzare il brano sul dispositivo ospite.")
                    partyGuestPlaybackTrackId = null
                    return@launch
                }
                val newestWire = latestPartyWireState ?: wire
                val newestActive = newestWire.queue
                    .firstOrNull { it.queueItemId == newestWire.currentQueueItemId }
                if (!_partyState.value.listenAlongEnabled || partyLeaving || newestActive?.track?.id != track.id) {
                    partyGuestPlaybackTrackId = null
                    return@launch
                }

                isApplyingPartyState = true
                try {
                    onTrackChanged(track.copy(isLiked = isLiked(track.id)))
                    onQueueChanged(newestWire.queue.map { it.track })
                    val targetMs = partyTargetPositionMs(newestWire)
                    onProgressChanged((targetMs / 1000L).toInt())
                    player.setMediaItem(buildMediaItem(url, track), targetMs)
                    player.prepare()
                    player.setPlaybackSpeed(1.0f)
                    if (newestWire.isPlaying) player.play() else player.pause()
                    AppDiagnostics.log("party", "Ascolto sincronizzato avviato per ${track.title}")
                } finally {
                    isApplyingPartyState = false
                }
            }
            return
        }

        if (wire.isPlaying && !player.playWhenReady) {
            val targetMs = partyTargetPositionMs(wire)
            val maxMs = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
            player.seekTo(targetMs.coerceIn(0L, maxMs))
            player.setPlaybackSpeed(PartyClockSync.SPEED_NORMAL)
            player.play()
        } else if (!wire.isPlaying && player.playWhenReady) {
            player.pause()
            player.setPlaybackSpeed(PartyClockSync.SPEED_NORMAL)
        }

        if (player.playbackState == Player.STATE_READY && wire.isPlaying) {
            checkGuestPlaybackSyncDrift(player, wire)
        }
    }

    private fun executeClicklessSeek(player: Player, targetMs: Long) {
        if (isClicklessSeeking) return
        isClicklessSeeking = true
        scope.launch {
            val originalVol = player.volume
            try {
                val maxMs = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                val boundedTargetMs = targetMs.coerceIn(0L, maxMs)

                player.volume = originalVol * 0.2f
                delay(25)
                player.volume = 0.0f
                player.seekTo(boundedTargetMs)
                player.setPlaybackSpeed(PartyClockSync.SPEED_NORMAL)
                delay(40)
                player.volume = originalVol * 0.5f
                delay(20)
                player.volume = originalVol
            } catch (_: Throwable) {
                val maxMs = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                player.seekTo(targetMs.coerceIn(0L, maxMs))
                player.setPlaybackSpeed(PartyClockSync.SPEED_NORMAL)
            } finally {
                player.volume = originalVol
                isClicklessSeeking = false
            }
        }
    }

    private fun checkGuestPlaybackSyncDrift(player: Player, wire: PartyWireState) {
        if (!wire.isPlaying || isApplyingPartyState || isClicklessSeeking) return
        val targetMs = partyTargetPositionMs(wire)
        val nowElapsed = elapsedRealtimeMs()
        val action = PartyClockSync.determineSyncAction(
            currentPositionMs = player.currentPosition,
            targetPositionMs = targetMs,
            nowElapsedMs = nowElapsed,
            lastHardSeekElapsedMs = partyLastHardSeekElapsedMs,
            useContinuousSpeed = true
        )
        when (action) {
            is PartyClockSync.SyncAction.HardSeek -> {
                partyLastHardSeekElapsedMs = nowElapsed
                executeClicklessSeek(player, action.targetPositionMs)
                AppDiagnostics.log("party", "Hard seek clickless alla posizione ${action.targetPositionMs}ms")
            }
            is PartyClockSync.SyncAction.AdjustSpeed -> {
                val currentSpeed = player.playbackParameters.speed
                val deltaSpeed = kotlin.math.abs(currentSpeed - action.speed)
                val stabilizationPassed = (nowElapsed - lastSpeedAdjustmentElapsedMs) >= SPEED_STABILIZATION_INTERVAL_MS
                val isReturningToNormal = action.speed == PartyClockSync.SPEED_NORMAL && currentSpeed != PartyClockSync.SPEED_NORMAL
                if ((deltaSpeed >= 0.002f && stabilizationPassed) || (isReturningToNormal && deltaSpeed >= 0.002f)) {
                    lastSpeedAdjustmentElapsedMs = nowElapsed
                    player.setPlaybackSpeed(action.speed)
                }
            }
        }
    }

    fun onPlayerReadySync(player: Player) {
        if (_partyState.value.isHost) {
            val engine = hostEngine
            val duration = player.duration
            if (engine != null && duration > 0L) {
                val durationSec = (duration / 1000L).toInt()
                val updated = engine.syncHostPlayback(
                    queueItemId = _partyState.value.currentQueueItemId,
                    isPlaying = isPlaying(),
                    positionMs = player.currentPosition.coerceAtLeast(0L),
                    durationSeconds = durationSec
                )
                broadcastState(updated)
            }
        }
        latestPartyWireState?.let { wire ->
            val party = _partyState.value
            val activeTrackId = wire.queue
                .firstOrNull { it.queueItemId == wire.currentQueueItemId }
                ?.track
                ?.id
            if (party.isConnected && !party.isHost && party.listenAlongEnabled &&
                activeTrackId == player.currentMediaItem?.mediaId
            ) {
                val targetMs = partyTargetPositionMs(wire)
                if (kotlin.math.abs(player.currentPosition - targetMs) > PartyClockSync.HARD_SEEK_BOUND_MS) {
                    executeClicklessSeek(player, targetMs)
                }
            }
        }
    }

    fun partyTargetPositionMs(wire: PartyWireState): Long {
        val ntpOffset = partyNtpSynchronizer?.takeIf { it.isSynchronized }?.estimatedOffsetMs
        return PartyClockSync.calculateTargetPositionMs(
            wire = wire,
            serverClockOffsetMs = ntpOffset ?: partyServerClockOffsetMs
        )
    }

    private fun updatePartyServerClock(wire: PartyWireState) {
        partyServerClockOffsetMs = PartyClockSync.computeUpdatedServerOffset(
            currentOffset = partyServerClockOffsetMs,
            serverSentAtMs = wire.serverSentAtMs
        )
    }

    private fun prefetchPartyQueue(wire: PartyWireState) {
        if (wire.queue.isEmpty()) return
        val currentIndex = wire.queue.indexOfFirst { it.queueItemId == wire.currentQueueItemId }
        val candidates = if (currentIndex >= 0) {
            wire.queue.drop(currentIndex + 1).take(PARTY_PREFETCH_COUNT)
        } else {
            wire.queue.take(PARTY_PREFETCH_COUNT)
        }.map { it.track }

        val pending = candidates.filter { track ->
            val cachedAt = streamCache.cachedAt(track.id)
            cachedAt == null || System.currentTimeMillis() - cachedAt >= StreamUrlCache.STREAM_CACHE_TTL_MS
        }
        if (pending.isEmpty()) return

        val signature = pending.joinToString("|") { it.id }
        if (partyPrefetchJob?.isActive == true && partyPrefetchSignature == signature) return
        partyPrefetchSignature = signature
        partyPrefetchJob?.cancel()
        partyPrefetchJob = scope.launch(ioDispatcher) {
            pending.forEach { track ->
                if (resolveAudioUrl(track) != null) {
                    AppDiagnostics.log("party", "Brano della coda Party preparato: ${track.title}")
                }
            }
        }
    }

    fun markPartyHostCommand() {
        partyHostCommandAtElapsedMs = elapsedRealtimeMs()
    }

    fun publishCurrentHostPlayback() {
        val engine = hostEngine ?: return
        val track = getCurrentTrack() ?: return
        val now = elapsedRealtimeMs()
        if (now - partyHostPublishAtElapsedMs < PARTY_HOST_PUBLISH_RETRY_MS) return
        partyHostPublishAtElapsedMs = now
        markPartyHostCommand()
        val positionMs = getPlayer()?.currentPosition?.coerceAtLeast(0L)
            ?: (getProgressSeconds() * 1000L)
        val updated = engine.handleCommand(
            fromId = localParticipantId,
            action = "host_set_current",
            payload = JsonObject().apply {
                add("track", PartyHostEngine.trackToJson(track))
                addProperty("positionMs", positionMs)
                addProperty("isPlaying", isPlaying())
            }
        ) ?: return
        broadcastState(updated)
        applyPartyState(updated, isHost = true)
    }

    private var lastSyncedPlaying: Boolean? = null
    private var lastSyncedQueueItemId: String? = null
    private var lastSyncedPositionMs: Long = -1L
    private var lastSyncSentElapsedMs: Long = 0L

    private fun startPartyPlaybackSync() {
        partySyncJob?.cancel()
        lastSyncedPlaying = null
        lastSyncedQueueItemId = null
        lastSyncedPositionMs = -1L
        lastSyncSentElapsedMs = 0L

        partySyncJob = scope.launch {
            while (_partyState.value.isConnected && _partyState.value.isHost) {
                val nowElapsed = elapsedRealtimeMs()
                val currentPlaying = isPlaying()
                val currentQueueItemId = _partyState.value.currentQueueItemId
                val currentPos = getPlayer()?.currentPosition?.coerceAtLeast(0L)
                    ?: (getProgressSeconds() * 1000L)
                val sinceCommandMs = nowElapsed - partyHostCommandAtElapsedMs

                if (sinceCommandMs >= PARTY_HOST_COMMAND_SYNC_HOLD_MS) {
                    val shouldTransmit = PartyClockSync.shouldTransmitHostSync(
                        nowElapsedMs = nowElapsed,
                        lastSyncSentElapsedMs = lastSyncSentElapsedMs,
                        currentPlaying = currentPlaying,
                        lastSyncedPlaying = lastSyncedPlaying,
                        currentQueueItemId = currentQueueItemId,
                        lastSyncedQueueItemId = lastSyncedQueueItemId,
                        currentPositionMs = currentPos,
                        lastSyncedPositionMs = lastSyncedPositionMs
                    )
                    if (shouldTransmit) {
                        val engine = hostEngine
                        if (engine != null) {
                            val durationSec = getPlayer()?.duration?.takeIf { it > 0L }?.let { (it / 1000L).toInt() }
                                ?: getCurrentTrack()?.durationSeconds?.takeIf { it > 0 }
                            val updated = engine.syncHostPlayback(
                                queueItemId = currentQueueItemId,
                                isPlaying = currentPlaying,
                                positionMs = currentPos,
                                durationSeconds = durationSec
                            )
                            broadcastState(updated)
                        }
                        lastSyncedPlaying = currentPlaying
                        lastSyncedQueueItemId = currentQueueItemId
                        lastSyncedPositionMs = currentPos
                        lastSyncSentElapsedMs = nowElapsed
                    }
                }

                val syncDelayMs = if (currentPlaying) {
                    HOST_PLAYING_SYNC_INTERVAL_MS
                } else {
                    PartyClockSync.PARTY_HOST_PAUSED_POLL_MS
                }
                delay(syncDelayMs)
            }
        }
    }

    private fun startPartyTimelineTicker() {
        partyTimelineTickerJob?.cancel()
        partyTimelineTickerJob = scope.launch {
            while (_partyState.value.isConnected) {
                delay(if (isUiVisible) 500L else 1_500L)
                val state = _partyState.value
                if (!state.isConnected) break
                val player = getPlayer()
                if (state.isHost) {
                    val currentPos = player?.currentPosition?.coerceAtLeast(0L)
                        ?: (getProgressSeconds() * 1000L)
                    _partyState.update {
                        it.copy(
                            positionSeconds = (currentPos / 1000L).toInt(),
                            positionMs = currentPos
                        )
                    }
                } else if (state.listenAlongEnabled && player != null && player.playbackState == Player.STATE_READY) {
                    val currentPos = player.currentPosition.coerceAtLeast(0L)
                    _partyState.update {
                        it.copy(
                            positionSeconds = (currentPos / 1000L).toInt(),
                            positionMs = currentPos
                        )
                    }
                    latestPartyWireState?.let { wire ->
                        checkGuestPlaybackSyncDrift(player, wire)
                    }
                } else {
                    latestPartyWireState?.let { wire ->
                        if (wire.isPlaying) {
                            val targetMs = partyTargetPositionMs(wire)
                            _partyState.update {
                                it.copy(
                                    positionSeconds = (targetMs / 1000L).toInt(),
                                    positionMs = targetMs
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    fun leaveParty() {
        connectionSeq.incrementAndGet()
        val wasHost = _partyState.value.isHost
        val activeEngine = hostEngine
        val activeTransport = transport
        partyLeaving = true
        partySuspendedForBackground = false
        lastSyncedPlaying = null
        lastSyncedQueueItemId = null
        lastSyncedPositionMs = -1L
        lastSyncSentElapsedMs = 0L
        partyReconnectAttempt = 0
        partyHadConnected = false
        partyServerClockOffsetMs = null
        partyNtpSynchronizer?.reset()
        partyHostCommandAtElapsedMs = 0L
        partyHostPublishAtElapsedMs = 0L
        suspendActiveLoopsForBackground()
        hostBackgroundGraceJob?.cancel()
        hostBackgroundGraceJob = null
        partyGuestPlaybackJob?.cancel()
        partyGuestPlaybackJob = null
        partyGuestPlaybackTrackId = null
        partyPrefetchSignature = ""
        latestPartyWireState = null
        knownHostId = null
        lastAcceptedRevision = -1
        partyConnectionInfo = null
        hostEngine = null

        if (_partyState.value.listenAlongEnabled && !wasHost) {
            getPlayer()?.pause()
        }
        if (wasHost) {
            getPlayer()?.volume = 1f
            if (activeEngine != null) {
                runCatching {
                    activeTransport?.sendBroadcast(
                        "party_terminated",
                        activeEngine.buildTerminatedPayload()
                    )
                }
            }
        } else if (activeTransport != null) {
            runCatching {
                activeTransport.sendBroadcast(
                    "guest_bye",
                    JsonObject().apply { addProperty("participantId", localParticipantId) }
                )
            }
        }
        activeTransport?.disconnect(1000, "user_left")
        transport = null
        _partyState.value = PartyUiState()
        _partySearchQuery.value = ""
        _partySearchResults.value = emptyList()
    }

    // === Two-Tier Lifecycle (AGENTS.md Rule #15) ===

    fun onAppBackgrounded() {
        isUiVisible = false
        transport?.updateBackgroundMode(isBackground = true)
        val state = _partyState.value
        if (partyLeaving || (!state.isConnected && !state.isReconnecting && partyReconnectJob?.isActive != true)) return
        val player = getPlayer()
        val isMusicPlaying = isPlaying() || (player?.isPlaying == true)
        val keepAlive = state.isConnected && isMusicPlaying && (state.isHost || state.listenAlongEnabled)
        if (!keepAlive) {
            if (state.isHost) {
                // Finestra di grazia 2 min: consente all'host di aprire WhatsApp/Telegram per condividere il codice
                // senza abbattere subito la stanza appena creata.
                partyNtpSynchronizer?.setSteadyIntervalMs(PartyNtpSynchronizer.BACKGROUND_STEADY_INTERVAL_MS)
                hostBackgroundGraceJob?.cancel()
                hostBackgroundGraceJob = scope.launch {
                    delay(hostBackgroundGraceMs)
                    if (!isUiVisible && !partyLeaving && !isPlaying() && (getPlayer()?.isPlaying != true)) {
                        enterTier2BackgroundSuspension()
                    }
                }
                AppDiagnostics.log("party", "Two-Tier Party (Host): pausa in background, grace timer ${hostBackgroundGraceMs}ms attivo")
            } else {
                enterTier2BackgroundSuspension()
            }
        } else {
            hostBackgroundGraceJob?.cancel()
            hostBackgroundGraceJob = null
            partyNtpSynchronizer?.setSteadyIntervalMs(PartyNtpSynchronizer.BACKGROUND_STEADY_INTERVAL_MS)
        }
    }

    private fun enterTier2BackgroundSuspension() {
        partySuspendedForBackground = true
        hostBackgroundGraceJob?.cancel()
        hostBackgroundGraceJob = null
        suspendActiveLoopsForBackground()
        transport?.disconnect(1000, "tier2_background")
        transport = null
        _partyState.update { it.copy(isConnected = false, isReconnecting = false) }
        AppDiagnostics.log("party", "Two-Tier Party: background inattivo, loop sospesi e WS disconnesso (1000)")
    }

    fun onAppForegrounded() {
        isUiVisible = true
        hostBackgroundGraceJob?.cancel()
        hostBackgroundGraceJob = null
        transport?.updateBackgroundMode(isBackground = false)
        partyNtpSynchronizer?.setSteadyIntervalMs(PartyNtpSynchronizer.FOREGROUND_STEADY_INTERVAL_MS)
        if (!partySuspendedForBackground) return
        partySuspendedForBackground = false
        val info = partyConnectionInfo ?: return
        AppDiagnostics.log("party", "Two-Tier Party: ritorno in foreground, riconnessione relay")
        connectToRoom(
            roomCode = info.roomCode,
            displayName = info.displayName,
            isHost = info.isHost,
            reconnecting = true
        )
    }

    fun onPlaybackStateChanged(isPlaying: Boolean, uiVisible: Boolean = isUiVisible) {
        isUiVisible = uiVisible
        val state = _partyState.value
        if (partyLeaving) return
        val player = getPlayer()
        val isMusicPlaying = isPlaying || (player?.isPlaying == true)

        if (isMusicPlaying) {
            hostBackgroundGraceJob?.cancel()
            hostBackgroundGraceJob = null
            if (partySuspendedForBackground) {
                val info = partyConnectionInfo ?: return
                partySuspendedForBackground = false
                AppDiagnostics.log("party", "Two-Tier Party: playback ripreso in background, riconnessione relay")
                connectToRoom(
                    roomCode = info.roomCode,
                    displayName = info.displayName,
                    isHost = info.isHost,
                    reconnecting = true
                )
            }
        } else if (!uiVisible && (state.isConnected || state.isReconnecting)) {
            if (state.isHost) {
                if (hostBackgroundGraceJob?.isActive != true) {
                    hostBackgroundGraceJob = scope.launch {
                        delay(hostBackgroundGraceMs)
                        if (!isUiVisible && !partyLeaving && !isPlaying() && (getPlayer()?.isPlaying != true)) {
                            enterTier2BackgroundSuspension()
                        }
                    }
                }
            } else {
                enterTier2BackgroundSuspension()
            }
        }
    }

    fun onNetworkRouteChanged() {
        scope.launch {
            if (partyLeaving) return@launch
            val state = _partyState.value
            if (!state.isConnected && !state.isReconnecting) return@launch
            val info = partyConnectionInfo ?: return@launch
            val now = elapsedRealtimeMs()
            if (now - lastRouteChangeAtMs < 1500L) return@launch
            lastRouteChangeAtMs = now
            AppDiagnostics.log("party", "Cambio rete rilevato: ricostruzione socket Party per C-DRX")
            transport?.disconnect(1000, "route_change")
            transport = null
            partyServerClockOffsetMs = null
            partyNtpSynchronizer?.reset()
            connectToRoom(
                roomCode = info.roomCode,
                displayName = info.displayName,
                isHost = info.isHost,
                reconnecting = true
            )
        }
    }

    internal fun seedActiveLoopsForTesting(
        isHost: Boolean = false,
        listenAlongEnabled: Boolean = true,
        ntpOffsetMs: Long = 0L,
        ntpRttMs: Long = 0L,
        isClockSynced: Boolean = false,
    ) {
        partyLeaving = false
        partySuspendedForBackground = false
        _partyState.value = PartyUiState(
            isConnected = true,
            roomCode = "TEST99",
            isHost = isHost,
            listenAlongEnabled = listenAlongEnabled,
            ntpOffsetMs = ntpOffsetMs,
            ntpRttMs = ntpRttMs,
            isClockSynced = isClockSynced
        )
        partyNtpSynchronizer = PartyNtpSynchronizer(scope) {}
        partyNtpJob = scope.launch { delay(60_000L) }
        partySyncJob = scope.launch { delay(60_000L) }
        partyTimelineTickerJob = scope.launch { delay(60_000L) }
        partyPrefetchJob = scope.launch { delay(60_000L) }
    }

    internal fun hasActiveBackgroundJobsForTesting(): Boolean =
        partyNtpJob?.isActive == true ||
            partySyncJob?.isActive == true ||
            partyTimelineTickerJob?.isActive == true ||
            partyReconnectJob?.isActive == true ||
            partyPrefetchJob?.isActive == true

    internal fun isHostBackgroundGraceActiveForTesting(): Boolean =
        hostBackgroundGraceJob?.isActive == true

    internal fun currentNtpSteadyIntervalForTesting(): Long? =
        partyNtpSynchronizer?.currentSteadyIntervalMs()

    fun updatePartySearch(query: String) {
        _partySearchQuery.value = query
        partySearchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            _partySearchResults.value = emptyList()
            return
        }
        partySearchJob = scope.launch {
            delay(300L)
            val results = runCatching {
                withContext(ioDispatcher) { searchTracks(trimmed) }
            }.getOrElse { error ->
                AppDiagnostics.log("party", "Ricerca Party fallita: ${SupabasePartyTransport.redactSecrets(error.message.orEmpty())}")
                emptyList()
            }
            if (_partySearchQuery.value.trim() == trimmed) {
                _partySearchResults.value = results.distinctBy { it.id }
            }
        }
    }

    fun hostPlayTrack(track: Track) {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.canControl) return
        if (state.isHost) markPartyHostCommand()
        dispatchRoomAction(
            action = "host_play_track",
            payload = JsonObject().apply {
                add("track", PartyHostEngine.trackToJson(track))
            }
        )
    }

    fun addTrackToParty(track: Track) {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.canControl) return
        dispatchRoomAction(
            action = "add_track",
            payload = JsonObject().apply {
                add("track", PartyHostEngine.trackToJson(track))
            }
        )
    }

    fun importPlaylistToParty(playlist: Playlist) {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.canControl || playlist.tracks.isEmpty()) return
        val tracksToImport = playlist.tracks.take(PartyHostEngine.MAX_IMPORT_BATCH)
        _isImportingPlaylist.value = true
        scope.launch {
            try {
                val arr = JsonArray()
                tracksToImport.forEach { arr.add(PartyHostEngine.trackToJson(it)) }
                dispatchRoomAction(
                    action = "import_playlist",
                    payload = JsonObject().apply { add("tracks", arr) }
                )
            } finally {
                delay(400L)
                _isImportingPlaylist.value = false
            }
        }
    }

    fun addPlaylistToParty(playlist: Playlist) = importPlaylistToParty(playlist)

    fun playPartyTrack(queueItemId: String) {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.canControl) return
        if (state.isHost) markPartyHostCommand()
        dispatchRoomAction(
            action = "play_track",
            payload = JsonObject().apply { addProperty("queueItemId", queueItemId) }
        )
    }

    fun removePartyTrack(queueItemId: String) {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.canControl) return
        dispatchRoomAction(
            action = "remove_track",
            payload = JsonObject().apply { addProperty("queueItemId", queueItemId) }
        )
    }

    fun movePartyTrack(queueItemId: String, toIndex: Int) {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.canControl) return
        dispatchRoomAction(
            action = "move_track",
            payload = JsonObject().apply {
                addProperty("queueItemId", queueItemId)
                addProperty("toIndex", toIndex)
            }
        )
    }

    fun movePartyTrackById(queueItemId: String, targetQueueItemId: String, placeAfter: Boolean = true) {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.canControl) return
        dispatchRoomAction(
            action = "move_track",
            payload = JsonObject().apply {
                addProperty("queueItemId", queueItemId)
                addProperty("targetQueueItemId", targetQueueItemId)
                addProperty("placeAfter", placeAfter)
            }
        )
    }

    fun togglePartyPlayback() {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.canControl) return
        val targetPlaying = !state.remoteIsPlaying
        if (state.isHost) markPartyHostCommand()
        val currentPos = getPlayer()?.currentPosition?.takeIf { it >= 0L }
        val payload = JsonObject().apply {
            addProperty("isPlaying", targetPlaying)
            if (currentPos != null) addProperty("positionMs", currentPos)
        }
        dispatchRoomAction("play_pause", payload)
    }

    fun nextPartyTrack() {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.canControl) return
        if (state.isHost) markPartyHostCommand()
        dispatchRoomAction("next", JsonObject())
    }

    fun previousPartyTrack() {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.canControl) return
        if (state.isHost) markPartyHostCommand()
        dispatchRoomAction("previous", JsonObject())
    }

    fun setPartyGuestControls(allowed: Boolean) {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.isHost) return
        dispatchRoomAction(
            action = "set_permissions",
            payload = JsonObject().apply { addProperty("allowGuestControls", allowed) }
        )
    }

    fun setPartyListenAlong(enabled: Boolean) {
        val state = _partyState.value
        if (!state.isConnected) return
        _partyState.update { it.copy(listenAlongEnabled = enabled) }
        if (state.isHost) {
            getPlayer()?.volume = if (enabled) 1f else 0f
            AppDiagnostics.log(
                "party",
                if (enabled) "Host: audio locale riattivato" else "Host: audio locale mutato (solo telecomando)"
            )
        } else {
            if (enabled) {
                getPlayer()?.volume = 1f
                latestPartyWireState?.let(::synchronizeGuestPartyPlayback)
            } else {
                partyGuestPlaybackJob?.cancel()
                partyGuestPlaybackJob = null
                partyGuestPlaybackTrackId = null
                getPlayer()?.pause()
            }
        }
    }

    fun requestSeek(positionMs: Long) {
        val state = _partyState.value
        if (!state.isConnected || state.isReconnecting || !state.canControl) return
        val now = elapsedRealtimeMs()
        if (now - lastSeekSentMs < 500L) return
        lastSeekSentMs = now
        if (state.isHost) markPartyHostCommand()
        val targetPos = positionMs.coerceAtLeast(0L)
        if (state.isHost || state.listenAlongEnabled) {
            getPlayer()?.seekTo(targetPos)
        }
        val durationSec = getPlayer()?.duration?.takeIf { it > 0L }?.let { (it / 1000L).toInt() }
            ?: getCurrentTrack()?.durationSeconds?.takeIf { it > 0 }
        val payload = JsonObject().apply {
            state.currentQueueItemId?.let { addProperty("queueItemId", it) }
            addProperty("isPlaying", if (state.isHost) isPlaying() else state.remoteIsPlaying)
            addProperty("positionMs", targetPos)
            if (durationSec != null && durationSec > 0) addProperty("durationSeconds", durationSec)
        }
        dispatchRoomAction("sync_playback", payload)
    }

    fun syncHostPosition(positionMs: Long) = requestSeek(positionMs)

    fun clearPartyError() = _partyState.update { it.copy(error = null) }

    companion object {
        const val SPEED_STABILIZATION_INTERVAL_MS = 500L
        const val PARTY_PREFETCH_COUNT = 3
        const val HOST_PLAYING_SYNC_INTERVAL_MS = 6_000L
        const val PARTY_HOST_COMMAND_SYNC_HOLD_MS = 1_000L
        const val PARTY_HOST_PUBLISH_RETRY_MS = 1_000L
        const val GUEST_DISCOVERY_TIMEOUT_MS = 6_000L
        const val HOST_DEPARTURE_GRACE_MS = 8_000L
        const val HOST_BACKGROUND_GRACE_MS = 120_000L
        const val PARTY_MAX_RECONNECT_ATTEMPTS = 6
        const val MISSING_RELAY_CONFIG_ERROR =
            "Relay Supabase non configurato. Aggiungi STAVE_PARTY_SUPABASE_URL e STAVE_PARTY_SUPABASE_ANON_KEY in local.properties e ricompila l'app."
        val PARTY_RECONNECT_DELAYS_MS = longArrayOf(750L, 1_500L, 3_000L, 6_000L, 10_000L, 15_000L)

        internal fun computeReconnectDelayMs(
            attempt: Int,
            randomFraction: Double = kotlin.random.Random.nextDouble()
        ): Long {
            val base = PARTY_RECONNECT_DELAYS_MS[attempt.coerceIn(0, PARTY_RECONNECT_DELAYS_MS.lastIndex)]
            val minDelay = (base / 2L).coerceAtLeast(250L)
            val fraction = randomFraction.coerceIn(0.0, 1.0)
            return minDelay + ((base - minDelay) * fraction).toLong()
        }
    }
}
