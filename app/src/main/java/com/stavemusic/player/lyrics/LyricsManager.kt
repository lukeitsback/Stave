package com.stavemusic.player.lyrics

import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.LyricLine
import com.stavemusic.player.model.Track
import com.stavemusic.player.network.LyricsResponse
import com.stavemusic.player.network.NetworkClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class LyricsUiState(
    val trackId: String? = null,
    val lines: List<LyricLine> = emptyList(),
    val isLoading: Boolean = false,
    val isSynced: Boolean = false,
    val isInstrumental: Boolean = false,
    val errorMessage: String? = null,
)

/** Loads and caches synced lyrics per track, publishing results through [state]. */
class LyricsManager(private val scope: CoroutineScope) {
    private val cache = ConcurrentHashMap<String, LyricsResponse>()
    private var loadJob: Job? = null
    private val _state = MutableStateFlow(LyricsUiState())
    val state: StateFlow<LyricsUiState> = _state.asStateFlow()

    fun load(track: Track, forceRefresh: Boolean = false) {
        val cacheKey = listOf(
            track.id,
            track.title,
            track.artist,
            track.album,
            track.durationSeconds.toString(),
        ).joinToString("|")

        if (!forceRefresh) {
            cache[cacheKey]?.let { cached ->
                val isSynced = cached.synced && cached.lyrics.any { it.actualTimestampMs > 0 }
                _state.value = LyricsUiState(
                    trackId = track.id,
                    lines = cached.lyrics,
                    isSynced = isSynced,
                    isInstrumental = cached.instrumental,
                )
                return
            }
            if (_state.value.trackId == track.id &&
                (_state.value.isLoading || _state.value.lines.isNotEmpty())
            ) {
                return
            }
        }

        loadJob?.cancel()
        _state.value = LyricsUiState(trackId = track.id, isLoading = true)
        loadJob = scope.launch {
            try {
                val response = LrcLibLyricsClient.fetchLyrics(
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    durationSeconds = track.durationSeconds,
                )
                val sortedLyrics = response.lyrics.sortedBy { it.actualTimestampMs }
                val isSynced = response.synced && sortedLyrics.any { it.actualTimestampMs > 0 }
                val normalizedResponse = response.copy(lyrics = sortedLyrics, synced = isSynced)
                cache[cacheKey] = normalizedResponse
                _state.value = LyricsUiState(
                    trackId = track.id,
                    lines = sortedLyrics,
                    isSynced = isSynced,
                    isInstrumental = response.instrumental,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (_state.value.trackId != track.id) return@launch
                _state.value = LyricsUiState(
                    trackId = track.id,
                    errorMessage = "Impossibile caricare il testo. Controlla la connessione e riprova.",
                )
                AppDiagnostics.log("lyrics", "Caricamento fallito per ${track.id}: ${error.message}")
            }
        }
    }

    /** Stops the in-flight load; called from the owning ViewModel's onCleared. */
    fun cancel() {
        loadJob?.cancel()
        loadJob = null
    }
}
