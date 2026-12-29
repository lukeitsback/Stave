package com.stavemusic.player.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.party.PartyCoordinator
import com.stavemusic.player.party.PartyUiState
import kotlinx.coroutines.flow.StateFlow

/**
 * ViewModel dedicato alla gestione dell'ascolto sincronizzato multi-dispositivo Stave Party
 * (phone-hosted su relay stateless Supabase Realtime Broadcast).
 */
class PartyViewModel(
    private val partyCoordinator: PartyCoordinator
) : ViewModel() {

    val partyState: StateFlow<PartyUiState> get() = partyCoordinator.partyState

    val isConnected: StateFlow<Boolean> = DerivedStateFlow(partyCoordinator.partyState) {
        partyCoordinator.partyState.value.isConnected
    }

    val isHost: StateFlow<Boolean> = DerivedStateFlow(partyCoordinator.partyState) {
        partyCoordinator.partyState.value.isHost
    }

    val roomCode: StateFlow<String?> = DerivedStateFlow(partyCoordinator.partyState) {
        partyCoordinator.partyState.value.roomCode.takeIf { it.isNotBlank() }
    }

    val partyInviteCode: StateFlow<String?> get() = partyCoordinator.partyInviteCode
    val partySearchQuery: StateFlow<String> get() = partyCoordinator.partySearchQuery
    val partySearchResults: StateFlow<List<Track>> get() = partyCoordinator.partySearchResults
    val suggestedPartyTracks: StateFlow<List<Track>> get() = partyCoordinator.suggestedPartyTracks
    val isImportingPlaylist: StateFlow<Boolean> get() = partyCoordinator.isImportingPlaylist

    fun createParty(displayName: String) = partyCoordinator.createParty(displayName)
    fun createRoom(displayName: String) = createParty(displayName)
    fun joinParty(roomCode: String, displayName: String) = partyCoordinator.joinParty(roomCode, displayName)
    fun joinRoom(roomCode: String, displayName: String) = joinParty(roomCode, displayName)
    fun leaveParty() = partyCoordinator.leaveParty()
    fun leaveRoom() = leaveParty()
    fun hostPlayTrack(track: Track) = partyCoordinator.hostPlayTrack(track)
    fun handlePartyInvite(uri: Uri?) = partyCoordinator.handlePartyInvite(uri)
    fun consumePartyInvite() = partyCoordinator.consumePartyInvite()
    fun updatePartySearch(query: String) = partyCoordinator.updatePartySearch(query)
    fun addTrackToParty(track: Track) = partyCoordinator.addTrackToParty(track)
    fun addPlaylistToParty(playlist: Playlist) = partyCoordinator.addPlaylistToParty(playlist)
    fun importPlaylistToParty(playlist: Playlist) = partyCoordinator.importPlaylistToParty(playlist)
    fun refreshSuggestedPartyTracks() = partyCoordinator.refreshSuggestedPartyTracks()
    fun playPartyTrack(queueItemId: String) = partyCoordinator.playPartyTrack(queueItemId)
    fun removePartyTrack(queueItemId: String) = partyCoordinator.removePartyTrack(queueItemId)
    fun movePartyTrack(queueItemId: String, toIndex: Int) = partyCoordinator.movePartyTrack(queueItemId, toIndex)
    fun movePartyTrackById(queueItemId: String, targetQueueItemId: String, placeAfter: Boolean = true) =
        partyCoordinator.movePartyTrackById(queueItemId, targetQueueItemId, placeAfter)
    fun togglePartyPlayback() = partyCoordinator.togglePartyPlayback()
    fun togglePlayback() = togglePartyPlayback()
    fun nextPartyTrack() = partyCoordinator.nextPartyTrack()
    fun previousPartyTrack() = partyCoordinator.previousPartyTrack()
    fun setPartyGuestControls(allowed: Boolean) = partyCoordinator.setPartyGuestControls(allowed)
    fun toggleGuestControls(allowed: Boolean) = setPartyGuestControls(allowed)
    fun setPartyListenAlong(enabled: Boolean) = partyCoordinator.setPartyListenAlong(enabled)
    fun seekTo(positionMs: Long) = partyCoordinator.requestSeek(positionMs)
    fun clearPartyError() = partyCoordinator.clearPartyError()
    fun release() = partyCoordinator.leaveParty()
}
