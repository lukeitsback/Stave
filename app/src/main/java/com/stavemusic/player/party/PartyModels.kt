package com.stavemusic.player.party

import androidx.annotation.Keep
import androidx.compose.runtime.Immutable
import com.stavemusic.player.BuildConfig
import com.stavemusic.player.model.Track
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

@Keep
@Immutable
data class PartyParticipant(
    val id: String = "",
    val name: String = "Ospite",
    val isHost: Boolean = false,
    val joinedAt: Double = 0.0
)

@Keep
@Immutable
data class PartyQueueItem(
    val queueItemId: String = "",
    val track: Track = Track(),
    val addedById: String = "",
    val addedByName: String = "Ospite"
)

@Immutable
data class PartyUiState(
    val isConnecting: Boolean = false,
    val isConnected: Boolean = false,
    val isReconnecting: Boolean = false,
    val roomCode: String = "",
    val isHost: Boolean = false,
    val participants: List<PartyParticipant> = emptyList(),
    val queue: List<PartyQueueItem> = emptyList(),
    val currentQueueItemId: String? = null,
    val remoteIsPlaying: Boolean = false,
    val positionSeconds: Int = 0,
    val positionMs: Long = 0L,
    val playbackUpdatedAtMs: Long = 0L,
    val listenAlongEnabled: Boolean = false,
    val allowGuestControls: Boolean = false,
    val error: String? = null,
    val ntpOffsetMs: Long = 0L,
    val ntpRttMs: Long = 0L,
    val isClockSynced: Boolean = false
) {
    val currentItem: PartyQueueItem?
        get() = queue.firstOrNull { it.queueItemId == currentQueueItemId }

    val canControl: Boolean
        get() = (isHost || allowGuestControls) && !isReconnecting
}

@Keep
data class PartyPongMessage(
    val type: String = "party_pong",
    val toId: String = "",
    val hostId: String = "",
    val clientSendMs: Long = 0L,
    val serverRecvAtMs: Long = 0L,
    val serverSentAtMs: Long = 0L
)

@Keep
data class PartyWireState(
    val type: String = "state",
    val hostId: String = "",
    val serverSentAtMs: Long = 0L,
    val roomCode: String = "",
    val participants: List<PartyParticipant> = emptyList(),
    val queue: List<PartyQueueItem> = emptyList(),
    val currentQueueItemId: String? = null,
    val isPlaying: Boolean = false,
    val positionSeconds: Int = 0,
    val positionMs: Long = 0L,
    val playbackUpdatedAtMs: Long = 0L,
    val allowGuestControls: Boolean = false,
    val revision: Int = 0
)

/**
 * Configurazione del relay stateless Supabase Realtime Broadcast.
 * I valori vengono letti da BuildConfig (popolato da local.properties / gradle.properties),
 * mai hardcodati nel sorgente.
 */
data class PartyRelayConfig(
    val supabaseUrl: String,
    val anonKey: String
) {
    val isConfigured: Boolean
        get() = supabaseUrl.isNotBlank() && anonKey.isNotBlank()

    private fun parseNormalizedEndpoint(allowInsecureLoopbackForTesting: Boolean): Pair<String, String> {
        val raw = supabaseUrl.trim().trimEnd('/')
        require(raw.isNotBlank()) { "URL relay Supabase mancante." }
        val uri = try {
            URI(raw)
        } catch (error: Exception) {
            throw IllegalArgumentException("URL relay Supabase non valido.")
        }
        val scheme = uri.scheme?.lowercase()
            ?: throw IllegalArgumentException("Schema URL relay Supabase mancante.")
        val host = uri.host?.lowercase()
            ?: throw IllegalArgumentException("Host URL relay Supabase mancante.")
        val isLoopback = host == "127.0.0.1" || host == "localhost"
        val wsScheme = when (scheme) {
            "https", "wss" -> "wss"
            "http", "ws" -> {
                if (allowInsecureLoopbackForTesting && isLoopback) {
                    "ws"
                } else {
                    throw IllegalArgumentException("Il relay Supabase deve usare HTTPS/WSS.")
                }
            }
            else -> throw IllegalArgumentException("Schema URL relay Supabase non supportato.")
        }
        val authority = if (uri.port > 0) "$host:${uri.port}" else host
        val path = uri.rawPath.orEmpty()
            .trimEnd('/')
            .removeSuffix("/realtime/v1/websocket")
            .trimEnd('/')
        return wsScheme to "$authority$path/realtime/v1/websocket"
    }

    /**
     * Costruisce l'URL WebSocket Phoenix Channels v1 con apikey nella query richiesta da Supabase.
     * Da non loggare mai in chiaro: usare sempre [redactedEndpoint].
     */
    fun buildRealtimeWebSocketUrl(allowInsecureLoopbackForTesting: Boolean = false): String {
        val key = anonKey.trim()
        require(key.isNotBlank()) { "Chiave anonima Supabase mancante." }
        val (wsScheme, endpointPath) = parseNormalizedEndpoint(allowInsecureLoopbackForTesting)
        val encodedKey = URLEncoder.encode(key, StandardCharsets.UTF_8.name())
        return "$wsScheme://$endpointPath?apikey=$encodedKey&vsn=1.0.0"
    }

    /**
     * Endpoint sicuro privo di credenziali per diagnostica e messaggi utente.
     */
    fun redactedEndpoint(allowInsecureLoopbackForTesting: Boolean = false): String {
        return try {
            val (wsScheme, endpointPath) = parseNormalizedEndpoint(allowInsecureLoopbackForTesting)
            "$wsScheme://$endpointPath"
        } catch (_: IllegalArgumentException) {
            "wss://[invalid-relay]"
        }
    }

    companion object {
        fun fromBuildConfig(): PartyRelayConfig = PartyRelayConfig(
            supabaseUrl = BuildConfig.STAVE_PARTY_SUPABASE_URL.trim(),
            anonKey = BuildConfig.STAVE_PARTY_SUPABASE_ANON_KEY.trim()
        )
    }
}
