package com.stavemusic.player.viewmodel

import androidx.lifecycle.ViewModel
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.queue.QueueCoordinator
import kotlinx.coroutines.flow.StateFlow

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * ViewModel managing the active audio playback queue, upcoming items,
 * shuffle state and repeat modes.
 */
class QueueViewModel(
    val queueCoordinator: QueueCoordinator = QueueCoordinator(),
    currentTrackFlow: StateFlow<Track?>? = null,
) : ViewModel() {

    private val _fallbackCurrentTrack = MutableStateFlow<Track?>(null)
    val currentTrack: StateFlow<Track?> = currentTrackFlow ?: _fallbackCurrentTrack.asStateFlow()

    fun setCurrentTrack(track: Track?) {
        _fallbackCurrentTrack.value = track
    }

    val queue: StateFlow<List<Track>> = queueCoordinator.queue
    val isShuffle: StateFlow<Boolean> = queueCoordinator.isShuffle
    val repeatMode: StateFlow<Int> = queueCoordinator.repeatMode

    fun setQueue(tracks: List<Track>) = queueCoordinator.setQueue(tracks)
    fun setQueueSilent(tracks: List<Track>) = queueCoordinator.setQueueSilent(tracks)
    fun updateQueue(transform: (List<Track>) -> List<Track>) = queueCoordinator.updateQueue(transform)
    fun addToQueue(track: Track, currentTrackId: String? = currentTrack.value?.id) =
        queueCoordinator.addToQueue(track, currentTrackId)
    fun appendTrack(track: Track) = queueCoordinator.appendTrack(track)
    fun playNext(track: Track, currentTrackId: String? = currentTrack.value?.id) =
        queueCoordinator.playNext(track, currentTrackId)
    fun removeTrackFromQueue(trackId: String) = queueCoordinator.removeTrackFromQueue(trackId)
    fun removeFromQueue(trackId: String) = removeTrackFromQueue(trackId)
    fun removeTracksFromQueue(trackIds: Set<String>) = queueCoordinator.removeTracksFromQueue(trackIds)
    fun moveTracksToTop(trackIds: Set<String>, currentTrackId: String? = currentTrack.value?.id) =
        queueCoordinator.moveTracksToTop(trackIds, currentTrackId)
    fun moveTracksToBottom(trackIds: Set<String>, currentTrackId: String? = currentTrack.value?.id) =
        queueCoordinator.moveTracksToBottom(trackIds, currentTrackId)
    fun clearQueue(currentTrack: Track? = null) = queueCoordinator.clearQueue(currentTrack)
    fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int, currentTrackId: String? = currentTrack.value?.id) =
        queueCoordinator.reorderQueue(fromUpcomingIndex, toUpcomingIndex, currentTrackId)
    fun reorderUpcoming(from: Int, to: Int, currentTrackId: String? = currentTrack.value?.id) =
        queueCoordinator.reorderQueue(from, to, currentTrackId)
    fun toggleShuffle(currentTrack: Track? = this.currentTrack.value): Boolean =
        queueCoordinator.toggleShuffle(currentTrack)
    fun playPlaylistShuffled(playlist: Playlist): List<Track> = queueCoordinator.playPlaylistShuffled(playlist)
    fun playTracksShuffled(
        tracks: List<Track>,
        currentPlayingTrack: Track? = currentTrack.value,
        forceNewTrack: Boolean = false,
    ): List<Track> =
        queueCoordinator.playTracksShuffled(tracks, currentPlayingTrack, forceNewTrack)
    fun resetShuffle() = queueCoordinator.resetShuffle()
    fun setRepeatMode(mode: Int) = queueCoordinator.setRepeatMode(mode)
    fun cycleRepeatMode(): Int = queueCoordinator.cycleRepeatMode()
}
