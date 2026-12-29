package com.example.spotifyclone.desktop.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.spotifyclone.desktop.data.DesktopDataRepository
import com.example.spotifyclone.desktop.data.LocalLibraryScanner
import com.example.spotifyclone.desktop.model.DesktopAlbum
import com.example.spotifyclone.desktop.model.DesktopArtist
import com.example.spotifyclone.desktop.model.DesktopTrack
import com.example.spotifyclone.desktop.network.DesktopDeezerService
import com.example.spotifyclone.desktop.network.FullAudioResolver
import com.example.spotifyclone.desktop.party.DesktopPartyClient
import com.example.spotifyclone.desktop.player.DesktopPlayerEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Stack

/** Top-level and detail navigation destinations for Sonora Desktop. */
sealed class Page {
    data object Home : Page()
    data object Search : Page()
    data object Library : Page()
    data object Party : Page()
    data object Settings : Page()
    data object Wrapped : Page()
    data object Lyrics : Page()
    data class ArtistDetail(val artistName: String, val artistId: String = "") : Page()
    data class AlbumDetail(val albumId: String, val coverUrl: String, val albumTitle: String, val artistName: String = "") : Page()
    data class PlaylistDetail(val playlistName: String) : Page()
}

/**
 * Main Centralized ViewModel for Sonora Desktop.
 * Provides unified reactive state for Navigation, Home feeds, Search, Library, Playlists,
 * Player playback, Equalizer DSP, Party Mode, and Dialogs.
 */
class SonoraViewModel(
    val playerEngine: DesktopPlayerEngine,
    val deezerService: DesktopDeezerService = DesktopDeezerService,
    val fullAudioResolver: FullAudioResolver = FullAudioResolver,
    val partyClient: DesktopPartyClient = DesktopPartyClient(playerEngine)
) : ViewModel() {

    private val dataRepository = DesktopDataRepository

    // ===== NAVIGATION STACK =====
    private val navigationHistory = Stack<Page>()
    private val _currentPage = MutableStateFlow<Page>(Page.Home)
    val currentPage: StateFlow<Page> = _currentPage.asStateFlow()

    fun navigateTo(page: Page) {
        if (_currentPage.value != page) {
            navigationHistory.push(_currentPage.value)
            _currentPage.value = page
        }
    }

    fun navigateBack(): Boolean {
        if (navigationHistory.isNotEmpty()) {
            _currentPage.value = navigationHistory.pop()
            return true
        }
        if (_currentPage.value != Page.Home) {
            _currentPage.value = Page.Home
            return true
        }
        return false
    }

    // ===== PLAYBACK STATE (Mirrored from PlayerEngine) =====
    val currentTrack: StateFlow<DesktopTrack?> = playerEngine.currentTrack
    val isPlaying: StateFlow<Boolean> = playerEngine.isPlaying
    val progressSeconds: StateFlow<Int> = playerEngine.progressSeconds
    val volume: StateFlow<Float> = playerEngine.volume
    val playbackSpeed: StateFlow<Float> = playerEngine.playbackSpeed

    private val _isShuffle = MutableStateFlow(false)
    val isShuffle: StateFlow<Boolean> = _isShuffle.asStateFlow()

    private val _repeatMode = MutableStateFlow(0) // 0: Off, 1: Repeat All, 2: Repeat One
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    // ===== HOME FEEDS STATE =====
    private val _topCharts = MutableStateFlow<List<DesktopTrack>>(emptyList())
    val topCharts: StateFlow<List<DesktopTrack>> = _topCharts.asStateFlow()

    private val _quickPicks = MutableStateFlow<List<DesktopTrack>>(emptyList())
    val quickPicks: StateFlow<List<DesktopTrack>> = _quickPicks.asStateFlow()

    private val _isHomeLoading = MutableStateFlow(false)
    val isHomeLoading: StateFlow<Boolean> = _isHomeLoading.asStateFlow()

    // ===== SEARCH STATE =====
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _isSearchLoading = MutableStateFlow(false)
    val isSearchLoading: StateFlow<Boolean> = _isSearchLoading.asStateFlow()

    private val _searchResults = MutableStateFlow<List<DesktopTrack>>(emptyList())
    val searchResults: StateFlow<List<DesktopTrack>> = _searchResults.asStateFlow()

    private val _artistResults = MutableStateFlow<List<DesktopArtist>>(emptyList())
    val artistResults: StateFlow<List<DesktopArtist>> = _artistResults.asStateFlow()

    private val _albumResults = MutableStateFlow<List<DesktopAlbum>>(emptyList())
    val albumResults: StateFlow<List<DesktopAlbum>> = _albumResults.asStateFlow()

    private val _selectedSearchTab = MutableStateFlow("Tutti")
    val selectedSearchTab: StateFlow<String> = _selectedSearchTab.asStateFlow()

    private val _recentSearches = MutableStateFlow<List<String>>(
        listOf("Sanremo 2026", "Top Italia", "Sfera Ebbasta", "Geolier", "Lazza", "Taylor Swift", "The Weeknd")
    )
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    private var searchJob: Job? = null

    // ===== LIBRARY & PLAYLISTS STATE =====
    private val _userPlaylists = MutableStateFlow<Map<String, List<DesktopTrack>>>(emptyMap())
    val userPlaylists: StateFlow<Map<String, List<DesktopTrack>>> = _userPlaylists.asStateFlow()

    private val _playlistCovers = MutableStateFlow<Map<String, String>>(emptyMap())
    val playlistCovers: StateFlow<Map<String, String>> = _playlistCovers.asStateFlow()

    private val _likedTracks = MutableStateFlow<List<DesktopTrack>>(emptyList())
    val likedTracks: StateFlow<List<DesktopTrack>> = _likedTracks.asStateFlow()

    private val _playHistory = MutableStateFlow<List<DesktopTrack>>(emptyList())
    val playHistory: StateFlow<List<DesktopTrack>> = _playHistory.asStateFlow()

    private val _followedArtists = MutableStateFlow<Set<String>>(emptySet())
    val followedArtists: StateFlow<Set<String>> = _followedArtists.asStateFlow()

    private val _localTracks = MutableStateFlow<List<DesktopTrack>>(emptyList())
    val localTracks: StateFlow<List<DesktopTrack>> = _localTracks.asStateFlow()

    // ===== EQUALIZER STATE =====
    private val _isEqualizerEnabled = MutableStateFlow(dataRepository.isEqEnabled)
    val isEqualizerEnabled: StateFlow<Boolean> = _isEqualizerEnabled.asStateFlow()

    private val _selectedEqPreset = MutableStateFlow(dataRepository.selectedEqPreset)
    val selectedEqPreset: StateFlow<String> = _selectedEqPreset.asStateFlow()

    private val _eqBandGains = MutableStateFlow(dataRepository.eqBandGains)
    val eqBandGains: StateFlow<List<Int>> = _eqBandGains.asStateFlow()

    private val _eqBassBoost = MutableStateFlow(dataRepository.eqBassBoost)
    val eqBassBoost: StateFlow<Int> = _eqBassBoost.asStateFlow()

    // ===== PARTY MODE STATE =====
    private val _isPartyConnected = MutableStateFlow(false)
    val isPartyConnected: StateFlow<Boolean> = _isPartyConnected.asStateFlow()

    private val _partyRoomPin = MutableStateFlow("")
    val partyRoomPin: StateFlow<String> = _partyRoomPin.asStateFlow()

    private val _partyParticipants = MutableStateFlow<List<String>>(emptyList())
    val partyParticipants: StateFlow<List<String>> = _partyParticipants.asStateFlow()

    // ===== SETTINGS STATE =====
    val audioQuality = MutableStateFlow("HD Lossless 320kbps")
    val volumeNormalization = MutableStateFlow(false)

    // ===== DIALOGS =====
    private val _showEqualizerDialog = MutableStateFlow(false)
    val showEqualizerDialog: StateFlow<Boolean> = _showEqualizerDialog.asStateFlow()

    private val _showCreatePlaylistDialog = MutableStateFlow(false)
    val showCreatePlaylistDialog: StateFlow<Boolean> = _showCreatePlaylistDialog.asStateFlow()

    private val _showImportPlaylistDialog = MutableStateFlow(false)
    val showImportPlaylistDialog: StateFlow<Boolean> = _showImportPlaylistDialog.asStateFlow()

    private val _trackToAddToPlaylist = MutableStateFlow<DesktopTrack?>(null)
    val trackToAddToPlaylist: StateFlow<DesktopTrack?> = _trackToAddToPlaylist.asStateFlow()

    private val _showNotificationsDialog = MutableStateFlow(false)
    val showNotificationsDialog: StateFlow<Boolean> = _showNotificationsDialog.asStateFlow()

    private val _showEditProfileDialog = MutableStateFlow(false)
    val showEditProfileDialog: StateFlow<Boolean> = _showEditProfileDialog.asStateFlow()

    init {
        refreshLibraryData()
        loadHomeData()
    }

    fun refreshLibraryData() {
        _userPlaylists.value = dataRepository.playlists.mapValues { it.value.toList() }
        _playlistCovers.value = dataRepository.playlistCovers.toMap()
        _likedTracks.value = dataRepository.likedTracks.toList()
        _playHistory.value = dataRepository.playHistory.toList()
        _followedArtists.value = dataRepository.followedArtists.toSet()
    }

    fun loadHomeData() {
        viewModelScope.launch {
            _isHomeLoading.value = true
            try {
                val charts = deezerService.getTopCharts(30)
                _topCharts.value = charts
                _quickPicks.value = charts.shuffled().take(8)
            } catch (e: Exception) {
                System.err.println("Failed to load home data: ${e.message}")
            } finally {
                _isHomeLoading.value = false
            }
        }
    }

    // ===== PLAYBACK ACTIONS =====
    fun playTrack(track: DesktopTrack) {
        playerEngine.playTrack(track)
        refreshLibraryData()
    }

    fun playFromQueue(tracks: List<DesktopTrack>, startIndex: Int = 0) {
        playerEngine.setQueueAndPlay(tracks, startIndex)
        refreshLibraryData()
    }

    fun togglePlayPause() = playerEngine.togglePlayPause()
    fun playNext() = playerEngine.nextTrack()
    fun playPrevious() = playerEngine.previousTrack()
    fun seekTo(seconds: Int) = playerEngine.seekTo(seconds)

    fun setVolume(level: Int) {
        playerEngine.setVolume(level / 100f)
    }

    fun toggleShuffle() {
        _isShuffle.value = !_isShuffle.value
    }

    fun toggleRepeat() {
        _repeatMode.value = (_repeatMode.value + 1) % 3
    }

    // ===== SEARCH ACTIONS =====
    fun search(query: String) {
        _searchQuery.value = query
        searchJob?.cancel()

        if (query.isBlank()) {
            _searchResults.value = emptyList()
            _artistResults.value = emptyList()
            _albumResults.value = emptyList()
            _isSearchLoading.value = false
            return
        }

        searchJob = viewModelScope.launch {
            delay(300) // Debounce 300ms
            _isSearchLoading.value = true
            try {
                _searchResults.value = deezerService.searchTracks(query, 30)
                _artistResults.value = deezerService.searchArtists(query, 12)
                _albumResults.value = deezerService.searchAlbums(query, 15)

                // Add to recent searches
                if (!_recentSearches.value.contains(query)) {
                    _recentSearches.value = (listOf(query) + _recentSearches.value).take(10)
                }
            } catch (e: Exception) {
                System.err.println("SonoraViewModel search error: ${e.message}")
            } finally {
                _isSearchLoading.value = false
            }
        }
    }

    fun selectSearchTab(tab: String) {
        _selectedSearchTab.value = tab
    }

    fun clearSearch() {
        _searchQuery.value = ""
        _searchResults.value = emptyList()
        _artistResults.value = emptyList()
        _albumResults.value = emptyList()
    }

    fun removeRecentSearch(query: String) {
        _recentSearches.value = _recentSearches.value.filter { it != query }
    }

    // ===== LIBRARY ACTIONS =====
    fun toggleLike(track: DesktopTrack): Boolean {
        val res = dataRepository.toggleLike(track)
        refreshLibraryData()
        return res
    }

    fun isLiked(track: DesktopTrack): Boolean = dataRepository.isLiked(track)

    fun createPlaylist(name: String, coverUrl: String = "") {
        if (name.isNotBlank()) {
            dataRepository.createPlaylist(name)
            if (coverUrl.isNotBlank()) {
                dataRepository.setPlaylistCover(name, coverUrl)
            }
            refreshLibraryData()
        }
    }

    fun deletePlaylist(name: String) {
        dataRepository.deletePlaylist(name)
        refreshLibraryData()
    }

    fun renamePlaylist(oldName: String, newName: String) {
        dataRepository.renamePlaylist(oldName, newName)
        refreshLibraryData()
    }

    fun addToPlaylist(playlistName: String, track: DesktopTrack) {
        dataRepository.addToPlaylist(playlistName, track)
        refreshLibraryData()
    }

    fun removeFromPlaylist(playlistName: String, track: DesktopTrack) {
        dataRepository.removeFromPlaylist(playlistName, track)
        refreshLibraryData()
    }

    fun setPlaylistCover(playlistName: String, coverUrl: String) {
        dataRepository.setPlaylistCover(playlistName, coverUrl)
        refreshLibraryData()
    }

    fun reorderPlaylist(playlistName: String, fromIndex: Int, toIndex: Int) {
        dataRepository.reorderPlaylist(playlistName, fromIndex, toIndex)
        refreshLibraryData()
    }

    fun toggleFollowArtist(artistName: String): Boolean {
        val res = dataRepository.toggleFollowArtist(artistName)
        refreshLibraryData()
        return res
    }

    fun isArtistFollowed(artistName: String): Boolean {
        return _followedArtists.value.contains(artistName)
    }

    fun scanLocalFolder(folderPath: String) {
        viewModelScope.launch {
            val tracks = LocalLibraryScanner.scanFolder(folderPath)
            _localTracks.value = tracks
        }
    }

    // ===== EQUALIZER ACTIONS =====
    fun setEqualizerEnabled(enabled: Boolean) {
        dataRepository.isEqEnabled = enabled
        dataRepository.saveData()
        _isEqualizerEnabled.value = enabled
        playerEngine.applyEqualizer()
    }

    fun setEqBandGain(bandIndex: Int, gain: Int) {
        val current = _eqBandGains.value.toMutableList()
        if (bandIndex in current.indices) {
            current[bandIndex] = gain
            _eqBandGains.value = current
            dataRepository.eqBandGains = current
            dataRepository.saveData()
            playerEngine.applyEqualizer()
        }
    }

    fun setEqBassBoost(boost: Int) {
        _eqBassBoost.value = boost
        dataRepository.eqBassBoost = boost
        dataRepository.saveData()
        playerEngine.applyEqualizer()
    }

    fun applyEqPreset(presetName: String) {
        _selectedEqPreset.value = presetName
        dataRepository.selectedEqPreset = presetName

        val gains = when (presetName) {
            "Bass Boost" -> listOf(8, 6, 2, 0, 1)
            "Rock" -> listOf(5, 3, -1, 3, 5)
            "Pop" -> listOf(-1, 2, 5, 2, -1)
            "Acoustic" -> listOf(4, 2, 2, 3, 4)
            "Electronic" -> listOf(6, 4, 0, 2, 5)
            "Vocal" -> listOf(-2, 1, 6, 4, -1)
            else -> listOf(0, 0, 0, 0, 0) // Flat / Normal
        }
        _eqBandGains.value = gains
        dataRepository.eqBandGains = gains
        dataRepository.saveData()
        playerEngine.applyEqualizer()
    }

    // ===== PARTY ACTIONS =====
    fun createPartyRoom(roomName: String = "Sonora Room") {
        val pin = (100000..999999).random().toString()
        _partyRoomPin.value = pin
        _isPartyConnected.value = true
        _partyParticipants.value = listOf(dataRepository.userName + " (Host)", "Ospite 1")
    }

    fun joinPartyRoom(pin: String) {
        if (pin.length >= 4) {
            _partyRoomPin.value = pin
            _isPartyConnected.value = true
            _partyParticipants.value = listOf("Host", dataRepository.userName + " (Tu)")
        }
    }

    fun leavePartyRoom() {
        _isPartyConnected.value = false
        _partyRoomPin.value = ""
        _partyParticipants.value = emptyList()
    }

    // ===== DIALOGS MANAGEMENT =====
    fun openEqualizerDialog() { _showEqualizerDialog.value = true }
    fun closeEqualizerDialog() { _showEqualizerDialog.value = false }

    fun openCreatePlaylistDialog() { _showCreatePlaylistDialog.value = true }
    fun closeCreatePlaylistDialog() { _showCreatePlaylistDialog.value = false }

    fun openImportPlaylistDialog() { _showImportPlaylistDialog.value = true }
    fun closeImportPlaylistDialog() { _showImportPlaylistDialog.value = false }

    fun openAddToPlaylistDialog(track: DesktopTrack) { _trackToAddToPlaylist.value = track }
    fun closeAddToPlaylistDialog() { _trackToAddToPlaylist.value = null }

    fun openNotificationsDialog() { _showNotificationsDialog.value = true }
    fun closeNotificationsDialog() { _showNotificationsDialog.value = false }

    fun openEditProfileDialog() { _showEditProfileDialog.value = true }
    fun closeEditProfileDialog() { _showEditProfileDialog.value = false }
}
