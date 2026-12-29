package com.stavemusic.player.queue

import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class QueueCoordinator(
    private val onExoPlayerQueueUpdated: (List<Track>) -> Unit = {},
    private val onExoPlayerItemMoved: (from: Int, to: Int) -> Unit = { _, _ -> },
    private val onExoPlayerItemRemoved: (trackId: String) -> Unit = {},
) {
    private val _queue = MutableStateFlow<List<Track>>(emptyList())
    val queue: StateFlow<List<Track>> = _queue.asStateFlow()

    private val _isShuffle = MutableStateFlow(false)
    val isShuffle: StateFlow<Boolean> = _isShuffle.asStateFlow()

    private val _repeatMode = MutableStateFlow(0) // 0: OFF, 1: ALL, 2: ONE
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    private var queueBeforeShuffle: List<Track>? = null

    fun setQueue(tracks: List<Track>) {
        _queue.value = tracks
        onExoPlayerQueueUpdated(tracks)
    }

    fun setQueueSilent(tracks: List<Track>) {
        _queue.value = tracks
    }

    fun updateQueue(transform: (List<Track>) -> List<Track>) {
        val updated = transform(_queue.value)
        _queue.value = updated
        onExoPlayerQueueUpdated(updated)
    }

    fun addToQueue(track: Track, currentTrackId: String? = null) {
        if (currentTrackId != null && track.id == currentTrackId) {
            return
        }
        val currentQueue = _queue.value.toMutableList()
        val existingIndex = currentQueue.indexOfFirst { it.id == track.id }
        if (existingIndex >= 0) {
            currentQueue.removeAt(existingIndex)
        }
        currentQueue.add(track)
        _queue.value = currentQueue
        onExoPlayerQueueUpdated(currentQueue)
    }

    fun appendTrack(track: Track) {
        addToQueue(track)
    }

    fun playNext(track: Track, currentTrackId: String?) {
        val currentQueue = _queue.value.toMutableList()
        val existingIndex = currentQueue.indexOfFirst { it.id == track.id }
        if (existingIndex >= 0) {
            currentQueue.removeAt(existingIndex)
        }
        val currentIndex = currentQueue.indexOfFirst { it.id == currentTrackId }
        val insertIndex = if (currentIndex >= 0) currentIndex + 1 else 0
        currentQueue.add(insertIndex.coerceIn(0, currentQueue.size), track)
        _queue.value = currentQueue
        onExoPlayerQueueUpdated(currentQueue)
    }

    fun removeTrackFromQueue(trackId: String) {
        val filtered = _queue.value.filterNot { it.id == trackId }
        _queue.value = filtered
        onExoPlayerQueueUpdated(filtered)
        onExoPlayerItemRemoved(trackId)
    }

    fun clearQueue(currentTrack: Track? = null) {
        val next = if (currentTrack != null) listOf(currentTrack) else emptyList()
        _queue.value = next
        onExoPlayerQueueUpdated(next)
    }

    fun moveTracksToTop(trackIds: Set<String>, currentTrackId: String?) {
        if (trackIds.isEmpty()) return
        val currentQueue = _queue.value.toMutableList()
        val toMove = currentQueue.filter { trackIds.contains(it.id) && it.id != currentTrackId }
        if (toMove.isEmpty()) return

        currentQueue.removeAll { trackIds.contains(it.id) && it.id != currentTrackId }
        val newCurrentIndex = currentQueue.indexOfFirst { it.id == currentTrackId }
        val insertIndex = if (newCurrentIndex >= 0) newCurrentIndex + 1 else 0
        currentQueue.addAll(insertIndex.coerceIn(0, currentQueue.size), toMove)
        _queue.value = currentQueue
        onExoPlayerQueueUpdated(currentQueue)
    }

    fun moveTracksToBottom(trackIds: Set<String>, currentTrackId: String?) {
        if (trackIds.isEmpty()) return
        val currentQueue = _queue.value.toMutableList()
        val toMove = currentQueue.filter { trackIds.contains(it.id) && it.id != currentTrackId }
        if (toMove.isEmpty()) return

        currentQueue.removeAll { trackIds.contains(it.id) && it.id != currentTrackId }
        currentQueue.addAll(toMove)
        _queue.value = currentQueue
        onExoPlayerQueueUpdated(currentQueue)
    }

    fun removeTracksFromQueue(trackIds: Set<String>) {
        if (trackIds.isEmpty()) return
        val filtered = _queue.value.filterNot { trackIds.contains(it.id) }
        _queue.value = filtered
        onExoPlayerQueueUpdated(filtered)
        trackIds.forEach { onExoPlayerItemRemoved(it) }
    }

    fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int, currentTrackId: String?) {
        val list = _queue.value.toMutableList()
        val currentIndex = list.indexOfFirst { it.id == currentTrackId }
        val absoluteFrom = if (currentIndex >= 0) currentIndex + 1 + fromUpcomingIndex else fromUpcomingIndex
        val absoluteTo = if (currentIndex >= 0) currentIndex + 1 + toUpcomingIndex else toUpcomingIndex
        if (absoluteFrom in list.indices && absoluteTo in list.indices && absoluteFrom != absoluteTo) {
            val moved = list.removeAt(absoluteFrom)
            list.add(absoluteTo, moved)
            _queue.value = list
            onExoPlayerItemMoved(absoluteFrom, absoluteTo)
            onExoPlayerQueueUpdated(list)
        }
    }

    fun toggleShuffle(currentTrack: Track?): Boolean {
        val enable = !_isShuffle.value
        _isShuffle.value = enable
        if (enable) {
            queueBeforeShuffle = _queue.value
            _queue.value = buildList {
                currentTrack?.let(::add)
                addAll(_queue.value.filterNot { it.id == currentTrack?.id }.shuffled())
            }
        } else {
            queueBeforeShuffle?.let { _queue.value = it }
            queueBeforeShuffle = null
        }
        return enable
    }

    fun playPlaylistShuffled(playlist: Playlist): List<Track> {
        return playTracksShuffled(playlist.tracks)
    }

    fun playTracksShuffled(
        tracks: List<Track>,
        currentPlayingTrack: Track? = null,
        forceNewTrack: Boolean = false,
    ): List<Track> {
        if (tracks.isEmpty()) return emptyList()
        queueBeforeShuffle = tracks
        _isShuffle.value = true
        val shuffled = if (forceNewTrack && tracks.size > 1) {
            val candidates = if (currentPlayingTrack != null) {
                tracks.filterNot { it.id == currentPlayingTrack.id }.ifEmpty { tracks }
            } else {
                tracks
            }
            val first = candidates.random()
            val remaining = tracks.filterNot { it.id == first.id }.shuffled()
            listOf(first) + remaining
        } else if (currentPlayingTrack != null && tracks.any { it.id == currentPlayingTrack.id }) {
            buildList {
                add(currentPlayingTrack)
                addAll(tracks.filterNot { it.id == currentPlayingTrack.id }.shuffled())
            }
        } else {
            tracks.shuffled()
        }
        _queue.value = shuffled
        onExoPlayerQueueUpdated(shuffled)
        return shuffled
    }

    fun resetShuffle() {
        _isShuffle.value = false
        queueBeforeShuffle = null
    }

    fun setRepeatMode(mode: Int) {
        _repeatMode.value = mode.coerceIn(0, 2)
    }

    fun cycleRepeatMode(): Int {
        val nextMode = (_repeatMode.value + 1) % 3
        _repeatMode.value = nextMode
        return nextMode
    }

    fun getNextTrack(currentTrack: Track?): Track? {
        val currentQueue = _queue.value
        if (currentQueue.isEmpty()) return null
        if (currentTrack == null) return currentQueue.firstOrNull()

        val currentIndex = currentQueue.indexOfFirst { it.id == currentTrack.id }
        if (currentIndex < 0) return currentQueue.firstOrNull()

        return if (currentIndex + 1 < currentQueue.size) {
            currentQueue[currentIndex + 1]
        } else if (_repeatMode.value == 1) { // Repeat ALL
            currentQueue.firstOrNull()
        } else {
            null
        }
    }

    fun getPreviousTrack(currentTrack: Track?): Track? {
        val currentQueue = _queue.value
        if (currentQueue.isEmpty()) return null
        if (currentTrack == null) return currentQueue.lastOrNull()

        val currentIndex = currentQueue.indexOfFirst { it.id == currentTrack.id }
        if (currentIndex <= 0) {
            return if (_repeatMode.value == 1) currentQueue.lastOrNull() else currentQueue.firstOrNull()
        }
        return currentQueue[currentIndex - 1]
    }
}
