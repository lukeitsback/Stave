package com.example.spotifyclone.desktop.party

import androidx.compose.runtime.Immutable
import com.example.spotifyclone.desktop.model.DesktopTrack

@Immutable
data class PartyParticipant(
    val id: String = "",
    val name: String = "Ospite PC",
    val isHost: Boolean = false,
    val joinedAt: Double = 0.0
)

data class PartyTrackDto(
    val id: String? = "",
    val title: String? = "",
    val artist: String? = "",
    val album: String? = "",
    val coverUrl: String? = "",
    val durationSeconds: Int? = 0,
    val streamUrl: String? = "",
    val isLiked: Boolean? = false
) {
    fun toDesktopTrack(): DesktopTrack = DesktopTrack(
        id = id.orEmpty(),
        title = title.orEmpty(),
        artist = artist.orEmpty(),
        album = album.orEmpty(),
        coverUrl = coverUrl.orEmpty(),
        durationSeconds = durationSeconds ?: 0,
        streamUrl = streamUrl.orEmpty(),
        isLiked = isLiked ?: false
    )
}

fun DesktopTrack.toDto() = PartyTrackDto(
    id = id,
    title = title,
    artist = artist,
    album = album,
    coverUrl = coverUrl,
    durationSeconds = durationSeconds,
    streamUrl = streamUrl,
    isLiked = isLiked
)

@Immutable
data class PartyQueueItem(
    val queueItemId: String = "",
    val track: PartyTrackDto = PartyTrackDto(),
    val addedById: String = "",
    val addedByName: String = "Ospite PC"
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
    val listenAlongEnabled: Boolean = true,
    val allowGuestControls: Boolean = true,
    val audioTrimOffsetMs: Long = -2500L,
    val error: String? = null
) {
    val currentItem: PartyQueueItem?
        get() = queue.firstOrNull { it.queueItemId == currentQueueItemId }
}

data class PartyWireState(
    val type: String = "",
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

data class PartyRoomCredentials(
    val roomCode: String,
    val hostToken: String,
    val baseUrl: String
)
