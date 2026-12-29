package com.stavemusic.player.ui.navigation

import android.content.Intent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Groups
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.ui.components.HeroHeaderSkeleton
import com.stavemusic.player.ui.components.StaveEmptyState
import com.stavemusic.player.ui.components.TrackItemSkeleton
import com.stavemusic.player.ui.screens.AlbumDetailScreen
import com.stavemusic.player.ui.screens.ArtistProfileScreen
import com.stavemusic.player.ui.screens.HomeScreen
import com.stavemusic.player.ui.screens.LibraryScreen
import com.stavemusic.player.ui.screens.LikedSongsScreen
import com.stavemusic.player.ui.screens.ListeningStatsScreen
import com.stavemusic.player.ui.screens.LyricsScreen
import com.stavemusic.player.ui.screens.OnDeviceAudioScreen
import com.stavemusic.player.ui.screens.PartyScreen
import com.stavemusic.player.ui.screens.PlaylistDetailScreen
import com.stavemusic.player.ui.screens.PlaylistImportScreen
import com.stavemusic.player.ui.screens.PlayerScreen
import com.stavemusic.player.ui.screens.ProfileScreen
import com.stavemusic.player.ui.screens.QueueScreen
import com.stavemusic.player.ui.screens.SearchScreen
import com.stavemusic.player.ui.screens.SettingsScreen
import com.stavemusic.player.viewmodel.MusicViewModel
import com.stavemusic.player.viewmodel.SettingsViewModel
import com.stavemusic.player.ui.navigation.StaveRoutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

const val DOWNLOADS_PLAYLIST_ID = "stave_downloads"

/**
 * Extracted NavHost with all 16 destinations.
 * Each destination collects only the StateFlows it needs.
 */
@OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
@Composable
fun StaveNavHost(
    navController: NavHostController,
    viewModel: MusicViewModel,
    settingsViewModel: SettingsViewModel,
    currentTrack: Track?,
    isPlaying: Boolean,
    isShuffle: Boolean,
    isRepeat: Boolean,
    userProfile: com.stavemusic.player.model.UserProfile,
    isOffline: Boolean,
    queue: List<Track>,
    showCreatePlaylistDialog: Boolean,
    onShowCreatePlaylistDialog: (Boolean) -> Unit,
    trackToAddToPlaylist: Track?,
    onTrackToAddToPlaylist: (Track?) -> Unit,
    onAddTracksToPlaylist: (List<Track>) -> Unit,
    snackbarHostState: androidx.compose.material3.SnackbarHostState,
    coroutineScope: CoroutineScope,
    onImportLocalAudio: (() -> Unit)? = null,
    onChangeCover: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val isActivated by viewModel.isActivated.collectAsStateWithLifecycle()

    val onAddToQueueTrack: (Track) -> Unit = remember(viewModel, coroutineScope, snackbarHostState) {
        { track ->
            viewModel.addTrackToQueue(track)
            coroutineScope.launch {
                snackbarHostState.showSnackbar(
                    message = "Aggiunto alla coda: ${track.title}",
                    duration = androidx.compose.material3.SnackbarDuration.Short
                )
            }
        }
    }
    val onPlayNextTrack: (Track) -> Unit = remember(viewModel, coroutineScope, snackbarHostState) {
        { track ->
            viewModel.playNext(track)
            coroutineScope.launch {
                snackbarHostState.showSnackbar(
                    message = "Prossimo brano in coda: ${track.title}",
                    duration = androidx.compose.material3.SnackbarDuration.Short
                )
            }
        }
    }
    val onAddToPartyQueueTrack: ((Track) -> Unit)? = if (viewModel.isPartyConnected.collectAsStateWithLifecycle().value) {
        remember(viewModel, coroutineScope, snackbarHostState) {
            { track ->
                viewModel.addTrackToParty(track)
                coroutineScope.launch {
                    snackbarHostState.showSnackbar(
                        message = "Aggiunto al Party: ${track.title}",
                        duration = androidx.compose.material3.SnackbarDuration.Short
                    )
                }
            }
        }
    } else {
        null
    }

    NavHost(
        navController = navController,
        startDestination = StaveRoutes.HOME,
        enterTransition = { slideInHorizontally(initialOffsetX = { 300 }, animationSpec = tween(300)) + fadeIn(animationSpec = tween(300)) },
        exitTransition = { slideOutHorizontally(targetOffsetX = { -300 }, animationSpec = tween(300)) + fadeOut(animationSpec = tween(300)) },
        popEnterTransition = { slideInHorizontally(initialOffsetX = { -300 }, animationSpec = tween(300)) + fadeIn(animationSpec = tween(300)) },
        popExitTransition = { slideOutHorizontally(targetOffsetX = { 300 }, animationSpec = tween(300)) + fadeOut(animationSpec = tween(300)) }
    ) {

        composable(StaveRoutes.HOME) {
            val homeRecommendations by viewModel.homeRecommendations.collectAsStateWithLifecycle()
            val recentlyPlayedTracks by viewModel.recentlyPlayedTracks.collectAsStateWithLifecycle()

            LaunchedEffect(homeRecommendations, recentlyPlayedTracks) {
                val candidates = (recentlyPlayedTracks.take(1) + homeRecommendations.take(2)).distinctBy { it.id }
                if (candidates.isNotEmpty()) {
                    viewModel.prewarmScreenTracks(candidates, limit = 2)
                }
            }

            HomeScreen(
                viewModel = viewModel,
                currentTrack = currentTrack,
                currentTrackId = currentTrack?.id,
                isPlaying = isPlaying,
                onTrackSelect = { track: Track ->
                    viewModel.playTrack(track)
                },
                onPlayPause = viewModel::togglePlayPause,
                onLikeToggle = { viewModel.toggleLike(it) },
                onPlaylistSelect = { playlist: Playlist ->
                    navController.navigate(StaveRoutes.playlistDetail(playlist.id))
                },
                onArtistSelect = { artist ->
                    viewModel.selectArtist(artist)
                    navController.navigate(StaveRoutes.artistDetail(artist.id))
                },
                onAlbumSelect = { album ->
                    viewModel.openSavedAlbum(album)
                    val navId = album.id.ifBlank { "album_${album.title.hashCode()}_${album.artist.hashCode()}" }
                    navController.navigate(StaveRoutes.albumDetail(navId))
                },
                onAddToQueueClick = onAddToQueueTrack,
                onPlayNextClick = onPlayNextTrack,
                onAddToPartyQueueClick = onAddToPartyQueueTrack,
                onAddToPlaylistClick = onTrackToAddToPlaylist,
                onSearchNavigate = {
                    navController.navigate(StaveRoutes.SEARCH) {
                        popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                        }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                onPartyClick = {
                    navController.navigate(StaveRoutes.PARTY) {
                        launchSingleTop = true
                    }
                },
                onSettingsClick = {
                    navController.navigate(StaveRoutes.SETTINGS)
                },
                onProfileClick = {
                    navController.navigate(StaveRoutes.PROFILE)
                },
                onRefreshHome = { viewModel.refreshHome(forceRefresh = true) }
            )
        }

        composable("search") {
            val searchVm = viewModel.searchViewModel
            val searchQuery by searchVm.searchQuery.collectAsStateWithLifecycle()
            val searchResults by searchVm.searchResults.collectAsStateWithLifecycle()
            val searchAlbumResults by searchVm.searchAlbumResults.collectAsStateWithLifecycle()
            val searchArtistResults by searchVm.searchArtistResults.collectAsStateWithLifecycle()
            val curatedSections by viewModel.curatedSections.collectAsStateWithLifecycle()
            val recentSearches by searchVm.recentSearches.collectAsStateWithLifecycle()
            val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()
            val isSearching by searchVm.isSearching.collectAsStateWithLifecycle()
            LaunchedEffect(searchResults) {
                if (searchResults.isNotEmpty()) {
                    kotlinx.coroutines.delay(300L)
                    viewModel.prewarmScreenTracks(searchResults, limit = 2)
                }
            }
            SearchScreen(
                searchQuery = searchQuery,
                searchResults = searchResults,
                searchAlbumResults = searchAlbumResults,
                searchArtistResults = searchArtistResults,
                curatedSections = curatedSections,
                recentSearches = recentSearches,
                likedTrackIds = likedTrackIds,
                currentTrackId = currentTrack?.id,
                isSearching = isSearching,
                isPlaying = isPlaying,
                onQueryChange = { searchVm.setQueryText(it) },
                onExecuteSearch = { searchVm.executeSearch(it) },
                onRemoveRecentSearch = { searchVm.removeRecentSearch(it) },
                onClearRecentSearches = { searchVm.clearRecentSearches() },
                onTrackSelect = { track ->
                    searchVm.recordRecentTrack(track)
                    val queue = if (searchQuery.isNotBlank()) searchResults else searchVm.recentSearches.value.mapNotNull { if (it is com.stavemusic.player.model.RecentSearchItem.TrackItem) it.track else null }
                    viewModel.playTrack(track, queue)
                },
                onAlbumSelect = { album ->
                    searchVm.recordRecentAlbum(album)
                    searchVm.openSavedAlbum(album)
                    navController.navigate(StaveRoutes.albumDetail(album.id))
                },
                onArtistSelect = { artist ->
                    searchVm.recordRecentArtist(artist)
                    searchVm.selectArtist(artist)
                    navController.navigate(StaveRoutes.artistDetail(artist.id))
                },
                onPlaylistSelect = { playlist ->
                    navController.navigate(StaveRoutes.playlistDetail(playlist.id))
                },
                onGenreSelect = { genre ->
                    navController.navigate(StaveRoutes.genreDetail(genre))
                },
                onLikeToggle = { viewModel.toggleLike(it) },
                onAddToPlaylistClick = { track ->
                    onTrackToAddToPlaylist(track)
                },
                onAddToQueueClick = onAddToQueueTrack,
                onPlayNextClick = onPlayNextTrack,
                onBackClick = {
                    navController.navigate("home") {
                        popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                        }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            )
        }

        composable(
            route = StaveRoutes.GENRE_DETAIL,
            arguments = listOf(navArgument("genreName") { type = NavType.StringType })
        ) { backStackEntry ->
            val rawGenre = backStackEntry.arguments?.getString("genreName").orEmpty()
            val genreName = android.net.Uri.decode(rawGenre)
            val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()

            com.stavemusic.player.ui.screens.GenreDetailScreen(
                genreName = genreName,
                likedTrackIds = likedTrackIds,
                currentTrackId = currentTrack?.id,
                onBackClick = { navController.popBackStack() },
                onPlaylistSelect = { playlist ->
                    navController.navigate(StaveRoutes.playlistDetail(playlist.id))
                },
                onTrackSelect = { track, tracks ->
                    viewModel.playTrack(track, tracks)
                },
                onLikeToggle = { viewModel.toggleLike(it) },
                onAddToPlaylistClick = { track ->
                    onTrackToAddToPlaylist(track)
                },
                onAddToQueueClick = onAddToQueueTrack,
                onPlayNextClick = onPlayNextTrack,
                isPlaying = isPlaying,
                onPlayPause = viewModel::togglePlayPause
            )
        }

        composable(
            route = "artist_detail/{artistId}",
            arguments = listOf(navArgument("artistId") { type = NavType.StringType })
        ) { backStackEntry ->
            val artistId = backStackEntry.arguments?.getString("artistId").orEmpty()
            val selectedArtistDetails by viewModel.selectedArtistDetails.collectAsStateWithLifecycle()
            val artistTracks by viewModel.artistTracks.collectAsStateWithLifecycle()
            val featuringTracks by viewModel.featuringTracks.collectAsStateWithLifecycle()
            val artistAlbums by viewModel.artistAlbums.collectAsStateWithLifecycle()
            val followedArtists by viewModel.followedArtists.collectAsStateWithLifecycle()
            val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()

            LaunchedEffect(artistId) {
                if (artistId.isNotBlank() && (selectedArtistDetails?.id != artistId && selectedArtistDetails?.name != artistId)) {
                    val cleanArtist = com.stavemusic.player.search.SearchCoordinator.cleanArtistName(artistId)
                    viewModel.selectArtist(com.stavemusic.player.model.Artist(id = artistId, name = cleanArtist))
                }
            }

            LaunchedEffect(artistTracks) {
                if (artistTracks.isNotEmpty()) viewModel.prewarmScreenTracks(artistTracks, limit = 6)
            }

            val isCurrentArtistFollowed = selectedArtistDetails?.let { artist ->
                followedArtists.any { savedArtist ->
                    (artist.id.isNotBlank() && savedArtist.id == artist.id) ||
                        savedArtist.name.equals(artist.name, ignoreCase = true)
                }
            } ?: false

            ArtistProfileScreen(
                artist = selectedArtistDetails,
                artistTracks = artistTracks,
                artistAlbums = artistAlbums,
                featuringTracks = featuringTracks,
                likedTrackIds = likedTrackIds,
                currentTrackId = currentTrack?.id,
                isFollowing = isCurrentArtistFollowed,
                isPlaying = isPlaying,
                onFollowToggle = { artist ->
                    val wasFollowed = followedArtists.any { savedArtist ->
                        (artist.id.isNotBlank() && savedArtist.id == artist.id) ||
                            savedArtist.name.equals(artist.name, ignoreCase = true)
                    }
                    viewModel.toggleFollowArtist(artist)
                    coroutineScope.launch {
                        snackbarHostState.showSnackbar(
                            if (wasFollowed) "Artista rimosso dalla Libreria" else "Artista aggiunto alla Libreria"
                        )
                    }
                },
                onBackClick = { navController.popBackStack() },
                onTrackSelect = { track ->
                    viewModel.playTrack(track, artistTracks)
                },
                onShuffle = {
                    val shuffled = artistTracks.shuffled()
                    shuffled.firstOrNull()?.let { viewModel.playTrack(it, shuffled) }
                },
                onAlbumSelect = { album ->
                    viewModel.openSavedAlbum(album)
                    navController.navigate(StaveRoutes.albumDetail(album.id))
                },
                onLikeToggle = { viewModel.toggleLike(it) },
                onAddToPlaylistClick = { track -> onTrackToAddToPlaylist(track) },
                onAddToQueueClick = onAddToQueueTrack,
                onPlayNextClick = onPlayNextTrack
            )
        }

        composable("library") {
            val userPlaylists by viewModel.userPlaylists.collectAsStateWithLifecycle()
            val followedArtists by viewModel.followedArtists.collectAsStateWithLifecycle()
            val savedAlbums by viewModel.savedAlbums.collectAsStateWithLifecycle()
            val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()
            val downloadedTracksList by viewModel.downloadedTracksList.collectAsStateWithLifecycle()
            val onDeviceTracks by viewModel.onDeviceTracks.collectAsStateWithLifecycle()
            val isLibraryRefreshing by viewModel.isLibraryRefreshing.collectAsStateWithLifecycle()
            LibraryScreen(
                userProfile = userProfile,
                playlists = userPlaylists,
                artists = followedArtists,
                albums = savedAlbums,
                likedTracksCount = likedTrackIds.size,
                downloadedTracks = downloadedTracksList,
                onDeviceTracksCount = onDeviceTracks.size,
                likedTrackIds = likedTrackIds,
                currentTrackId = currentTrack?.id,
                isOffline = isOffline,
                isRefreshing = isLibraryRefreshing,
                onLikedSongsClick = { navController.navigate("liked_songs") },
                onCreatePlaylistClick = { onShowCreatePlaylistDialog(true) },
                onImportPlaylistsClick = { navController.navigate("playlist_import") },
                onLocalAudioClick = { navController.navigate(StaveRoutes.ON_DEVICE_AUDIO) },
                onDownloadsClick = { navController.navigate(StaveRoutes.playlistDetail(DOWNLOADS_PLAYLIST_ID)) },
                onPlaylistClick = { playlist ->
                    navController.navigate(StaveRoutes.playlistDetail(playlist.id))
                },
                onArtistClick = { artist ->
                    viewModel.selectArtist(artist)
                    navController.navigate(StaveRoutes.artistDetail(artist.id))
                },
                onAlbumClick = { album ->
                    viewModel.openSavedAlbum(album)
                    navController.navigate(StaveRoutes.albumDetail(album.id.ifBlank { "saved" }))
                },
                onTrackSelect = { viewModel.playTrack(it) },
                onLikeToggle = { viewModel.toggleLike(it) },
                onAddToPlaylistClick = { onTrackToAddToPlaylist(it) },
                onSettingsClick = { navController.navigate("settings") },
                onProfileClick = { navController.navigate("profile") },
                onDeletePlaylist = { viewModel.deletePlaylist(it.id) },
                onDuplicatePlaylist = { viewModel.duplicatePlaylist(it.id) },
                onAddToQueuePlaylist = { viewModel.addPlaylistToQueue(it.id) },
                onRefresh = viewModel::refreshLibrary,
                isPlaying = isPlaying,
            )
        }

        composable(StaveRoutes.ON_DEVICE_AUDIO) {
            val onDeviceTracks by viewModel.onDeviceTracks.collectAsStateWithLifecycle()
            val isScanningOnDevice by viewModel.isScanningOnDevice.collectAsStateWithLifecycle()
            val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()

            OnDeviceAudioScreen(
                items = onDeviceTracks,
                isScanning = isScanningOnDevice,
                likedTrackIds = likedTrackIds,
                currentTrackId = currentTrack?.id,
                isPlaying = isPlaying,
                onBackClick = { navController.popBackStack() },
                onRefreshScan = { viewModel.refreshOnDeviceAudio(context) },
                onImportFilesClick = { onImportLocalAudio?.invoke() },
                onTrackSelect = { track, tracks ->
                    viewModel.playTrack(track, tracks)
                },
                onShufflePlay = { tracks ->
                    val shuffled = tracks.shuffled()
                    shuffled.firstOrNull()?.let { viewModel.playTrack(it, shuffled) }
                },
                onPlayPause = viewModel::togglePlayPause,
                onLikeToggle = { viewModel.toggleLike(it) },
                onAddToPlaylistClick = { track -> onTrackToAddToPlaylist(track) },
                onAddToQueueClick = onAddToQueueTrack,
                onPlayNextClick = onPlayNextTrack,
            )
        }

        composable("playlist_import") {
            val playlistImportState by viewModel.playlistImportState.collectAsStateWithLifecycle()
            PlaylistImportScreen(
                state = playlistImportState,
                onBackClick = { navController.popBackStack() },
                onImportFile = { viewModel.importPlaylistFile(context.applicationContext, it) },
                onAnalyzeUrl = { viewModel.analyzePlaylistUrl(it) },
                onConfirmImportUrl = { viewModel.confirmImportPlaylist(it) },
                onClearUrlPreview = { viewModel.clearUrlPreview() }
            )
        }

        composable("profile") {
            val recentlyPlayedTracks by viewModel.recentlyPlayedTracks.collectAsStateWithLifecycle()
            val userPlaylists by viewModel.userPlaylists.collectAsStateWithLifecycle()
            val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()
            val downloadedTracksList by viewModel.downloadedTracksList.collectAsStateWithLifecycle()
            val isPro = com.stavemusic.player.account.Entitlements.isProEntitled(context, isActivated)
            ProfileScreen(
                userProfile = userProfile,
                recentlyPlayedTracks = recentlyPlayedTracks,
                userPlaylists = userPlaylists,
                likedTracksCount = likedTrackIds.size,
                downloadedTracksCount = downloadedTracksList.size,
                currentTrackId = currentTrack?.id,
                likedTrackIds = likedTrackIds,
                isPro = isPro,
                onBackClick = { navController.popBackStack() },
                onEditProfileClick = {},
                onListeningStatsClick = { navController.navigate("listening_stats") },
                onTrackSelect = { viewModel.playTrack(it, recentlyPlayedTracks) },
                onLikeToggle = { viewModel.toggleLike(it) },
                onPlaylistClick = { playlist ->
                    navController.navigate(StaveRoutes.playlistDetail(playlist.id))
                },
                onAddToPlaylistClick = { onTrackToAddToPlaylist(it) },
                onAddToQueueClick = onAddToQueueTrack,
                onPlayNextClick = onPlayNextTrack,
                onSaveProfile = { name, avatar, bio ->
                    viewModel.updateUserProfile(name, avatar, bio)
                },
                isPlaying = isPlaying
            )
        }

        composable("listening_stats") {
            val listeningStats by viewModel.listeningStats.collectAsStateWithLifecycle()
            ListeningStatsScreen(
                stats = listeningStats,
                onBackClick = { navController.popBackStack() },
                onTrackSelect = viewModel::playTrack,
                currentTrackId = currentTrack?.id,
                isPlaying = isPlaying
            )
        }

        composable("liked_songs") {
            val likedTracksList by viewModel.likedTracksList.collectAsStateWithLifecycle()
            val downloadedTrackIds by viewModel.downloadedTrackIds.collectAsStateWithLifecycle()
            val downloadingTrackIds by viewModel.downloadingTrackIds.collectAsStateWithLifecycle()

            LaunchedEffect(likedTracksList) {
                if (likedTracksList.isNotEmpty()) viewModel.prewarmScreenTracks(likedTracksList, limit = 3)
            }

            LikedSongsScreen(
                likedTracks = likedTracksList,
                downloadedTrackIds = downloadedTrackIds,
                downloadingTrackIds = downloadingTrackIds,
                currentTrackId = currentTrack?.id,
                onBackClick = { navController.popBackStack() },
                onTrackSelect = { viewModel.playTrack(it, likedTracksList) },
                onShuffle = {
                    val shuffled = likedTracksList.shuffled()
                    shuffled.firstOrNull()?.let { viewModel.playTrack(it, shuffled) }
                },
                onDownloadAll = { tracks -> viewModel.downloadTracks(tracks) },
                onLikeToggle = { viewModel.toggleLike(it) },
                onAddToPlaylistClick = { track ->
                    onTrackToAddToPlaylist(track)
                },
                onAddToQueueClick = onAddToQueueTrack,
                onPlayNextClick = onPlayNextTrack,
                isPlaying = isPlaying,
                onPlayPause = viewModel::togglePlayPause
            )
        }

        composable(
            route = "playlist_detail/{playlistId}",
            arguments = listOf(navArgument("playlistId") { type = NavType.StringType })
        ) { backStackEntry ->
            val playlistId = backStackEntry.arguments?.getString("playlistId")
            val userPlaylists by viewModel.userPlaylists.collectAsStateWithLifecycle()
            val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()
            val downloadedTrackIds by viewModel.downloadedTrackIds.collectAsStateWithLifecycle()
            val downloadingTrackIds by viewModel.downloadingTrackIds.collectAsStateWithLifecycle()
            val downloadedTracks by viewModel.downloadedTracksList.collectAsStateWithLifecycle()
            val currentPlayingPlaylistId by viewModel.currentPlayingPlaylistId.collectAsStateWithLifecycle()

            var loadedCuratedPlaylist by remember(playlistId) { mutableStateOf<Playlist?>(null) }
            var isCuratedLoading by remember(playlistId) { mutableStateOf(false) }

            LaunchedEffect(playlistId) {
                if (playlistId != null && userPlaylists.none { it.id == playlistId } &&
                    playlistId != "stave_local_audio" && playlistId != DOWNLOADS_PLAYLIST_ID) {
                    isCuratedLoading = true
                    val loaded = viewModel.loadCuratedPlaylist(playlistId)
                    loadedCuratedPlaylist = loaded
                    isCuratedLoading = false
                }
            }

            val userOwned = userPlaylists.find { it.id == playlistId }
            val sharedViewingPlaylist = viewModel.getCachedViewingPlaylist(playlistId ?: "")
            val localAudioPlaylist = userPlaylists.firstOrNull { it.id == "stave_local_audio" }
            val playlist = userOwned
                ?: if (playlistId == "stave_local_audio") {
                    localAudioPlaylist ?: Playlist(
                        id = "stave_local_audio",
                        title = "File locali",
                        description = "Audio importato dal dispositivo · disponibile offline",
                    )
                } else if (playlistId == DOWNLOADS_PLAYLIST_ID) {
                    Playlist(
                        id = DOWNLOADS_PLAYLIST_ID,
                        title = "Brani scaricati",
                        description = "${downloadedTracks.size} brani scaricati · disponibili offline",
                        coverUrl = downloadedTracks.firstOrNull()?.coverUrl.orEmpty(),
                        trackCount = downloadedTracks.size,
                        tracks = downloadedTracks,
                    )
                } else sharedViewingPlaylist ?: loadedCuratedPlaylist

            val isAlreadySaved = remember(userPlaylists, playlist?.title) {
                playlist != null && userPlaylists.any { it.title.equals(playlist.title, ignoreCase = true) }
            }

            LaunchedEffect(playlist?.id, playlist?.tracks) {
                playlist?.tracks?.let { tracks ->
                    if (tracks.isNotEmpty()) viewModel.prewarmScreenTracks(tracks, limit = 6)
                }
            }

            if (isCuratedLoading && playlist == null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(com.stavemusic.player.ui.theme.StaveTheme.colors.background)
                        .statusBarsPadding()
                ) {
                    HeroHeaderSkeleton()
                    repeat(5) {
                        TrackItemSkeleton(modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            } else if (playlist != null) {
                PlaylistDetailScreen(
                    playlist = playlist,
                    likedTrackIds = likedTrackIds,
                    downloadedTrackIds = downloadedTrackIds,
                    downloadingTrackIds = downloadingTrackIds,
                    currentTrackId = currentTrack?.id,
                    isGloballyPlaying = isPlaying,
                    isCurrentPlaylistPlaying = currentPlayingPlaylistId == playlist.id,
                    isShuffle = isShuffle,
                    onBackClick = { navController.popBackStack() },
                    onTrackSelect = { track, tracks ->
                        val targetIndex = tracks.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                        viewModel.playPlaylistTracks(tracks, targetIndex, playlist.id)
                    },
                    onShufflePlay = {
                        viewModel.playPlaylistShuffled(playlist)
                    },
                    onShuffleTracks = { tracks ->
                        viewModel.playTracksShuffled(tracks, playlist.id)
                    },
                    onPlayTracks = { tracks, startIndex ->
                        viewModel.playPlaylistTracks(tracks, startIndex, playlist.id)
                    },
                    onPlayPausePlaylist = {
                        if (currentPlayingPlaylistId == playlist.id && currentTrack != null) {
                            viewModel.togglePlayPause()
                        } else if (playlist.tracks.isNotEmpty()) {
                            viewModel.playPlaylistTracks(playlist.tracks, 0, playlist.id)
                        }
                    },
                    onDownloadAll = if (playlist.id == DOWNLOADS_PLAYLIST_ID) null else { tracks ->
                        viewModel.downloadTracks(tracks)
                    },
                    onImportLocalAudio = if (playlist.id == "stave_local_audio") onImportLocalAudio else null,
                    onLikeToggle = { viewModel.toggleLike(it) },
                    onRemoveTrack = { trackId ->
                        if (playlist.id == DOWNLOADS_PLAYLIST_ID) {
                            viewModel.removeDownload(trackId)
                        } else {
                            viewModel.removeTrackFromPlaylist(playlist.id, trackId)
                        }
                    },
                    onRemoveDownload = { trackId ->
                        viewModel.removeDownload(trackId)
                    },
                    isEditable = userOwned != null && playlist.id != "stave_local_audio" && playlist.id != DOWNLOADS_PLAYLIST_ID,
                    onDeletePlaylist = {
                        viewModel.deletePlaylist(playlist.id)
                        navController.popBackStack()
                    },
                    onRenamePlaylist = { name -> viewModel.renamePlaylist(playlist.id, name) },
                    onChangeCover = { onChangeCover(playlist.id) },
                    onResetCover = { viewModel.resetPlaylistCustomCover(playlist.id) },
                    onOpenSource = { url ->
                        val parsed = runCatching { url.trim().toUri() }.getOrNull()
                        val scheme = parsed?.scheme?.lowercase(java.util.Locale.US)
                        if (parsed != null && (scheme == "https" || scheme == "http") && !parsed.host.isNullOrBlank()) {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, parsed))
                            }
                        }
                    },
                    onAddToPlaylistClick = { track ->
                        onTrackToAddToPlaylist(track)
                    },
                    onAddToQueueClick = onAddToQueueTrack,
                    onPlayNextClick = onPlayNextTrack,
                        onTogglePrivacy = if (userOwned != null && playlist.id != "stave_local_audio" && playlist.id != DOWNLOADS_PLAYLIST_ID) {
                        { viewModel.togglePlaylistPrivacy(playlist.id) }
                    } else null,
                    onSaveToLibrary = if (userOwned == null && playlistId != "stave_local_audio" && playlistId != DOWNLOADS_PLAYLIST_ID) {
                        {
                            val existingSaved = userPlaylists.firstOrNull {
                                it.title.equals(playlist.title, ignoreCase = true)
                            }
                            if (existingSaved != null) {
                                viewModel.deletePlaylist(existingSaved.id)
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar("Playlist \"${playlist.title}\" rimossa dalla Libreria")
                                }
                            } else {
                                viewModel.saveCuratedPlaylistToLibrary(playlist)
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar("Playlist \"${playlist.title}\" salvata nella tua Libreria!")
                                }
                            }
                        }
                    } else null,
                    isSavedInLibrary = isAlreadySaved,
                    onReorder = { from, to ->
                        viewModel.reorderPlaylistTracks(playlist.id, from, to)
                    }
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(com.stavemusic.player.ui.theme.StaveTheme.colors.background),
                    contentAlignment = Alignment.Center
                ) {
                    StaveEmptyState(
                        title = "Playlist non disponibile",
                        message = "Impossibile caricare i contenuti di questa playlist.",
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        actionLabel = "Torna indietro",
                        onActionClick = { navController.popBackStack() }
                    )
                }
            }
        }

        composable(
            route = "album_detail/{albumId}",
            arguments = listOf(navArgument("albumId") { type = NavType.StringType })
        ) { backStackEntry ->
            val albumId = backStackEntry.arguments?.getString("albumId").orEmpty()
            val selectedAlbumDetails by viewModel.selectedAlbumDetails.collectAsStateWithLifecycle()
            val albumDetailsLoading by viewModel.albumDetailsLoading.collectAsStateWithLifecycle()
            val albumDetailsError by viewModel.albumDetailsError.collectAsStateWithLifecycle()
            val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()
            val downloadedTrackIds by viewModel.downloadedTrackIds.collectAsStateWithLifecycle()
            val downloadingTrackIds by viewModel.downloadingTrackIds.collectAsStateWithLifecycle()
            val savedAlbums by viewModel.savedAlbums.collectAsStateWithLifecycle()

            LaunchedEffect(albumId) {
                val current = selectedAlbumDetails
                val isFullAlbumPopulated = current != null && current.tracks.isNotEmpty() &&
                    current.id == albumId && !albumId.startsWith("single_")
                if (!isFullAlbumPopulated && albumId.isNotBlank()) {
                    if (albumId.startsWith("single_")) {
                        val track = current?.tracks?.firstOrNull()
                        if (track != null) {
                            viewModel.openAlbumForTrack(track) { resolvedId ->
                                if (resolvedId != albumId && !resolvedId.startsWith("single_")) {
                                    navController.navigate(StaveRoutes.albumDetail(resolvedId)) {
                                        popUpTo("album_detail/$albumId") { inclusive = true }
                                    }
                                }
                            }
                        } else if (current != null && current.title.isNotBlank()) {
                            viewModel.openAlbumForTrack(current.title, current.artist) { resolvedId ->
                                if (resolvedId != albumId && !resolvedId.startsWith("single_")) {
                                    navController.navigate(StaveRoutes.albumDetail(resolvedId)) {
                                        popUpTo("album_detail/$albumId") { inclusive = true }
                                    }
                                }
                            }
                        }
                    } else if (albumId.startsWith("dl_album_") || albumId.startsWith("album_") || albumId == "saved") {
                        if (current == null || current.tracks.isEmpty() || current.id != albumId) {
                            if (current != null && current.title.isNotBlank()) {
                                viewModel.openAlbumForTrack(current.title, current.artist) {}
                            }
                        }
                    } else {
                        viewModel.fetchAlbumDetails(albumId)
                    }
                }
            }

            LaunchedEffect(selectedAlbumDetails?.id, selectedAlbumDetails?.tracks) {
                selectedAlbumDetails?.tracks?.let { tracks ->
                    if (tracks.isNotEmpty()) viewModel.prewarmScreenTracks(tracks, limit = 6)
                }
            }

            val isCurrentAlbumSaved = selectedAlbumDetails?.let { album ->
                savedAlbums.any { savedAlbum ->
                    (album.id.isNotBlank() && savedAlbum.id == album.id) ||
                        (savedAlbum.title.equals(album.title, ignoreCase = true) &&
                            savedAlbum.artist.equals(album.artist, ignoreCase = true))
                }
            } ?: false

            AlbumDetailScreen(
                album = selectedAlbumDetails,
                isLoading = albumDetailsLoading,
                errorMessage = albumDetailsError,
                onRetry = viewModel::retryAlbumDetails,
                likedTrackIds = likedTrackIds,
                downloadedTrackIds = downloadedTrackIds,
                downloadingTrackIds = downloadingTrackIds,
                currentTrackId = currentTrack?.id,
                isPlaying = isPlaying,
                isSaved = isCurrentAlbumSaved,
                onArtistClick = { artistName ->
                    val cleanArtist = com.stavemusic.player.search.SearchCoordinator.cleanArtistName(artistName)
                    val firstTrackArtistId = selectedAlbumDetails?.tracks?.firstOrNull()?.artistId?.takeIf { it.isNotBlank() }
                    val artistId = firstTrackArtistId ?: cleanArtist
                    if (artistId.isNotBlank()) {
                        viewModel.selectArtist(
                            com.stavemusic.player.model.Artist(
                                id = artistId,
                                name = cleanArtist
                            )
                        )
                        navController.navigate(StaveRoutes.artistDetail(artistId))
                    }
                },
                onSaveToggle = { album ->
                    val wasSaved = savedAlbums.any { savedAlbum ->
                        (album.id.isNotBlank() && savedAlbum.id == album.id) ||
                            (savedAlbum.title.equals(album.title, ignoreCase = true) &&
                                savedAlbum.artist.equals(album.artist, ignoreCase = true))
                    }
                    viewModel.toggleSavedAlbum(album)
                    coroutineScope.launch {
                        snackbarHostState.showSnackbar(
                            if (wasSaved) "Album rimosso dalla Libreria" else "Album salvato nella Libreria"
                        )
                    }
                },
                onBackClick = { navController.popBackStack() },
                onTrackSelect = { track -> viewModel.playTrack(track, selectedAlbumDetails?.tracks) },
                onShuffle = {
                    val shuffled = selectedAlbumDetails?.tracks.orEmpty().shuffled()
                    shuffled.firstOrNull()?.let { viewModel.playTrack(it, shuffled) }
                },
                onDownloadAll = { tracks ->
                    selectedAlbumDetails?.let { album ->
                        viewModel.saveAlbum(album)
                    }
                    viewModel.downloadTracks(tracks)
                },
                onLikeToggle = { viewModel.toggleLike(it) },
                onAddToPlaylistClick = { track ->
                    onTrackToAddToPlaylist(track)
                },
                onAddToQueueClick = onAddToQueueTrack,
                onPlayNextClick = onPlayNextTrack,
                onAddAllToPlaylist = {
                    val allTracks = selectedAlbumDetails?.tracks.orEmpty()
                    if (allTracks.isNotEmpty()) {
                        onTrackToAddToPlaylist(allTracks.first())
                        onAddTracksToPlaylist(allTracks)
                    }
                }
            )
        }

        composable(StaveRoutes.PARTY) {
            val partyState by viewModel.partyState.collectAsStateWithLifecycle()
            val partySearchQuery by viewModel.partySearchQuery.collectAsStateWithLifecycle()
            val partySearchResults by viewModel.partySearchResults.collectAsStateWithLifecycle()
            val suggestedPartyTracks by viewModel.suggestedPartyTracks.collectAsStateWithLifecycle()
            val isImportingPlaylist by viewModel.isImportingPlaylist.collectAsStateWithLifecycle()
            val userPlaylists by viewModel.userPlaylists.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) {
                viewModel.refreshSuggestedPartyTracks()
            }
            PartyScreen(
                state = partyState,
                profileName = userProfile.name,
                searchQuery = partySearchQuery,
                searchResults = partySearchResults,
                suggestedTracks = suggestedPartyTracks,
                userPlaylists = userPlaylists,
                isImportingPlaylist = isImportingPlaylist,
                onBack = { navController.popBackStack() },
                onCreate = { displayName -> viewModel.createParty(displayName) },
                onJoin = { code, displayName -> viewModel.joinParty(code, displayName) },
                onLeave = { viewModel.leaveParty() },
                onSearch = { query -> viewModel.updatePartySearch(query) },
                onAddTrack = { track -> viewModel.addTrackToParty(track) },
                onPlayTrack = { queueItemId -> viewModel.playPartyTrack(queueItemId) },
                onRemoveTrack = { queueItemId -> viewModel.removePartyTrack(queueItemId) },
                onMoveTrack = { queueItemId, toIndex -> viewModel.movePartyTrack(queueItemId, toIndex) },
                onMoveTrackById = { queueItemId, targetId, placeAfter ->
                    viewModel.movePartyTrackById(queueItemId, targetId, placeAfter)
                },
                onPlayPause = { viewModel.togglePartyPlayback() },
                onPrevious = { viewModel.previousPartyTrack() },
                onNext = { viewModel.nextPartyTrack() },
                onListenAlongChanged = { enabled -> viewModel.setPartyListenAlong(enabled) },
                onGuestControlsChanged = { allowed -> viewModel.setPartyGuestControls(allowed) },
                onImportPlaylist = { playlist -> viewModel.importPlaylistToParty(playlist) },
                onRefreshSuggestions = { viewModel.refreshSuggestedPartyTracks() },
                onSeek = { positionMs -> viewModel.partySeekTo(positionMs) }
            )
        }

        composable("settings") {
            val volumeNormalization by settingsViewModel.volumeNormalization.collectAsStateWithLifecycle()
            val wifiOnlyDownload by settingsViewModel.wifiOnlyDownload.collectAsStateWithLifecycle()
            val dataSaver by settingsViewModel.dataSaver.collectAsStateWithLifecycle()
            val downloadQuality by settingsViewModel.downloadQuality.collectAsStateWithLifecycle()
            val autoDownloadFavorites by settingsViewModel.autoDownloadFavorites.collectAsStateWithLifecycle()
            val themeMode by settingsViewModel.themeMode.collectAsStateWithLifecycle()
            val visualProfile by settingsViewModel.visualProfile.collectAsStateWithLifecycle()
            SettingsScreen(
                userProfile = userProfile,
                volumeNormalization = volumeNormalization,
                wifiOnlyDownload = wifiOnlyDownload,
                dataSaver = dataSaver,
                themeMode = themeMode,
                visualProfile = visualProfile,
                downloadQuality = downloadQuality,
                autoDownloadFavorites = autoDownloadFavorites,
                viewModel = viewModel,
                onThemeModeChange = { settingsViewModel.setThemeMode(it) },
                onVisualProfileChange = { settingsViewModel.setVisualProfile(it) },
                onDownloadQualityChange = { settingsViewModel.setDownloadQuality(it) },
                onAutoDownloadFavoritesToggle = { settingsViewModel.toggleAutoDownloadFavorites(it) },
                onBackClick = { navController.popBackStack() },
                onUpdateUserProfile = { name, avatarUrl -> viewModel.updateUserProfile(name, avatarUrl) },
                onVolumeNormalizationToggle = {
                    settingsViewModel.toggleVolumeNormalization(it)
                    viewModel.applyVolumeNormalization()
                },
                onWifiOnlyDownloadToggle = { settingsViewModel.toggleWifiOnlyDownload(it) },
                onDataSaverToggle = { settingsViewModel.toggleDataSaver(it) },
                onClearCacheClick = { viewModel.clearCache() },
                onRestoreBackupClick = viewModel::restoreBackupFromExternalStorage,
                onImportPlaylistsClick = { navController.navigate("playlist_import") }
            )
        }

        composable(
            route = "player",
            enterTransition = { slideInVertically(initialOffsetY = { it }, animationSpec = tween(350)) + fadeIn(animationSpec = tween(350)) },
            exitTransition = { slideOutVertically(targetOffsetY = { it }, animationSpec = tween(350)) + fadeOut(animationSpec = tween(350)) },
            popEnterTransition = { slideInVertically(initialOffsetY = { it }, animationSpec = tween(350)) + fadeIn(animationSpec = tween(350)) },
            popExitTransition = { slideOutVertically(targetOffsetY = { it }, animationSpec = tween(350)) + fadeOut(animationSpec = tween(350)) }
        ) {
            currentTrack?.let { track ->
                PlayerScreen(
                    track = track,
                    viewModel = viewModel,
                    onBackClick = { navController.popBackStack() },
                    onLyricsClick = { navController.navigate("lyrics") },
                    onQueueClick = { navController.navigate("queue") },
                    onOptionAddToPlaylist = { onTrackToAddToPlaylist(track) },
                    onOptionViewAlbum = {
                        val activeTrack = viewModel.currentTrack.value ?: track
                        viewModel.openAlbumForTrack(activeTrack) { albumId ->
                            navController.navigate(StaveRoutes.albumDetail(albumId))
                        }
                    },
                    onArtistClick = {
                        val activeTrack = viewModel.currentTrack.value ?: track
                        val cleanArtist = com.stavemusic.player.search.SearchCoordinator.cleanArtistName(activeTrack.artist)
                        val artistId = activeTrack.artistId?.takeIf { it.isNotBlank() } ?: cleanArtist
                        if (artistId.isNotBlank()) {
                            viewModel.selectArtist(
                                com.stavemusic.player.model.Artist(
                                    id = artistId,
                                    name = cleanArtist
                                )
                            )
                            navController.navigate(StaveRoutes.artistDetail(artistId))
                        }
                    },
                    onAlbumClick = {
                        val activeTrack = viewModel.currentTrack.value ?: track
                        viewModel.openAlbumForTrack(activeTrack) { albumId ->
                            navController.navigate(StaveRoutes.albumDetail(albumId))
                        }
                    }
                )
            }
        }

        composable("lyrics") {
            val lyricsState by viewModel.lyricsState.collectAsStateWithLifecycle()
            currentTrack?.let { track ->
                LyricsScreen(
                    track = track,
                    progressFlow = viewModel.playbackProgress,
                    progressMsFlow = viewModel.playbackPositionMs,
                    state = lyricsState,
                    isPlaying = isPlaying,
                    onLoad = viewModel::loadLyrics,
                    onSeek = viewModel::seekTo,
                    onSeekMs = viewModel::seekToMs,
                    onCloseClick = { navController.popBackStack() },
                    onArtistClick = {
                        val cleanArtist = com.stavemusic.player.search.SearchCoordinator.cleanArtistName(track.artist)
                        val artistId = track.artistId?.takeIf { it.isNotBlank() } ?: cleanArtist
                        navController.navigate(StaveRoutes.artistDetail(artistId))
                    },
                    onPlayPause = viewModel::togglePlayPause,
                    onPreviousClick = viewModel::playPreviousTrack,
                    onNextClick = viewModel::playNextTrack,
                )
            }
        }

        composable("queue") {
            val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()
            val repeatMode by viewModel.repeatMode.collectAsStateWithLifecycle()
            val isAutoplayEnabled by viewModel.isAutoplayEnabled.collectAsStateWithLifecycle()
            QueueScreen(
                currentTrack = currentTrack,
                queue = queue,
                likedTrackIds = likedTrackIds,
                onCloseClick = { navController.popBackStack() },
                onTrackSelect = { viewModel.playTrack(it, queue) },
                onLikeToggle = { viewModel.toggleLike(it) },
                onRemoveFromQueue = { viewModel.removeTrackFromQueue(it) },
                onClearQueue = { viewModel.clearQueue() },
                onReorder = viewModel::reorderQueue,
                onPlayNext = { viewModel.playNext(it) },
                onAppendTrack = { viewModel.addToQueue(it) },
                onBatchPlayNext = { viewModel.moveQueueTracksToTop(it) },
                onBatchMoveToBottom = { viewModel.moveQueueTracksToBottom(it) },
                onBatchRemove = { viewModel.removeQueueTracks(it) },
                isPlaying = isPlaying,
                isShuffle = isShuffle,
                repeatMode = repeatMode,
                isAutoplayEnabled = isAutoplayEnabled,
                onToggleShuffle = viewModel::toggleShuffle,
                onToggleRepeat = viewModel::toggleRepeat,
                onToggleAutoplay = viewModel::toggleAutoplay,
            )
        }
    }
}
