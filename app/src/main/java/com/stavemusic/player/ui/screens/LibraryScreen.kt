package com.stavemusic.player.ui.screens

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.rememberEffectiveBottomContentPadding
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.UserProfile
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.ui.components.FramelessMediaCard
import com.stavemusic.player.ui.components.OfflineBanner
import com.stavemusic.player.ui.components.StaveBottomSheet
import com.stavemusic.player.ui.components.StaveCategoryListRow
import com.stavemusic.player.ui.components.StaveEmptyState
import com.stavemusic.player.ui.components.StaveMonochromeChip
import com.stavemusic.player.ui.components.StaveSearchBarField
import com.stavemusic.player.ui.components.StaveSectionHeader
import com.stavemusic.player.ui.components.StaveSheetActionRow
import com.stavemusic.player.ui.components.StaveSheetHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackActionSheet
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.util.formatItalianCount
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass
import com.stavemusic.player.ui.util.rememberAvatarImageModel
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface LibraryRecentEntry {
    val key: String
    data class PlaylistEntry(val playlist: Playlist) : LibraryRecentEntry {
        override val key: String = "recent_pl_${playlist.id}"
    }
    data class AlbumEntry(val album: Album) : LibraryRecentEntry {
        override val key: String = "recent_al_${album.id}_${album.title.hashCode()}"
    }
}

@Composable
fun LibraryScreen(
    userProfile: UserProfile = UserProfile(name = "Luca"),
    playlists: List<Playlist>,
    artists: List<Artist>,
    albums: List<Album> = emptyList(),
    likedTracksCount: Int,
    downloadedTracks: List<Track> = emptyList(),
    onDeviceTracksCount: Int? = null,
    likedTrackIds: Set<String> = emptySet(),
    currentTrackId: String? = null,
    isOffline: Boolean = false,
    onLikedSongsClick: () -> Unit,
    onCreatePlaylistClick: () -> Unit,
    onImportPlaylistsClick: () -> Unit = {},
    onLocalAudioClick: () -> Unit = {},
    onDownloadsClick: () -> Unit = {},
    onPlaylistClick: (Playlist) -> Unit,
    onArtistClick: (Artist) -> Unit,
    onAlbumClick: (Album) -> Unit = {},
    onTrackSelect: (Track) -> Unit = {},
    onLikeToggle: (Track) -> Unit = {},
    onAddToPlaylistClick: (Track) -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onProfileClick: () -> Unit = {},
    onDeletePlaylist: (Playlist) -> Unit = {},
    onDuplicatePlaylist: (Playlist) -> Unit = {},
    onAddToQueuePlaylist: (Playlist) -> Unit = {},
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    isPlaying: Boolean = true,
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val coroutineScope = rememberCoroutineScope()
    val prefsWriteMutex = remember { Mutex() }
    val latestGridView = remember { AtomicBoolean(true) }
    val hasUserToggledGridView = remember { AtomicBoolean(false) }
    var isGridView by remember { mutableStateOf(true) }

    LaunchedEffect(appContext) {
        val loaded = withContext(Dispatchers.IO) {
            appContext.getSharedPreferences("stave_prefs", Context.MODE_PRIVATE)
                .getBoolean("library_is_grid_view", true)
        }
        if (!hasUserToggledGridView.get()) {
            latestGridView.set(loaded)
            isGridView = loaded
        }
    }

    val avatarModel = rememberAvatarImageModel(userProfile.avatarUrl)

    LibraryScreenContent(
        avatarModel = avatarModel,
        playlists = playlists,
        artists = artists,
        albums = albums,
        likedTracksCount = likedTracksCount,
        downloadedTracks = downloadedTracks,
        onDeviceTracksCount = onDeviceTracksCount,
        likedTrackIds = likedTrackIds,
        currentTrackId = currentTrackId,
        isPlaying = isPlaying,
        isOffline = isOffline,
        isGridView = isGridView,
        onToggleGridView = {
            val newVal = !isGridView
            hasUserToggledGridView.set(true)
            isGridView = newVal
            latestGridView.set(newVal)
            coroutineScope.launch(Dispatchers.IO) {
                prefsWriteMutex.withLock {
                    appContext.getSharedPreferences("stave_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean("library_is_grid_view", latestGridView.get())
                        .apply()
                }
            }
        },
        onLikedSongsClick = onLikedSongsClick,
        onCreatePlaylistClick = onCreatePlaylistClick,
        onImportPlaylistsClick = onImportPlaylistsClick,
        onLocalAudioClick = onLocalAudioClick,
        onDownloadsClick = onDownloadsClick,
        onPlaylistClick = onPlaylistClick,
        onArtistClick = onArtistClick,
        onAlbumClick = onAlbumClick,
        onTrackSelect = onTrackSelect,
        onLikeToggle = onLikeToggle,
        onAddToPlaylistClick = onAddToPlaylistClick,
        onProfileClick = onProfileClick,
        onDeletePlaylist = onDeletePlaylist,
        onDuplicatePlaylist = onDuplicatePlaylist,
        onAddToQueuePlaylist = onAddToQueuePlaylist,
        isRefreshing = isRefreshing,
        onRefresh = onRefresh
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryScreenContent(
    avatarModel: Any?,
    playlists: List<Playlist>,
    artists: List<Artist>,
    albums: List<Album>,
    likedTracksCount: Int,
    downloadedTracks: List<Track>,
    onDeviceTracksCount: Int? = null,
    likedTrackIds: Set<String>,
    currentTrackId: String?,
    isPlaying: Boolean,
    isOffline: Boolean,
    isGridView: Boolean,
    onToggleGridView: () -> Unit,
    onLikedSongsClick: () -> Unit,
    onCreatePlaylistClick: () -> Unit,
    onImportPlaylistsClick: () -> Unit,
    onLocalAudioClick: () -> Unit,
    onDownloadsClick: () -> Unit,
    onPlaylistClick: (Playlist) -> Unit,
    onArtistClick: (Artist) -> Unit,
    onAlbumClick: (Album) -> Unit,
    onTrackSelect: (Track) -> Unit,
    onLikeToggle: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onProfileClick: () -> Unit,
    onDeletePlaylist: (Playlist) -> Unit,
    onDuplicatePlaylist: (Playlist) -> Unit,
    onAddToQueuePlaylist: (Playlist) -> Unit,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val localAudioPlaylist = remember(playlists) { playlists.firstOrNull { it.id == "stave_local_audio" } }
    val userOwnedPlaylists = remember(playlists) { playlists.filterNot { it.id == "stave_local_audio" } }

    var libraryQuery by remember { mutableStateOf("") }
    val normalizedQuery = libraryQuery.trim()
    fun matchesQuery(vararg values: String): Boolean = normalizedQuery.isBlank() ||
        values.any { it.contains(normalizedQuery, ignoreCase = true) }

    val sortOptions = remember { listOf("Recenti", "A-Z", "Più brani") }
    var sortMode by remember { mutableStateOf(sortOptions.first()) }
    var showSortSheet by remember { mutableStateOf(false) }

    var selectedFilter by remember(isOffline) { mutableStateOf(if (isOffline) "Scaricati" else "Tutti") }
    val filters = remember(isOffline) {
        if (isOffline) listOf("Scaricati") else listOf("Tutti", "Playlist", "Album", "Artisti", "Scaricati")
    }

    var selectedMenuPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var selectedActionTrack by remember { mutableStateOf<Track?>(null) }

    val sortedPlaylists = remember(userOwnedPlaylists, sortMode) {
        when (sortMode) {
            "A-Z" -> userOwnedPlaylists.sortedBy { it.title.lowercase() }
            "Più brani" -> userOwnedPlaylists.sortedByDescending { it.tracks.size }
            else -> userOwnedPlaylists
        }
    }

    val effectiveAlbums = remember(albums, downloadedTracks) {
        val savedAlbumTitles = albums.map { it.title.lowercase().trim() }.toSet()
        val syntheticAlbums = downloadedTracks
            .filter { it.album.isNotBlank() && it.album.lowercase().trim() !in savedAlbumTitles }
            .groupBy { "${it.album.lowercase().trim()}|${it.artist.lowercase().trim()}" }
            .map { (_, trackGroup) ->
                val first = trackGroup.first()
                Album(
                    id = "dl_album_${first.album.hashCode()}",
                    title = first.album,
                    artist = first.artist,
                    coverUrl = first.coverUrl,
                    releaseYear = "",
                    tracks = trackGroup
                )
            }
        (albums + syntheticAlbums).distinctBy { "${it.title.lowercase().trim()}|${it.artist.lowercase().trim()}" }
    }

    val sortedAlbums = remember(effectiveAlbums, sortMode) {
        when (sortMode) {
            "A-Z" -> effectiveAlbums.sortedBy { it.title.lowercase() }
            "Più brani" -> effectiveAlbums.sortedByDescending { it.tracks.size }
            else -> effectiveAlbums
        }
    }

    val sortedArtists = remember(artists, sortMode) {
        if (sortMode == "A-Z") artists.sortedBy { it.name.lowercase() } else artists
    }

    val sortedDownloads = remember(downloadedTracks, sortMode) {
        when (sortMode) {
            "A-Z" -> downloadedTracks.sortedBy { it.title.lowercase() }
            "Più brani" -> downloadedTracks.sortedByDescending { it.durationSeconds }
            else -> downloadedTracks
        }
    }

    val visiblePlaylists = remember(sortedPlaylists, normalizedQuery) {
        sortedPlaylists
            .filter { playlist -> matchesQuery(playlist.title, playlist.description) }
            .distinctBy { it.id }
    }
    val visibleAlbums = remember(sortedAlbums, normalizedQuery) {
        sortedAlbums
            .filter { album -> matchesQuery(album.title, album.artist, album.releaseYear) }
            .distinctBy { it.id }
    }
    val visibleArtists = remember(sortedArtists, normalizedQuery) {
        sortedArtists
            .filter { artist -> matchesQuery(artist.name) }
            .distinctBy { it.id.ifBlank { it.name.lowercase() } }
    }
    val visibleDownloads = remember(sortedDownloads, normalizedQuery) {
        sortedDownloads
            .filter { track -> matchesQuery(track.title, track.artist, track.album) }
            .distinctBy { it.id }
    }

    val recentEntries = remember(visiblePlaylists, visibleAlbums, sortMode) {
        val raw = visiblePlaylists.map { LibraryRecentEntry.PlaylistEntry(it) } +
            visibleAlbums.map { LibraryRecentEntry.AlbumEntry(it) }
        when (sortMode) {
            "A-Z" -> raw.sortedBy { entry ->
                when (entry) {
                    is LibraryRecentEntry.PlaylistEntry -> entry.playlist.title.lowercase()
                    is LibraryRecentEntry.AlbumEntry -> entry.album.title.lowercase()
                }
            }
            "Più brani" -> raw.sortedByDescending { entry ->
                when (entry) {
                    is LibraryRecentEntry.PlaylistEntry -> entry.playlist.tracks.size
                    is LibraryRecentEntry.AlbumEntry -> entry.album.tracks.size
                }
            }
            else -> raw
        }
    }

    val recentEntryChunks = remember(recentEntries) { recentEntries.chunked(2) }
    val visiblePlaylistChunks = remember(visiblePlaylists) { visiblePlaylists.chunked(2) }
    val visibleAlbumChunks = remember(visibleAlbums) { visibleAlbums.chunked(2) }
    val visibleArtistChunks = remember(visibleArtists) { visibleArtists.chunked(2) }

    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = rememberEffectiveBottomContentPadding())
        ) {
            // 1. Offline Banner
            if (isOffline) {
                item(key = "offline_banner", contentType = "offline_banner") {
                    OfflineBanner()
                }
            }

            // 2. Large Title Header + 48.dp Touch Target Actions
            item(key = "library_header", contentType = "library_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Libreria",
                        style = MaterialTheme.typography.displayLarge,
                        color = colors.textHero,
                        modifier = Modifier.weight(1f)
                    )
                    StaveTopBarCircleButton(
                        icon = Icons.Default.CloudDownload,
                        contentDescription = "Importa playlist",
                        onClick = onImportPlaylistsClick
                    )
                    StaveTopBarCircleButton(
                        icon = Icons.Default.Add,
                        contentDescription = "Crea playlist",
                        onClick = onCreatePlaylistClick
                    )
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onProfileClick),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(colors.surfaceSmokeElevated)
                                .hairlineBorder(cornerRadiusDp = 999.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (avatarModel != null) {
                                val avatarRequest = remember(context, avatarModel) {
                                    ImageRequest.Builder(context)
                                        .data(avatarModel)
                                        .size(120, 120)
                                        .crossfade(true)
                                        .build()
                                }
                                AsyncImage(
                                    model = avatarRequest,
                                    contentDescription = "Profilo Utente",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Person,
                                    contentDescription = "Profilo",
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 3. Search Field + Filter Chips
            item(key = "library_search_filters", contentType = "library_search_filters") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    StaveSearchBarField(
                        query = libraryQuery,
                        onQueryChange = { libraryQuery = it },
                        placeholder = "Cerca nella libreria",
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filters, key = { it }, contentType = { "library_filter_chip" }) { filter ->
                            StaveMonochromeChip(
                                label = filter,
                                selected = selectedFilter == filter,
                                onClick = { selectedFilter = filter }
                            )
                        }
                    }
                }
            }

            // 4. Quick Library Shortcuts (unique destinations not covered by filter chips)
            if (normalizedQuery.isBlank() && (selectedFilter == "Tutti" || isOffline)) {
                item(key = "library_quick_categories", contentType = "library_quick_categories") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                    ) {
                        if (!isOffline) {
                            StaveCategoryListRow(
                                icon = Icons.Default.FavoriteBorder,
                                title = "Brani piaciuti",
                                trailingCount = likedTracksCount.toString(),
                                onClick = onLikedSongsClick,
                                showDivider = true
                            )
                        }
                        StaveCategoryListRow(
                            icon = Icons.Default.DownloadDone,
                            title = "Brani scaricati",
                            trailingCount = downloadedTracks.size.toString(),
                            onClick = onDownloadsClick,
                            showDivider = true
                        )
                        StaveCategoryListRow(
                            icon = Icons.Default.AudioFile,
                            title = "Sul dispositivo",
                            trailingCount = (onDeviceTracksCount ?: localAudioPlaylist?.tracks?.size ?: 0).toString(),
                            onClick = onLocalAudioClick,
                            showDivider = false
                        )
                    }
                }
            }

            // 5. Section Header + Sort Pill + Grid/List View Toggle
            item(key = "library_section_controls", contentType = "library_section_controls") {
                val sectionTitle = when (selectedFilter) {
                    "Tutti" -> "Aggiunti di recente"
                    "Playlist" -> "Le tue playlist"
                    "Album" -> "Album salvati"
                    "Artisti" -> "Artisti seguiti"
                    else -> "Scaricati offline"
                }
                Spacer(modifier = Modifier.height(24.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = sectionTitle,
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.textHero,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (selectedFilter != "Artisti") {
                        Box(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { showSortSheet = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                modifier = Modifier
                                    .smokeGlass(cornerRadiusDp = 12.dp, isFloating = false, elevation = 0.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SwapVert,
                                    contentDescription = "Ordina",
                                    tint = colors.accentPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = sortMode,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = colors.textPrimary
                                )
                            }
                        }
                    }
                    if (selectedFilter != "Scaricati") {
                        IconButton(
                            onClick = onToggleGridView,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = if (isGridView) Icons.AutoMirrored.Filled.List else Icons.Default.GridView,
                                contentDescription = if (isGridView) "Passa a vista elenco" else "Passa a vista griglia",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            // 6. Content Area per Filter
            when (selectedFilter) {
                "Tutti" -> {
                    if (recentEntries.isEmpty() && visibleArtists.isEmpty()) {
                        item(key = "library_empty_all", contentType = "library_empty") {
                            StaveEmptyState(
                                title = if (normalizedQuery.isBlank()) "La tua libreria è vuota" else "Nessuna corrispondenza",
                                message = if (normalizedQuery.isBlank()) {
                                    "Crea una playlist o salva un album per ritrovarli qui."
                                } else {
                                    "Non abbiamo trovato elementi per \"$normalizedQuery\"."
                                },
                                icon = Icons.Default.LibraryMusic,
                                actionLabel = if (normalizedQuery.isBlank()) "Crea playlist" else "Cancella filtro",
                                onActionClick = {
                                    if (normalizedQuery.isBlank()) onCreatePlaylistClick() else libraryQuery = ""
                                }
                            )
                        }
                    } else if (isGridView) {
                        itemsIndexed(
                            items = recentEntryChunks,
                            key = { _, chunk -> "recent_grid_${chunk.first().key}" },
                            contentType = { _, _ -> "library_recent_grid_row" }
                        ) { _, chunk ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                LibraryRecentGridCell(
                                    entry = chunk[0],
                                    onPlaylistClick = onPlaylistClick,
                                    onPlaylistLongClick = { selectedMenuPlaylist = it },
                                    onAlbumClick = onAlbumClick,
                                    modifier = Modifier.weight(1f)
                                )
                                if (chunk.size > 1) {
                                    LibraryRecentGridCell(
                                        entry = chunk[1],
                                        onPlaylistClick = onPlaylistClick,
                                        onPlaylistLongClick = { selectedMenuPlaylist = it },
                                        onAlbumClick = onAlbumClick,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    } else {
                        itemsIndexed(
                            items = recentEntries,
                            key = { _, entry -> "recent_list_${entry.key}" },
                            contentType = { _, _ -> "library_recent_list_row" }
                        ) { index, entry ->
                            when (entry) {
                                is LibraryRecentEntry.PlaylistEntry -> LibraryMediaListRow(
                                    title = entry.playlist.title,
                                    subtitle = if (entry.playlist.id.startsWith("spotify_")) {
                                        "Spotify · ${formatItalianCount(entry.playlist.tracks.size, "brano", "brani")}"
                                    } else {
                                        "Playlist · ${formatItalianCount(entry.playlist.tracks.size, "brano", "brani")}"
                                    },
                                    coverUrl = entry.playlist.displayCoverUrl,
                                    isCircularArtwork = false,
                                    fallbackIcon = Icons.AutoMirrored.Filled.QueueMusic,
                                    onClick = { onPlaylistClick(entry.playlist) },
                                    onLongClick = { selectedMenuPlaylist = entry.playlist },
                                    onMoreClick = { selectedMenuPlaylist = entry.playlist },
                                    showDivider = index < recentEntries.lastIndex
                                )
                                is LibraryRecentEntry.AlbumEntry -> LibraryMediaListRow(
                                    title = entry.album.title,
                                    subtitle = "Album · ${entry.album.artist}",
                                    coverUrl = entry.album.displayCoverUrl,
                                    isCircularArtwork = false,
                                    fallbackIcon = Icons.Default.Album,
                                    onClick = { onAlbumClick(entry.album) },
                                    showDivider = index < recentEntries.lastIndex
                                )
                            }
                        }
                    }

                    if (visibleArtists.isNotEmpty()) {
                        item(key = "library_artists_subhead", contentType = "library_section_header") {
                            Spacer(modifier = Modifier.height(24.dp))
                            StaveSectionHeader(
                                title = "Artisti seguiti",
                                onClick = { selectedFilter = "Artisti" }
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                        if (isGridView) {
                            itemsIndexed(
                                items = visibleArtistChunks,
                                key = { _, chunk -> "all_artist_grid_${chunk.first().id.ifBlank { chunk.first().name.lowercase() }}" },
                                contentType = { _, _ -> "library_artist_grid_row" }
                            ) { _, chunk ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    FramelessMediaCard(
                                        title = chunk[0].name,
                                        subtitle = "Artista",
                                        coverUrl = chunk[0].imageUrl,
                                        onClick = { onArtistClick(chunk[0]) },
                                        cardWidth = null,
                                        isCircularArtwork = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (chunk.size > 1) {
                                        FramelessMediaCard(
                                            title = chunk[1].name,
                                            subtitle = "Artista",
                                            coverUrl = chunk[1].imageUrl,
                                            onClick = { onArtistClick(chunk[1]) },
                                            cardWidth = null,
                                            isCircularArtwork = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                    } else {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        } else {
                            itemsIndexed(
                                items = visibleArtists,
                                key = { index, artist -> "all_artist_list_${artist.id}_$index" },
                                contentType = { _, _ -> "library_artist_list_row" }
                            ) { index, artist ->
                                LibraryMediaListRow(
                                    title = artist.name,
                                    subtitle = "Artista",
                                    coverUrl = artist.imageUrl,
                                    isCircularArtwork = true,
                                    fallbackIcon = Icons.Default.Person,
                                    onClick = { onArtistClick(artist) },
                                    showDivider = index < visibleArtists.lastIndex
                                )
                            }
                        }
                    }
                }

                "Playlist" -> {
                    if (visiblePlaylists.isEmpty()) {
                        item(key = "library_empty_playlists", contentType = "library_empty") {
                            StaveEmptyState(
                                title = "Nessuna playlist",
                                message = if (normalizedQuery.isBlank()) {
                                    "Crea una nuova playlist o importala dal tuo profilo."
                                } else {
                                    "Nessuna playlist corrisponde a \"$normalizedQuery\"."
                                },
                                icon = Icons.AutoMirrored.Filled.QueueMusic,
                                actionLabel = if (normalizedQuery.isBlank()) "Crea playlist" else "Cancella filtro",
                                onActionClick = {
                                    if (normalizedQuery.isBlank()) onCreatePlaylistClick() else libraryQuery = ""
                                }
                            )
                        }
                    } else if (isGridView) {
                        itemsIndexed(
                            items = visiblePlaylistChunks,
                            key = { _, chunk -> "pl_grid_${chunk.first().id}" },
                            contentType = { _, _ -> "library_playlist_grid_row" }
                        ) { _, chunk ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                FramelessMediaCard(
                                    title = chunk[0].title,
                                    subtitle = formatItalianCount(chunk[0].tracks.size, "brano", "brani"),
                                    coverUrl = chunk[0].displayCoverUrl,
                                    onClick = { onPlaylistClick(chunk[0]) },
                                    onLongClick = { selectedMenuPlaylist = chunk[0] },
                                    cardWidth = null,
                                    modifier = Modifier.weight(1f)
                                )
                                if (chunk.size > 1) {
                                    FramelessMediaCard(
                                        title = chunk[1].title,
                                        subtitle = formatItalianCount(chunk[1].tracks.size, "brano", "brani"),
                                        coverUrl = chunk[1].displayCoverUrl,
                                        onClick = { onPlaylistClick(chunk[1]) },
                                        onLongClick = { selectedMenuPlaylist = chunk[1] },
                                        cardWidth = null,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    } else {
                        itemsIndexed(
                            items = visiblePlaylists,
                            key = { _, playlist -> "pl_list_${playlist.id}" },
                            contentType = { _, _ -> "library_playlist_row" }
                        ) { index, playlist ->
                            LibraryMediaListRow(
                                title = playlist.title,
                                subtitle = if (playlist.id.startsWith("spotify_")) {
                                    "Spotify · ${formatItalianCount(playlist.tracks.size, "brano", "brani")}"
                                } else {
                                    "Playlist · ${formatItalianCount(playlist.tracks.size, "brano", "brani")}"
                                },
                                coverUrl = playlist.displayCoverUrl,
                                isCircularArtwork = false,
                                fallbackIcon = Icons.AutoMirrored.Filled.QueueMusic,
                                onClick = { onPlaylistClick(playlist) },
                                onLongClick = { selectedMenuPlaylist = playlist },
                                onMoreClick = { selectedMenuPlaylist = playlist },
                                showDivider = index < visiblePlaylists.lastIndex
                            )
                        }
                    }
                }

                "Album" -> {
                    if (visibleAlbums.isEmpty()) {
                        item(key = "library_empty_albums", contentType = "library_empty") {
                            StaveEmptyState(
                                title = "Nessun album salvato",
                                message = "Apri un album e salvalo nella tua libreria per trovarlo qui.",
                                icon = Icons.Default.Album
                            )
                        }
                    } else if (isGridView) {
                        itemsIndexed(
                            items = visibleAlbumChunks,
                            key = { _, chunk -> "al_grid_${chunk.first().id}" },
                            contentType = { _, _ -> "library_album_grid_row" }
                        ) { _, chunk ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                FramelessMediaCard(
                                    title = chunk[0].title,
                                    subtitle = chunk[0].artist,
                                    coverUrl = chunk[0].displayCoverUrl,
                                    onClick = { onAlbumClick(chunk[0]) },
                                    cardWidth = null,
                                    modifier = Modifier.weight(1f)
                                )
                                if (chunk.size > 1) {
                                    FramelessMediaCard(
                                        title = chunk[1].title,
                                        subtitle = chunk[1].artist,
                                        coverUrl = chunk[1].displayCoverUrl,
                                        onClick = { onAlbumClick(chunk[1]) },
                                        cardWidth = null,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    } else {
                        itemsIndexed(
                            items = visibleAlbums,
                            key = { _, album -> "al_list_${album.id}" },
                            contentType = { _, _ -> "library_album_row" }
                        ) { index, album ->
                            LibraryMediaListRow(
                                title = album.title,
                                subtitle = "Album · ${album.artist}",
                                coverUrl = album.displayCoverUrl,
                                isCircularArtwork = false,
                                fallbackIcon = Icons.Default.Album,
                                onClick = { onAlbumClick(album) },
                                showDivider = index < visibleAlbums.lastIndex
                            )
                        }
                    }
                }

                "Artisti" -> {
                    if (visibleArtists.isEmpty()) {
                        item(key = "library_empty_artists", contentType = "library_empty") {
                            StaveEmptyState(
                                title = "Nessun artista seguito",
                                message = "Apri il profilo di un artista e tocca Segui per aggiungerlo qui.",
                                icon = Icons.Default.Person
                            )
                        }
                    } else if (isGridView) {
                        itemsIndexed(
                            items = visibleArtistChunks,
                            key = { _, chunk -> "ar_grid_${chunk.first().id.ifBlank { chunk.first().name.lowercase() }}" },
                            contentType = { _, _ -> "library_artist_grid_row" }
                        ) { _, chunk ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                FramelessMediaCard(
                                    title = chunk[0].name,
                                    subtitle = "Artista",
                                    coverUrl = chunk[0].imageUrl,
                                    onClick = { onArtistClick(chunk[0]) },
                                    cardWidth = null,
                                    isCircularArtwork = true,
                                    modifier = Modifier.weight(1f)
                                )
                                if (chunk.size > 1) {
                                    FramelessMediaCard(
                                        title = chunk[1].name,
                                        subtitle = "Artista",
                                        coverUrl = chunk[1].imageUrl,
                                        onClick = { onArtistClick(chunk[1]) },
                                        cardWidth = null,
                                        isCircularArtwork = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    } else {
                        itemsIndexed(
                            items = visibleArtists,
                            key = { _, artist -> "ar_list_${artist.id.ifBlank { artist.name.lowercase() }}" },
                            contentType = { _, _ -> "library_artist_row" }
                        ) { index, artist ->
                            LibraryMediaListRow(
                                title = artist.name,
                                subtitle = "Artista",
                                coverUrl = artist.imageUrl,
                                isCircularArtwork = true,
                                fallbackIcon = Icons.Default.Person,
                                onClick = { onArtistClick(artist) },
                                showDivider = index < visibleArtists.lastIndex
                            )
                        }
                    }
                }

                "Scaricati" -> {
                    if (visibleDownloads.isEmpty() && visibleAlbums.isEmpty()) {
                        item(key = "library_empty_downloads", contentType = "library_empty") {
                            StaveEmptyState(
                                title = "Nessun contenuto offline",
                                message = "Scarica brani o album per ascoltarli senza connessione.",
                                icon = Icons.Default.DownloadDone
                            )
                        }
                    } else {
                        if (visibleAlbums.isNotEmpty()) {
                            itemsIndexed(
                                items = visibleAlbumChunks,
                                key = { _, chunk -> "dl_al_grid_${chunk.first().id}" },
                                contentType = { _, _ -> "library_album_grid_row" }
                            ) { _, chunk ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    FramelessMediaCard(
                                        title = chunk[0].title,
                                        subtitle = chunk[0].artist,
                                        coverUrl = chunk[0].displayCoverUrl,
                                        onClick = { onAlbumClick(chunk[0]) },
                                        cardWidth = null,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (chunk.size > 1) {
                                        FramelessMediaCard(
                                            title = chunk[1].title,
                                            subtitle = chunk[1].artist,
                                            coverUrl = chunk[1].displayCoverUrl,
                                            onClick = { onAlbumClick(chunk[1]) },
                                            cardWidth = null,
                                            modifier = Modifier.weight(1f)
                                        )
                                    } else {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                        if (visibleDownloads.isNotEmpty()) {
                            item(key = "dl_tracks_header", contentType = "library_section_header") {
                                Spacer(modifier = Modifier.height(16.dp))
                                StaveSectionHeader(
                                    title = "Brani scaricati",
                                    subtitle = "${visibleDownloads.size} brani offline"
                                )
                            }
                            itemsIndexed(
                                items = visibleDownloads,
                                key = { index, track -> "dl_track_${track.id}_$index" },
                                contentType = { _, _ -> "library_downloaded_track_row" }
                            ) { index, track ->
                                val isCurrent = track.id == currentTrackId
                                StaveTrackRow(
                                    title = track.title,
                                    subtitle = track.artist,
                                    leading = TrackRowLeading.Artwork(track.displayCoverUrl),
                                    isCurrent = isCurrent,
                                    isPlaying = isCurrent && isPlaying,
                                    isDownloaded = true,
                                    onClick = { onTrackSelect(track) },
                                    onMoreClick = { selectedActionTrack = track },
                                    showDivider = index < visibleDownloads.lastIndex
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSortSheet) {
        StaveBottomSheet(
            onDismissRequest = { showSortSheet = false },
            header = StaveSheetHeader(
                title = "Ordina libreria",
                subtitle = "Seleziona l'ordinamento di playlist, album e brani"
            )
        ) {
            sortOptions.forEachIndexed { index, option ->
                StaveSheetActionRow(
                    icon = Icons.Default.SwapVert,
                    label = option,
                    isSelected = sortMode == option,
                    showDivider = index < sortOptions.lastIndex,
                    onClick = {
                        sortMode = option
                        showSortSheet = false
                    }
                )
            }
        }
    }

    selectedMenuPlaylist?.let { playlist ->
        StaveBottomSheet(
            onDismissRequest = { selectedMenuPlaylist = null },
            header = StaveSheetHeader(
                title = playlist.title,
                subtitle = formatItalianCount(playlist.tracks.size, "brano", "brani"),
                coverUrl = playlist.displayCoverUrl
            )
        ) {
            StaveSheetActionRow(
                icon = Icons.Default.PlayArrow,
                label = "Riproduci ora",
                onClick = {
                    selectedMenuPlaylist = null
                    onPlaylistClick(playlist)
                }
            )
            StaveSheetActionRow(
                icon = Icons.Default.ContentCopy,
                label = "Duplica playlist",
                onClick = {
                    selectedMenuPlaylist = null
                    onDuplicatePlaylist(playlist)
                }
            )
            StaveSheetActionRow(
                icon = Icons.AutoMirrored.Filled.QueueMusic,
                label = "Aggiungi alla coda",
                onClick = {
                    selectedMenuPlaylist = null
                    onAddToQueuePlaylist(playlist)
                }
            )
            StaveSheetActionRow(
                icon = Icons.Default.DeleteOutline,
                label = "Elimina playlist",
                isDestructive = true,
                showDivider = false,
                onClick = {
                    selectedMenuPlaylist = null
                    onDeletePlaylist(playlist)
                }
            )
        }
    }

    selectedActionTrack?.let { track ->
        StaveTrackActionSheet(
            track = track,
            isLiked = likedTrackIds.contains(track.id),
            onDismissRequest = { selectedActionTrack = null },
            onLikeToggle = { onLikeToggle(track) },
            onAddToPlaylist = { onAddToPlaylistClick(track) }
        )
    }
}

@Composable
private fun LibraryRecentGridCell(
    entry: LibraryRecentEntry,
    onPlaylistClick: (Playlist) -> Unit,
    onPlaylistLongClick: (Playlist) -> Unit,
    onAlbumClick: (Album) -> Unit,
    modifier: Modifier = Modifier
) {
    when (entry) {
        is LibraryRecentEntry.PlaylistEntry -> FramelessMediaCard(
            title = entry.playlist.title,
            subtitle = formatItalianCount(entry.playlist.tracks.size, "brano", "brani"),
            coverUrl = entry.playlist.displayCoverUrl,
            onClick = { onPlaylistClick(entry.playlist) },
            onLongClick = { onPlaylistLongClick(entry.playlist) },
            cardWidth = null,
            modifier = modifier
        )
        is LibraryRecentEntry.AlbumEntry -> FramelessMediaCard(
            title = entry.album.title,
            subtitle = entry.album.artist,
            coverUrl = entry.album.displayCoverUrl,
            onClick = { onAlbumClick(entry.album) },
            cardWidth = null,
            modifier = modifier
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryMediaListRow(
    title: String,
    subtitle: String,
    coverUrl: String,
    isCircularArtwork: Boolean,
    fallbackIcon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null,
    showDivider: Boolean = true
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val artworkShape = if (isCircularArtwork) CircleShape else RoundedCornerShape(6.dp)
    val artworkCorner = if (isCircularArtwork) 999.dp else 6.dp
    val clickModifier = if (onLongClick != null) {
        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
    } else {
        Modifier.clickable(onClick = onClick)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .then(clickModifier)
                .padding(start = 16.dp, end = if (onMoreClick != null) 4.dp else 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(artworkShape)
                    .background(colors.surfaceSmokeElevated)
                    .hairlineBorder(cornerRadiusDp = artworkCorner),
                contentAlignment = Alignment.Center
            ) {
                if (coverUrl.isNotBlank()) {
                    val imageRequest = remember(context, coverUrl) {
                        ImageRequest.Builder(context)
                            .data(coverUrl)
                            .size(144, 144)
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        imageVector = fallbackIcon,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (onMoreClick != null) {
                IconButton(
                    onClick = onMoreClick,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreHoriz,
                        contentDescription = "Altre opzioni",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        if (showDivider) {
            StaveHairlineDivider(startIndent = 76.dp)
        }
    }
}

@Preview(
    name = "Dark",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Light",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun LibraryScreenPreview() {
    val sampleTracks = listOf(
        Track(
            id = "t1",
            title = "Midnight Telemetry",
            artist = "Monolith Ensemble",
            album = "Obsidian Sessions",
            durationSeconds = 224
        ),
        Track(
            id = "t2",
            title = "Silver Horizon",
            artist = "Klangwerk",
            album = "Concrete Acoustics",
            durationSeconds = 198
        )
    )
    val samplePlaylists = listOf(
        Playlist(
            id = "pl1",
            title = "Obsidian Late Night",
            description = "Selezione elettronica",
            tracks = sampleTracks
        ),
        Playlist(
            id = "pl2",
            title = "Studio Minimal 2026",
            description = "Deep & Ambient",
            tracks = sampleTracks.take(1)
        )
    )
    val sampleAlbums = listOf(
        Album(
            id = "al1",
            title = "Obsidian Sessions",
            artist = "Monolith Ensemble",
            releaseYear = "2026",
            tracks = sampleTracks
        ),
        Album(
            id = "al2",
            title = "Concrete Acoustics",
            artist = "Klangwerk",
            releaseYear = "2025",
            tracks = sampleTracks
        )
    )
    val sampleArtists = listOf(
        Artist(id = "ar1", name = "Monolith Ensemble"),
        Artist(id = "ar2", name = "Klangwerk")
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        LibraryScreenContent(
            avatarModel = null,
            playlists = samplePlaylists,
            artists = sampleArtists,
            albums = sampleAlbums,
            likedTracksCount = 48,
            downloadedTracks = sampleTracks,
            likedTrackIds = setOf("t1"),
            currentTrackId = "t1",
            isPlaying = true,
            isOffline = false,
            isGridView = true,
            onToggleGridView = {},
            onLikedSongsClick = {},
            onCreatePlaylistClick = {},
            onImportPlaylistsClick = {},
            onLocalAudioClick = {},
            onDownloadsClick = {},
            onPlaylistClick = {},
            onArtistClick = {},
            onAlbumClick = {},
            onTrackSelect = {},
            onLikeToggle = {},
            onAddToPlaylistClick = {},
            onProfileClick = {},
            onDeletePlaylist = {},
            onDuplicatePlaylist = {},
            onAddToQueuePlaylist = {},
            isRefreshing = false,
            onRefresh = {}
        )
    }
}
