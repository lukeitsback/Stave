@file:Suppress("SpellCheckingInspection", "DEPRECATION")



package com.stavemusic.player.viewmodel



import com.stavemusic.player.queue.QueueCoordinator

import com.stavemusic.player.library.UserLibraryCoordinator

import com.stavemusic.player.playback.LoudnessLimiterManager

import com.stavemusic.player.playback.SmartCacheManager



import android.content.Context

import android.content.Intent

import android.content.SharedPreferences

import androidx.core.content.edit

import androidx.core.net.toUri



import android.media.AudioManager

import android.media.MediaMetadataRetriever

import android.media.audiofx.LoudnessEnhancer

import android.os.Build

import android.provider.OpenableColumns

import android.util.Log



import androidx.lifecycle.Lifecycle

import androidx.lifecycle.ProcessLifecycleOwner

import androidx.lifecycle.ViewModel

import androidx.lifecycle.viewModelScope

import androidx.media3.common.C

import androidx.media3.common.MediaItem

import androidx.media3.common.MediaMetadata

import androidx.media3.common.MimeTypes

import androidx.media3.common.PlaybackException

import androidx.media3.common.Player

import androidx.media3.common.util.UnstableApi

import androidx.media3.datasource.HttpDataSource

import androidx.media3.exoplayer.ExoPlayer

import androidx.media3.cast.CastPlayer

import androidx.media3.cast.SessionAvailabilityListener



import com.stavemusic.player.model.Album

import com.stavemusic.player.model.Artist

import com.stavemusic.player.model.Category

import com.stavemusic.player.dlna.DlnaDevice

import com.stavemusic.player.dlna.DlnaManager

import com.stavemusic.player.diagnostics.AppDiagnostics

import com.stavemusic.player.data.LibrarySnapshot

import com.stavemusic.player.importer.PlaylistImportUiState

import com.stavemusic.player.importer.MusicService

import com.stavemusic.player.importer.PlaylistImportSource

import com.stavemusic.player.importer.SpotifyPlaylistImportSource

import com.stavemusic.player.importer.TidalPlaylistImportSource

import com.stavemusic.player.importer.parsePlaylistText



import com.stavemusic.player.model.FullUserDataBackup

import com.stavemusic.player.model.ListeningStatsSnapshot

import com.stavemusic.player.model.LyricLine

import com.stavemusic.player.model.Playlist

import com.stavemusic.player.model.Track

import com.stavemusic.player.model.UserProfile

import com.stavemusic.player.model.deduplicateAlbums

import com.stavemusic.player.model.deduplicateTracks

import com.stavemusic.player.model.mergeTracks

import com.stavemusic.player.model.trackCanonicalKey

import com.stavemusic.player.network.NetworkClient

import com.stavemusic.player.network.LyricsResponse

import com.stavemusic.player.playback.MediaControllerManager

import com.stavemusic.player.playback.MusicPlaybackService

import com.stavemusic.player.playback.StreamUrlCache

import com.stavemusic.player.playback.PlaybackConnection

import com.google.android.gms.cast.framework.CastContext

import com.google.gson.reflect.TypeToken

import kotlinx.coroutines.CancellationException

import kotlinx.coroutines.Dispatchers

import kotlinx.coroutines.Job

import kotlinx.coroutines.async

import kotlinx.coroutines.awaitAll

import kotlinx.coroutines.coroutineScope

import kotlinx.coroutines.delay

import kotlinx.coroutines.flow.MutableStateFlow

import kotlinx.coroutines.flow.SharingStarted

import kotlinx.coroutines.flow.StateFlow

import kotlinx.coroutines.flow.asStateFlow

import kotlinx.coroutines.flow.collectLatest

import kotlinx.coroutines.flow.combine

import kotlinx.coroutines.flow.debounce

import kotlinx.coroutines.flow.distinctUntilChanged

import kotlinx.coroutines.flow.drop

import kotlinx.coroutines.flow.map

import kotlinx.coroutines.flow.stateIn

import kotlinx.coroutines.flow.update

import kotlinx.coroutines.flow.firstOrNull

import kotlinx.coroutines.launch

import kotlinx.coroutines.isActive

import kotlinx.coroutines.withContext

import kotlinx.coroutines.withTimeoutOrNull

import kotlinx.coroutines.sync.Mutex

import kotlinx.coroutines.sync.withLock

import java.io.File

import java.util.Locale

import java.util.concurrent.ConcurrentHashMap

import java.util.concurrent.TimeUnit

import java.util.concurrent.atomic.AtomicBoolean

import java.util.UUID



@androidx.compose.runtime.Immutable

sealed interface AccountSwitchState {

    data object Idle : AccountSwitchState

    data class Switching(val targetUserId: String?) : AccountSwitchState

    data class Failed(val error: String) : AccountSwitchState

}



@androidx.compose.runtime.Immutable

data class EqualizerPreset(

    val name: String,

    val bandGains: List<Int>,

    val bassBoost: Int = 0,

    val virtualizer: Int = 0

)



@androidx.compose.runtime.Immutable

data class EqualizerUiState(

    val enabled: Boolean = false,

    val presets: List<EqualizerPreset> = listOf(

        EqualizerPreset("Flat", listOf(0, 0, 0, 0, 0), 0, 0),

        EqualizerPreset("Bass Boost", listOf(7, 5, 1, 2, 4), 85, 30),

        EqualizerPreset("Hip Hop", listOf(6, 3, -1, 2, 4), 70, 35),

        EqualizerPreset("Pop", listOf(-1, 2, 5, 3, -1), 30, 20),

        EqualizerPreset("Rock", listOf(5, 3, -1, 3, 5), 50, 30),

        EqualizerPreset("Electronic", listOf(5, 4, 1, 3, 5), 65, 60),

        EqualizerPreset("Vocal Boost", listOf(-2, 1, 5, 4, 1), 10, 20),

        EqualizerPreset("Acoustic", listOf(3, 2, 1, 3, 4), 25, 30),

        EqualizerPreset("Jazz", listOf(3, 2, 0, 2, 4), 30, 40),

        EqualizerPreset("3D Surround", listOf(2, 1, 2, 4, 5), 40, 90),

        EqualizerPreset("Custom", listOf(0, 0, 0, 0, 0), 0, 0)

    ),

    val selectedPresetName: String = "Flat",

    val bandGainsDb: List<Int> = listOf(0, 0, 0, 0, 0),

    val bassBoostStrength: Int = 0,

    val virtualizerStrength: Int = 0

)







data class LoginResultDto(

    val success: Boolean,

    val requires2FA: Boolean = false,

    val loginTicket: String? = null,

    val maskedEmail: String? = null,

    val message: String

)



@Suppress("unused", "UnusedSymbol", "DEPRECATION")

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])

class MusicViewModel : ViewModel(), PlaybackController {





    private val _sharedMediaControllerManager = lazy {

        MediaControllerManager(appContext ?: com.stavemusic.player.StaveApp.instance)

    }

    val mediaControllerManager: MediaControllerManager

        get() = _sharedMediaControllerManager.value



    private var exoPlayer: Player? = null

    private var castPlayer: CastPlayer? = null

    private var castPlayerListener: Player.Listener? = null

    private var castSessionAvailabilityListener: SessionAvailabilityListener? = null

    private var loudnessEnhancer: android.media.audiofx.LoudnessEnhancer? = null



    private var searchJob: Job? = null

    private var playTrackJob: Job? = null

    private var equalizerPersistJob: Job? = null



    private var searchHistoryJob: Job? = null

    private var searchPrewarmJob: Job? = null

    private var backendWarmupJob: Job? = null

    private var startupStreamWarmupJob: Job? = null

    private var playbackConnectionJob: Job? = null

    private var connectivityManager: android.net.ConnectivityManager? = null

    private var connectivityCallback: android.net.ConnectivityManager.NetworkCallback? = null

    private var prefs: SharedPreferences? = null

    private var appContext: Context? = null

    private var libraryStore: com.stavemusic.player.library.LibraryStore? = null



    private val _playbackError = MutableStateFlow<String?>(null)

    val playbackError: StateFlow<String?> = _playbackError.asStateFlow()



    private val _isOffline = MutableStateFlow(false)

    val isOffline: StateFlow<Boolean> = _isOffline.asStateFlow()



    /** True when the active network connection is Wi-Fi (used to enforce Wi-Fi-only downloads). */

    private val _isOnWifi = MutableStateFlow(false)

    val isOnWifi: StateFlow<Boolean> = _isOnWifi.asStateFlow()



    val queueCoordinator: QueueCoordinator = QueueCoordinator(

        onExoPlayerQueueUpdated = { updatedQueue: List<Track> ->

            _currentTrack.value?.let { prefetchUpcomingTracks(it, updatedQueue) }

        },

        onExoPlayerItemMoved = { from: Int, to: Int ->

            viewModelScope.launch(Dispatchers.Main.immediate) {

                val player = exoPlayer ?: return@launch

                val curIdx = player.currentMediaItemIndex

                if (curIdx == C.INDEX_UNSET) return@launch

                val queueList = queueCoordinator.queue.value

                val current = _currentTrack.value

                val currentIndexInQueue = if (current != null) queueList.indexOfFirst { it.id == current.id } else -1



                val fromUpcoming = if (currentIndexInQueue >= 0) from - (currentIndexInQueue + 1) else from

                val toUpcoming = if (currentIndexInQueue >= 0) to - (currentIndexInQueue + 1) else to



                val exoFrom = curIdx + 1 + fromUpcoming

                val exoTo = curIdx + 1 + toUpcoming



                if (exoFrom in 0 until player.mediaItemCount && exoTo in 0 until player.mediaItemCount) {

                    player.moveMediaItem(exoFrom, exoTo)

                } else {

                    if (curIdx + 1 < player.mediaItemCount) {

                        player.removeMediaItems(curIdx + 1, player.mediaItemCount)

                    }

                }

                current?.let { prefetchUpcomingTracks(it, queueList) }

            }

        },

        onExoPlayerItemRemoved = { trackId: String ->

            viewModelScope.launch(Dispatchers.Main.immediate) {

                removeMediaItemsById(exoPlayer, trackId)

                removeMediaItemsById(castPlayer, trackId)

            }

        }

    )



    val userLibraryCoordinator = UserLibraryCoordinator(

        scope = viewModelScope,

        prefsProvider = { prefs },

        libraryStoreProvider = { libraryStore },

        onNotificationMessage = { msg: String -> _playbackError.value = msg },

        onTrackLikeStateChangedInPlayer = { trackId: String, isLiked: Boolean ->

            _currentTrack.value?.let { current ->

                if (current.id == trackId) {

                    _currentTrack.value = current.copy(isLiked = isLiked)

                }

            }

            _recentlyPlayedTracks.value = _recentlyPlayedTracks.value.map {

                if (it.id == trackId) it.copy(isLiked = isLiked) else it

            }

            _allTracks.value = _allTracks.value.map {

                if (it.id == trackId) it.copy(isLiked = isLiked) else it

            }

        },

        onAllTracksUpdated = { imported: List<Track> ->

            _allTracks.value = (_allTracks.value + imported).distinctBy { it.id }

        }

    )



    private val listeningStatsManager: com.stavemusic.player.stats.ListeningStatsManager = com.stavemusic.player.stats.ListeningStatsManager(

        scope = viewModelScope,

        context = appContext ?: runCatching { com.stavemusic.player.StaveApp.instance }.getOrNull(),

        prefsProvider = { prefs },

        currentTrack = { _currentTrack.value },

        isPlaying = { _isPlaying.value },

        onTrackStarted = ::recordTrackForHome,

        onStatsUpdated = {
            // Standalone 100% locale: statistiche salvate solo sul dispositivo
        },

    )



    private val downloadCoordinator = com.stavemusic.player.download.DownloadCoordinator(

        scope = viewModelScope,

        prefsProvider = { prefs },

        isOffline = { _isOffline.value },

        isOnWifi = { _isOnWifi.value },

        onMessage = { _playbackError.value = it },

        onTrackDownloaded = { persistLibrary() },

        isProEntitled = { isProEntitled() },

    )

    private val gson = com.stavemusic.player.util.appGson

    private val streamCache = com.stavemusic.player.playback.StreamUrlCache(

        prefsProvider = { prefs },

        isOnWifi = { _isOnWifi.value },

    )

    private val searchResponseCache = com.stavemusic.player.search.SearchResponseCache()

    private var streamPrefetchJob: Job? = null

    private val prefetchTriggerPolicy = com.stavemusic.player.playback.PrefetchTriggerPolicy()

    private var playbackProgressJob: Job? = null

    private var lastDlnaProgressPollAt = 0L

    @Volatile private var dlnaLastAdvancedTrackId: String? = null

    private val lyricsManager = com.stavemusic.player.lyrics.LyricsManager(viewModelScope)

    private var sleepTimerJob: Job? = null

    private var playbackRecoveryJob: Job? = null

    private var playbackStallJob: Job? = null

    private var playbackStallTrackId: String? = null

    private var castTransferJob: Job? = null

    @Volatile private var castMediaTransferred = false

    @Volatile private var castLastPositionMs = 0L

    @Volatile private var castShouldResumeLocally = false

    private var playbackRecoveryTrackId: String? = null

    private var playbackRecoveryAttempts: Int = 0

    private val playbackRecoveryFailedClients = mutableSetOf<String>()

    @Volatile private var pendingPlaybackStartedAt: Long = 0L

    @Volatile private var pendingPlaybackTrackId: String? = null

    @Volatile private var isPreemptedByOtherDevice = false

    @Volatile private var isHandlingTrackEnd = false



    // Two-Tier lifecycle osservato a livello di processo (F-19)

    private val processLifecycleObserver = object : androidx.lifecycle.DefaultLifecycleObserver {

        override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
            if (partyCoordinatorLazy.isInitialized()) {
                partyCoordinator.onAppForegrounded()
            }
        }



        override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
            if (partyCoordinatorLazy.isInitialized()) {
                partyCoordinator.onAppBackgrounded()
            }
            flushLibraryPersistence()

        }

    }

    private val partyCoordinatorLazy = lazy {
        com.stavemusic.player.party.PartyCoordinator(
            scope = viewModelScope,
            streamCache = streamCache,
            getPlayer = { currentPlayer },
            getCurrentTrack = { _currentTrack.value },
            isLiked = { trackId -> likedTrackIds.value.contains(trackId) },
            isPlaying = { _isPlaying.value },
            getProgressSeconds = { _playbackProgress.value },
            playTrackFromParty = { track: Track, q: List<Track> -> playTrack(track, q) },
            togglePlayPauseAction = { togglePlayPause() },
            resolveAudioUrl = { track: Track -> resolveAudioUrl(track) },
            buildMediaItem = { url: String, track: Track -> buildMediaItem(url, track) },
            onPlaybackError = { message: String -> _playbackError.value = message },
            onTrackChanged = { track: Track -> _currentTrack.value = track },
            onQueueChanged = { q: List<Track> -> queueCoordinator.setQueue(q) },
            onProgressChanged = { sec: Int ->
                _playbackProgress.value = sec.coerceAtLeast(0)
                _playbackPositionMs.value = sec.coerceAtLeast(0) * 1000L
            },
            canUseParty = { true },
            getSuggestedTracks = { getPartySuggestedTracks() },
            searchTracks = { query -> com.stavemusic.player.network.DeezerApiService.searchTracks(query, limit = 25) },
            isOnWifi = { _isOnWifi.value }
        )
    }

    val partyCoordinator: com.stavemusic.player.party.PartyCoordinator
        get() = partyCoordinatorLazy.value

    private val _partyViewModel = lazy {
        PartyViewModel(partyCoordinator)
    }

    val partyViewModel: PartyViewModel by _partyViewModel

    val partyState: StateFlow<com.stavemusic.player.party.PartyUiState> get() = partyViewModel.partyState
    val isPartyConnected: StateFlow<Boolean> get() = partyViewModel.isConnected
    val partyInviteCode: StateFlow<String?> get() = partyViewModel.partyInviteCode
    val partySearchQuery: StateFlow<String> get() = partyViewModel.partySearchQuery
    val partySearchResults: StateFlow<List<Track>> get() = partyViewModel.partySearchResults
    val suggestedPartyTracks: StateFlow<List<Track>> get() = partyViewModel.suggestedPartyTracks
    val isImportingPlaylist: StateFlow<Boolean> get() = partyViewModel.isImportingPlaylist

    fun getPartySuggestedTracks(): List<Track> =
        (_recentlyPlayedTracks.value + _homeRecommendations.value + likedTracksList.value)
            .distinctBy { it.id }
            .take(12)

    fun createParty(displayName: String) = partyViewModel.createParty(displayName)
    fun createRoom(displayName: String) = partyViewModel.createRoom(displayName)
    fun joinParty(roomCode: String, displayName: String) = partyViewModel.joinParty(roomCode, displayName)
    fun joinRoom(roomCode: String, displayName: String) = partyViewModel.joinRoom(roomCode, displayName)
    fun leaveParty() = partyViewModel.leaveParty()
    fun leaveRoom() = partyViewModel.leaveRoom()
    fun hostPlayTrack(track: Track) = partyViewModel.hostPlayTrack(track)
    fun handlePartyInvite(uri: android.net.Uri?) = partyViewModel.handlePartyInvite(uri)
    fun consumePartyInvite() = partyViewModel.consumePartyInvite()
    fun updatePartySearch(query: String) = partyViewModel.updatePartySearch(query)
    fun refreshSuggestedPartyTracks() = partyViewModel.refreshSuggestedPartyTracks()
    fun addTrackToParty(track: Track) = partyViewModel.addTrackToParty(track)
    fun addPlaylistToParty(playlist: Playlist) = partyViewModel.addPlaylistToParty(playlist)
    fun importPlaylistToParty(playlist: Playlist) = partyViewModel.importPlaylistToParty(playlist)
    fun playPartyTrack(queueItemId: String) = partyViewModel.playPartyTrack(queueItemId)
    fun removePartyTrack(queueItemId: String) = partyViewModel.removePartyTrack(queueItemId)
    fun movePartyTrack(queueItemId: String, toIndex: Int) = partyViewModel.movePartyTrack(queueItemId, toIndex)
    fun movePartyTrackById(queueItemId: String, targetQueueItemId: String, placeAfter: Boolean = true) =
        partyViewModel.movePartyTrackById(queueItemId, targetQueueItemId, placeAfter)
    fun togglePartyPlayback() = partyViewModel.togglePartyPlayback()
    fun nextPartyTrack() = partyViewModel.nextPartyTrack()
    fun previousPartyTrack() = partyViewModel.previousPartyTrack()
    fun setPartyGuestControls(allowed: Boolean) = partyViewModel.setPartyGuestControls(allowed)
    fun setPartyListenAlong(enabled: Boolean) = partyViewModel.setPartyListenAlong(enabled)
    fun partySeekTo(positionMs: Long) = partyViewModel.seekTo(positionMs)
    fun clearPartyError() = partyViewModel.clearPartyError()



    val searchCoordinator: com.stavemusic.player.search.SearchCoordinator by lazy {

        com.stavemusic.player.search.SearchCoordinator(

            scope = viewModelScope,

            getLocalTracks = { _allTracks.value },

            getLocalAlbums = { _allAlbums.value },

            isAlbumSaved = { album: Album -> userLibraryCoordinator.isAlbumSaved(album) },

            onAlbumSavedUpdated = { album: Album -> userLibraryCoordinator.updateSavedAlbum(album) },

            prewarmTracks = { _: String, tracks: List<Track> ->

                prewarmSearchTracks(tracks)

            },

            isOnWifi = { _isOnWifi.value },

            onRecordRecentSearchTrack = { track: Track ->

                viewModelScope.launch(Dispatchers.IO) {

                    runCatching { libraryRepository.recordRecentSearchTrack(track) }

                }

            },

            onSaveRecentSearchTracks = { tracks: List<Track> ->

                if (tracks.isEmpty()) {

                    prefs?.edit()?.remove("recent_search_tracks_json")?.apply()

                } else {

                    prefs?.edit()?.putString("recent_search_tracks_json", gson.toJson(tracks))?.apply()

                }

            },

            onSaveRecentSearchesMixed = { items: List<com.stavemusic.player.model.RecentSearchItem> ->

                if (items.isEmpty()) {

                    prefs?.edit()?.remove("recent_searches_mixed_json")?.apply()

                } else {

                    val wrappers = items.map { com.stavemusic.player.model.RecentSearchItemWrapper.fromDomain(it) }

                    prefs?.edit()?.putString("recent_searches_mixed_json", gson.toJson(wrappers))?.apply()

                }

            },

            onDeleteRecentSearchTrack = { trackId: String ->

                viewModelScope.launch(Dispatchers.IO) {

                    runCatching { libraryRepository.deleteRecentSearchTrack(trackId) }

                }

            },

            onClearRecentSearchTracks = {

                prefs?.edit()?.remove("recent_search_tracks_json")?.apply()

                viewModelScope.launch(Dispatchers.IO) {

                    runCatching { libraryRepository.clearRecentSearchTracks() }

                }

            },

        )

    }



    val playlistImportCoordinator: com.stavemusic.player.importer.PlaylistImportCoordinator by lazy {

        com.stavemusic.player.importer.PlaylistImportCoordinator(

            scope = viewModelScope,

            getUserPlaylists = { userPlaylists.value },

            onSaveUserPlaylists = { playlists: List<Playlist> ->

                userLibraryCoordinator.restore(

                    currentLibrarySnapshot().copy(playlists = playlists)

                )

            },

        )

    }



    val equalizerCoordinator: com.stavemusic.player.audiofx.EqualizerCoordinator by lazy {

        com.stavemusic.player.audiofx.EqualizerCoordinator(

            scope = viewModelScope,

            onSavePreferences = { enabled: Boolean, preset: String, gains: String, bass: Int, virt: Int ->

                prefs?.edit()?.let { edit ->

                    edit.putBoolean("eq_enabled", enabled)

                    edit.putString("eq_preset", preset)

                    edit.putString("eq_gains", gains)

                    edit.putInt("eq_bass", bass)

                    edit.putInt("eq_virtualizer", virt)

                    edit.apply()

                }

            },

            canUseEqualizer = { isProEntitled() },

            // I DSP hardware (Equalizer/BassBoost/Virtualizer) appartengono a MusicPlaybackService:

            // MusicViewModel funge da facade UI e inoltra gli aggiornamenti su Dispatchers.Main.immediate.

            attachHardwareLocally = false,

            onStateChanged = { state -> PlaybackConnection.applyEqualizerState(state) },

        )

    }



    val audioQuality: StateFlow<com.stavemusic.player.playback.AudioQuality> get() = playerViewModel.audioQuality

    val currentModifierPreset: StateFlow<com.stavemusic.player.audio.ModifierPreset> get() = playerViewModel.currentModifierPreset

    val sleepTimerMinutes: StateFlow<Int?> get() = playerViewModel.sleepTimerMinutes

    val sleepTimerRemainingMs: StateFlow<Long?> get() = playerViewModel.sleepTimerRemainingMs



    private val _isAutoplayEnabled = MutableStateFlow(true)

    val isAutoplayEnabled: StateFlow<Boolean> = _isAutoplayEnabled.asStateFlow()



    private val _isLoadingRadio = MutableStateFlow(false)

    val isLoadingRadio: StateFlow<Boolean> = _isLoadingRadio.asStateFlow()



    fun setModifierPreset(preset: com.stavemusic.player.audio.ModifierPreset) {

        playerViewModel.setModifierPreset(preset)

    }



    fun setAudioQuality(quality: com.stavemusic.player.playback.AudioQuality) {

        playerViewModel.setAudioQuality(quality)

    }



    fun setSleepTimer(minutes: Int?, endOfTrack: Boolean = false) {

        playerViewModel.setSleepTimer(minutes, endOfTrack)

    }



    fun toggleAutoplay() {

        val next = !_isAutoplayEnabled.value

        _isAutoplayEnabled.value = next

        appContext?.getSharedPreferences("stave_audio_settings", Context.MODE_PRIVATE)

            ?.edit()

            ?.putBoolean("autoplay_enabled", next)

            ?.apply()

    }



    fun setAutoplayEnabled(enabled: Boolean) {

        _isAutoplayEnabled.value = enabled

        appContext?.getSharedPreferences("stave_audio_settings", Context.MODE_PRIVATE)

            ?.edit()

            ?.putBoolean("autoplay_enabled", enabled)

            ?.apply()

    }



    fun startRadioFromTrack(seedTrack: Track) {

        viewModelScope.launch {

            _isLoadingRadio.value = true

            AppDiagnostics.log("radio", "Generazione stazione radio per '${seedTrack.title}' - ${seedTrack.artist}")

            val radioTracks = NetworkClient.fetchTrackRadio(seedTrack, limit = 30)

            _isLoadingRadio.value = false

            val combinedQueue = if (radioTracks.isNotEmpty()) {

                val withoutSeed = radioTracks.filterNot { it.id == seedTrack.id || (it.title.equals(seedTrack.title, true) && it.artist.equals(seedTrack.artist, true)) }

                listOf(seedTrack) + withoutSeed

            } else {

                listOf(seedTrack)

            }

            playTrack(seedTrack, combinedQueue)

        }

    }



    fun triggerAutoplay(seedTrack: Track) {

        if (!_isAutoplayEnabled.value) return

        viewModelScope.launch {

            AppDiagnostics.log("autoplay", "Autoplay attivato: caricamento brani radio correlati a '${seedTrack.title}'")

            val radioTracks = NetworkClient.fetchTrackRadio(seedTrack, limit = 20)

            val currentQueue = queue.value

            val filtered = radioTracks.filterNot { rt ->

                currentQueue.any { it.id == rt.id || (it.title.equals(rt.title, true) && it.artist.equals(rt.artist, true)) }

            }

            if (filtered.isNotEmpty()) {

                queueCoordinator.updateQueue { current -> current + filtered }

                AppDiagnostics.log("autoplay", "Autoplay: accodati ${filtered.size} nuovi brani radio")

                if (exoPlayer?.isPlaying == false) {

                    filtered.firstOrNull()?.let { next -> playTrack(next, queue.value) }

                }

            }

        }

    }



    fun prefetchAutoplayQueue(seedTrack: Track) {

        if (!_isAutoplayEnabled.value) return

        viewModelScope.launch(Dispatchers.IO) {

            try {

                AppDiagnostics.log("autoplay", "Pre-popolamento coda autoplay per '${seedTrack.title}'")

                val radioTracks = NetworkClient.fetchTrackRadio(seedTrack, limit = 15)

                val currentQueue = queue.value

                val filtered = radioTracks.filterNot { rt ->

                    currentQueue.any { it.id == rt.id || (it.title.equals(rt.title, true) && it.artist.equals(rt.artist, true)) }

                }

                if (filtered.isNotEmpty()) {

                    withContext(Dispatchers.Main.immediate) {

                        if (_currentTrack.value?.id == seedTrack.id) {

                            queueCoordinator.updateQueue { current -> current + filtered }

                            AppDiagnostics.log("autoplay", "Pre-popolamento: accodati ${filtered.size} brani consigliati in background")

                        }

                    }

                }

            } catch (e: Exception) {

                AppDiagnostics.log("autoplay", "Errore prefetch autoplay: ${e.message}")

            }

        }

    }



    init {

        viewModelScope.launch {

            com.stavemusic.player.core.event.AppEventBus.events.collect { action ->

                when (action) {

                    is com.stavemusic.player.core.event.PlaybackAction.PlayTrack -> {

                        val track = _allTracks.value.firstOrNull { it.id == action.trackId }

                            ?: queue.value.firstOrNull { it.id == action.trackId }

                        if (track != null) playTrack(track)

                    }

                    is com.stavemusic.player.core.event.PlaybackAction.Pause -> {

                        ensureLocalPlaybackPlayer()?.pause()

                    }

                    is com.stavemusic.player.core.event.PlaybackAction.TogglePlayPause -> {

                        togglePlayPause()

                    }

                    is com.stavemusic.player.core.event.PlaybackAction.SeekTo -> {

                        seekToMs(action.positionMs)

                    }

                    is com.stavemusic.player.core.event.PlaybackAction.AudioSessionBound -> {

                        equalizerCoordinator.setupEqualizerEffects(action.sessionId)

                    }

                    is com.stavemusic.player.core.event.PlaybackAction.ErrorMessage -> {

                        _playbackError.value = action.message

                    }

                }

            }

        }

        // La sincronizzazione automatica cloud multi-dispositivo è gestita centralmente

        // Libreria salvata in locale su Room (standalone 100%).

        runCatching {

            val mainLooper = android.os.Looper.getMainLooper()

            if (mainLooper != null && android.os.Looper.myLooper() == mainLooper) {

                ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver)

            } else if (mainLooper != null) {

                android.os.Handler(mainLooper).post {

                    runCatching { ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver) }

                }

            }

        }

    }



    private val onboardingCoordinatorLazy = lazy {

        com.stavemusic.player.onboarding.OnboardingCoordinator(

            scope = viewModelScope,

            onOnboardingComplete = { name: String, avatarUrl: String, selectedArtists: List<Artist> ->

                prefs?.edit()?.putBoolean(ONBOARDING_COMPLETED_PREFS_KEY, true)?.apply()

                com.stavemusic.player.account.AuthManager.setOnboardingCompleted(true)

                updateUserProfile(name, avatarUrl)

                val currentFollowed = followedArtists.value

                val merged = (selectedArtists + currentFollowed).distinctBy { it.id.ifBlank { it.name.lowercase() } }

                userLibraryCoordinator.restore(currentLibrarySnapshot().copy(followedArtists = merged))

                buildHomeRecommendations(selectedArtists)

            },

        )

    }

    val onboardingCoordinator: com.stavemusic.player.onboarding.OnboardingCoordinator get() = onboardingCoordinatorLazy.value



    val exploreCoordinator: com.stavemusic.player.explore.ExploreCoordinator by lazy {

        val appCtx = appContext ?: com.stavemusic.player.StaveApp.instance

        val explorePrefs = appCtx.getSharedPreferences("sonora_explore_cache", Context.MODE_PRIVATE)

        com.stavemusic.player.explore.ExploreCoordinator(

            scope = viewModelScope,

            context = appCtx,

            prefs = explorePrefs,

            gson = gson

        )

    }



    val dlnaManager = DlnaManager()



    // DLNA casting state exposed to UI

    private val _isDlnaCasting = MutableStateFlow(false)

    val isDlnaCasting: StateFlow<Boolean> = _isDlnaCasting.asStateFlow()



    private val _dlnaCurrentDevice = MutableStateFlow<DlnaDevice?>(null)

    val dlnaCurrentDevice: StateFlow<DlnaDevice?> = _dlnaCurrentDevice.asStateFlow()



    // Cast session state exposed to UI (e.g. to show "Casting to ..." indicators)

    private val _isCasting = MutableStateFlow(false)

    val isCasting: StateFlow<Boolean> = _isCasting.asStateFlow()



    /**

     * The player currently driving playback.

     * - When a Cast session is active, this returns the [castPlayer] (media is sent to the receiver).

     * - When a DLNA session is active, returns null: playback is remote and controlled via [dlnaManager],

     *   so the local player must be left idle.

     * - Otherwise it returns the local [exoPlayer].

     * Returns null only if neither player is the active source.

     */

    private val currentPlayer: Player?

        get() = when {

            _isDlnaCasting.value -> null

            isCastingActive -> castPlayer

            else -> exoPlayer

        }



    /** True se il Cast player è attivo e in riproduzione su un dispositivo remoto. */

    private val isCastingActive: Boolean

        get() = _isCasting.value && castPlayer?.isCastSessionAvailable == true



    // Real categories



    // State Flows

    private val _currentTrack = MutableStateFlow<Track?>(null)

    override val currentTrack: StateFlow<Track?> = _currentTrack.asStateFlow()



    private val _isPlaying = MutableStateFlow(false)

    override val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()



    private val _isBuffering = MutableStateFlow(false)

    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()



    private val _playbackProgress = MutableStateFlow(0)

    override val playbackProgress: StateFlow<Int> = _playbackProgress.asStateFlow()



    private val _playbackPositionMs = MutableStateFlow(0L)

    val playbackPositionMs: StateFlow<Long> = _playbackPositionMs.asStateFlow()



    private val accountSwitchMutex = kotlinx.coroutines.sync.Mutex()

    @Volatile private var isSyncSuspended = false

    @Volatile private var activeUserId: String? = null



    private val _accountSwitchState = MutableStateFlow<AccountSwitchState>(AccountSwitchState.Idle)

    val accountSwitchState: StateFlow<AccountSwitchState> = _accountSwitchState.asStateFlow()



    private val _playbackStatusMessage = MutableStateFlow<String?>(null)

    val playbackStatusMessage: StateFlow<String?> = _playbackStatusMessage.asStateFlow()



    private val _currentPlayingPlaylistId = MutableStateFlow<String?>(null)

    val currentPlayingPlaylistId: StateFlow<String?> = _currentPlayingPlaylistId.asStateFlow()



    private val _dailyMixes = MutableStateFlow<List<Playlist>>(emptyList())

    val dailyMixes: StateFlow<List<Playlist>> = _dailyMixes.asStateFlow()



    private val _isDailyMixLoading = MutableStateFlow(false)

    val isDailyMixLoading: StateFlow<Boolean> = _isDailyMixLoading.asStateFlow()



    private val dailyMixCoordinator by lazy {

        com.stavemusic.player.recommendation.DailyMixCoordinator(appContext ?: com.stavemusic.player.StaveApp.instance)

    }



    val lyricsState: StateFlow<com.stavemusic.player.lyrics.LyricsUiState> = lyricsManager.state



    val queueViewModel: QueueViewModel by lazy { QueueViewModel(queueCoordinator, _currentTrack.asStateFlow()) }

    private val _playerViewModel = lazy {

        PlayerViewModel(

            mediaControllerManager = mediaControllerManager,

            playbackProgressFlow = _playbackProgress.asStateFlow(),

            playbackPositionMsFlow = _playbackPositionMs.asStateFlow(),

            externalScope = viewModelScope

        )

    }

    val playerViewModel: PlayerViewModel by _playerViewModel



    val libraryRepository: com.stavemusic.player.data.LibraryRepository by lazy {

        com.stavemusic.player.data.LibraryRepository(appContext ?: com.stavemusic.player.StaveApp.instance, activeUserId)

    }



    private val _searchViewModel = lazy {

        SearchViewModel(searchCoordinator)

    }

    val searchViewModel: SearchViewModel by _searchViewModel



    private val _audioFxViewModel = lazy {

        AudioFxViewModel(equalizerCoordinator, mediaControllerManager)

    }

    val audioFxViewModel: AudioFxViewModel by _audioFxViewModel

    val equalizerViewModel: EqualizerViewModel get() = audioFxViewModel



    val downloadViewModel: DownloadViewModel by lazy {

        DownloadViewModel(downloadCoordinator)

    }



    override val isShuffle: StateFlow<Boolean> = queueCoordinator.isShuffle

    val repeatMode: StateFlow<Int> = queueCoordinator.repeatMode

    override val isRepeat: StateFlow<Boolean> = queueCoordinator.repeatMode.map { mode: Int -> mode != 0 }.stateIn(

        viewModelScope, SharingStarted.Eagerly, false

    )

    override val queue: StateFlow<List<Track>> = queueCoordinator.queue



    private val _sleepTimerRemainingSeconds = MutableStateFlow<Int?>(null)

    val sleepTimerRemainingSeconds: StateFlow<Int?> = _sleepTimerRemainingSeconds.asStateFlow()



    // Fail-closed: attivo solo dopo checkActivation(); i gate Pro nei coordinator

    // si affidano a questo stato tramite isProEntitled().

    private val _isActivated = MutableStateFlow(false)

    val isActivated: StateFlow<Boolean> = _isActivated.asStateFlow()



    /** Unica fonte di verità per i gate Pro, condivisa da UI e coordinator. */

    private fun isProEntitled(): Boolean {

        val ctx = appContext ?: return false

        return com.stavemusic.player.account.Entitlements.isProEntitled(ctx, _isActivated.value)

    }



    val equalizerState: StateFlow<EqualizerUiState> get() = equalizerCoordinator.equalizerState







    val listeningStats: StateFlow<ListeningStatsSnapshot> = listeningStatsManager.state



    private val audioSessionListener = object : Player.Listener {

        override fun onAudioSessionIdChanged(audioSessionId: Int) {

            // Hardware DSP lifecycle e binding audioSessionId gestiti in MusicPlaybackService

            attachLoudnessEnhancer(audioSessionId)

        }

    }



    private val localPlayerListener = object : Player.Listener {

        override fun onIsPlayingChanged(playing: Boolean) {

            _isPlaying.value = playing

            if (playing) {

                _isBuffering.value = false

                cancelPlaybackStallRecovery()

                listeningStatsManager.onPlaybackStarted()

            } else {

                listeningStatsManager.onPlaybackPaused()

            }

            if (partyCoordinatorLazy.isInitialized()) {
                partyCoordinator.onPlaybackStateChanged(playing)
            }

            if (playing && pendingPlaybackStartedAt > 0L &&

                exoPlayer?.currentMediaItem?.mediaId == pendingPlaybackTrackId

            ) {

                com.stavemusic.player.diagnostics.PlaybackLatencyTracker.onFirstAudioPlaying()

                AppDiagnostics.log(

                    "performance",

                    "Audio avviato in ${android.os.SystemClock.elapsedRealtime() - pendingPlaybackStartedAt}ms",

                )

                pendingPlaybackStartedAt = 0L

                pendingPlaybackTrackId = null

            }

            if (playing) ensurePlaybackProgressLoop() else stopPlaybackProgressLoopIfIdle()

        }



        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {

            val player = exoPlayer ?: return

            if (playWhenReady && player.playbackState == Player.STATE_BUFFERING) {

                schedulePlaybackStallRecovery(player)

            } else if (!playWhenReady) {

                _isBuffering.value = false

                cancelPlaybackStallRecovery()

            }

        }



        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {

            isHandlingTrackEnd = false

            if (mediaItem == null) {

                if (pendingPlaybackTrackId != null) {

                    // Ignore transition to null if we are preparing a new track

                    return

                }

                _currentTrack.value = null

                playerViewModel.updateCurrentTrack(null)

                return

            }

            val trackId = mediaItem.mediaId.takeIf { it.isNotBlank() } ?: run {

                if (pendingPlaybackTrackId != null) return

                _currentTrack.value = null

                playerViewModel.updateCurrentTrack(null)

                return

            }

            val pendingId = pendingPlaybackTrackId

            if (pendingId != null && trackId != pendingId) {

                AppDiagnostics.log("media", "Transizione ignorata ($trackId) in favore della richiesta utente ($pendingId)")

                return

            }

            listeningStatsManager.flush(forcePersist = true)

            listeningStatsManager.onTrackChanged()

            prefetchTriggerPolicy.onTrackChanged()

            queue.value.firstOrNull { it.id == trackId }?.let { track ->

                val homeTrack = track.copy(isLiked = likedTrackIds.value.contains(track.id))

                _currentTrack.value = homeTrack

                playerViewModel.updateCurrentTrack(homeTrack)

                _playbackProgress.value = 0

                // Keep the tail of the queue warm as playback advances.

                prefetchUpcomingTracks(track, queue.value)

            }

            if (exoPlayer?.isPlaying == true) listeningStatsManager.recordCurrentTrackStarted()

        }



        override fun onPlaybackStateChanged(state: Int) {

            val player = exoPlayer ?: return

            _isBuffering.value = state == Player.STATE_BUFFERING && player.playWhenReady && !player.isPlaying

            val duration = player.duration

            if (state == Player.STATE_READY) {

                com.stavemusic.player.diagnostics.PlaybackLatencyTracker.onPlaybackStateReady()

                _isBuffering.value = false

                cancelPlaybackStallRecovery()

                if (partyCoordinatorLazy.isInitialized()) {
                    partyCoordinator.onPlayerReadySync(player)
                }

                if (duration > 0) {

                    publishDurationToSystemPlayer(player, duration)

                    val streamSeconds = (duration / 1000).toInt()

                    _currentTrack.value?.let { current ->

                        // Aggiorna la durata non appena il player è READY (> 0s),

                        // eliminando la soglia arbitraria di 45s che bloccava album e singoli corti.

                        if (streamSeconds > 0 && current.durationSeconds != streamSeconds) {

                            _currentTrack.value = current.copy(durationSeconds = streamSeconds)

                        }

                    }

                }

            } else if (state == Player.STATE_BUFFERING && player.playWhenReady) {

                schedulePlaybackStallRecovery(player)

            } else if (state == Player.STATE_ENDED) {

                cancelPlaybackStallRecovery()

                if (isHandlingTrackEnd) return

                // Una traccia è terminata realmente SOLO se:

                // 1) Non c'è una risoluzione/avvio in corso (pendingPlaybackTrackId == null)

                // 2) Il player non è in fase transitoria di buffering

                // 3) Il player possiede effettivamente item (non è stato appena svuotato o rilasciato)

                // 4) L'item terminato corrisponde alla traccia corrente monitorata

                if (pendingPlaybackTrackId != null || _isBuffering.value || player.mediaItemCount == 0 || player.currentMediaItem == null) {

                    AppDiagnostics.log("playback", "STATE_ENDED ignorato: player vuoto, buffering o transizione in corso (pending=$pendingPlaybackTrackId)")

                    return

                }

                val current = _currentTrack.value

                if (player.currentMediaItem?.mediaId != current?.id) {

                    AppDiagnostics.log("playback", "STATE_ENDED ignorato: mediaId (${player.currentMediaItem?.mediaId}) != current (${current?.id})")

                    return

                }

                AppDiagnostics.log("playback", "Player ha raggiunto STATE_ENDED per track=${current?.title}")

                isHandlingTrackEnd = true

                if (repeatMode.value == 2) {

                    // Modalità Ripeti 1 (Player.REPEAT_MODE_ONE): riavvia dall'inizio senza scorrere la coda

                    player.seekTo(0L)

                    player.prepare()

                    player.play()

                    isHandlingTrackEnd = false

                } else {

                    playNextTrack()

                }

            } else if (state == Player.STATE_IDLE) {

                cancelPlaybackStallRecovery()

            }

        }



        override fun onPlayerError(error: PlaybackException) {

            _isBuffering.value = false

            pendingPlaybackStartedAt = 0L

            pendingPlaybackTrackId = null

            isHandlingTrackEnd = false

            val activePlayer = mediaControllerManager?.player?.value ?: PlaybackConnection.currentPlayer()

            if (activePlayer !== exoPlayer) {

                // Honor can report a release timeout while Android is intentionally destroying

                // the idle service. It is not a failure of the selected song and must not start

                // stream recovery against a player that no longer exists.

                AppDiagnostics.log("media", "Errore del player ignorato durante il rilascio del servizio")

                exoPlayer = null

                cancelPlaybackStallRecovery()

                return

            }

            AppDiagnostics.log(

                "player",

                "Errore servizio audio code=${error.errorCode} queue=${queue.value.size}",

                error,

            )

            recoverFromPlaybackError(error)

        }



        override fun onEvents(player: Player, events: Player.Events) {

            val positionMs = player.currentPosition

            // During buffering Media3 may expose a changing position while playWhenReady

            // is true. Do not move the UI slider until audio is actually being rendered.

            if (player.isPlaying && player.duration > 0) {

                val newProgress = (positionMs / 1000L).toInt()

                if (_playbackProgress.value != newProgress) {

                    _playbackProgress.value = newProgress

                }

            }

            // Keep a thread-safe snapshot of the buffered window so background

            // coroutines (prewarm, warmLikelyFirstStreams) never need to touch the

            // ExoPlayer instance from a non-Main dispatcher.

            _totalBufferedDurationMs.value = player.totalBufferedDuration

        }

    }



    // Home Recommendations & Recently Played

    private val _homeRecommendations = MutableStateFlow<List<Track>>(emptyList())

    val homeRecommendations: StateFlow<List<Track>> = _homeRecommendations.asStateFlow()



    private val _recentlyPlayedTracks = MutableStateFlow<List<Track>>(emptyList())

    val recentlyPlayedTracks: StateFlow<List<Track>> = _recentlyPlayedTracks.asStateFlow()



    private val _recentlyPlayedAlbums = MutableStateFlow<List<Album>>(emptyList())

    val recentlyPlayedAlbums: StateFlow<List<Album>> = _recentlyPlayedAlbums.asStateFlow()



    private val _allTracks = MutableStateFlow<List<Track>>(emptyList())

    val allTracks: StateFlow<List<Track>> = _allTracks.asStateFlow()



    private val _allAlbums = MutableStateFlow<List<Album>>(emptyList())

    val allAlbums: StateFlow<List<Album>> = _allAlbums.asStateFlow()



    // Coordinator Flow Aliases

    val onboardingCompleted: StateFlow<Boolean?> get() = onboardingCoordinator.onboardingCompleted

    val onboardingArtists: StateFlow<List<Artist>> get() = onboardingCoordinator.onboardingArtists

    val onboardingSearchResults: StateFlow<List<Artist>> get() = onboardingCoordinator.searchResults

    val isOnboardingSearching: StateFlow<Boolean> get() = onboardingCoordinator.isSearching



    val searchQuery: StateFlow<String> get() = searchCoordinator.searchQuery

    val isSearching: StateFlow<Boolean> get() = searchCoordinator.isSearching

    val recentSearches: StateFlow<List<com.stavemusic.player.model.RecentSearchItem>> get() = searchCoordinator.recentSearches

    val searchResults: StateFlow<List<Track>> get() = searchCoordinator.searchResults

    val searchAlbumResults: StateFlow<List<Album>> get() = searchCoordinator.searchAlbumResults

    val searchArtistResults: StateFlow<List<Artist>> get() = searchCoordinator.searchArtistResults

    val selectedAlbumDetails: StateFlow<Album?> get() = searchCoordinator.selectedAlbumDetails

    val albumDetailsLoading: StateFlow<Boolean> get() = searchCoordinator.albumDetailsLoading

    val albumDetailsError: StateFlow<String?> get() = searchCoordinator.albumDetailsError

    val selectedArtistDetails: StateFlow<Artist?> get() = searchCoordinator.selectedArtistDetails

    val artistTracks: StateFlow<List<Track>> get() = searchCoordinator.artistTracks

    val featuringTracks: StateFlow<List<Track>> get() = searchCoordinator.featuringTracks

    val artistAlbums: StateFlow<List<Album>> get() = searchCoordinator.artistAlbums



    /**

     * Cached snapshot of [ExoPlayer.totalBufferedDuration] updated by [localPlayerListener]

     * on the Main thread. Background coroutines must read this StateFlow instead of accessing

     * [exoPlayer] directly to avoid the "Player accessed on wrong thread" crash that occurs

     * when the Main Looper is busy during a Wi-Fi → mobile data network transition.

     */

    private val _totalBufferedDurationMs = MutableStateFlow(0L)







    fun clearPlaybackError() {

        _playbackError.value = null

    }



    fun registerNetworkCallback(context: Context) {

        if (connectivityCallback != null) return

        val appContext = context.applicationContext

        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return



        fun updateConnectivity(caps: android.net.NetworkCapabilities?) {

            val online = caps?.hasCapability(

                android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET

            ) == true && caps.hasCapability(

                android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED

            )

            val offline = !online

            val stateChanged = _isOffline.value != offline

            val onWifi = caps?.hasTransport(

                android.net.NetworkCapabilities.TRANSPORT_WIFI

            ) == true

            val routeChanged = _isOnWifi.value != onWifi

            _isOffline.value = offline

            _isOnWifi.value = onWifi

            NetworkClient.updateNetworkRoute(onWifi)



            if (routeChanged) {

                // Work started on the previous route must not repopulate the cache after the

                // incompatible entries below have been removed.

                streamCache.onNetworkRouteChanged()

                streamCache.discardRouteBound()

                backendWarmupJob?.cancel()

                backendWarmupJob = null

                startupStreamWarmupJob?.cancel()

                searchPrewarmJob?.cancel()

                streamPrefetchJob?.cancel()

            }



            if (!stateChanged && !routeChanged) return

            AppDiagnostics.log(

                "network",

                when {

                    offline -> "Connessione internet assente"

                    routeChanged && onWifi -> "Connessione passata al Wi-Fi"

                    routeChanged -> "Connessione passata ai dati mobili"

                    else -> "Connessione internet ripristinata"

                },

            )

            if (offline) {

                backendWarmupJob?.cancel()

                backendWarmupJob = null

                NetworkClient.invalidateBackendSelection()

                startupStreamWarmupJob?.cancel()

                searchPrewarmJob?.cancel()

                streamPrefetchJob?.cancel()

            } else {

                streamCache.discardIncompatibleWithCurrentNetwork()

                if (routeChanged) {
                    if (partyCoordinatorLazy.isInitialized()) {
                        partyCoordinator.onNetworkRouteChanged()
                    }
                    // Give Android 200ms to finish establishing the new network route

                    // before launching prewarm coroutines. Without this pause the Main

                    // Looper is overwhelmed by ConnectivityManager callbacks, StateFlow

                    // collectors, and ExoPlayer error-recovery all firing at once,

                    // which previously caused the WorkManager ForegroundService timeout.

                    viewModelScope.launch(Dispatchers.IO) {

                        delay(200L)

                        warmLikelyFirstStreams(postRouteChange = true)

                    }

                } else {

                    warmLikelyFirstStreams()

                }

            }

        }



        val checkOnline = {

            val activeNetwork = cm.activeNetwork

            val caps = if (activeNetwork != null) cm.getNetworkCapabilities(activeNetwork) else null

            updateConnectivity(caps)

        }



        checkOnline()



        try {

            val callback = object : android.net.ConnectivityManager.NetworkCallback() {

                override fun onAvailable(network: android.net.Network) {

                    streamCache.onNetworkRouteChanged()

                    streamCache.discardRouteBound()

                    backendWarmupJob?.cancel()

                    backendWarmupJob = null

                    NetworkClient.invalidateBackendSelection()

                    checkOnline()

                    if (partyCoordinatorLazy.isInitialized() && partyCoordinator.partyState.value.isReconnecting) {
                        partyCoordinator.retryPartyConnectionNow()
                    }

                    warmBackendEndpoint()

                }



                override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {

                    updateConnectivity(caps)

                }



                override fun onLost(network: android.net.Network) {

                    // This is the default-network callback: losing it means there is no usable

                    // route until Android reports a replacement through onAvailable.

                    streamCache.onNetworkRouteChanged()

                    streamCache.discardRouteBound()

                    updateConnectivity(null)

                }

            }

            cm.registerDefaultNetworkCallback(callback)

            connectivityManager = cm

            connectivityCallback = callback

        } catch (e: Exception) {

            Log.e("MusicViewModel", "Error registering network callback: ${e.message}")

        }

    }



    private fun warmBackendEndpoint() {

        if (_isOffline.value || backendWarmupJob?.isActive == true) return

        backendWarmupJob = viewModelScope.launch(Dispatchers.IO) {

            NetworkClient.warmUpBackend()

        }

    }



    private fun attachLocalPlaybackPlayer(player: Player) {

        if (exoPlayer === player) return

        exoPlayer?.let { previous ->

            runCatching {

                previous.removeListener(localPlayerListener)

                previous.removeListener(audioSessionListener)

                previous.pause()

                previous.stop()

                previous.clearMediaItems()

            }

        }

        exoPlayer = player

        player.removeListener(localPlayerListener)

        player.addListener(localPlayerListener)

        // Lo shuffle è espresso dall'ordine della coda (QueueCoordinator), non dalla timeline

        // interna di ExoPlayer: tenerlo sempre disabilitato evita il doppio shuffle e mantiene

        // l'ordine mostrato in coda coerente con l'avanzamento reale.

        player.shuffleModeEnabled = false

        player.repeatMode = when (repeatMode.value) {

            1 -> Player.REPEAT_MODE_ALL

            2 -> Player.REPEAT_MODE_ONE

            else -> Player.REPEAT_MODE_OFF

        }

        setupLoudnessEnhancer(player)

    }



    private fun observePlaybackConnection() {

        val manager = mediaControllerManager ?: return

        if (playbackConnectionJob?.isActive == true) return

        playbackConnectionJob = viewModelScope.launch {

            launch {

                manager.player.collectLatest { connectedPlayer ->

                    when {

                        connectedPlayer == null && exoPlayer != null -> {

                            exoPlayer?.let { stalePlayer ->

                                runCatching {

                                    stalePlayer.removeListener(localPlayerListener)

                                    stalePlayer.removeListener(audioSessionListener)

                                    stalePlayer.pause()

                                    stalePlayer.stop()

                                    stalePlayer.clearMediaItems()

                                }

                            }

                            exoPlayer = null

                            _isPlaying.value = false

                            _isBuffering.value = false

                            cancelPlaybackStallRecovery()

                            AppDiagnostics.log("media", "Interfaccia scollegata dal servizio musicale terminato")

                        }

                        connectedPlayer != null && exoPlayer !== connectedPlayer -> {

                            attachLocalPlaybackPlayer(connectedPlayer)

                        }

                    }

                }

            }

            launch {

                manager.audioSessionId.collectLatest { sessionId ->

                    if (sessionId != 0 && sessionId != C.AUDIO_SESSION_ID_UNSET) {

                        attachLoudnessEnhancer(sessionId)

                        audioFxViewModel.onAudioSessionIdChanged(sessionId)

                    }

                }

            }

        }

    }



    /** Restores the playback connection if Android destroyed the playback service. */

    private fun ensureLocalPlaybackPlayer(): Player? {

        val context = appContext ?: return null

        val manager = mediaControllerManager

        manager.connect()



        // MediaControllerManager gestisce il binding e ciclo di vita del servizio secondo standard Media3



        if (exoPlayer == null) {

            val player = manager.player.value

                ?: runCatching { PlaybackConnection.currentPlayer() ?: PlaybackConnection.obtain(context) }.getOrNull()

            if (player != null) {

                attachLocalPlaybackPlayer(player)

                AppDiagnostics.log("media", "Interfaccia collegata al servizio musicale")

            }

        }

        return exoPlayer

    }



    fun initExoPlayer(context: Context) {

        val appCtx = context.applicationContext

        appContext = appCtx

        observePlaybackConnection()

        ensureLocalPlaybackPlayer()

        registerNetworkCallback(appCtx)

        warmBackendEndpoint()

        dlnaManager.init(appCtx)



        ensureStorageAndDatabaseInitialized(appCtx)

    }



    private fun ensureStorageAndDatabaseInitialized(context: Context) {

        if (prefs != null) return

        val appCtx = context.applicationContext

        appContext = appCtx

        val appPrefs = appCtx.getSharedPreferences("stave_prefs", Context.MODE_PRIVATE)

        prefs = appPrefs

        downloadCoordinator.initialize(appCtx)

        userLibraryCoordinator.loadFromStorage()



        // Il widget deve riflettere lo stato del player anche con app in background:

        // osserviamo cambi di traccia/stato e ridisegnamo i RemoteViews.

        viewModelScope.launch {

            combine(_currentTrack, _isPlaying) { track, playing -> track to playing }

                .distinctUntilChanged()

                .collect { (track, playing) ->

                    runCatching {

                        com.stavemusic.player.widget.StaveWidgetProvider.updateWidget(appCtx, track, playing)

                    }

                }

        }



        // Bonifica asincrona SharedPreferences legacy su worker thread (Room SSOT)

        viewModelScope.launch(Dispatchers.IO) {

            runCatching {

                val keysToRemove = appPrefs.all.keys.filter { key ->

                    key == "user_playlists_v1" ||

                        key.startsWith("library_snapshot_v2") ||

                        key.startsWith("explore_charts_") ||

                        key.startsWith("explore_curated_")

                }

                if (keysToRemove.isNotEmpty()) {

                    val editor = appPrefs.edit()

                    for (k in keysToRemove) {

                        editor.remove(k)

                    }

                    editor.apply()

                    AppDiagnostics.log(

                        "storage",

                        "Bonifica SharedPreferences legacy completata: rimosse ${keysToRemove.size} chiavi sovradimensionate",

                    )

                }

            }

        }



        downloadCoordinator.loadFromStorage()

        loadHomeRecommendationsFromStorage()

        loadRecentlyPlayedFromStorage()

        val recentSearchesMixedJson = prefs?.getString("recent_searches_mixed_json", null)

        val recentSearchTracksJson = prefs?.getString("recent_search_tracks_json", null)

        

        if (!recentSearchesMixedJson.isNullOrBlank()) {

            val wrapperListType = object : TypeToken<List<com.stavemusic.player.model.RecentSearchItemWrapper>>() {}.type

            val wrappers: List<com.stavemusic.player.model.RecentSearchItemWrapper> = runCatching {

                gson.fromJson<List<com.stavemusic.player.model.RecentSearchItemWrapper>>(recentSearchesMixedJson, wrapperListType)

            }.getOrNull().orEmpty()

            

            val domainItems = wrappers.mapNotNull { it.toDomain() }

            if (domainItems.isNotEmpty()) {

                searchCoordinator.loadInitialHistory(domainItems)

            }

        } else if (!recentSearchTracksJson.isNullOrBlank()) {

            val trackListType = object : TypeToken<List<Track>>() {}.type

            val tracks: List<Track> = runCatching {

                gson.fromJson<List<Track>>(recentSearchTracksJson, trackListType)

            }.getOrNull().orEmpty()

            if (tracks.isNotEmpty()) {

                searchCoordinator.loadInitialHistory(tracks.map { com.stavemusic.player.model.RecentSearchItem.TrackItem(it) })

            }

        }

        prefs?.let { p ->

            val enabled = p.getBoolean("eq_enabled", false)

            val preset = p.getString("eq_preset", "Flat") ?: "Flat"

            val gainsStr = p.getString("eq_gains", "0,0,0,0,0") ?: "0,0,0,0,0"

            val bass = p.getInt("eq_bass", 0)

            val virtualizer = p.getInt("eq_virtualizer", 0)

            val gains = gainsStr.split(",").mapNotNull { it.trim().toIntOrNull() }.takeIf { it.size == 5 } ?: listOf(0, 0, 0, 0, 0)

            equalizerCoordinator.loadInitialSettings(enabled, preset, gains, bass, virtualizer)

        }



        streamCache.loadFromStorage()

        listeningStatsManager.loadFromStorage()



        initializeLibraryDatabase(appCtx)

        viewModelScope.launch(Dispatchers.IO) {

            runCatching {

                // Se la storia mista è vuota, ripristinare dal DB locale (legacy)

                if (searchCoordinator.recentSearches.value.isEmpty()) {

                    val dbTracks = libraryRepository.getRecentSearchTracks()

                    if (dbTracks.isNotEmpty()) {

                        searchCoordinator.loadInitialHistory(dbTracks.map { com.stavemusic.player.model.RecentSearchItem.TrackItem(it) })

                    }

                }

            }

        }



        // Onboarding già completato solo se il flag esplicito è true oppure esistono dati di

        // libreria reali (utenti legacy). Il solo profilo salvato (nome dall'username) NON deve

        // contare: un nuovo account a metà onboarding ha già un profilo ma nessuna libreria.

        val hasExistingData = prefs?.getBoolean(ONBOARDING_COMPLETED_PREFS_KEY, false) == true ||

            prefs?.contains(UserLibraryCoordinator.USER_PLAYLISTS_PREFS_KEY) == true ||

            prefs?.contains(UserLibraryCoordinator.LIKED_TRACKS_PREFS_KEY) == true ||

            prefs?.contains(FOLLOWED_ARTISTS_PREFS_KEY) == true

        onboardingCoordinator.setInitialCompleted(hasExistingData)

        warmLikelyFirstStreams()

        generateDailyMixes()

        exploreCoordinator.prewarmPlaylist("chart_it", "deezer_playlist_1116187241")

        exploreCoordinator.prewarmPlaylist("chart_global", "deezer_playlist_3155776842")



        viewModelScope.launch {

            exploreCoordinator.topChartsItalia

                .collect { itCharts ->

                    if (itCharts.isNotEmpty() && _dailyMixes.value.all { it.tracks.isEmpty() }) {

                        generateDailyMixes()

                    }

                }

        }



        viewModelScope.launch {

            combine(

                userLibraryCoordinator.userPlaylists,

                userLibraryCoordinator.likedTracksList,

                _recentlyPlayedTracks

            ) { playlists, likes, recent ->

                Triple(playlists.sumOf { it.tracks.size }, likes.size, recent.size)

            }

            .distinctUntilChanged()

            .debounce(1000)

            .collect { (plTrackCount, likeCount, recentCount) ->

                if (plTrackCount > 0 || likeCount > 0 || recentCount > 0) {

                    generateDailyMixes()

                }

            }

        }



        val previousPlayer = exoPlayer

        val connectedPlayer = ensureLocalPlaybackPlayer()

        if (connectedPlayer != null && previousPlayer !== connectedPlayer) {

            val mediaItem = connectedPlayer.currentMediaItem

            if (mediaItem != null) {

                val serviceQueue = (0 until connectedPlayer.mediaItemCount).map { index ->

                    trackFromMediaItem(connectedPlayer.getMediaItemAt(index))

                }

                if (serviceQueue.isNotEmpty()) queueCoordinator.setQueue(serviceQueue)

                val active = serviceQueue.firstOrNull { it.id == mediaItem.mediaId }

                    ?: trackFromMediaItem(mediaItem)

                _currentTrack.value = active

                playerViewModel.updateCurrentTrack(active)

                _isPlaying.value = connectedPlayer.isPlaying

                _playbackProgress.value = (connectedPlayer.currentPosition / 1000L).toInt()

            } else {

                _currentTrack.value = null

                playerViewModel.updateCurrentTrack(null)

                queueCoordinator.clearQueue(null)

            }

        }



        if (_isPlaying.value || _isDlnaCasting.value) ensurePlaybackProgressLoop()



        // Set up the Cast player. It mirrors the ExoPlayer API (MediaItem-based), so the same

        // load/play/seek logic works on both. When a Cast session starts, [currentPlayer]

        // automatically switches to this one.

        if (castPlayer == null) {

            val ctx = appContext ?: return

            val existingCastContext = com.stavemusic.player.StaveApp.instance.castContext

                ?: runCatching { CastContext.getSharedInstance() }.getOrNull()

            if (existingCastContext != null) {

                attachCastPlayer(existingCastContext)

            } else {

                val initExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->

                    Thread(runnable, "sonora-vm-cast-init").apply { isDaemon = true }

                }

                runCatching {

                    CastContext.getSharedInstance(ctx, initExecutor)

                        .addOnSuccessListener(androidx.core.content.ContextCompat.getMainExecutor(ctx)) { castCtx ->

                            attachCastPlayer(castCtx)

                        }

                        .addOnFailureListener { err ->

                            Log.w("MusicViewModel", "Cast unavailable: ${err.message}")

                        }

                        .addOnCompleteListener {

                            initExecutor.shutdown()

                        }

                }.onFailure { err ->

                    initExecutor.shutdown()

                    Log.w("MusicViewModel", "CastPlayer async init skipped: ${err.message}")

                }

            }

        }

    }



    private fun attachCastPlayer(castContext: CastContext) {

        if (castPlayer != null) return

        runCatching {

            val playerListener = object : Player.Listener {

                override fun onIsPlayingChanged(playing: Boolean) {

                    _isPlaying.value = playing

                    if (castMediaTransferred) castShouldResumeLocally = playing

                    if (playing) {

                        listeningStatsManager.onPlaybackStarted()

                    } else {

                        listeningStatsManager.onPlaybackPaused()

                    }

                    if (playing) ensurePlaybackProgressLoop() else stopPlaybackProgressLoopIfIdle()

                }



                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {

                    val trackId = mediaItem?.mediaId ?: return

                    val track = queue.value.firstOrNull { it.id == trackId } ?: return

                    // Chiudi l'evento analytics del brano PRECEDENTE prima di cambiare stato:

                    // senza questo su Cast i secondi finivano sul brano vecchio e i play sul nuovo.

                    listeningStatsManager.flush(forcePersist = true)

                    listeningStatsManager.onTrackChanged()

                    _currentTrack.value = track.copy(

                        isLiked = likedTrackIds.value.contains(track.id),

                    )

                    _playbackProgress.value = 0

                    if (castPlayer?.isPlaying == true) listeningStatsManager.recordCurrentTrackStarted()

                    viewModelScope.launch { appendUpcomingTracksToCast(track) }

                }



                override fun onPlaybackStateChanged(state: Int) {

                    val player = castPlayer ?: return

                    if (player.currentPosition >= 0L) {

                        castLastPositionMs = player.currentPosition

                    }

                    val dur = player.duration

                    if (state == Player.STATE_READY && dur > 0) {

                        val streamSec = (dur / 1000).toInt()

                        _currentTrack.value?.let { current ->

                            if (streamSec > 45 && current.durationSeconds != streamSec && streamSec > 0) {

                                _currentTrack.value = current.copy(durationSeconds = streamSec)

                            }

                        }

                    } else if (state == Player.STATE_ENDED && dur > 0) {

                        if (player.currentPosition >= dur - 2000L) {

                            playNextTrack()

                        }

                    }

                }



                override fun onPlayerError(error: PlaybackException) {

                    AppDiagnostics.log("cast", "Riproduzione Cast fallita: ${error.message}", error)

                    _playbackError.value = "Chromecast non riesce a riprodurre questo brano."

                    runCatching {

                        CastContext.getSharedInstance()

                            ?.sessionManager

                            ?.endCurrentSession(true)

                    }

                }



                override fun onEvents(player: Player, events: Player.Events) {

                    val positionMs = player.currentPosition

                    castLastPositionMs = positionMs

                    if (player.duration > 0) {

                        val newProgress = (positionMs / 1000L).toInt()

                        if (_playbackProgress.value != newProgress) {

                            _playbackProgress.value = newProgress

                        }

                    }

                }

            }

            val availabilityListener = object : SessionAvailabilityListener {

                override fun onCastSessionAvailable() {

                    // A Cast session just started: hand the current track to the receiver.

                    _isCasting.value = true

                    transferCurrentTrackToCast()

                }



                override fun onCastSessionUnavailable() {

                    // Session ended: resume locally from the cast position.

                    _isCasting.value = false

                    castTransferJob?.cancel()

                    resumeLocalAfterCast()

                }

            }

            castPlayerListener = playerListener

            castSessionAvailabilityListener = availabilityListener

            castPlayer = CastPlayer(castContext).apply {

                addListener(playerListener)

                setSessionAvailabilityListener(availabilityListener)

            }

        }.onFailure { Log.e("MusicViewModel", "CastPlayer init failed: ${it.message}") }

    }



    /**

     * Stream extraction is the only expensive part of a cold first play. Warm the most likely

     * recent/home source immediately after startup. This fetches only a tiny signed URL, not the

     * audio payload; on mobile data a single candidate is used instead of two.

     *

     * @param postRouteChange When true the function was called right after a Wi-Fi ↔ mobile

     *   data transition. In that case we cap the candidate list to 1 regardless of the current

     *   transport to avoid overloading the Main Looper while network state is still settling.

     */

    private fun warmLikelyFirstStreams(postRouteChange: Boolean = false) {
        // Modalità standalone on-device: risoluzione solo su richiesta per evitare burst anti-bot YouTube all'avvio.
        startupStreamWarmupJob?.cancel()
        startupStreamWarmupJob = null
    }



    /**

     * Sends the currently selected track to the Cast receiver at the same playback position

     * the local ExoPlayer had reached.

     */

    private fun transferCurrentTrackToCast() {

        val cp = castPlayer ?: return

        val track = _currentTrack.value ?: return

        val positionMs = exoPlayer?.currentPosition ?: 0L

        val wasPlaying = exoPlayer?.isPlaying == true



        castTransferJob?.cancel()

        castMediaTransferred = false

        castLastPositionMs = positionMs

        castShouldResumeLocally = wasPlaying



        // Pause the local player so audio doesn't double-play while we load on the receiver.

        exoPlayer?.pause()



        castTransferJob = viewModelScope.launch {

            val url = withTimeoutOrNull(CAST_TRANSFER_TIMEOUT_MS) {

                resolveCastAudioUrl(track)

            }

            if (url.isNullOrBlank() || !_isCasting.value) {

                _playbackError.value = if (isTrackLocalOnly(track)) {

                    "I file salvati solo sul telefono non possono essere inviati a Chromecast."

                } else {

                    "Connessione a Chromecast non riuscita. Riprova."

                }

                resumeLocalAfterCast()

                return@launch

            }

            cp.setMediaItem(buildMediaItem(url, track))

            cp.prepare()

            cp.seekTo(positionMs)

            castMediaTransferred = true

            if (wasPlaying) cp.play() else cp.pause()

            appendUpcomingTracksToCast(track)

        }

    }



    /**

     * Resumes local playback from the position the Cast receiver had reached.

     */

    private fun resumeLocalAfterCast() {

        val ep = exoPlayer ?: return

        val track = _currentTrack.value ?: return

        val liveCastPosition = castPlayer?.currentPosition

            ?.takeIf { it >= 0L }

        val positionMs = liveCastPosition ?: castLastPositionMs

        val shouldPlay = castShouldResumeLocally

        val shouldRestore = castMediaTransferred || ep.currentMediaItem?.mediaId != track.id

        castPlayer?.pause()

        castMediaTransferred = false



        if (!shouldRestore) {

            if (shouldPlay) ep.play()

            return

        }



        viewModelScope.launch {

            val url = resolveAudioUrl(track) ?: return@launch

            ep.setMediaItem(buildMediaItem(url, track), positionMs)

            ep.prepare()

            if (shouldPlay) ep.play() else ep.pause()

        }

    }



    private fun isTrackLocalOnly(track: Track): Boolean {

        if (track.id.startsWith(LOCAL_AUDIO_TRACK_PREFIX)) return true

        return downloadedFileForTrack(track.id) != null

    }



    /** Returns a verified local source that can be played without any network connection. */

    private fun localPlaybackUrl(track: Track): String? {

        if (track.id.startsWith(LOCAL_AUDIO_TRACK_PREFIX) && !track.streamUrl.isNullOrBlank()) {

            val localUri = android.net.Uri.parse(track.streamUrl)

            if (localUri.scheme != "file" || File(localUri.path.orEmpty()).exists()) {

                return track.streamUrl

            }

        }

        val file = downloadedFileForTrack(track.id)

        if (file != null && file.exists() && file.length() > 0L) {

            if (!isProEntitled()) {

                if (_isOffline.value) {

                    _playbackError.value = "I download offline richiedono un abbonamento Stave Pro."

                }

                return null

            }

            return file.toUri().toString()

        }

        return null

    }



    private suspend fun resolveCastAudioUrl(track: Track): String? {

        if (isTrackLocalOnly(track)) return null

        val requestId = track.id.ifBlank { "${track.title}|${track.artist}" }

        val query = buildString {

            append(track.title); append(" "); append(track.artist)

            if (track.album.isNotBlank() && track.album != track.title && track.album != track.artist) {

                append(" "); append(track.album)

            }

        }.trim()



        val durationParam = track.durationSeconds.takeIf { it > 0 }

        val remoteResponse = try {

            NetworkClient.remoteApi?.getStreamUrl(requestId, query, duration = durationParam)

        } catch (error: CancellationException) {

            throw error

        } catch (_: Exception) {

            null

        }

        remoteResponse?.streamUrl

            ?.takeIf { it.startsWith("https://", ignoreCase = true) }

            ?.let { return it }



        val lanResponse = try {

            NetworkClient.lanApi?.getStreamUrl(requestId, query, duration = durationParam)

        } catch (error: CancellationException) {

            throw error

        } catch (_: Exception) {

            null

        }

        return lanResponse?.streamUrl?.takeIf { url ->

            url.startsWith("http://", ignoreCase = true) ||

                url.startsWith("https://", ignoreCase = true)

        }

    }



    private suspend fun appendUpcomingTracksToCast(current: Track) {

        val cp = castPlayer ?: return

        val currentIndex = queue.value.indexOfFirst { it.id == current.id }

        if (currentIndex < 0) return

        queue.value

            .drop(currentIndex + 1)

            .take(CAST_QUEUE_PREFETCH_COUNT)

            .forEach { nextTrack ->

                if (!_isCasting.value || !castMediaTransferred) return

                val url = withTimeoutOrNull(CAST_QUEUE_ITEM_TIMEOUT_MS) {

                    resolveCastAudioUrl(nextTrack)

                } ?: return@forEach

                cp.addMediaItem(buildMediaItem(url, nextTrack))

            }

    }



    /**

     * Builds a [MediaItem] carrying both the stream [url] and the track metadata.

     * The metadata (title/artist/album/artwork) is what the system reads to populate the

     * lock-screen miniplayer, the status-bar media notification and the Honor Magic Capsule.

     */

    // Loudness/true-peak reali per traccia (da /api/stream), usati per la normalizzazione DSP.

    // In-memory per sessione: la risoluzione di ogni traccia popola la mappa prima del build.

    private val resolvedLoudness =

        java.util.concurrent.ConcurrentHashMap<String, Pair<Float?, Float?>>()



    private fun buildMediaItem(url: String, track: Track): MediaItem {

        // Loudness reale misurata dal backend (fallback ai valori nominali se assente).

        val loudness = resolvedLoudness[track.id]

        val lufs = loudness?.first ?: -14.0f

        val truePeak = loudness?.second ?: -0.5f

        val qualityParam = playerViewModel.audioQuality.value.effectiveParam(appContext, 0L)

        val customKey = if (track.id.isNotBlank()) {

            SmartCacheManager.buildCacheKey(track.id, qualityParam, "aac", "mp4")

        } else {

            SmartCacheManager.resolveCacheKey(null, url)

        }

        return MediaItem.Builder()

            .setMediaId(track.id)

            .setUri(url)

            .setRequestMetadata(

                MediaItem.RequestMetadata.Builder()

                    .setMediaUri(url.toUri())

                    .setExtras(

                        android.os.Bundle().apply {

                            putString("custom_cache_key", customKey)

                        }

                    )

                    .build()

            )

            .setCustomCacheKey(customKey)

            .apply { audioMimeType(url)?.let(::setMimeType) }

            .setMediaMetadata(

                MediaMetadata.Builder()

                    .setTitle(track.title)

                    .setArtist(track.artist)

                    .setAlbumTitle(track.album)

                    .setDurationMs(track.durationSeconds.coerceAtLeast(0) * 1000L)

                    .apply {

                        if (track.coverUrl.isNotBlank()) {

                            setArtworkUri(track.coverUrl.toUri())

                        }

                    }

                    .setExtras(

                        android.os.Bundle().apply {

                            putString("custom_cache_key", customKey)

                            putFloat("loudness_lufs", lufs)

                            putFloat("album_loudness_lufs", lufs)

                            putFloat("true_peak_dbtp", truePeak)

                        }

                    )

                    .build()

            )

            .build()

    }



    /**

     * Never force an arbitrary container for signed or extension-less URLs: Media3 can infer it

     * from the response. A wrong forced MIME type is worse than no hint and caused silent audio

     * failures for WebM/HLS sources.

     */

    private fun audioMimeType(url: String): String? = when {

        url.substringBefore('?').endsWith(".mp3", ignoreCase = true) -> MimeTypes.AUDIO_MPEG

        url.substringBefore('?').endsWith(".ogg", ignoreCase = true) -> MimeTypes.AUDIO_OGG

        url.substringBefore('?').endsWith(".wav", ignoreCase = true) -> MimeTypes.AUDIO_WAV

        url.substringBefore('?').endsWith(".m4a", ignoreCase = true) ||

            url.substringBefore('?').endsWith(".aac", ignoreCase = true) -> MimeTypes.AUDIO_AAC

        url.substringBefore('?').endsWith(".webm", ignoreCase = true) -> MimeTypes.AUDIO_WEBM

        url.substringBefore('?').endsWith(".m3u8", ignoreCase = true) -> MimeTypes.APPLICATION_M3U8

        else -> null

    }



    private fun trackFromMediaItem(mediaItem: MediaItem): Track {

        val metadata = mediaItem.mediaMetadata

        return Track(

            id = mediaItem.mediaId,

            title = metadata.title?.toString().orEmpty(),

            artist = metadata.artist?.toString().orEmpty(),

            album = metadata.albumTitle?.toString().orEmpty(),

            coverUrl = metadata.artworkUri?.toString().orEmpty(),

            durationSeconds = ((metadata.durationMs ?: 0L) / 1000L).toInt(),

            isLiked = likedTrackIds.value.contains(mediaItem.mediaId),

        )

    }



    /**

     * Imported CSV tracks do not carry a duration. Once ExoPlayer has read the real stream,

     * publish it back through the MediaItem metadata so Android can build a seek bar for the

     * lock screen and notification shade. Replacing an item with the same URI/media id only

     * refreshes its metadata and keeps the current playback position.

     */

    private fun publishDurationToSystemPlayer(player: Player, durationMs: Long) {

        if (durationMs <= 0L || player.currentMediaItemIndex == C.INDEX_UNSET) return

        val item = player.currentMediaItem ?: return

        if (item.mediaMetadata.durationMs == durationMs) return



        val updatedMetadata = item.mediaMetadata.buildUpon()

            .setDurationMs(durationMs)

            .build()

        player.replaceMediaItem(

            player.currentMediaItemIndex,

            item.buildUpon().setMediaMetadata(updatedMetadata).build()

        )

    }



    /**

     * Resolves the streaming URL for [track] using the same priority order as playTrack

     * (offline file -> backend -> Piped -> Invidious).

     * Preview URLs from iTunes/Deezer/Spotify are deliberately excluded because they

     * contain only about 30 seconds and must never masquerade as full playback.

     * Extracted here so both the local and cast load paths can reuse it.

     */

    private suspend fun resolveAudioUrl(

        track: Track,

        forceBackendProxy: Boolean = false,

        excludeClients: Set<String> = emptySet(),

    ): String? {

        localPlaybackUrl(track)?.let { return it }

        if (_isOffline.value) return null



        if (!forceBackendProxy) {

            streamCache.cachedUrl(track.id)?.let { return it }

        }



        return streamCache.withResolutionLock(track.id) {

            if (!forceBackendProxy) {

                streamCache.cachedUrl(track.id)?.let { return@withResolutionLock it }

            }



            var streamUrl: String? = null

            try {

                // Read the buffered duration from the thread-safe StateFlow snapshot

                // (updated by localPlayerListener.onEvents on the Main thread). Never

                // access exoPlayer.totalBufferedDuration from a background dispatcher —

                // ExoPlayer enforces Main-thread access and the Main Looper can be busy

                // during a Wi-Fi → mobile data transition, causing a deadlock / ANR.

                val bufferedMs = _totalBufferedDurationMs.value

                val qualityParam = playerViewModel.audioQuality.value.effectiveParam(appContext, bufferedMs)

                val source = NetworkClient.resolveAudioSource(

                    track,

                    qualityParam,

                    forceBackendProxy = forceBackendProxy,

                    excludeClients = excludeClients,

                )

                streamUrl = source?.primaryUrl

                source?.fallbackUrl?.let { streamCache.storeFallback(track.id, it) }

                // Memorizza i metadati loudness/true-peak reali per la normalizzazione DSP del brano.

                if (track.id.isNotBlank() && source != null &&

                    (source.loudnessLufs != null || source.truePeakDbtp != null)

                ) {

                    resolvedLoudness[track.id] = source.loudnessLufs to source.truePeakDbtp

                }

            } catch (e: CancellationException) {

                throw e

            } catch (e: Exception) {

                Log.e("MusicViewModel", "Backend stream error: ${e.message}")

                AppDiagnostics.log("playback", "Backend non ha risolto ${track.title} — ${track.artist}", e)

            }



            streamUrl?.takeIf(String::isNotEmpty)?.let { resolvedUrl ->

                streamCache.store(track.id, resolvedUrl)

            }

            streamUrl

        }

    }



    private fun isLikelyPreviewUrl(url: String?): Boolean {

        val value = url.orEmpty().lowercase()

        return "preview" in value || "itunes.apple.com" in value || "api.deezer.com" in value

    }



    private fun recoverFromPlaybackError(error: PlaybackException) {

        var cause: Throwable? = error

        var rejectedBySource = false

        var isGoogleVideoForbidden = false

        while (cause != null) {

            if (cause is HttpDataSource.InvalidResponseCodeException &&

                cause.responseCode in setOf(401, 403, 410)

            ) {

                rejectedBySource = true

                val uriStr = cause.dataSpec.uri.toString()

                if (uriStr.contains("googlevideo.com", ignoreCase = true) || cause.responseCode in setOf(403, 410)) {

                    isGoogleVideoForbidden = true

                }

                break

            }

            cause = cause.cause

        }

        val track = _currentTrack.value ?: return

        val player = exoPlayer ?: return

        if (player.currentMediaItem?.mediaId != track.id) return

        val currentUri = player.currentMediaItem?.localConfiguration?.uri?.toString().orEmpty()

        val isFailedGoogleVideo = isGoogleVideoForbidden || currentUri.contains("googlevideo.com", ignoreCase = true)



        if (playbackRecoveryTrackId == track.id && playbackRecoveryAttempts >= MAX_PLAYBACK_RECOVERY_ATTEMPTS) {

            _isPlaying.value = false

            _playbackError.value = "${track.title}: impossibile avviare l'audio. Riprova o scegli un'altra versione."

            return

        }



        if (playbackRecoveryTrackId != track.id) {

            playbackRecoveryAttempts = 0

            playbackRecoveryFailedClients.clear()

        }

        playbackRecoveryTrackId = track.id

        playbackRecoveryAttempts += 1

        if (rejectedBySource || isFailedGoogleVideo) {

            com.stavemusic.player.playback.ClientStreamResolver

                .reportStreamFailure(trackId = track.id, failedUrl = currentUri)

                ?.let { playbackRecoveryFailedClients.add(it) }

        }

        val excludedSnapshot = playbackRecoveryFailedClients.toSet()

        streamCache.evict(track.id, persistNow = true)

        appContext?.let { SmartCacheManager.evictTrack(it, track.id) }



        var isContainerOrParserError = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||

            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED

        var testCause: Throwable? = error

        while (testCause != null) {

            if (testCause is androidx.media3.common.ParserException) {

                isContainerOrParserError = true

                break

            }

            testCause = testCause.cause

        }



        playbackRecoveryJob?.cancel()

        playbackRecoveryJob = viewModelScope.launch {

            AppDiagnostics.log(

                "playback",

                if (isFailedGoogleVideo) "Errore sorgente Google Video per ${track.title} (tentativo $playbackRecoveryAttempts/$MAX_PLAYBACK_RECOVERY_ATTEMPTS); rotazione client InnerTube/fallback"

                else if (rejectedBySource) "Sorgente rifiutata per ${track.title} (tentativo $playbackRecoveryAttempts/$MAX_PLAYBACK_RECOVERY_ATTEMPTS); provo il recupero automatico"

                else if (isContainerOrParserError) "Errore container malformato (NAL/parser) per ${track.title}; provo recupero dall'inizio con cache pulita"

                else "Errore sorgente per ${track.title}; provo il recupero automatico",

            )

            val alternateUrl = resolveAlternateAudioUrl(

                track,

                forceBackendProxy = isFailedGoogleVideo,

                excludeClients = excludedSnapshot,

            )

            if (_currentTrack.value?.id != track.id) return@launch



            if (alternateUrl.isNullOrBlank()) {

                _isPlaying.value = false

                _playbackError.value = "${track.title}: sorgente temporaneamente non disponibile. Riprova tra poco."

                AppDiagnostics.log("playback", "Recupero automatico non disponibile per ${track.title}")

                return@launch

            }



            // On container parser errors (e.g. Invalid NAL length), seeking to mid-stream causes parser desync.

            // Reset to 0L for a clean demuxing start.

            val rawPositionMs = player.currentPosition.coerceAtLeast(0L)

            val resumePositionMs = if (isContainerOrParserError) 0L else rawPositionMs

            player.setMediaItem(buildMediaItem(alternateUrl, track), resumePositionMs)

            player.prepare()

            player.play()

            AppDiagnostics.log("playback", "Recupero automatico avviato per ${track.title} (pos=${resumePositionMs}ms)")

        }

    }



    /** Switches source if Media3 remains buffering while playback was requested. */

    private fun schedulePlaybackStallRecovery(player: Player) {

        if (isPreemptedByOtherDevice) return

        val track = _currentTrack.value ?: return

        if (playbackStallTrackId == track.id && playbackStallJob?.isActive == true) return



        playbackStallJob?.cancel()

        playbackStallTrackId = track.id

        playbackStallJob = viewModelScope.launch {

            delay(PLAYBACK_STALL_TIMEOUT_MS)

            if (isPreemptedByOtherDevice ||

                exoPlayer !== player ||

                player.currentMediaItem?.mediaId != track.id ||

                !player.playWhenReady ||

                player.isPlaying ||

                player.playbackState != Player.STATE_BUFFERING

            ) return@launch



            recoverFromStalledStream(track, player)

        }

    }



    private fun cancelPlaybackStallRecovery() {

        playbackStallJob?.cancel()

        playbackStallJob = null

        playbackStallTrackId = null

    }



    private fun recoverFromStalledStream(track: Track, player: Player) {

        if (isPreemptedByOtherDevice) return

        if (playbackRecoveryTrackId == track.id) return



        playbackRecoveryTrackId = track.id

        playbackRecoveryJob?.cancel()

        playbackRecoveryJob = viewModelScope.launch {

            val resumePositionMs = player.currentPosition.coerceAtLeast(0L)

            AppDiagnostics.log(

                "playback",

                "Buffering oltre ${PLAYBACK_STALL_TIMEOUT_MS / 1_000}s per ${track.title}; provo il fallback",

            )

            val alternateUrl = resolveAlternateAudioUrl(track)

            if (_currentTrack.value?.id != track.id) return@launch



            if (alternateUrl.isNullOrBlank()) {

                _isPlaying.value = false

                _playbackError.value = "${track.title}: la connessione audio si è interrotta. Riprova tra poco."

                return@launch

            }



            player.setMediaItem(buildMediaItem(alternateUrl, track), resumePositionMs)

            player.prepare()

            player.play()

            AppDiagnostics.log("playback", "Fallback avviato da ${resumePositionMs / 1_000}s per ${track.title}")

        }

    }



    private suspend fun resolveAlternateAudioUrl(

        track: Track,

        forceBackendProxy: Boolean = false,

        excludeClients: Set<String> = emptySet(),

    ): String? {

        val previousDirectUrl = streamCache.popFallback(track.id)

        streamCache.evict(track.id)



        if (!_isOffline.value) {

            NetworkClient.invalidateBackendSelection()

            resolveAudioUrl(

                track,

                forceBackendProxy = forceBackendProxy,

                excludeClients = excludeClients,

            )?.takeIf { it.isNotBlank() }?.let { refreshedUrl ->

                AppDiagnostics.log("playback", "Sorgente rigenerata sulla rete attiva")

                return refreshedUrl

            }

        } else {

            return null

        }



        val query = buildString {

            append(track.title); append(" "); append(track.artist)

            if (track.album.isNotBlank() && track.album != track.title && track.album != track.artist) {

                append(" "); append(track.album)

            }

        }.trim()



        val pipedUrl = try {

            NetworkClient.fetchPipedAudioStream(query)

        } catch (error: CancellationException) {

            throw error

        } catch (_: Exception) {

            null

        }

            ?.takeUnless { it.contains("googlevideo.com", ignoreCase = true) }

        if (!pipedUrl.isNullOrBlank()) return pipedUrl



        previousDirectUrl

            ?.takeIf { NetworkClient.isStreamUrlCompatibleWithNetwork(it, _isOnWifi.value) }

            ?.let { return it }



        return try {

            val videoId = NetworkClient.invidiousApi.search(query).firstOrNull()?.videoId

            videoId?.takeIf { it.isNotBlank() }

                ?.let { "${NetworkClient.INVIDIOUS_BASE_URL}latest_version?id=$it&itag=140" }

        } catch (error: CancellationException) {

            throw error

        } catch (_: Exception) {

            null

        }

    }



    /**

     * Routes local audio output (Bluetooth headset / wired / phone speaker).

     *

     * Note: Chromecast / Smart TV routing is NO LONGER handled here. It is managed

     * automatically by the Google Cast framework (CastButton + CastPlayer), which opens

     * a real Cast session and streams the media to the receiver. The previous code used

     * the legacy platform MediaRouter.selectRoute() which did not actually transfer playback.

     */

    fun setAudioOutputDevice(deviceName: String) {

        val context = appContext ?: return

        try {

            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager



            if (deviceName == "Questo smartphone") {

                mediaControllerManager?.setPreferredAudioDevice(null)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {

                    audioManager?.clearCommunicationDevice()

                }

                AppDiagnostics.log("controls", "Audio output reset to local speaker")

                return

            }



            // Find a matching local Bluetooth/headset output device and prefer it on the player.

            if (audioManager != null) {

                val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

                val matchedDevice = devices.find { dev ->

                    val prodName = dev.productName?.toString() ?: ""

                    (prodName.isNotBlank() && prodName.contains(deviceName, ignoreCase = true)) || (deviceName.isNotBlank() && deviceName.contains(prodName, ignoreCase = true))

                }

                if (matchedDevice != null) {

                    mediaControllerManager?.setPreferredAudioDevice(matchedDevice)

                    AppDiagnostics.log("controls", "Audio output set to Bluetooth: ${matchedDevice.productName}")

                }

            }

        } catch (e: Exception) {

            Log.e("MusicViewModel", "Error setting audio output device: ${e.message}")

        }

    }



    // ---- DLNA casting ----



    /** Discover DLNA renderers on the local network. */

    suspend fun discoverDlnaDevices(): List<DlnaDevice> = dlnaManager.discoverDevices()



    /**

     * Sends the currently selected track to the given DLNA renderer and pauses the local player.

     * The renderer fetches the stream URL directly over HTTP.

     */

    fun castToDlnaDevice(device: DlnaDevice) {

        val track = _currentTrack.value ?: return

        // Pause local playback immediately so audio doesn't double up while loading.

        exoPlayer?.pause()

        _isPlaying.value = false

        castTrackToDlna(device, track)

    }



    /**

     * Invia un brano al renderer DLNA mantenendo lo stato di casting. Riusata per il cambio

     * traccia manuale e per l'auto-advance a fine brano.

     */

    private fun castTrackToDlna(device: DlnaDevice, track: Track) {

        viewModelScope.launch {

            // A renderer cannot access this phone's file:// URI; always resolve a network URL.

            val url = resolveCastAudioUrl(track) ?: run {

                Log.e("MusicViewModel", "DLNA cast: could not resolve stream URL for ${track.title}")

                _playbackError.value = "${track.title}: il dispositivo non può raggiungere questa sorgente."

                return@launch

            }

            if (dlnaManager.castToDevice(device, url, track.title)) {

                _isDlnaCasting.value = true

                _dlnaCurrentDevice.value = device

                _currentTrack.value = track.copy(isLiked = likedTrackIds.value.contains(track.id))

                _isPlaying.value = true

                _playbackProgress.value = 0

                _playbackPositionMs.value = 0L

                dlnaLastAdvancedTrackId = null

                ensurePlaybackProgressLoop()

            } else {

                _playbackError.value = "${track.title}: invio al dispositivo DLNA non riuscito."

            }

        }

    }



    /** Auto-advance DLNA: quando il renderer raggiunge la fine del brano, invia il successivo. */

    private fun maybeAdvanceDlna() {

        val ended = _currentTrack.value ?: return

        if (dlnaLastAdvancedTrackId == ended.id) return

        val device = _dlnaCurrentDevice.value ?: return

        val next = queueCoordinator.getNextTrack(ended) ?: return

        dlnaLastAdvancedTrackId = ended.id

        AppDiagnostics.log("dlna", "Auto-advance DLNA: ${ended.title} -> ${next.title}")

        castTrackToDlna(device, next)

    }



    /** Disconnects from the DLNA renderer and resumes local playback from the same position. */

    fun stopDlna() {

        val track = _currentTrack.value

        viewModelScope.launch {

            val positionMs = dlnaManager.disconnect()

            _isDlnaCasting.value = false

            _dlnaCurrentDevice.value = null



            if (track != null) {

                val ep = exoPlayer ?: return@launch

                val url = resolveAudioUrl(track) ?: return@launch

                ep.setMediaItem(buildMediaItem(url, track), positionMs)

                ep.prepare()

                ep.play()

                _isPlaying.value = true

            }

        }

    }





    fun addToQueue(track: Track) = addTrackToQueue(track)



    fun playNext(track: Track) {

        if (_currentTrack.value == null) {

            playTrack(track)

        } else {

            queueCoordinator.playNext(track, currentTrack.value?.id)

        }

    }



    fun appendTrack(track: Track) = addTrackToQueue(track)



    override fun addTrackToQueue(track: Track) {

        if (_currentTrack.value == null) {

            playTrack(track)

            return

        }

        queueCoordinator.addToQueue(track, _currentTrack.value?.id)

        prefetchUpcomingTracks(track, queue.value)

    }



    override fun removeTrackFromQueue(trackId: String) {

        queueCoordinator.removeTrackFromQueue(trackId)

        removeMediaItemsById(exoPlayer, trackId)

        removeMediaItemsById(castPlayer, trackId)

    }



    override fun clearQueue() {

        queueCoordinator.clearQueue(_currentTrack.value)

        trimPlayerToCurrentItem(exoPlayer)

        trimPlayerToCurrentItem(castPlayer)

    }



    private fun removeMediaItemsById(player: Player?, trackId: String) {

        player ?: return

        val currentIndex = player.currentMediaItemIndex

        (player.mediaItemCount - 1 downTo 0).forEach { index ->

            if (index != currentIndex && player.getMediaItemAt(index).mediaId == trackId) {

                player.removeMediaItem(index)

            }

        }

    }



    private fun trimPlayerToCurrentItem(player: Player?) {

        player ?: return

        val currentIndex = player.currentMediaItemIndex

        if (currentIndex == C.INDEX_UNSET) {

            player.clearMediaItems()

            return

        }

        if (currentIndex + 1 < player.mediaItemCount) {

            player.removeMediaItems(currentIndex + 1, player.mediaItemCount)

        }

        if (currentIndex > 0) player.removeMediaItems(0, currentIndex)

    }



    private fun currentLibrarySnapshot(): LibrarySnapshot = LibrarySnapshot(

        profile = userProfile.value,

        likedTracks = likedTracksList.value,

        downloadedTracks = downloadCoordinator.downloadedTracksList.value,

        playlists = userPlaylists.value,

        savedAlbums = savedAlbums.value,

        followedArtists = followedArtists.value,

        recentlyPlayedTracks = _recentlyPlayedTracks.value,

    )



    private fun buildFullUserDataBackup() = FullUserDataBackup(

        profile = userProfile.value,

        likedTracks = likedTracksList.value,

        playlists = userPlaylists.value,

        recentSearches = emptyList(),

        audioQuality = prefs?.getString("setting_audio_quality", "Automatica") ?: "Automatica",

        crossfadeEnabled = prefs?.getBoolean("setting_crossfade", true) ?: true,

        volumeNormalization = prefs?.getBoolean("setting_volume_norm", true) ?: true,

        wifiOnlyDownload = prefs?.getBoolean("setting_wifi_only", true) ?: true,

        dataSaver = prefs?.getBoolean("setting_data_saver", false) ?: false,

        savedAlbums = savedAlbums.value,

        followedArtists = followedArtists.value,

        recentlyPlayedTracks = _recentlyPlayedTracks.value,

        listeningStats = listeningStatsManager.state.value,

    )



    private fun initializeLibraryDatabase(context: Context) {

        if (libraryStore != null) return

        val currentUid = com.stavemusic.player.account.AuthManager.currentUserId

        activeUserId = currentUid

        val store = com.stavemusic.player.library.LibraryStore(

            appContext = context,

            prefs = prefs ?: return,

            snapshotProvider = ::currentLibrarySnapshot,

            backupProvider = ::buildFullUserDataBackup,

            initialUserId = currentUid,

        )

        libraryStore = store

        downloadCoordinator.switchUser(activeUserId)

        userLibraryCoordinator.startObservingRoomDatabase(store.repository)

        store.initialize(applySnapshot = ::applyLibrarySnapshot)

    }



    private fun applyLibrarySnapshot(snapshot: LibrarySnapshot) {

        userLibraryCoordinator.applySnapshot(snapshot)

        downloadCoordinator.applyLibraryTracks(snapshot.downloadedTracks)

        if (snapshot.recentlyPlayedTracks.isNotEmpty()) {

            val distinctRecent = deduplicateTracks(snapshot.recentlyPlayedTracks)

            _recentlyPlayedTracks.value = distinctRecent

            saveRecentlyPlayedTracksToStorage(distinctRecent)

        } else if (_recentlyPlayedTracks.value.isNotEmpty()) {

            libraryStore?.schedulePersist()

        }

        val localTracks = snapshot.playlists

            .firstOrNull { it.id == com.stavemusic.player.library.UserLibraryCoordinator.LOCAL_AUDIO_PLAYLIST_ID || it.id == "user_local_audio_playlist" }

            ?.tracks.orEmpty()

        if (localTracks.isNotEmpty()) {

            _allTracks.value = (_allTracks.value + localTracks).distinctBy { it.id }

        }

        warmLikelyFirstStreams()

    }



    fun persistLibrary(snapshot: LibrarySnapshot? = null) = userLibraryCoordinator.persistLibrary(snapshot)



    fun flushLibraryPersistence() = userLibraryCoordinator.flushLibraryPersistence()





    /**

     * Attaches a [LoudnessEnhancer] to the ExoPlayer's audio session so that the

     * "Volume normalization" setting actually does something. The enhancer applies a target

     * loudness gain (dB) to bring quiet/loud tracks to a comparable level.

     * ExoPlayer assigns the audio session id lazily, so we listen for onAudioSessionIdChanged.

     */

    private fun setupLoudnessEnhancer(player: Player) {

        if (player is ExoPlayer) {

            player.removeListener(audioSessionListener)

            player.addListener(audioSessionListener)

            if (player.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {

                attachLoudnessEnhancer(player.audioSessionId)

            }

        } else {

            mediaControllerManager?.requestAudioSessionId()

        }

    }



    @androidx.annotation.OptIn(UnstableApi::class)

    private fun attachLoudnessEnhancer(audioSessionId: Int) {

        runCatching {

            loudnessEnhancer?.release()

            loudnessEnhancer = null

            Log.i("MusicViewModel", "Audio session updated without hardware LoudnessEnhancer conflict (sessionId=$audioSessionId)")

        }.onFailure { Log.e("MusicViewModel", "attachLoudnessEnhancer failed: ${it.message}") }

    }



    /** Enables/disables volume normalization synchronized with LoudnessLimiterManager (AES TD1008). */

    fun applyVolumeNormalization() {

        val normEnabled = prefs?.getBoolean("setting_volume_norm", true) ?: true

        prefs?.edit()?.putBoolean("setting_volume_norm", normEnabled)?.apply()

        val ctx = appContext ?: runCatching { com.stavemusic.player.StaveApp.instance }.getOrNull()

        if (ctx != null) {

            LoudnessLimiterManager.setEnabled(ctx, normEnabled)

        }

        runCatching {

            loudnessEnhancer?.enabled = normEnabled

        }

        AppDiagnostics.log("controls", "Volume normalization: ${if (normEnabled) "ON" else "OFF"}")

    }



    fun applyVolumeNormalization(enabled: Boolean) {

        prefs?.edit()?.putBoolean("setting_volume_norm", enabled)?.apply()

        val ctx = appContext ?: runCatching { com.stavemusic.player.StaveApp.instance }.getOrNull()

        if (ctx != null) {

            LoudnessLimiterManager.setEnabled(ctx, enabled)

        }

        runCatching {

            loudnessEnhancer?.enabled = enabled

        }

        AppDiagnostics.log("controls", "Volume normalization: ${if (enabled) "ON" else "OFF"}")

    }





    @OptIn(coil.annotation.ExperimentalCoilApi::class)

    fun clearCache() {

        streamCache.clearAll()

        appContext?.let { context ->

            val imageLoader = coil.Coil.imageLoader(context)

            imageLoader.memoryCache?.clear()

            viewModelScope.launch(Dispatchers.IO) { imageLoader.diskCache?.clear() }

        }

        AppDiagnostics.log("controls", "Cache cleared")

    }



    private fun trackFileStem(trackId: String): String =

        com.stavemusic.player.download.DownloadStorage.fileStem(trackId)



    /** Finds both the new safe file name and downloads created by older releases. */

    private fun downloadedFileForTrack(trackId: String): File? = downloadCoordinator.downloadedFile(trackId)



    fun refreshLibrary() = userLibraryCoordinator.refreshLibrary(

        onDownloadedTracksRefresh = { tracks -> downloadCoordinator.applyLibraryTracks(tracks) },

        onRecentlyPlayedRefresh = { tracks -> _recentlyPlayedTracks.value = deduplicateTracks(tracks) }

    )







    fun loadOnboardingArtists() = onboardingCoordinator.loadOnboardingArtists()



    fun searchOnboardingArtists(query: String) = onboardingCoordinator.searchArtists(query)



    fun completeOnboarding(name: String, avatarUrl: String, selectedArtists: List<Artist>) =

        onboardingCoordinator.completeOnboarding(name, avatarUrl, selectedArtists)



    private fun getUserStoragePrefix(userId: String? = activeUserId): String {

        val appCtx = appContext ?: runCatching { com.stavemusic.player.StaveApp.instance }.getOrNull()

        val ns = com.stavemusic.player.security.KeystoreHelper.accountNamespace(userId, appCtx)

        return "${ns}_"

    }



    private fun userRecentlyPlayedTracksKey(userId: String? = activeUserId): String =

        "${getUserStoragePrefix(userId)}$RECENTLY_PLAYED_TRACKS_PREFS_KEY"



    private fun userRecentlyPlayedAlbumsKey(userId: String? = activeUserId): String =

        "${getUserStoragePrefix(userId)}$RECENTLY_PLAYED_ALBUMS_PREFS_KEY"



    private fun userHomeRecommendationsKey(userId: String? = activeUserId): String =

        "${getUserStoragePrefix(userId)}$HOME_RECOMMENDATIONS_PREFS_KEY"



    private fun loadHomeRecommendationsFromStorage() {

        runCatching {

            val key = userHomeRecommendationsKey()

            prefs?.getString(key, null)?.let { json ->

                val type = object : TypeToken<List<Track>>() {}.type

                _homeRecommendations.value = gson.fromJson<List<Track>>(json, type).orEmpty()

            }

        }.onFailure { Log.e("MusicViewModel", "Error loading Home recommendations", it) }

    }



    private fun loadRecentlyPlayedFromStorage() {

        runCatching {

            val tracksKey = userRecentlyPlayedTracksKey()

            prefs?.getString(tracksKey, null)?.let { json ->

                val type = object : TypeToken<List<Track>>() {}.type

                val savedTracks = gson.fromJson<List<Track>>(json, type).orEmpty()

                if (savedTracks.isNotEmpty() && _recentlyPlayedTracks.value.isEmpty()) {

                    _recentlyPlayedTracks.value = deduplicateTracks(savedTracks)

                }

            }

            val albumsKey = userRecentlyPlayedAlbumsKey()

            prefs?.getString(albumsKey, null)?.let { json ->

                val type = object : TypeToken<List<Album>>() {}.type

                val savedAlbums = gson.fromJson<List<Album>>(json, type).orEmpty()

                if (savedAlbums.isNotEmpty() && _recentlyPlayedAlbums.value.isEmpty()) {

                    _recentlyPlayedAlbums.value = deduplicateAlbums(savedAlbums)

                }

            }

        }.onFailure { Log.e("MusicViewModel", "Error loading recently played from storage", it) }

    }



    private fun saveRecentlyPlayedTracksToStorage(tracks: List<Track>) {

        val key = userRecentlyPlayedTracksKey()

        if (tracks.isEmpty()) {

            prefs?.edit()?.remove(key)?.apply()

            return

        }

        val trimmed = tracks.take(MAX_RECENTLY_PLAYED_STORAGE_TRACKS)

        prefs?.edit()?.putString(key, gson.toJson(trimmed))?.apply()

    }



    private fun saveRecentlyPlayedAlbumsToStorage(albums: List<Album>) {

        val key = userRecentlyPlayedAlbumsKey()

        if (albums.isEmpty()) {

            prefs?.edit()?.remove(key)?.apply()

            return

        }

        val trimmed = albums.take(MAX_RECENTLY_PLAYED_STORAGE_ALBUMS)

        prefs?.edit()?.putString(key, gson.toJson(trimmed))?.apply()

    }



    /** Registers every played queue item in Home with strict LIFO ordering and deduping. */

    private fun recordTrackForHome(track: Track) {

        val canonicalKey = trackCanonicalKey(track)

        val existingMatch = _recentlyPlayedTracks.value.firstOrNull {

            it.id == track.id || trackCanonicalKey(it) == canonicalKey

        }

        val trackToRecord = if (existingMatch != null) {

            mergeTracks(existingMatch, track)

        } else {

            track

        }



        val remainingTracks = _recentlyPlayedTracks.value.filterNot {

            it.id == track.id || trackCanonicalKey(it) == canonicalKey

        }

        val updatedTracks = listOf(trackToRecord) + remainingTracks

        val newRecent = deduplicateTracks(updatedTracks).take(MAX_RECENTLY_PLAYED_TRACKS)

        _recentlyPlayedTracks.value = newRecent

        saveRecentlyPlayedTracksToStorage(newRecent)



        // Registra in background nel database Room (tabella recently_played)

        viewModelScope.launch(Dispatchers.IO) {

            runCatching {

                libraryStore?.repository?.recordRecentlyPlayed(trackToRecord)

            }

        }

        // Standalone 100% locale: nessun cloud sync



        // Se il brano appartiene a un album valido, aggiorna anche la cronologia album

        if (trackToRecord.album.isNotBlank() && !trackToRecord.album.equals("Single", ignoreCase = true)) {

            val album = Album(

                id = trackToRecord.albumId?.ifBlank { null } ?: "album_${trackToRecord.album.hashCode()}_${trackToRecord.artist.hashCode()}",

                title = trackToRecord.album,

                artist = trackToRecord.artist,

                coverUrl = trackToRecord.coverUrl,

                releaseYear = "",

                tracks = emptyList()

            )

            recordAlbumForHome(album)

        }



        persistLibrary()

    }



    /** Registra un album recentemente aperto o riprodotto in testa alla cronologia. */

    fun recordAlbumForHome(album: Album) {

        if (album.title.isBlank()) return

        val updatedAlbums = listOf(album) + _recentlyPlayedAlbums.value.filterNot {

            (it.id.isNotBlank() && it.id == album.id) ||

            (it.title.equals(album.title, ignoreCase = true) && it.artist.equals(album.artist, ignoreCase = true))

        }

        val newRecentAlbums = updatedAlbums.take(20)

        _recentlyPlayedAlbums.value = newRecentAlbums

        saveRecentlyPlayedAlbumsToStorage(newRecentAlbums)

        persistLibrary()

    }



    private fun buildHomeRecommendations(artists: List<Artist>) {



        if (artists.isEmpty()) return

        viewModelScope.launch {

            val tracks = coroutineScope {

                artists.take(8).map { artist ->

                    async {

                        runCatching {

                            com.stavemusic.player.network.DeezerApiService.searchTracks(artist.name, limit = 5).take(3)

                        }.getOrDefault(emptyList())

                    }

                }.awaitAll().flatten()

            }.distinctBy { it.id }.take(24)

            if (tracks.isNotEmpty()) {

                _homeRecommendations.value = tracks

                prefs?.edit()?.putString(userHomeRecommendationsKey(), gson.toJson(tracks))?.apply()

            }

        }

    }



    fun playTrack(track: Track) = playTrack(track, null)



    override fun playTrack(track: Track, newQueue: List<Track>?) {

        isHandlingTrackEnd = false

        isPreemptedByOtherDevice = false

        if (partyCoordinatorLazy.isInitialized() &&
            partyCoordinator.partyState.value.isConnected &&
            !partyCoordinator.isApplyingPartyState
        ) {
            val party = partyCoordinator.partyState.value
            if (party.isHost || party.allowGuestControls) {
                if (party.isHost) partyCoordinator.markPartyHostCommand()
                partyCoordinator.hostPlayTrack(track)
            } else if (party.listenAlongEnabled) {
                partyCoordinator.setPartyListenAlong(false)
            }
        }

        val remotePlayerActive = _isDlnaCasting.value || castPlayer?.isCastSessionAvailable == true

        if (!remotePlayerActive && ensureLocalPlaybackPlayer() == null) {

            _isPlaying.value = false

            _isBuffering.value = false

            _playbackError.value = "Il lettore audio non è pronto. Riprova tra un istante."

            AppDiagnostics.log("playback", "Riproduzione bloccata: servizio musicale non disponibile")

            return

        }

        val isUserLocalTrack = track.id.startsWith(LOCAL_AUDIO_TRACK_PREFIX) ||

                (track.streamUrl?.startsWith("file://") == true && !track.streamUrl.contains(".enc.sonora"))

        val isDownloadedOfflineTrack = downloadedFileForTrack(track.id) != null



        // Blocco offline: i brani scaricati offline richiedono Pro SOLO se il dispositivo è offline.

        // Se il dispositivo è connesso a internet, l'utente Free può riprodurlo liberamente in streaming standard!

        if (isDownloadedOfflineTrack && !isUserLocalTrack && !isProEntitled()) {

            if (_isOffline.value) {

                _isPlaying.value = false

                _isBuffering.value = false

                _playbackError.value = "I download offline richiedono un abbonamento Stave Pro."

                AppDiagnostics.log("playback", "Riproduzione offline bloccata: utente non Pro offline")

                return

            }

            AppDiagnostics.log("playback", "Brano scaricato riprodotto in streaming online per utente Free")

        }



        val availableLocalUrl = localPlaybackUrl(track)

        if (_isOffline.value && availableLocalUrl == null) {

            _isPlaying.value = false

            _isBuffering.value = false

            _playbackError.value = "Nessuna connessione internet. Scarica \"${track.title}\" per ascoltarlo offline."

            AppDiagnostics.log("playback", "Riproduzione online bloccata: dispositivo offline")

            return

        }

        try {

            AppDiagnostics.log("playback", "playTrack: ${track.title} (${track.id})")

            com.stavemusic.player.diagnostics.PlaybackLatencyTracker.onUserTapPlay(track.title)

            com.stavemusic.player.diagnostics.PlaybackLatencyTracker.onViewModelPlayTrackInvoked()

            pendingPlaybackStartedAt = android.os.SystemClock.elapsedRealtime()

            pendingPlaybackTrackId = track.id

            isHandlingTrackEnd = false

            PlaybackConnection.activePlaybackRequested = true

            PlaybackConnection.activePlaybackTrackId = track.id

            playTrackJob?.cancel()

            _playbackStatusMessage.value = null

            streamPrefetchJob?.cancel()

            streamPrefetchJob = null

            screenPrewarmJob?.cancel()

            screenPrewarmJob = null

            cancelPlaybackStallRecovery()

            playbackRecoveryJob?.cancel()

            playbackRecoveryTrackId = null

            playbackRecoveryAttempts = 0

            playbackRecoveryFailedClients.clear()

            val isLiked = likedTrackIds.value.contains(track.id)

            val updatedTrack = track.copy(isLiked = isLiked)



            _currentTrack.value = updatedTrack

            // The player is only requesting playback at this point. The real playing state

            // is published by Player.Listener.onIsPlayingChanged after audio starts.

            _isPlaying.value = false

            // Resolving a signed source is part of loading from the user's point of view.

            _isBuffering.value = true

            _playbackProgress.value = 0



            val targetQueue = newQueue ?: if (queue.value.any { it.id == track.id }) {

                queue.value

            } else if (searchResults.value.any { it.id == track.id }) {

                searchResults.value

            } else if (recentlyPlayedTracks.value.any { it.id == track.id }) {

                recentlyPlayedTracks.value

            } else if (homeRecommendations.value.any { it.id == track.id }) {

                homeRecommendations.value

            } else if (allTracks.value.any { it.id == track.id }) {

                allTracks.value

            } else {

                listOf(updatedTrack)

            }

            queueCoordinator.setQueue(targetQueue)

            AppDiagnostics.log("playback", "Richiesta riproduzione queue=${targetQueue.size}")

            if (targetQueue.size <= 1 && _isAutoplayEnabled.value) {

                prefetchAutoplayQueue(updatedTrack)

            }



            isPreemptedByOtherDevice = false

            streamPrefetchJob?.cancel()

            exoPlayer?.let { player ->

                player.pause()

                player.clearMediaItems()

            }

            // Also clear any pending media on the cast player so it doesn't resume stale content.

            castPlayer?.let { player ->

                player.stop()

                player.clearMediaItems()

            }



            playTrackJob = viewModelScope.launch {

                try {

                    val resolutionStartedAt = android.os.SystemClock.elapsedRealtime()

                    val localUrl = if (isProEntitled() || isUserLocalTrack) (localPlaybackUrl(track) ?: availableLocalUrl) else null



                    // Campiona lo stato della cache PRIMA della risoluzione di rete: se l'entry

                    // è già presente, resolveAudioUrl userà quella (< 5ms); se non c'è, farà

                    // la chiamata al backend. Misurare dopo la risoluzione dava sempre true

                    // perché la chiamata di rete scriveva la nuova URL in cache prima del check.

                    val wasInCacheBeforeResolve = streamCache.cachedUrl(track.id) != null

                    val googleCastActive = castPlayer?.isCastSessionAvailable == true

                    val audioUrl: String? = if (googleCastActive) {

                        resolveCastAudioUrl(track)

                    } else if (localUrl != null) {

                        AppDiagnostics.log("playback", "Riproduzione da sorgente locale/offline")

                        localUrl

                    } else if (_isOffline.value) {

                        null

                    } else {

                        _playbackStatusMessage.value = "Ricerca della sorgente audio in corso..."

                        resolveAudioUrl(track)

                    }

                    _playbackStatusMessage.value = null

                    val isFromCache = localUrl != null || wasInCacheBeforeResolve

                    val isFirstChunkCached = localUrl != null || (appContext?.let { ctx ->

                        val effectiveQuality = playerViewModel.audioQuality.value.effectiveParam(ctx, 0L)

                        SmartCacheManager.isFirstChunkCached(ctx, track.id, quality = effectiveQuality)

                    } ?: false)

                    com.stavemusic.player.diagnostics.PlaybackLatencyTracker.onUrlResolved(

                        fromCache = isFromCache,

                        isFirstChunkCached = isFirstChunkCached

                    )

                    AppDiagnostics.log(

                        "performance",

                        "Sorgente audio risolta in ${android.os.SystemClock.elapsedRealtime() - resolutionStartedAt}ms (urlCached=$isFromCache, chunkCached=$isFirstChunkCached)",

                    )



                    // A slow earlier resolution must never replace the most recently tapped song.

                    if (pendingPlaybackTrackId != track.id || !isActive) return@launch

                    if (!audioUrl.isNullOrBlank()) {

                        val player = currentPlayer ?: if (!_isDlnaCasting.value) {

                            ensureLocalPlaybackPlayer()

                        } else {

                            null

                        }

                        if (player == null) {

                            pendingPlaybackStartedAt = 0L

                            pendingPlaybackTrackId = null

                            _isPlaying.value = false

                            _isBuffering.value = false

                            _playbackError.value = "Il lettore audio è stato riavviato. Premi di nuovo Play."

                            AppDiagnostics.log("playback", "Sorgente risolta ma player non collegato")

                            return@launch

                        }



                        val mediaItem = buildMediaItem(audioUrl, track)

                        player.setMediaItem(mediaItem, /* resetPosition = */ true)

                        player.prepare()

                        com.stavemusic.player.diagnostics.PlaybackLatencyTracker.onPlayerPrepared()

                        player.play()

                        if (player === castPlayer) {

                            castMediaTransferred = true

                            castShouldResumeLocally = true

                            appendUpcomingTracksToCast(track)

                        } else {

                            prefetchUpcomingTracks(track, targetQueue)

                        }

                    } else {

                        com.stavemusic.player.diagnostics.PlaybackLatencyTracker.cancelTracking()

                        pendingPlaybackStartedAt = 0L

                        pendingPlaybackTrackId = null

                        _isPlaying.value = false

                        _isBuffering.value = false

                        _playbackError.value = if (_isOffline.value) {

                            "Nessuna connessione internet. Scarica \"${track.title}\" per ascoltarlo offline."

                        } else if (com.stavemusic.player.playback.ClientStreamResolver.wasLastFailureBotChallenge()) {

                            "YouTube ha temporaneamente limitato questa connessione (verifica anti-bot). Attendi qualche minuto o cambia rete (Wi-Fi/dati mobili) e riprova."

                        } else {

                            "${track.title}: brano completo non disponibile al momento. Riprova tra poco."

                        }

                        AppDiagnostics.log("playback", "URL audio non risolto per ${track.title} — ${track.artist}; id=${track.id}; queue=${targetQueue.size}")

                    }

                } catch (error: CancellationException) {

                    _playbackStatusMessage.value = null

                    throw error

                } catch (error: Exception) {

                    _playbackStatusMessage.value = null

                    if (_currentTrack.value?.id == track.id) {

                        pendingPlaybackStartedAt = 0L

                        pendingPlaybackTrackId = null

                        _isPlaying.value = false

                        _isBuffering.value = false

                        _playbackError.value = "${track.title}: impossibile avviare l'audio. Riprova."

                    }

                    Log.e("MusicViewModel", "Playback start failed: ${error.message}", error)

                    AppDiagnostics.log("playback", "Avvio audio fallito per ${track.title}", error)

                }

            }

        } catch (e: Exception) {

            pendingPlaybackStartedAt = 0L

            pendingPlaybackTrackId = null

            _isPlaying.value = false

            _isBuffering.value = false

            Log.e("MusicViewModel", "Error in playTrack: ${e.message}")

            AppDiagnostics.log("playback", "Errore durante playTrack", e)

        }

    }



    private fun prefetchUpcomingTracks(current: Track, queue: List<Track>) {

        streamPrefetchJob?.cancel()

        if (queue.size < 2) return

        val currentIndex = queue.indexOfFirst { it.id == current.id }.takeIf { it >= 0 } ?: return

        if (com.stavemusic.player.playback.ClientStreamResolver.isRecentlyBotChallenged()) return

        // Modalità standalone: prefetch gapless limitato al solo brano successivo immediato.
        val prefetchCount = 1

        val upcoming = queue

            .drop(currentIndex + 1)

            .take(prefetchCount)

            .distinctBy { it.id }

        if (upcoming.isEmpty()) return

        streamPrefetchJob = viewModelScope.launch(Dispatchers.IO) {

            // Dwell delay: consente alla traccia corrente di riempire il buffer fino a 10-15s

            // prima di avviare chiamate di rete in background, eliminando il micro-stutter

            delay(PREFETCH_DWELL_DELAY_MS)

            if (!isActive || isPreemptedByOtherDevice || _currentTrack.value?.id != current.id) return@launch

            if (com.stavemusic.player.playback.ClientStreamResolver.isRecentlyBotChallenged()) return@launch



            // Standalone 100% locale: prefetch solo on-device tramite resolveAudioUrl / ClientStreamResolver

            val immediateNext = upcoming.firstOrNull()

            if (immediateNext != null) {

                val startedAt = android.os.SystemClock.elapsedRealtime()

                val url = resolveAudioUrl(immediateNext)

                if (!isActive || isPreemptedByOtherDevice || _currentTrack.value?.id != current.id) return@launch

                if (url != null) {

                    withContext(Dispatchers.Main.immediate) {

                        if (!isActive || isPreemptedByOtherDevice || _currentTrack.value?.id != current.id) return@withContext

                        val player = exoPlayer ?: return@withContext

                        val currentPlaylistIds = (0 until player.mediaItemCount)

                            .map { player.getMediaItemAt(it).mediaId }

                        if (immediateNext.id !in currentPlaylistIds) {

                            player.addMediaItem(buildMediaItem(url, immediateNext))

                            AppDiagnostics.log(

                                "prefetch",

                                "MediaItem prioritario accodato in ExoPlayer per transizione gapless: ${immediateNext.title}",

                            )

                        }

                    }

                    AppDiagnostics.log(

                        "prefetch",

                        "Brano prioritario ${immediateNext.title} preparato in ${android.os.SystemClock.elapsedRealtime() - startedAt}ms",

                    )

                }

            }

        }

    }



    private var screenPrewarmJob: Job? = null



    fun prewarmScreenTracks(tracks: List<Track>, limit: Int = 6) {
        // Modalità standalone on-device: disabilita il prewarm speculativo multi-brano su
        // Home/Cerca/Playlist/Album/Artista per evitare burst di richieste anonime /player
        // che attivano il blocco anti-bot YouTube (LOGIN_REQUIRED) e ridurre consumo dati/batteria.
        screenPrewarmJob?.cancel()
        screenPrewarmJob = null
    }



    private fun prewarmSearchTracks(tracks: List<Track>) =

        prewarmScreenTracks(tracks, limit = if (_isOnWifi.value) 2 else 1)





    override fun togglePlayPause() {
        if (partyCoordinatorLazy.isInitialized() &&
            partyCoordinator.partyState.value.isConnected &&
            !partyCoordinator.isApplyingPartyState
        ) {
            val party = partyCoordinator.partyState.value
            if (party.isHost || party.allowGuestControls) {
                if (party.isHost) partyCoordinator.markPartyHostCommand()
                partyCoordinator.togglePartyPlayback()
                return
            }
            if (party.listenAlongEnabled) {
                partyCoordinator.setPartyListenAlong(false)
            } else if (party.currentItem != null) {
                partyCoordinator.setPartyListenAlong(true)
            }
            return
        }

        if (_isDlnaCasting.value) {

            viewModelScope.launch {

                val shouldPlay = !_isPlaying.value

                val changed = if (shouldPlay) dlnaManager.play() else dlnaManager.pause()

                if (changed) _isPlaying.value = shouldPlay

                else _playbackError.value = "Il dispositivo DLNA non ha confermato il comando."

            }

            return

        }

        val player = if (castPlayer?.isCastSessionAvailable == true) {

            castPlayer

        } else {

            ensureLocalPlaybackPlayer()

        }

        if (player == null) {

            _playbackError.value = "Il lettore audio non è pronto. Riprova tra un istante."

            return

        }

        if (player.currentMediaItem == null) {

            _currentTrack.value?.let { track ->

                playTrack(track, queue.value.ifEmpty { listOf(track) })

            }

            return

        }

        val currentMedia = player.currentMediaItem

        val currentUri = currentMedia?.localConfiguration?.uri?.toString().orEmpty()

        val isRestoredOrExpired = currentUri.isBlank() ||

            StreamUrlCache.isExpiredSignedUrl(currentUri) ||

            player.playbackState == Player.STATE_IDLE



        val isAtEnd = player.playbackState == Player.STATE_ENDED ||

            (player.duration > 0L && player.currentPosition >= player.duration)



        if (player.isPlaying) {

            player.pause()

            _isPlaying.value = false

        } else if (isRestoredOrExpired) {

            isPreemptedByOtherDevice = false

            resumeRestoredTrack(player)

        } else if (isAtEnd) {

            isPreemptedByOtherDevice = false

            AppDiagnostics.log("playback", "Riavvio brano terminato dall'inizio (STATE_ENDED)")

            _playbackPositionMs.value = 0L

            _playbackProgress.value = 0

            player.seekTo(0L)

            player.prepare()

            player.play()

        } else {

            isPreemptedByOtherDevice = false

            player.play()

        }

    }



    fun startSleepTimer(minutes: Int) {

        playerViewModel.setSleepTimer(minutes, endOfTrack = false)

    }



    fun cancelSleepTimer() {

        playerViewModel.setSleepTimer(null, endOfTrack = false)

    }



    fun setPlaybackSpeed(speed: Float) {

        val clampedSpeed = speed.coerceIn(0.5f, 2.0f)

        _playbackSpeed.value = clampedSpeed

        exoPlayer?.playbackParameters = androidx.media3.common.PlaybackParameters(clampedSpeed)

    }



    fun setEqualizerEnabled(enabled: Boolean) = audioFxViewModel.setEqualizerEnabled(enabled)

    fun setBandLevel(band: Int, levelMb: Int) = audioFxViewModel.setBandLevel(band, levelMb)

    fun applyPreset(presetName: String) = audioFxViewModel.applyPreset(presetName)

    fun setBassBoost(strength: Float) = audioFxViewModel.setBassBoost(strength)

    fun setVirtualizer(strength: Float) = audioFxViewModel.setVirtualizer(strength)



    @Deprecated("Usa direttamente equalizerViewModel.toggleEqualizer", ReplaceWith("equalizerViewModel.toggleEqualizer(enabled)"))

    fun toggleEqualizer(enabled: Boolean) = equalizerViewModel.toggleEqualizer(enabled)



    @Deprecated("Usa direttamente equalizerViewModel.selectPreset", ReplaceWith("equalizerViewModel.selectPreset(presetName)"))

    fun selectEqualizerPreset(presetName: String) = equalizerViewModel.selectPreset(presetName)



    @Deprecated("Usa direttamente equalizerViewModel.setBandGain", ReplaceWith("equalizerViewModel.setBandGain(bandIndex, gainDb)"))

    fun setEqualizerBandGain(bandIndex: Int, gainDb: Int) = equalizerViewModel.setBandGain(bandIndex, gainDb)



    @Deprecated("Usa direttamente equalizerViewModel.setBassBoost", ReplaceWith("equalizerViewModel.setBassBoost(strength)"))

    fun setEqualizerBassBoost(strength: Int) = equalizerViewModel.setBassBoost(strength)



    @Deprecated("Usa direttamente equalizerViewModel.setVirtualizer", ReplaceWith("equalizerViewModel.setVirtualizer(strength)"))

    fun setEqualizerVirtualizer(strength: Int) = equalizerViewModel.setVirtualizer(strength)



    @Deprecated("Usa direttamente equalizerViewModel.selectPreset", ReplaceWith("equalizerViewModel.selectPreset(presetName)"))

    fun setEqualizerPreset(presetName: String) = equalizerViewModel.selectPreset(presetName)



    @Deprecated("Usa direttamente equalizerViewModel.setBandGain", ReplaceWith("equalizerViewModel.setBandGain(bandIndex, level)"))

    fun setCustomBandLevel(bandIndex: Int, level: Int) = equalizerViewModel.setBandGain(bandIndex, level)



    @Deprecated("Usa direttamente equalizerViewModel.setBassBoost", ReplaceWith("equalizerViewModel.setBassBoost(strength)"))

    fun setBassBoost(strength: Int) = equalizerViewModel.setBassBoost(strength)



    @Deprecated("Usa direttamente equalizerViewModel.setVirtualizer", ReplaceWith("equalizerViewModel.setVirtualizer(strength)"))

    fun setVirtualizer(strength: Int) = equalizerViewModel.setVirtualizer(strength)



    @Deprecated("Usa direttamente equalizerViewModel.resetToFlat", ReplaceWith("equalizerViewModel.resetToFlat()"))

    fun resetToFlat() = equalizerViewModel.resetToFlat()



    @Deprecated("Usa direttamente equalizerViewModel.release", ReplaceWith("equalizerViewModel.release()"))

    fun resetEqualizer() = equalizerViewModel.release()



    /**

     * Runs dynamic progress/listening-time tick (100ms in foreground for smooth lyric sync,

     * 1000ms in background/screen-off to allow AP deep-sleep C-states).

     */

    private fun ensurePlaybackProgressLoop() {

        if (playbackProgressJob?.isActive == true) return

        playbackProgressJob = viewModelScope.launch(Dispatchers.Main.immediate) {

            var accumulatedMs = 0L

            while (isActive) {

                val isForeground = runCatching {

                    ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

                }.getOrDefault(true)

                val intervalMs = if (isForeground) 100L else 1000L

                delay(intervalMs)

                updatePlaybackProgress()

                accumulatedMs += intervalMs

                while (accumulatedMs >= 1000L) {

                    accumulatedMs -= 1000L

                    listeningStatsManager.onPlaybackTick()

                }

            }

        }

    }



    private fun stopPlaybackProgressLoopIfIdle() {

        if (_isPlaying.value || _isDlnaCasting.value) return

        playbackProgressJob?.cancel()

        playbackProgressJob = null

    }



    /** Publishes the position reported by the active player, never a synthetic timer value. */

    private fun updatePlaybackProgress() {

        if (_isDlnaCasting.value) {

            val now = android.os.SystemClock.elapsedRealtime()

            if (now - lastDlnaProgressPollAt < DLNA_PROGRESS_POLL_INTERVAL_MS) return

            lastDlnaProgressPollAt = now

            viewModelScope.launch(Dispatchers.IO) {

                dlnaManager.getProgress()?.let { (positionMs, durationMs) ->

                    withContext(Dispatchers.Main.immediate) {

                        _playbackPositionMs.value = positionMs.coerceAtLeast(0L)

                        _playbackProgress.value = (positionMs.coerceAtLeast(0L) / 1_000L).toInt()

                        if (durationMs > 0L) {

                            _currentTrack.value?.let { track ->

                                val seconds = (durationMs / 1_000L).toInt()

                                if (track.durationSeconds != seconds) _currentTrack.value = track.copy(durationSeconds = seconds)

                            }

                        }

                    }

                    // Fine brano sul renderer: invia il successivo (auto-advance).

                    if (durationMs > 0L && positionMs >= durationMs - DLNA_END_THRESHOLD_MS) {

                        withContext(Dispatchers.Main.immediate) { maybeAdvanceDlna() }

                    }

                }

            }

            return

        }

        val player = currentPlayer ?: return

        if (!player.isPlaying) return



        val currentMs = player.currentPosition.coerceAtLeast(0L)

        _playbackPositionMs.value = currentMs

        val positionSeconds = (currentMs / 1_000L).toInt()

        if (_playbackProgress.value != positionSeconds) {

            _playbackProgress.value = positionSeconds

        }



        // Aggiorna la durata su _currentTrack appena il player la espone (es. file locali)

        val playerDurationMs = player.duration

        if (playerDurationMs > 0L) {

            val streamSeconds = (playerDurationMs / 1_000L).toInt()

            _currentTrack.value?.let { current ->

                if (current.durationSeconds != streamSeconds) {

                    _currentTrack.value = current.copy(durationSeconds = streamSeconds)

                }

            }

        }



        // Trigger prefetch industriale al 90% del brano (eseguito esattamente una volta per traccia)

        val durationMs = player.duration

        val current = _currentTrack.value

        if (current != null && prefetchTriggerPolicy.shouldTriggerPrefetch(current.id, currentMs, durationMs)) {

            val progressRatio = currentMs.toFloat() / durationMs.toFloat()

            AppDiagnostics.log(

                "prefetch",

                "Trigger 90% raggiunto per ${current.title} (${(progressRatio * 100).toInt()}%): avvio prefetch traccia successiva",

            )

            prefetchUpcomingTracks(current, queue.value)

        }

    }



    private fun resumeRestoredTrack(player: Player) {

        isPreemptedByOtherDevice = false

        val track = _currentTrack.value ?: return

        val isAtEnd = player.playbackState == Player.STATE_ENDED ||

            (player.duration > 0L && player.currentPosition >= player.duration)

        val resumePositionMs = if (isAtEnd) 0L else player.currentPosition.coerceAtLeast(0L)

        val restoredQueue = queue.value.ifEmpty { listOf(track) }

        pendingPlaybackStartedAt = android.os.SystemClock.elapsedRealtime()

        pendingPlaybackTrackId = track.id

        _isPlaying.value = false

        _isBuffering.value = true

        if (isAtEnd) {

            _playbackPositionMs.value = 0L

            _playbackProgress.value = 0

        }



        viewModelScope.launch {

            val resolutionStartedAt = android.os.SystemClock.elapsedRealtime()

            val freshUrl = resolveAudioUrl(track)

            AppDiagnostics.log(

                "performance",

                "Sorgente ripristinata risolta in ${android.os.SystemClock.elapsedRealtime() - resolutionStartedAt}ms",

            )

            if (freshUrl.isNullOrBlank()) {

                pendingPlaybackStartedAt = 0L

                pendingPlaybackTrackId = null

                _isPlaying.value = false

                _isBuffering.value = false

                _playbackError.value = "${track.title}: sorgente temporaneamente non disponibile."

                return@launch

            }



            player.setMediaItem(buildMediaItem(freshUrl, track), resumePositionMs)

            player.prepare()

            player.play()

            prefetchUpcomingTracks(track, restoredQueue)

        }

    }



    override fun toggleShuffle() {

        val enable = queueCoordinator.toggleShuffle(_currentTrack.value)

        exoPlayer?.let { player ->

            player.shuffleModeEnabled = false

            val currentIndex = player.currentMediaItemIndex

            if (currentIndex != C.INDEX_UNSET && currentIndex + 1 < player.mediaItemCount) {

                player.removeMediaItems(currentIndex + 1, player.mediaItemCount)

            }

        }

        _currentTrack.value?.let { prefetchUpcomingTracks(it, queue.value) }

    }



    fun playPlaylistShuffled(playlist: Playlist) {

        playTracksShuffled(playlist.tracks, playlist.id)

    }



    fun playTracksShuffled(tracks: List<Track>, playlistId: String? = null) {

        if (tracks.isEmpty()) return

        playlistId?.let { setCurrentPlayingPlaylistId(it) }

        val activePlayingTrack = _currentTrack.value?.takeIf { current ->

            currentPlayingPlaylistId.value == playlistId && tracks.any { it.id == current.id }

        }

        val shuffled = queueCoordinator.playTracksShuffled(tracks, activePlayingTrack, forceNewTrack = true)

        if (shuffled.isNotEmpty()) {

            // La lista passata a playTrack è già l'ordine shuffle definitivo: non va

            // ulteriormente randomizzata da ExoPlayer.

            exoPlayer?.shuffleModeEnabled = false

            playTrack(shuffled.first(), shuffled)

        }

    }



    fun playPlaylistTracks(tracks: List<Track>, startIndex: Int = 0, playlistId: String? = null) {

        if (tracks.isEmpty()) return

        playlistId?.let { setCurrentPlayingPlaylistId(it) }

        queueCoordinator.resetShuffle()

        exoPlayer?.shuffleModeEnabled = false

        val targetIndex = startIndex.coerceIn(0, tracks.lastIndex)

        playTrack(tracks[targetIndex], tracks)

    }



    fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int) =

        queueCoordinator.reorderQueue(fromUpcomingIndex, toUpcomingIndex, _currentTrack.value?.id)



    fun moveQueueTracksToTop(trackIds: Set<String>) =

        queueCoordinator.moveTracksToTop(trackIds, _currentTrack.value?.id)



    fun moveQueueTracksToBottom(trackIds: Set<String>) =

        queueCoordinator.moveTracksToBottom(trackIds, _currentTrack.value?.id)



    fun removeQueueTracks(trackIds: Set<String>) =

        queueCoordinator.removeTracksFromQueue(trackIds)



    // Playback speed cycling: 1.0 -> 1.25 -> 1.5 -> 0.75 -> 1.0

    private val _playbackSpeed = MutableStateFlow(1.0f)

    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()



    fun cyclePlaybackSpeed() {

        val next = when (_playbackSpeed.value) {

            1.0f -> 1.25f

            1.25f -> 1.5f

            1.5f -> 0.75f

            else -> 1.0f

        }

        _playbackSpeed.value = next

        exoPlayer?.setPlaybackSpeed(next)

        castPlayer?.setPlaybackSpeed(next)

    }



    override fun toggleRepeat() {

        val next = queueCoordinator.cycleRepeatMode()

        exoPlayer?.repeatMode = when (next) {

            1 -> Player.REPEAT_MODE_ALL

            2 -> Player.REPEAT_MODE_ONE

            else -> Player.REPEAT_MODE_OFF

        }

        castPlayer?.repeatMode = when (next) {

            1 -> Player.REPEAT_MODE_ALL

            2 -> Player.REPEAT_MODE_ONE

            else -> Player.REPEAT_MODE_OFF

        }

    }



    fun setRepeatMode(mode: Int) {

        queueCoordinator.setRepeatMode(mode)

        exoPlayer?.repeatMode = when (mode) {

            1 -> Player.REPEAT_MODE_ALL

            2 -> Player.REPEAT_MODE_ONE

            else -> Player.REPEAT_MODE_OFF

        }

        castPlayer?.repeatMode = when (mode) {

            1 -> Player.REPEAT_MODE_ALL

            2 -> Player.REPEAT_MODE_ONE

            else -> Player.REPEAT_MODE_OFF

        }

    }



    fun cycleRepeatMode() = toggleRepeat()



    override fun playNextTrack() {

        try {
            if (partyCoordinatorLazy.isInitialized() &&
                partyCoordinator.partyState.value.isConnected &&
                !partyCoordinator.isApplyingPartyState
            ) {
                val party = partyCoordinator.partyState.value
                if (party.isHost || party.allowGuestControls) {
                    if (party.isHost) partyCoordinator.markPartyHostCommand()
                    partyCoordinator.nextPartyTrack()
                    return
                }
            }

            val currentList = queue.value

            AppDiagnostics.log("controls", "Comando avanti; queue=${currentList.size}")

            if (currentList.isEmpty()) return



            // DLNA: l'avanzamento deve restare sul renderer, non riportare l'audio in locale.

            if (_isDlnaCasting.value) {

                val device = _dlnaCurrentDevice.value

                val current = _currentTrack.value

                if (device != null && current != null) {

                    val next = if (repeatMode.value == 2) current else queueCoordinator.getNextTrack(current)

                    if (next != null) castTrackToDlna(device, next)

                    return

                }

            }



            if (repeatMode.value == 2) {

                _currentTrack.value?.let { playTrack(it, currentList) }

                return

            }



            currentPlayer?.takeIf { it.hasNextMediaItem() }?.let { player ->

                player.seekToNextMediaItem()

                player.play()

                return

            }



            val nextTrack: Track? = queueCoordinator.getNextTrack(_currentTrack.value)

            if (nextTrack != null) {

                playTrack(nextTrack, currentList)

            } else if (_isAutoplayEnabled.value && _currentTrack.value != null) {

                triggerAutoplay(_currentTrack.value!!)

            } else {

                _isPlaying.value = false

            }

        } finally {

            isHandlingTrackEnd = false

        }

    }



    override fun playPreviousTrack() {
        if (partyCoordinatorLazy.isInitialized() &&
            partyCoordinator.partyState.value.isConnected &&
            !partyCoordinator.isApplyingPartyState
        ) {
            val party = partyCoordinator.partyState.value
            if (party.isHost || party.allowGuestControls) {
                if (party.isHost) partyCoordinator.markPartyHostCommand()
                partyCoordinator.previousPartyTrack()
                return
            }
        }

        val currentList = queue.value

        AppDiagnostics.log("controls", "Comando indietro; queue=${currentList.size}")

        currentPlayer?.let { player ->

            if (player.currentPosition > 3_000L) {

                val wasEnded = player.playbackState == Player.STATE_ENDED

                player.seekTo(0L)

                if (wasEnded) {

                    player.prepare()

                    player.play()

                }

                return

            }

            if (player.hasPreviousMediaItem()) {

                player.seekToPreviousMediaItem()

                player.play()

                return

            }

        }

        val prevTrack: Track? = queueCoordinator.getPreviousTrack(_currentTrack.value)

        if (prevTrack != null) {

            playTrack(prevTrack, currentList)

        }

    }



    override fun seekTo(seconds: Int) {

        seekToMs(seconds * 1000L)

    }



    fun seekToMs(positionMs: Long) {

        val isMainThread = runCatching {

            android.os.Looper.myLooper() != null && android.os.Looper.myLooper() == android.os.Looper.getMainLooper()

        }.getOrDefault(true)

        if (!isMainThread) {

            viewModelScope.launch(Dispatchers.Main.immediate) {

                seekToMs(positionMs)

            }

            return

        }

        _playbackPositionMs.value = positionMs

        _playbackProgress.value = (positionMs / 1000L).toInt()

        if (_isDlnaCasting.value) {

            viewModelScope.launch { dlnaManager.seek(positionMs) }

            return

        }

        currentPlayer?.let { player ->

            val durationMs = player.duration

            if (durationMs <= 0L) return

            val targetMs = positionMs.coerceIn(0L, durationMs)

            player.seekTo(targetMs)

            if (partyCoordinatorLazy.isInitialized() &&
                partyCoordinator.partyState.value.isConnected &&
                !partyCoordinator.isApplyingPartyState &&
                partyCoordinator.partyState.value.isHost
            ) {
                partyCoordinator.syncHostPosition(targetMs)
            }

            if (player.playbackState == Player.STATE_ENDED) {

                player.prepare()

            }

        }

    }



    fun seekRelative(offsetMs: Long) {

        val current = _playbackPositionMs.value

        val target = kotlin.math.max(0L, current + offsetMs)

        seekToMs(target)

    }



    fun loadLyrics(track: Track, forceRefresh: Boolean = false) {

        lyricsManager.load(track, forceRefresh)

    }



    fun toggleLike(track: Track) {

        val wasLikedBefore = userLibraryCoordinator.likedTrackIds.value.contains(track.id)

        userLibraryCoordinator.toggleLike(track)

        val isLikedNow = userLibraryCoordinator.likedTrackIds.value.contains(track.id)

        if (!wasLikedBefore && isLikedNow) {

            val autoDownload = prefs?.getBoolean("setting_auto_download_favorites", false) == true

            if (autoDownload) {

                downloadCoordinator.downloadTrack(track)

            }

        }

    }



    fun toggleLike(trackId: String) {

        val wasLikedBefore = userLibraryCoordinator.likedTrackIds.value.contains(trackId)

        val resolveTrack: (String) -> Track? = { id: String ->

            (userLibraryCoordinator.likedTracksList.value +

                searchResults.value +

                listOfNotNull(_currentTrack.value) +

                (selectedAlbumDetails.value?.tracks ?: emptyList()) +

                _homeRecommendations.value +

                topChartsItalia.value +

                topChartsGlobal.value +

                dailyMixes.value.flatMap { it.tracks } +

                userPlaylists.value.flatMap { it.tracks } +

                artistTracks.value +

                featuringTracks.value +

                _allTracks.value +

                _recentlyPlayedTracks.value +

                queue.value +

                downloadCoordinator.downloadedTracksList.value)

                .find { it.id == id } ?: _currentTrack.value?.takeIf { it.id == id }

        }

        userLibraryCoordinator.toggleLike(trackId, resolveTrack)

        val isLikedNow = userLibraryCoordinator.likedTrackIds.value.contains(trackId)

        if (!wasLikedBefore && isLikedNow) {

            val autoDownload = prefs?.getBoolean("setting_auto_download_favorites", false) == true

            if (autoDownload) {

                val targetTrack = resolveTrack(trackId)

                if (targetTrack != null && targetTrack.id == trackId) {

                    downloadCoordinator.downloadTrack(targetTrack)

                }

            }

        }

    }



    fun setQueryText(query: String) = searchCoordinator.setQueryText(query)



    fun executeSearch(query: String = searchCoordinator.searchQuery.value, addToRecent: Boolean = false) =

        searchCoordinator.executeSearch(query, addToRecent)



    fun clearSearchHistory() {

        searchCoordinator.clearRecentSearches()

    }



    fun updateSearchQuery(query: String) = setQueryText(query)



    fun selectArtist(artist: Artist) = searchCoordinator.selectArtist(artist)



    fun openAlbumForTrack(track: Track, onAlbumFound: (albumId: String) -> Unit) =

        searchCoordinator.openAlbumForTrack(track, onAlbumFound)



    fun openAlbumForTrack(albumName: String, artistName: String? = null, onAlbumFound: (albumId: String) -> Unit) =

        searchCoordinator.openAlbumForTrack(albumName, null, artistName, onAlbumFound)



    fun fetchAlbumDetails(albumId: String) = searchCoordinator.fetchAlbumDetails(albumId)



    fun retryAlbumDetails() = searchCoordinator.retryAlbumDetails()



    fun openSavedAlbum(album: Album) {

        recordAlbumForHome(album)

        searchCoordinator.openSavedAlbum(album)

    }



    // Playlist Import Delegates

    val playlistImportState: StateFlow<com.stavemusic.player.importer.PlaylistImportUiState> get() = playlistImportCoordinator.playlistImportState

    fun selectImportService(context: Context, service: com.stavemusic.player.importer.MusicService) =

        playlistImportCoordinator.selectImportService(context, service)

    fun createImportAuthorizationUri(context: Context): android.net.Uri? =

        playlistImportCoordinator.createImportAuthorizationUri(context)

    fun handleImportAuthorizationCallback(context: Context, uri: android.net.Uri?) =

        playlistImportCoordinator.handleImportAuthorizationCallback(context, uri)

    fun loadImportPlaylists(context: Context) = playlistImportCoordinator.loadImportPlaylists(context)

    fun setImportPlaylistSelected(playlistId: String, selected: Boolean) =

        playlistImportCoordinator.setImportPlaylistSelected(playlistId, selected)

    fun importSelectedPlaylists(context: Context) = playlistImportCoordinator.importSelectedPlaylists(context)

    fun disconnectImportService() = playlistImportCoordinator.disconnectImportService()

    fun importPlaylistFile(context: Context, uri: android.net.Uri) =

        playlistImportCoordinator.importPlaylistFile(context, uri)

    fun analyzePlaylistUrl(url: String) =

        playlistImportCoordinator.analyzePlaylistUrl(url)

    fun clearUrlPreview() =

        playlistImportCoordinator.clearUrlPreview()

    fun confirmImportPlaylist(customTitle: String? = null) =

        playlistImportCoordinator.confirmImportPlaylist(customTitle)



    // User Library Delegates

    val userProfile: StateFlow<UserProfile> get() = userLibraryCoordinator.userProfile

    val likedTracksList: StateFlow<List<Track>> get() = userLibraryCoordinator.likedTracksList

    val likedTrackIds: StateFlow<Set<String>> get() = userLibraryCoordinator.likedTrackIds

    val userPlaylists: StateFlow<List<Playlist>> get() = userLibraryCoordinator.userPlaylists

    val savedAlbums: StateFlow<List<Album>> get() = userLibraryCoordinator.savedAlbums

    val followedArtists: StateFlow<List<Artist>> get() = userLibraryCoordinator.followedArtists

    val isLibraryRefreshing: StateFlow<Boolean> get() = userLibraryCoordinator.isLibraryRefreshing

    val onDeviceTracks: StateFlow<List<com.stavemusic.player.library.OnDeviceAudioItem>> get() =
        userLibraryCoordinator.onDeviceTracks

    val isScanningOnDevice: StateFlow<Boolean> get() = userLibraryCoordinator.isScanningOnDevice



    private val _sharedViewingPlaylist = MutableStateFlow<Playlist?>(null)

    val sharedViewingPlaylist: StateFlow<Playlist?> = _sharedViewingPlaylist.asStateFlow()



    fun setSharedViewingPlaylist(playlist: Playlist?) {

        _sharedViewingPlaylist.value = playlist

    }



    fun getCachedViewingPlaylist(playlistId: String): Playlist? {

        return _sharedViewingPlaylist.value?.takeIf { it.id == playlistId }

    }



    fun createPlaylist(title: String, description: String = "", isPublic: Boolean = true) =

        userLibraryCoordinator.createPlaylist(title, description, isPublic)



    fun togglePlaylistPrivacy(playlistId: String) =

        userLibraryCoordinator.togglePlaylistPrivacy(playlistId)

    fun deletePlaylist(playlistId: String) = userLibraryCoordinator.deletePlaylist(playlistId)

    fun renamePlaylist(playlistId: String, requestedName: String) = userLibraryCoordinator.renamePlaylist(playlistId, requestedName)

    fun duplicatePlaylist(playlistId: String) = userLibraryCoordinator.duplicatePlaylist(playlistId)

    fun addPlaylistToQueue(playlistId: String) {

        val target = userPlaylists.value.find { it.id == playlistId } ?: return

        target.tracks.forEach { addToQueue(it) }

    }

    fun addTrackToPlaylist(playlistId: String, track: Track) = userLibraryCoordinator.addTrackToPlaylist(playlistId, track)

    fun addTracksToPlaylist(playlistId: String, tracks: List<Track>) = userLibraryCoordinator.addTracksToPlaylist(playlistId, tracks)

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) = userLibraryCoordinator.removeTrackFromPlaylist(playlistId, trackId)

    fun reorderPlaylistTracks(playlistId: String, fromIndex: Int, toIndex: Int) =

        userLibraryCoordinator.reorderPlaylistTracks(playlistId, fromIndex, toIndex)

    fun setPlaylistCustomCover(context: Context, playlistId: String, sourceUri: android.net.Uri) =

        userLibraryCoordinator.setPlaylistCustomCover(context, playlistId, sourceUri)

    fun resetPlaylistCustomCover(playlistId: String) = userLibraryCoordinator.resetPlaylistCustomCover(playlistId)

    fun toggleSavedAlbum(album: Album) = userLibraryCoordinator.toggleSavedAlbum(album)

    fun saveAlbum(album: Album) = userLibraryCoordinator.saveAlbum(album)

    fun isAlbumSaved(album: Album): Boolean = userLibraryCoordinator.isAlbumSaved(album)

    fun toggleFollowArtist(artist: Artist) = userLibraryCoordinator.toggleFollowArtist(artist)

    fun isArtistFollowed(artist: Artist): Boolean = userLibraryCoordinator.isArtistFollowed(artist)

    fun importLocalAudioFiles(context: Context, uris: List<android.net.Uri>) =

        userLibraryCoordinator.importLocalAudioFiles(context, uris)

    fun refreshOnDeviceAudio(context: Context) =

        userLibraryCoordinator.refreshOnDeviceAudio(context)



    // Explore & Charts Delegates

    val topChartsItalia: StateFlow<List<Track>> get() = exploreCoordinator.topChartsItalia

    val topChartsGlobal: StateFlow<List<Track>> get() = exploreCoordinator.topChartsGlobal

    val curatedSections: StateFlow<List<com.stavemusic.player.model.CuratedSection>> get() = exploreCoordinator.curatedSections

    val isExploreLoading: StateFlow<Boolean> get() = exploreCoordinator.isExploreLoading

    val editorialPlaylists: StateFlow<List<com.stavemusic.player.model.CuratedPlaylist>> get() = exploreCoordinator.editorialPlaylists



    fun refreshExplore(forceRefresh: Boolean = false) = exploreCoordinator.refreshExploreData(forceRefresh)

    /** Pull-to-Refresh handler: triggers a full explore data refresh. */

    fun refreshHome(forceRefresh: Boolean = false) = exploreCoordinator.refreshExploreData(forceRefresh)

    suspend fun loadCuratedPlaylist(id: String, source: String? = null): Playlist? {

        val daily = _dailyMixes.value.find { it.id == id }

        if (daily != null && daily.tracks.isNotEmpty()) {

            return daily

        }

        return exploreCoordinator.loadCuratedPlaylist(id, source)

    }

    fun prewarmCuratedPlaylist(playlistId: String, source: String? = null) {

        exploreCoordinator.prewarmPlaylist(playlistId, source)

    }

    fun saveCuratedPlaylistToLibrary(playlist: Playlist) =

        userLibraryCoordinator.importCuratedPlaylist(playlist)



    fun setCurrentPlayingPlaylistId(id: String?) {

        _currentPlayingPlaylistId.value = id

    }



    fun playPlaylistDirectly(playlistId: String, playlistTitle: String = "", source: String? = null, startPlaying: Boolean = true) {

        viewModelScope.launch {

            if (_currentPlayingPlaylistId.value == playlistId && _currentTrack.value != null) {

                togglePlayPause()

                return@launch

            }



            // 1. Check SSOT in-memory cache in exploreCoordinator first!

            val cachedTracks = exploreCoordinator.getCachedTracksForPlaylist(playlistId)

            if (!cachedTracks.isNullOrEmpty()) {

                _currentPlayingPlaylistId.value = playlistId

                playTrack(cachedTracks.first(), cachedTracks)

                return@launch

            }



            // 2. Check daily mixes stateflow

            val dailyMix = _dailyMixes.value.find { it.id == playlistId }

            if (dailyMix != null && dailyMix.tracks.isNotEmpty()) {

                _currentPlayingPlaylistId.value = playlistId

                playTrack(dailyMix.tracks.first(), dailyMix.tracks)

                return@launch

            }



            // 3. Check user playlists

            val userPl = userPlaylists.value.find { it.id == playlistId }

            if (userPl != null && userPl.tracks.isNotEmpty()) {

                _currentPlayingPlaylistId.value = playlistId

                playTrack(userPl.tracks.first(), userPl.tracks)

                return@launch

            }



            // 4. Check chart_it and chart_global

            if (playlistId == "chart_it") {

                val tracks = topChartsItalia.value.ifEmpty {

                    exploreCoordinator.loadCuratedPlaylist("chart_it")?.tracks.orEmpty()

                }

                if (tracks.isNotEmpty()) {

                    _currentPlayingPlaylistId.value = playlistId

                    playTrack(tracks.first(), tracks)

                    return@launch

                }

            }

            if (playlistId == "chart_global") {

                val tracks = topChartsGlobal.value.ifEmpty {

                    exploreCoordinator.loadCuratedPlaylist("chart_global")?.tracks.orEmpty()

                }

                if (tracks.isNotEmpty()) {

                    _currentPlayingPlaylistId.value = playlistId

                    playTrack(tracks.first(), tracks)

                    return@launch

                }

            }



            // 5. Asynchronous load and play with source propagated

            val loaded = exploreCoordinator.loadCuratedPlaylist(playlistId, source)

            if (loaded != null && loaded.tracks.isNotEmpty()) {

                _currentPlayingPlaylistId.value = playlistId

                playTrack(loaded.tracks.first(), loaded.tracks)

            }

        }

    }



    fun generateDailyMixes() {

        viewModelScope.launch(Dispatchers.IO) {

            // Se in memoria non ci sono ancora i Daily Mix, carica subito la cache Room (offline first / instant render)

            if (_dailyMixes.value.isEmpty() || _dailyMixes.value.all { it.tracks.isEmpty() }) {

                val cached = runCatching { libraryRepository.getCachedDailyMixes() }.getOrNull().orEmpty()

                if (cached.isNotEmpty()) {

                    _dailyMixes.value = cached

                    for (mix in cached) {

                        exploreCoordinator.registerLoadedPlaylistTracks(mix.id, mix.tracks)

                    }

                }

            }

            _isDailyMixLoading.value = true

            try {

                val mixes = dailyMixCoordinator.generateDailyMixes(

                    userPlaylists = userLibraryCoordinator.userPlaylists.value,

                    recentlyPlayedTracks = _recentlyPlayedTracks.value,

                    likedTracksList = userLibraryCoordinator.likedTracksList.value,

                    followedArtists = userLibraryCoordinator.followedArtists.value,

                    topChartsItalia = exploreCoordinator.topChartsItalia.value

                )

                if (mixes.isNotEmpty() && mixes.any { it.tracks.isNotEmpty() }) {

                    _dailyMixes.value = mixes

                    for (mix in mixes) {

                        exploreCoordinator.registerLoadedPlaylistTracks(mix.id, mix.tracks)

                    }

                    runCatching { libraryRepository.saveDailyMixes(mixes) }

                }

            } catch (e: Exception) {

                Log.e("MusicViewModel", "Error generating Daily Mixes: ${e.message}", e)

            } finally {

                _isDailyMixLoading.value = false

            }

        }

    }



    fun restoreBackupFromExternalStorage(onResult: (Boolean) -> Unit = {}) {

        viewModelScope.launch(Dispatchers.IO) {

            val backupData = libraryStore?.readBackup()

            val restored = backupData?.let { applyRestoredBackup(it) } ?: false

            withContext(Dispatchers.Main.immediate) { onResult(restored) }

        }

    }



    fun exportBackupToUri(
        context: Context,
        uri: android.net.Uri,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val appCtx = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val outcome = runCatching {
                val backup = buildFullUserDataBackup()
                appCtx.contentResolver.openOutputStream(uri)?.use { out ->
                    com.stavemusic.player.library.LocalBackupArchiveManager.exportToZip(
                        backup = backup,
                        outputStream = out,
                        filesDir = appCtx.filesDir
                    )
                } ?: error("Impossibile aprire il file di destinazione.")
            }
            withContext(Dispatchers.Main) {
                outcome.fold(
                    onSuccess = {
                        AppDiagnostics.log("backup", "Backup ZIP esportato correttamente")
                        onResult(true, "Backup ZIP esportato con successo.")
                    },
                    onFailure = { error ->
                        AppDiagnostics.log("backup", "Errore esportazione backup ZIP", error)
                        onResult(false, error.message ?: "Errore durante l'esportazione del backup.")
                    }
                )
            }
        }
    }

    fun importBackupFromUri(
        context: Context,
        uri: android.net.Uri,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val appCtx = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val outcome = runCatching {
                val restoredBackup = appCtx.contentResolver.openInputStream(uri)?.use { input ->
                    com.stavemusic.player.library.LocalBackupArchiveManager.importFromStream(
                        inputStream = input,
                        filesDir = appCtx.filesDir
                    )
                } ?: error("Impossibile aprire il file di backup selezionato.")
                val ok = withContext(Dispatchers.Main.immediate) {
                    applyRestoredBackup(restoredBackup)
                }
                if (!ok) error("Impossibile applicare il backup selezionato.")
                com.stavemusic.player.account.AuthManager.updateProfile(
                    displayName = restoredBackup.profile.name,
                    avatarUrl = restoredBackup.profile.avatarUrl.takeIf { it.isNotBlank() },
                    bio = restoredBackup.profile.bio
                )
                libraryStore?.flush()
                restoredBackup
            }
            withContext(Dispatchers.Main) {
                outcome.fold(
                    onSuccess = { b ->
                        val count = b.playlists.size
                        onResult(true, "Backup ripristinato ($count playlist, ${b.likedTracks.size} preferiti).")
                    },
                    onFailure = { error ->
                        AppDiagnostics.log("backup", "Errore importazione backup", error)
                        onResult(false, error.message ?: "File di backup non valido o illeggibile.")
                    }
                )
            }
        }
    }

    private fun applyRestoredBackup(backupData: FullUserDataBackup): Boolean {

        return try {

            val snapshot = LibrarySnapshot(

                profile = backupData.profile,

                likedTracks = backupData.likedTracks,

                playlists = backupData.playlists,

                savedAlbums = backupData.savedAlbums ?: emptyList(),

                followedArtists = backupData.followedArtists ?: emptyList(),

                recentlyPlayedTracks = backupData.recentlyPlayedTracks ?: emptyList(),

            )

            applyLibrarySnapshot(snapshot)

            prefs?.edit()

                ?.putString("user_profile_json", gson.toJson(backupData.profile))

                ?.putString("liked_tracks_json", gson.toJson(backupData.likedTracks))

                ?.putString("user_playlists_json", gson.toJson(backupData.playlists))

                ?.putString("setting_audio_quality", backupData.audioQuality)

                ?.putBoolean("setting_crossfade", backupData.crossfadeEnabled)

                ?.putBoolean("setting_volume_norm", backupData.volumeNormalization)

                ?.putBoolean("setting_wifi_only", backupData.wifiOnlyDownload)

                ?.putBoolean("setting_data_saver", backupData.dataSaver)

                ?.apply()

            backupData.listeningStats?.let { listeningStatsManager.restore(it) }

            persistLibrary()

            AppDiagnostics.log("backup", "Restored backup for user: ${backupData.profile.name}")

            true

        } catch (e: Exception) {

            Log.e("MusicViewModel", "Error restoring external backup: ${e.message}")

            false

        }

    }



    // Download Delegates (Single Source of Truth su downloadViewModel / downloadCoordinator)

    val downloadedTracksList: StateFlow<List<Track>> get() = downloadViewModel.downloadedTracksList

    val downloadedTrackIds: StateFlow<Set<String>> get() = downloadViewModel.downloadedTrackIds

    val downloadingTrackIds: StateFlow<Set<String>> get() = downloadViewModel.downloadingTrackIds

    val downloadProgress: StateFlow<Map<String, Float>> get() = downloadViewModel.downloadProgress



    fun downloadTrack(track: Track) = downloadViewModel.downloadTrack(track)

    fun downloadTracks(tracks: List<Track>) = downloadViewModel.downloadTracks(tracks)

    fun cancelDownload(trackId: String) = downloadViewModel.cancelDownload(trackId)

    fun removeDownload(trackId: String) = downloadViewModel.removeDownload(trackId)

    fun cleanStorage(onResult: (Long) -> Unit = {}) = downloadViewModel.cleanStorage(onResult)



    // Search History Delegates (Spotify Pattern)

    fun recordRecentSearchTrack(track: Track) = searchCoordinator.recordRecentSearch(com.stavemusic.player.model.RecentSearchItem.TrackItem(track))

    fun removeRecentSearch(track: Track) = searchCoordinator.removeRecentSearchTrack(track)

    fun removeRecentSearch(query: String) {

        searchCoordinator.removeRecentSearch(query)

    }

    fun clearRecentSearches() {

        searchCoordinator.clearRecentSearches()

    }



    // License & Activation

    fun checkActivation(context: Context) {

        _isActivated.value = com.stavemusic.player.auth.LicenseManager.isActivated(context)

    }



    suspend fun activateWithCode(context: Context, code: String): Pair<Boolean, String> {

        val result = com.stavemusic.player.auth.LicenseManager.activate(context, code)

        if (result.first) {

            _isActivated.value = true

        }

        return result

    }



    fun deactivateLicense(context: Context) {

        com.stavemusic.player.auth.LicenseManager.deactivate(context)

        _isActivated.value = false

    }



    fun getActiveLicenseCode(context: Context): String? =

        com.stavemusic.player.auth.LicenseManager.getSavedCode(context)



    // Smart Cache Automatica

    private val _smartCacheSizeFormatted = MutableStateFlow("0 MB")

    val smartCacheSizeFormatted: StateFlow<String> = _smartCacheSizeFormatted.asStateFlow()



    private val _smartCacheUsageRatio = MutableStateFlow(0f)

    val smartCacheUsageRatio: StateFlow<Float> = _smartCacheUsageRatio.asStateFlow()



    private val _smartCacheEnabled = MutableStateFlow(true)

    val smartCacheEnabled: StateFlow<Boolean> = _smartCacheEnabled.asStateFlow()



    fun initSmartCache(context: Context) {

        _smartCacheEnabled.value = com.stavemusic.player.playback.SmartCacheManager.isSmartCacheEnabled(context)

        refreshSmartCacheSize(context)

    }



    fun refreshSmartCacheSize(context: Context) {

        viewModelScope.launch(Dispatchers.IO) {

            val bytes = com.stavemusic.player.playback.SmartCacheManager.getCacheSizeBytes(context)

            val maxBytes = com.stavemusic.player.playback.SmartCacheManager.getMaxCacheSizeMb(context)

                .coerceAtLeast(1L) * 1024L * 1024L

            _smartCacheUsageRatio.value = (bytes.toFloat() / maxBytes.toFloat()).coerceIn(0f, 1f)

            val mb = bytes / (1024 * 1024)

            _smartCacheSizeFormatted.value = if (mb >= 1024) {

                String.format(java.util.Locale.US, "%.1f GB", mb / 1024.0)

            } else {

                "$mb MB"

            }

        }

    }



    fun toggleSmartCache(context: Context, enabled: Boolean) {

        com.stavemusic.player.playback.SmartCacheManager.setSmartCacheEnabled(context, enabled)

        _smartCacheEnabled.value = enabled

    }



    fun clearSmartCache(context: Context, onResult: (Boolean) -> Unit = {}) {

        viewModelScope.launch(Dispatchers.IO) {

            val success = com.stavemusic.player.playback.SmartCacheManager.clearCache(context)

            refreshSmartCacheSize(context)

            withContext(Dispatchers.Main) {

                onResult(success)

            }

        }

    }



    fun updateUserProfile(name: String, avatarUrl: String, bio: String = "") {

        userLibraryCoordinator.updateUserProfile(name, avatarUrl, bio)

        viewModelScope.launch(Dispatchers.IO) {

            var localAvatarPath: String? = null

            val ctx = appContext ?: runCatching { com.stavemusic.player.StaveApp.instance }.getOrNull()

            if (avatarUrl.isNotBlank()) {

                val file = com.stavemusic.player.account.AuthManager.resolveLocalAvatarFile(avatarUrl)

                if (file != null && file.exists() && ctx != null) {

                    localAvatarPath = if (file.absolutePath.startsWith(ctx.filesDir.absolutePath)) {

                        file.absolutePath

                    } else {

                        runCatching {

                            com.stavemusic.player.account.AuthManager.saveLocalAvatar(ctx, file.readBytes())

                        }.getOrNull() ?: file.absolutePath

                    }

                } else if (avatarUrl.startsWith("content://") && ctx != null) {

                    localAvatarPath = runCatching {

                        ctx.contentResolver.openInputStream(android.net.Uri.parse(avatarUrl))?.use { it.readBytes() }

                            ?.let { com.stavemusic.player.account.AuthManager.saveLocalAvatar(ctx, it) }

                    }.getOrNull()

                } else if (avatarUrl.startsWith("http://") || avatarUrl.startsWith("https://")) {

                    localAvatarPath = avatarUrl

                }

            }

            if (localAvatarPath != null && localAvatarPath != avatarUrl) {

                userLibraryCoordinator.updateUserProfile(name, localAvatarPath, bio)

            }

            com.stavemusic.player.account.AuthManager.updateProfile(

                displayName = name,

                avatarUrl = localAvatarPath,

                bio = bio

            )

        }

    }



    fun updateUserProfile(name: String, avatarUrl: String) {

        updateUserProfile(name, avatarUrl, userLibraryCoordinator.userProfile.value.bio)

    }



    // Local profile integration

    val sessionState: StateFlow<com.stavemusic.player.account.SessionState> get() = com.stavemusic.player.account.AuthManager.sessionState

    val authUser: StateFlow<com.stavemusic.player.network.AuthUser?> get() = com.stavemusic.player.account.AuthManager.currentUser

    val isProUser: StateFlow<Boolean> get() = com.stavemusic.player.account.AuthManager.isPro

    val hasLocalDataToMigrate: Boolean get() = userPlaylists.value.isNotEmpty() || likedTracksList.value.isNotEmpty()



    @Volatile
    private var authObserversInitialized = false

    fun initAuth(context: Context) {

        com.stavemusic.player.account.AuthManager.initialize(context)

        ensureStorageAndDatabaseInitialized(context)

        if (authObserversInitialized) return

        authObserversInitialized = true

        viewModelScope.launch {

            com.stavemusic.player.account.AuthManager.currentUser.collect { user ->

                if (user != null) {

                    val resolvedName = user.display_name?.ifBlank { null } ?: user.username

                    val currentProfile = userLibraryCoordinator.userProfile.value

                    val resolvedAvatar = com.stavemusic.player.account.AuthManager.resolveAvatarUrl(user.avatar_url)?.ifBlank { null }

                        ?: currentProfile.avatarUrl

                    if (resolvedName.isNotBlank() && (currentProfile.name != resolvedName || (resolvedAvatar.isNotBlank() && currentProfile.avatarUrl != resolvedAvatar))) {

                        userLibraryCoordinator.updateUserProfile(resolvedName, resolvedAvatar)

                    }

                    val uid = user.id.takeIf { it.isNotBlank() }

                    if (uid != null && uid != activeUserId) {

                        switchAccountData(uid)

                    }

                } else if (activeUserId != null && com.stavemusic.player.account.AuthManager.sessionState.value is com.stavemusic.player.account.SessionState.Unauthenticated) {

                    switchAccountData(null)

                }

            }

        }

        viewModelScope.launch {

            _isOffline.collect { offline ->

                com.stavemusic.player.account.AuthManager.setOffline(offline)

            }

        }

    }



    suspend fun switchAccountData(newUserId: String?) {

        accountSwitchMutex.withLock {

            if (activeUserId == newUserId) return@withLock

            _accountSwitchState.value = AccountSwitchState.Switching(newUserId)

            isSyncSuspended = true

            try {

                val targetContext = appContext ?: runCatching { com.stavemusic.player.StaveApp.instance }.getOrNull()



                // 1. Flush della persistenza per il vecchio account

                runCatching { userLibraryCoordinator.flushLibraryPersistence() }



                // 2. Arresto immediato e totale della riproduzione, azzeramento sessione, code e controller

                withContext(Dispatchers.Main.immediate) {

                    runCatching {

                        // Ferma player locale / cast / DLNA con sequenza corretta Media3

                        currentPlayer?.pause()

                        currentPlayer?.clearMediaItems()

                        currentPlayer?.stop()



                        // Resetta mediaController e notifica al service in background

                        mediaControllerManager.resetPlayback()

                        PlaybackConnection.stopAndClearAll(targetContext)



                        dlnaManager.stop()

                        _isDlnaCasting.value = false

                        _dlnaCurrentDevice.value = null



                        // Azzeramento totale stati di riproduzione UI

                        _isPlaying.value = false

                        _isBuffering.value = false

                        _currentTrack.value = null

                        _currentPlayingPlaylistId.value = null

                        _playbackProgress.value = 0

                        _playbackPositionMs.value = 0L



                        // Azzeramento code

                        queueCoordinator.clearQueue(null)

                        queueViewModel.clearQueue(null)



                        // Azzeramento PlayerViewModel

                        playerViewModel.updateCurrentTrack(null)

                        playerViewModel.resetPlaybackState()



                        // Azzeramento cache in-memory

                        _recentlyPlayedTracks.value = emptyList()

                        _recentlyPlayedAlbums.value = emptyList()

                        _homeRecommendations.value = emptyList()

                        _dailyMixes.value = emptyList()

                        downloadCoordinator.applyLibraryTracks(emptyList())



                        playbackRecoveryJob?.cancel()

                        playbackRecoveryTrackId = null

                        playbackRecoveryAttempts = 0

                        playbackRecoveryFailedClients.clear()

                        playTrackJob?.cancel()

                        streamPrefetchJob?.cancel()

                        playbackProgressJob?.cancel()

                    }

                }



                // 3. Azzeramento SharedPreferences con namespace del vecchio account

                withContext(Dispatchers.IO) {

                    val prevPrefix = getUserStoragePrefix(activeUserId)

                    prefs?.edit()?.apply {

                        remove("${prevPrefix}$RECENTLY_PLAYED_TRACKS_PREFS_KEY")

                        remove("${prevPrefix}$RECENTLY_PLAYED_ALBUMS_PREFS_KEY")

                        remove("${prevPrefix}$HOME_RECOMMENDATIONS_PREFS_KEY")

                        // Rimozione chiavi legacy non prefissate

                        remove(RECENTLY_PLAYED_TRACKS_PREFS_KEY)

                        remove(RECENTLY_PLAYED_ALBUMS_PREFS_KEY)

                        remove(HOME_RECOMMENDATIONS_PREFS_KEY)

                        remove("recent_searches_json")

                        remove("recent_search_tracks_json")

                        apply()

                    }

                    targetContext?.getSharedPreferences("sonora_playback_state", Context.MODE_PRIVATE)

                        ?.edit()?.remove("last_queue_v1")?.commit()

                }



                // 4. Reset in-memory states e coordinator

                userLibraryCoordinator.resetInMemoryState()

                searchCoordinator.clearRecentSearches()

                com.stavemusic.player.data.analytics.ListeningMetricsTracker.reset()

                // Isola il Wrapped per account: senza questo, le statistiche del profilo

                // precedente verrebbero fuse in quelle del nuovo (leakage cross-account).

                listeningStatsManager.setUserScope(newUserId)



                // 5. Aggiorna activeUserId

                activeUserId = newUserId



                // 6. Switch repository Room DB al namespace del nuovo account

                targetContext?.let { ctx ->

                    libraryRepository.switchDatabase(ctx, newUserId)

                }



                // 7. Switch downloads scope

                downloadCoordinator.switchUser(newUserId)



                // 8. Switch Room DB e carica snapshot del nuovo account

                val snapshot = libraryStore?.switchUser(newUserId)

                libraryStore?.let { userLibraryCoordinator.startObservingRoomDatabase(it.repository) }

                if (snapshot != null) {

                    withContext(Dispatchers.Main.immediate) {

                        userLibraryCoordinator.applySnapshot(snapshot)

                        downloadCoordinator.applyLibraryTracks(snapshot.downloadedTracks)

                        _recentlyPlayedTracks.value = snapshot.recentlyPlayedTracks

                        if (snapshot.recentlyPlayedTracks.isNotEmpty()) {

                            saveRecentlyPlayedTracksToStorage(snapshot.recentlyPlayedTracks)

                        }

                        if (snapshot.followedArtists.isNotEmpty()) {

                            buildHomeRecommendations(snapshot.followedArtists)

                        }

                    }

                } else {

                    AppDiagnostics.log("account", "Snapshot non disponibile per $newUserId: preservo stato corrente in-memory")

                }



                _accountSwitchState.value = AccountSwitchState.Idle

            } catch (e: Exception) {

                Log.e("MusicViewModel", "Errore durante il cambio account: ${e.message}", e)

                _accountSwitchState.value = AccountSwitchState.Failed(e.message ?: "Errore durante il cambio account")

            } finally {

                isSyncSuspended = false

            }

        }

    }



    suspend fun loginUser(username: String, password: String): LoginResultDto {

        val result = com.stavemusic.player.account.AuthManager.login(username, password)

        return when (result) {

            is com.stavemusic.player.network.NetworkResult.Success -> {

                if (result.data.requires_2fa) {

                    LoginResultDto(

                        success = true,

                        requires2FA = true,

                        loginTicket = result.data.login_ticket,

                        maskedEmail = result.data.email_masked,

                        message = result.data.message ?: "Codice di sicurezza inviato all'indirizzo email."

                    )

                } else {

                    val user = result.data.user

                    val newUid = user?.id?.takeIf { it.isNotBlank() }

                    switchAccountData(newUid)



                    onboardingCoordinator.setInitialCompleted(true)

                    prefs?.edit()?.putBoolean(ONBOARDING_COMPLETED_PREFS_KEY, true)?.apply()

                    com.stavemusic.player.account.AuthManager.setOnboardingCompleted(true)

                    if (user != null) {

                        val resolvedName = user.display_name?.ifBlank { null } ?: user.username

                        val currentAvatar = userLibraryCoordinator.userProfile.value.avatarUrl

                        val resolvedAvatar = com.stavemusic.player.account.AuthManager.resolveAvatarUrl(user.avatar_url)?.ifBlank { null }

                            ?: currentAvatar

                        userLibraryCoordinator.updateUserProfile(resolvedName, resolvedAvatar)

                    }

                    // Standalone 100% locale: nessuna sincronizzazione cloud

                    LoginResultDto(

                        success = true,

                        requires2FA = false,

                        message = result.data.message ?: "Accesso effettuato con successo!"

                    )

                }

            }

            is com.stavemusic.player.network.NetworkResult.Error -> {

                LoginResultDto(success = false, message = result.message)

            }

            is com.stavemusic.player.network.NetworkResult.Loading -> {

                LoginResultDto(success = false, message = "Caricamento in corso...")

            }

        }

    }



    suspend fun verifyLoginUser(loginTicket: String, code: String): Pair<Boolean, String> {

        val result = com.stavemusic.player.account.AuthManager.verifyLogin(loginTicket, code)

        return when (result) {

            is com.stavemusic.player.network.NetworkResult.Success -> {

                val user = result.data.user

                val newUid = user?.id?.takeIf { it.isNotBlank() }

                switchAccountData(newUid)



                onboardingCoordinator.setInitialCompleted(true)

                prefs?.edit()?.putBoolean(ONBOARDING_COMPLETED_PREFS_KEY, true)?.apply()

                com.stavemusic.player.account.AuthManager.setOnboardingCompleted(true)

                if (user != null) {

                    val resolvedName = user.display_name?.ifBlank { null } ?: user.username

                    val currentAvatar = userLibraryCoordinator.userProfile.value.avatarUrl

                    val resolvedAvatar = com.stavemusic.player.account.AuthManager.resolveAvatarUrl(user.avatar_url)?.ifBlank { null }

                        ?: currentAvatar

                    userLibraryCoordinator.updateUserProfile(resolvedName, resolvedAvatar)

                }

                // Standalone 100% locale: nessuna sincronizzazione cloud

                Pair(true, result.data.message ?: "Accesso verificato con successo!")

            }

            is com.stavemusic.player.network.NetworkResult.Error -> {

                Pair(false, result.message)

            }

            is com.stavemusic.player.network.NetworkResult.Loading -> {

                Pair(false, "Verifica in corso...")

            }

        }

    }



    suspend fun resendLoginCode(loginTicket: String): Pair<Boolean, String> {

        return com.stavemusic.player.account.AuthManager.resendLoginCode(loginTicket)

    }



    suspend fun registerUser(username: String, password: String, email: String = "", displayName: String = ""): Pair<Boolean, String> {

        val result = com.stavemusic.player.account.AuthManager.register(username, password, email, displayName)

        return when (result) {

            is com.stavemusic.player.network.NetworkResult.Success -> {

                if (result.data.requires_verification) {

                    Pair(true, result.data.message ?: "Codice di attivazione inviato all'indirizzo email indicato.")

                } else {

                    val user = result.data.user

                    val newUid = user?.id?.takeIf { it.isNotBlank() }

                    switchAccountData(newUid)



                    // I nuovi account registrati eseguono l'onboarding musicale

                    onboardingCoordinator.setInitialCompleted(false)

                    prefs?.edit()?.putBoolean(ONBOARDING_COMPLETED_PREFS_KEY, false)?.apply()

                    com.stavemusic.player.account.AuthManager.setOnboardingCompleted(false)

                    if (user != null) {

                        val resolvedName = user.display_name?.ifBlank { null } ?: user.username

                        val currentAvatar = userLibraryCoordinator.userProfile.value.avatarUrl

                        val resolvedAvatar = com.stavemusic.player.account.AuthManager.resolveAvatarUrl(user.avatar_url)?.ifBlank { null }

                            ?: currentAvatar

                        userLibraryCoordinator.updateUserProfile(resolvedName, resolvedAvatar)

                    }

                    // Standalone 100% locale: nessuna sincronizzazione cloud

                    Pair(true, result.data.message ?: "Account creato con successo!")

                }

            }

            is com.stavemusic.player.network.NetworkResult.Error -> {

                Pair(false, result.message)

            }

            is com.stavemusic.player.network.NetworkResult.Loading -> {

                Pair(false, "Caricamento in corso...")

            }

        }

    }



    suspend fun verifyRegistrationUser(username: String, code: String): Pair<Boolean, String> {

        val result = com.stavemusic.player.account.AuthManager.verifyRegistration(username, code)

        return when (result) {

            is com.stavemusic.player.network.NetworkResult.Success -> {

                val user = result.data.user

                val newUid = user?.id?.takeIf { it.isNotBlank() }

                switchAccountData(newUid)



                // I nuovi account registrati eseguono l'onboarding musicale

                onboardingCoordinator.setInitialCompleted(false)

                prefs?.edit()?.putBoolean(ONBOARDING_COMPLETED_PREFS_KEY, false)?.apply()

                com.stavemusic.player.account.AuthManager.setOnboardingCompleted(false)

                if (user != null) {

                    val resolvedName = user.display_name?.ifBlank { null } ?: user.username

                    val currentAvatar = userLibraryCoordinator.userProfile.value.avatarUrl

                    val resolvedAvatar = com.stavemusic.player.account.AuthManager.resolveAvatarUrl(user.avatar_url)?.ifBlank { null }

                        ?: currentAvatar

                    userLibraryCoordinator.updateUserProfile(resolvedName, resolvedAvatar)

                }

                // Standalone 100% locale: nessuna sincronizzazione cloud

                Pair(true, result.data.message ?: "Account attivato con successo!")

            }

            is com.stavemusic.player.network.NetworkResult.Error -> {

                Pair(false, result.message)

            }

            is com.stavemusic.player.network.NetworkResult.Loading -> {

                Pair(false, "Verifica in corso...")

            }

        }

    }



    suspend fun resendRegistrationCode(username: String): Pair<Boolean, String> {

        return com.stavemusic.player.account.AuthManager.resendRegistrationCode(username)

    }



    suspend fun confirmMigrateLocalDataToCloud() = Unit



    suspend fun discardLocalDataForNewAccount(context: Context? = null) {

        accountSwitchMutex.withLock {

            withContext(Dispatchers.Main.immediate) {

                userLibraryCoordinator.resetInMemoryState()

                downloadCoordinator.applyLibraryTracks(emptyList())

                _recentlyPlayedTracks.value = emptyList()

                _recentlyPlayedAlbums.value = emptyList()

                _homeRecommendations.value = emptyList()

            }

            withContext(Dispatchers.IO) {

                val prevPrefix = getUserStoragePrefix(activeUserId)

                prefs?.edit()?.apply {

                    remove("${prevPrefix}$RECENTLY_PLAYED_TRACKS_PREFS_KEY")

                    remove("${prevPrefix}$RECENTLY_PLAYED_ALBUMS_PREFS_KEY")

                    remove("${prevPrefix}$HOME_RECOMMENDATIONS_PREFS_KEY")

                    remove(RECENTLY_PLAYED_TRACKS_PREFS_KEY)

                    remove(RECENTLY_PLAYED_ALBUMS_PREFS_KEY)

                    remove(HOME_RECOMMENDATIONS_PREFS_KEY)

                    apply()

                }

            }

            libraryStore?.repository?.clearLocalLibraryForNewAccount()

        }

    }



        // Standalone 100% locale: rimossi logoutUser e redeemProCode server-side



    fun syncLibraryToCloud(force: Boolean = false) {

        if (isSyncSuspended) return

        triggerCloudSync(force)

    }



    fun triggerCloudSync(force: Boolean = false) {
        // Standalone 100% locale: sincronizzazione cloud disattivata
    }



    fun restoreCloudLibrary() {

        val jobUid = activeUserId

        viewModelScope.launch(Dispatchers.IO) {

            val cloud = com.stavemusic.player.account.AuthManager.fetchCloudLibrary() ?: return@launch

            if (jobUid != activeUserId || isSyncSuspended || !isActive) return@launch

            val pType = object : com.google.gson.reflect.TypeToken<List<Playlist>>() {}.type

            val cloudPlaylists: List<Playlist>? = runCatching {

                if (cloud.playlists_json.isNotBlank() && cloud.playlists_json != "[]") {

                    gson.fromJson<List<Playlist>>(cloud.playlists_json, pType)

                } else emptyList()

            }.getOrNull()



            val lType = object : com.google.gson.reflect.TypeToken<List<Track>>() {}.type

            val cloudLikes: List<Track>? = runCatching {

                if (cloud.liked_tracks_json.isNotBlank() && cloud.liked_tracks_json != "[]") {

                    gson.fromJson<List<Track>>(cloud.liked_tracks_json, lType)

                } else emptyList()

            }.getOrNull()



            if (!cloudPlaylists.isNullOrEmpty() || !cloudLikes.isNullOrEmpty()) {

                if (jobUid != activeUserId || isSyncSuspended || !isActive) return@launch

                withContext(Dispatchers.Main.immediate) {

                    val current = currentLibrarySnapshot()

                    val localPlaylists = current.playlists.filter {

                        it.id == com.stavemusic.player.library.UserLibraryCoordinator.LOCAL_AUDIO_PLAYLIST_ID ||

                            it.id == "user_local_audio_playlist" ||

                            it.tracks.any { t -> t.id.startsWith(com.stavemusic.player.library.UserLibraryCoordinator.LOCAL_AUDIO_TRACK_PREFIX) }

                    }

                    val newPlaylists = ((cloudPlaylists ?: emptyList()) + localPlaylists).distinctBy { it.id }

                    val newLikes = (cloudLikes ?: emptyList()).distinctBy { it.id }

                    applyLibrarySnapshot(current.copy(playlists = newPlaylists, likedTracks = newLikes))

                    AppDiagnostics.log("cloud", "Libreria ripristinata dal cloud: ${newPlaylists.size} playlist, ${newLikes.size} preferiti")

                }

            }

        }

    }



    override fun onCleared() {

        super.onCleared()



        // 0. Disregistra observer ProcessLifecycleOwner e flush persistenza libreria

        runCatching {

            val mainLooper = android.os.Looper.getMainLooper()

            if (mainLooper != null && android.os.Looper.myLooper() == mainLooper) {

                ProcessLifecycleOwner.get().lifecycle.removeObserver(processLifecycleObserver)

            } else if (mainLooper != null) {

                android.os.Handler(mainLooper).post {

                    runCatching { ProcessLifecycleOwner.get().lifecycle.removeObserver(processLifecycleObserver) }

                }

            }

        }

        runCatching { libraryStore?.flush() }



        // 1. Disregistra il callback di connettività di rete per prevenire il leak del ViewModel tramite ConnectivityManager.sCallbacks

        try {

            connectivityCallback?.let { callback ->

                connectivityManager?.unregisterNetworkCallback(callback)

            }

        } catch (e: Exception) {

            Log.w("MusicViewModel", "Failed to unregister network callback: ${e.message}")

        }

        connectivityCallback = null

        connectivityManager = null



        // 2. Coordinatori e osservatori LiveData/background

        runCatching { downloadCoordinator.shutdown() }

        runCatching { searchCoordinator.shutdown() }

        if (onboardingCoordinatorLazy.isInitialized()) {

            runCatching { onboardingCoordinator.shutdown() }

        }

        runCatching { lyricsManager.cancel() }

        runCatching { dlnaManager.cleanup() }

        runCatching { equalizerCoordinator.release() }



        // 3. Child ViewModels & MediaController

        if (_playerViewModel.isInitialized()) runCatching { playerViewModel.release() }

        if (_searchViewModel.isInitialized()) runCatching { searchViewModel.release() }

        if (_audioFxViewModel.isInitialized()) runCatching { audioFxViewModel.release() }

        if (_partyViewModel.isInitialized()) runCatching { partyViewModel.release() }

        if (_sharedMediaControllerManager.isInitialized()) {

            runCatching { mediaControllerManager.release() }

        }



        // 4. Rilascio CastPlayer e rimozione listener per prevenire memory leak dal singleton statico CastContext

        runCatching {

            castPlayer?.setSessionAvailabilityListener(null)

            castSessionAvailabilityListener = null

            castPlayerListener?.let { castPlayer?.removeListener(it) }

            castPlayerListener = null

            castPlayer?.release()

        }

        castPlayer = null



        // 5. Rilascio DSP nativi

        runCatching { loudnessEnhancer?.release() }

        loudnessEnhancer = null



        // 5. Cancellazione di tutti i Job coroutine attivi

        backendWarmupJob?.cancel()

        backendWarmupJob = null

        startupStreamWarmupJob?.cancel()

        startupStreamWarmupJob = null

        searchPrewarmJob?.cancel()

        searchPrewarmJob = null

        streamPrefetchJob?.cancel()

        streamPrefetchJob = null

        playbackProgressJob?.cancel()

        playbackProgressJob = null

        sleepTimerJob?.cancel()

        sleepTimerJob = null

        playbackRecoveryJob?.cancel()

        playbackRecoveryJob = null

        playbackRecoveryTrackId = null

        playbackRecoveryAttempts = 0

        playbackRecoveryFailedClients.clear()

        playbackStallJob?.cancel()

        playbackStallJob = null

        castTransferJob?.cancel()

        castTransferJob = null

        playbackConnectionJob?.cancel()

        playbackConnectionJob = null

        searchJob?.cancel()

        searchJob = null

        playTrackJob?.cancel()

        playTrackJob = null

        equalizerPersistJob?.cancel()

        equalizerPersistJob = null

        searchHistoryJob?.cancel()

        searchHistoryJob = null



        // 6. Riferimenti al contesto applicativo

        appContext = null

        prefs = null

    }



    fun logFeatureUsed(feature: String, context: Map<String, String> = emptyMap()) {

        playerViewModel.logFeatureUsed(feature, context)

    }



    private companion object {

        const val CAST_TRANSFER_TIMEOUT_MS = 20_000L

        const val PLAYBACK_STALL_TIMEOUT_MS = 12_000L

        const val MAX_PLAYBACK_RECOVERY_ATTEMPTS = 2

        const val DLNA_PROGRESS_POLL_INTERVAL_MS = 1_000L

        const val DLNA_END_THRESHOLD_MS = 2_000L

        const val BACKEND_RECOVERY_PROBE_WAIT_MS = 2_250L

        const val CAST_QUEUE_ITEM_TIMEOUT_MS = 12_000L

        const val CAST_QUEUE_PREFETCH_COUNT = 3

        const val MAX_RECENTLY_PLAYED_TRACKS = 20

        const val SEARCH_PREWARM_COUNT = 2

        const val SEARCH_PREWARM_DELAY_MS = 180L

        const val SEARCH_PREWARM_STAGGER_MS = 250L

        const val LOCAL_AUDIO_PLAYLIST_ID = "stave_local_audio"

        const val LOCAL_AUDIO_TRACK_PREFIX = "local_audio_"

        const val ONBOARDING_COMPLETED_PREFS_KEY = "onboarding_completed_v1"

        const val HOME_RECOMMENDATIONS_PREFS_KEY = "home_recommendations_json"

        const val SAVED_ALBUMS_PREFS_KEY = "saved_albums_json"

        const val FOLLOWED_ARTISTS_PREFS_KEY = "followed_artists_json"

        const val MAX_RECENTLY_PLAYED_STORAGE_TRACKS = 12

        const val MAX_RECENTLY_PLAYED_STORAGE_ALBUMS = 8

        const val RECENTLY_PLAYED_TRACKS_PREFS_KEY = "recently_played_tracks_cache_v1"

        const val RECENTLY_PLAYED_ALBUMS_PREFS_KEY = "recently_played_albums_cache_v1"

        // Dwell delay per stabilizzare il buffer della traccia corrente prima di avviare

        // il prefetch successivo: evita la saturazione di banda nei primi istanti di

        // decodifica e i micro-stutter al cambio traccia.

        const val PREFETCH_DWELL_DELAY_MS = 4_000L

    }

}

