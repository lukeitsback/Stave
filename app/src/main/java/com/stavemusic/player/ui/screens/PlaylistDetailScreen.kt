package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.LocalBottomControlsPadding
import com.stavemusic.player.rememberEffectiveBottomContentPadding
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.model.hasCustomCover
import com.stavemusic.player.ui.components.DualPlaybackCtaBar
import com.stavemusic.player.ui.components.StaveBottomSheet
import com.stavemusic.player.ui.components.StaveDialog
import com.stavemusic.player.ui.components.StaveEmptyState
import com.stavemusic.player.ui.components.StaveSheetActionRow
import com.stavemusic.player.ui.components.StaveSheetHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackActionSheet
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass
import com.stavemusic.player.library.PlaylistM3uExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

internal data class PlaylistTrackEntry(
    val key: String,
    val track: Track
)

/**
 * Genera voci con chiavi deterministiche e garantite univoche anche quando la playlist
 * contiene più occorrenze dello stesso brano (prevenendo IllegalArgumentException di LazyColumn).
 */
internal fun buildUniquePlaylistTrackEntries(tracks: List<Track>): List<PlaylistTrackEntry> {
    if (tracks.isEmpty()) return emptyList()
    val occurrences = HashMap<String, Int>(tracks.size)
    return tracks.map { track ->
        val occ = occurrences[track.id] ?: 0
        occurrences[track.id] = occ + 1
        PlaylistTrackEntry(
            key = "pl_track_${track.id}_$occ",
            track = track
        )
    }
}

enum class PlaylistSortOrder(val label: String) {
    CUSTOM("Ordine personalizzato"),
    DATE_ADDED("Data di aggiunta"),
    ALPHABETICAL("Alfabetico"),
    ALBUM("Album"),
    ARTIST("Artista")
}

private data class PlaylistSheetMenuItem(
    val icon: ImageVector,
    val label: String,
    val isSelected: Boolean = false,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlaylistDetailScreen(
    playlist: Playlist,
    likedTrackIds: Set<String>,
    downloadedTrackIds: Set<String> = emptySet(),
    downloadingTrackIds: Set<String> = emptySet(),
    currentTrackId: String?,
    onBackClick: () -> Unit,
    onTrackSelect: (Track, List<Track>) -> Unit,
    onShufflePlay: () -> Unit = {},
    onShuffleTracks: ((List<Track>) -> Unit)? = null,
    onPlayTracks: ((List<Track>, Int) -> Unit)? = null,
    onDownloadAll: ((List<Track>) -> Unit)? = null,
    onImportLocalAudio: (() -> Unit)? = null,
    onLikeToggle: (Track) -> Unit,
    onRemoveTrack: (trackId: String) -> Unit,
    onDeletePlaylist: () -> Unit,
    onRenamePlaylist: (String) -> Unit = {},
    onChangeCover: () -> Unit = {},
    onResetCover: () -> Unit = {},
    onOpenSource: (String) -> Unit = {},
    onAddToPlaylistClick: ((Track) -> Unit)? = null,
    onAddToQueueClick: ((Track) -> Unit)? = null,
    onPlayNextClick: ((Track) -> Unit)? = null,
    onSaveToLibrary: (() -> Unit)? = null,
    onTogglePrivacy: (() -> Unit)? = null,
    onReorder: (fromIndex: Int, toIndex: Int) -> Unit = { _, _ -> },
    onRemoveDownload: ((trackId: String) -> Unit)? = null,
    isEditable: Boolean = true,
    isSavedInLibrary: Boolean = false,
    isGloballyPlaying: Boolean = false,
    isCurrentPlaylistPlaying: Boolean = false,
    isShuffle: Boolean = false,
    onPlayPausePlaylist: (() -> Unit)? = null
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val exportScope = rememberCoroutineScope()
    val exportM3uLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri ->
        if (uri != null) {
            val content = PlaylistM3uExporter.format(playlist)
            exportScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { stream ->
                            stream.write(content.toByteArray(Charsets.UTF_8))
                        } ?: error("Stream nullo")
                    }.isSuccess
                }
                Toast.makeText(
                    context,
                    if (ok) "Playlist esportata in M3U8." else "Impossibile esportare la playlist.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    val configuration = LocalConfiguration.current
    val heroArtworkSize = if (configuration.screenWidthDp < 360 || configuration.screenHeightDp < 660) 220.dp else 240.dp

    var showRenameDialog by remember { mutableStateOf(false) }
    var playlistName by remember(playlist.id, playlist.title) { mutableStateOf(playlist.title) }

    var isSearchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedSort by rememberSaveable { mutableStateOf(PlaylistSortOrder.CUSTOM) }
    var showSortSheet by remember { mutableStateOf(false) }
    var showMoreSheet by remember { mutableStateOf(false) }
    var selectedActionTrack by remember { mutableStateOf<Track?>(null) }

    BackHandler(enabled = isSearchActive) {
        isSearchActive = false
        searchQuery = ""
    }

    val initialEntries = remember(playlist.id) {
        buildUniquePlaylistTrackEntries(playlist.tracks)
    }

    val displayedEntries by produceState(
        initialValue = initialEntries,
        playlist.tracks,
        selectedSort,
        searchQuery
    ) {
        if (searchQuery.isNotBlank()) {
            delay(150L)
        }
        val computed = withContext(Dispatchers.Default) {
            val sorted = when (selectedSort) {
                PlaylistSortOrder.CUSTOM -> playlist.tracks
                PlaylistSortOrder.DATE_ADDED -> playlist.tracks.reversed()
                PlaylistSortOrder.ALPHABETICAL -> playlist.tracks.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
                PlaylistSortOrder.ALBUM -> playlist.tracks.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.album })
                PlaylistSortOrder.ARTIST -> playlist.tracks.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.artist })
            }
            val filtered = if (searchQuery.isBlank()) {
                sorted
            } else {
                val q = searchQuery.trim().lowercase()
                sorted.filter { track ->
                    track.title.lowercase().contains(q) ||
                        track.artist.lowercase().contains(q) ||
                        track.album.lowercase().contains(q)
                }
            }
            buildUniquePlaylistTrackEntries(filtered)
        }
        value = computed
    }

    val displayedTracks = remember(displayedEntries) {
        displayedEntries.map { it.track }
    }

    // Il riordino drag&drop è possibile solo sull'ordine personalizzato e senza filtri attivi,
    // perché gli indici di displayedEntries devono coincidere con quelli di playlist.tracks.
    val listState = rememberLazyListState()
    val canReorder = isEditable && selectedSort == PlaylistSortOrder.CUSTOM && !isSearchActive && searchQuery.isBlank()

    val isHeaderCollapsed by remember {
        derivedStateOf {
            !isSearchActive && (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 300)
        }
    }

    val reorderableListState = rememberReorderableLazyListState(listState) { from, to ->
        if (!canReorder) return@rememberReorderableLazyListState
        val fromKey = from.key as? String ?: return@rememberReorderableLazyListState
        val toKey = to.key as? String ?: return@rememberReorderableLazyListState
        val fromIndex = displayedEntries.indexOfFirst { it.key == fromKey }
        val toIndex = displayedEntries.indexOfFirst { it.key == toKey }
        if (fromIndex >= 0 && toIndex >= 0 && fromIndex != toIndex) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onReorder(fromIndex, toIndex)
        }
    }

    val coverUrl = playlist.displayCoverUrl
    val isUserManagedPlaylist = isEditable && playlist.id != "stave_local_audio" && playlist.id != "stave_downloads"
    val isThisPlaylistPlaying = isCurrentPlaylistPlaying && isGloballyPlaying
    val isAllDownloaded = remember(playlist.tracks, downloadedTrackIds) {
        playlist.tracks.isNotEmpty() && playlist.tracks.all { it.id in downloadedTrackIds }
    }
    val isDownloadingAny = remember(playlist.tracks, downloadingTrackIds) {
        playlist.tracks.any { it.id in downloadingTrackIds }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        if (isSearchActive) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.dockBackground)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            isSearchActive = false
                            searchQuery = ""
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Chiudi ricerca",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .smokeGlass(cornerRadiusDp = 12.dp, isFloating = false, elevation = 0.dp)
                            .padding(start = 12.dp, end = if (searchQuery.isNotEmpty()) 0.dp else 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = colors.textPrimary
                            ),
                            cursorBrush = SolidColor(colors.accentPrimary),
                            modifier = Modifier.weight(1f),
                            decorationBox = { innerTextField ->
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "Cerca nella playlist",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                innerTextField()
                            }
                        )
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { searchQuery = "" },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Cancella testo",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = { showSortSheet = true },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Sort,
                            contentDescription = "Ordina playlist",
                            tint = if (selectedSort != PlaylistSortOrder.CUSTOM) colors.accentPrimary else colors.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                StaveHairlineDivider()
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = rememberEffectiveBottomContentPadding())
            ) {
                if (!isSearchActive) {
                    // 1. Centered Editorial Hero Header
                    item(key = "playlist_hero_header", contentType = "playlist_hero") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            colors.surfaceSmokeLow.copy(alpha = 0.65f),
                                            colors.background
                                        )
                                    )
                                )
                                .statusBarsPadding()
                                .padding(top = 60.dp, bottom = 20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(heroArtworkSize)
                                    .shadow(
                                        elevation = 20.dp,
                                        shape = RoundedCornerShape(12.dp),
                                        ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.55f else 0.14f),
                                        spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.65f else 0.18f)
                                    )
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.surfaceSmoke)
                                    .hairlineBorder(cornerRadiusDp = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (coverUrl.isNotBlank()) {
                                    val imageRequest = remember(context, coverUrl) {
                                        ImageRequest.Builder(context)
                                            .data(coverUrl)
                                            .size(640, 640)
                                            .crossfade(true)
                                            .build()
                                    }
                                    AsyncImage(
                                        model = imageRequest,
                                        contentDescription = playlist.title,
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.MusicNote,
                                        contentDescription = null,
                                        tint = colors.textTertiary,
                                        modifier = Modifier.size(48.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(20.dp))

                            Text(
                                text = playlist.title,
                                style = MaterialTheme.typography.titleLarge,
                                color = colors.textHero,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 24.dp)
                            )

                            if (playlist.description.isNotBlank()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = playlist.description,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textSecondary,
                                    textAlign = TextAlign.Center,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 24.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            val metadataSummary = buildString {
                                append("${playlist.tracks.size} ${if (playlist.tracks.size == 1) "brano" else "brani"}")
                                if (selectedSort != PlaylistSortOrder.CUSTOM) {
                                    append(" · ${selectedSort.label}")
                                }
                            }.uppercase()

                            Row(
                                modifier = Modifier.padding(horizontal = 24.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = metadataSummary,
                                    style = MaterialTheme.typography.labelMedium.merge(
                                        TabularNumericStyle.copy(fontWeight = FontWeight.SemiBold)
                                    ),
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )

                                if (onTogglePrivacy != null && onSaveToLibrary == null && playlist.id != "stave_local_audio") {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Box(
                                        modifier = Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .clickable(
                                                role = Role.Button,
                                                onClickLabel = if (playlist.isPublic) "Imposta come privata" else "Imposta come pubblica",
                                                onClick = onTogglePrivacy
                                            )
                                            .semantics(mergeDescendants = true) {
                                                contentDescription = if (playlist.isPublic) {
                                                    "Playlist pubblica, tocca per rendere privata"
                                                } else {
                                                    "Playlist privata, tocca per rendere pubblica"
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(colors.surfaceSmoke)
                                                .hairlineBorder(cornerRadiusDp = 999.dp)
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = if (playlist.isPublic) Icons.Default.Public else Icons.Default.Lock,
                                                contentDescription = null,
                                                tint = colors.textPrimary,
                                                modifier = Modifier.size(12.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = if (playlist.isPublic) "Pubblica" else "Privata",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = colors.textPrimary
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            DualPlaybackCtaBar(
                                onPlayClick = {
                                    if (displayedTracks.isNotEmpty()) {
                                        if (isThisPlaylistPlaying) {
                                            onPlayPausePlaylist?.invoke()
                                        } else if (isCurrentPlaylistPlaying && currentTrackId != null && displayedTracks.any { it.id == currentTrackId }) {
                                            onPlayPausePlaylist?.invoke()
                                        } else if (onPlayTracks != null) {
                                            onPlayTracks(displayedTracks, 0)
                                        } else {
                                            onTrackSelect(displayedTracks[0], displayedTracks)
                                        }
                                    }
                                },
                                onShuffleClick = {
                                    if (displayedTracks.isNotEmpty()) {
                                        if (onShuffleTracks != null) {
                                            onShuffleTracks(displayedTracks)
                                        } else {
                                            onShufflePlay()
                                        }
                                    }
                                },
                                playLabel = if (isThisPlaylistPlaying) "Pausa" else "Riproduci",
                                shuffleLabel = if (isShuffle && isCurrentPlaylistPlaying) "Casuale attivo" else "Casuale",
                                enabled = displayedTracks.isNotEmpty(),
                                isPlaying = isThisPlaylistPlaying
                            )

                            val hasSecondaryPills = onSaveToLibrary != null ||
                                (onDownloadAll != null && playlist.id != "stave_local_audio") ||
                                onImportLocalAudio != null ||
                                playlist.id.startsWith("spotify_")

                            if (hasSecondaryPills) {
                                Spacer(modifier = Modifier.height(12.dp))
                                FlowRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (onSaveToLibrary != null) {
                                        PlaylistActionPill(
                                            icon = if (isSavedInLibrary) Icons.Default.BookmarkAdded else Icons.Default.BookmarkAdd,
                                            label = if (isSavedInLibrary) "Salvata" else "Salva in Libreria",
                                            highlighted = isSavedInLibrary,
                                            onClick = onSaveToLibrary
                                        )
                                    }

                                    if (onDownloadAll != null && playlist.id != "stave_local_audio") {
                                        PlaylistActionPill(
                                            icon = if (isAllDownloaded) Icons.Default.DownloadDone else Icons.Default.CloudDownload,
                                            label = if (isAllDownloaded) "Scaricata" else "Scarica tutto",
                                            highlighted = isAllDownloaded,
                                            isLoading = isDownloadingAny,
                                            enabled = playlist.tracks.isNotEmpty(),
                                            onClick = {
                                                if (playlist.tracks.isNotEmpty()) {
                                                    onDownloadAll(playlist.tracks)
                                                }
                                            }
                                        )
                                    }

                                    if (onImportLocalAudio != null) {
                                        PlaylistActionPill(
                                            icon = Icons.Default.Add,
                                            label = "Aggiungi file audio",
                                            onClick = onImportLocalAudio
                                        )
                                    }

                                    if (playlist.id.startsWith("spotify_")) {
                                        PlaylistActionPill(
                                            icon = Icons.AutoMirrored.Filled.OpenInNew,
                                            label = "Apri su Spotify",
                                            onClick = {
                                                onOpenSource("https://open.spotify.com/playlist/${playlist.id.removePrefix("spotify_")}")
                                            }
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(20.dp))

                            StaveHairlineDivider()
                        }
                    }
                }

                // 2. Track List or Empty/Search-No-Results State
                if (displayedTracks.isEmpty()) {
                    item(key = "playlist_empty_state", contentType = "playlist_empty") {
                        if (searchQuery.isNotBlank()) {
                            StaveEmptyState(
                                title = "Nessun brano trovato per \"$searchQuery\"",
                                message = "Verifica l'ortografia o prova a cercare un altro titolo o artista.",
                                icon = Icons.Default.Search,
                                actionLabel = "Cancella ricerca",
                                onActionClick = { searchQuery = "" }
                            )
                        } else {
                            StaveEmptyState(
                                title = if (onImportLocalAudio != null) "Nessun file audio" else "Playlist vuota",
                                message = if (onImportLocalAudio != null) {
                                    "Premi Aggiungi file audio per iniziare."
                                } else {
                                    "Nessun brano aggiunto a questa playlist."
                                },
                                icon = Icons.Default.MusicNote,
                                actionLabel = if (onImportLocalAudio != null) "Aggiungi file audio" else null,
                                onActionClick = onImportLocalAudio
                            )
                        }
                    }
                } else {
                    if (isSearchActive && searchQuery.isNotBlank()) {
                        item(key = "playlist_search_count", contentType = "playlist_search_count") {
                            Text(
                                text = "${displayedTracks.size} ${if (displayedTracks.size == 1) "risultato" else "risultati"}",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                color = colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                    }

                    itemsIndexed(
                        items = displayedEntries,
                        key = { _, entry -> entry.key },
                        contentType = { _, _ -> "playlist_track" }
                    ) { index, entry ->
                        val track = entry.track
                        val isTrackDownloaded = track.id in downloadedTrackIds

                        ReorderableItem(
                            state = reorderableListState,
                            key = entry.key
                        ) { _ ->
                            StaveTrackRow(
                                title = track.title,
                                subtitle = track.artist,
                                leading = TrackRowLeading.Artwork(track.displayCoverUrl),
                                isCurrent = currentTrackId == track.id,
                                isPlaying = currentTrackId == track.id && isGloballyPlaying,
                                isDownloaded = isTrackDownloaded,
                                dragHandleModifier = if (canReorder) {
                                    Modifier.draggableHandle(
                                        onDragStarted = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                                        onDragStopped = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                                    )
                                } else null,
                                onClick = { onTrackSelect(track, displayedTracks) },
                                onMoreClick = { selectedActionTrack = track },
                                showDivider = index < displayedEntries.lastIndex
                            )
                        }
                    }
                }
            }

            // 3. Transparent Floating Top Bar (Non-collapsed, non-search)
            androidx.compose.animation.AnimatedVisibility(
                visible = !isSearchActive && !isHeaderCollapsed,
                enter = fadeIn(animationSpec = tween(150)),
                exit = fadeOut(animationSpec = tween(150)),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StaveTopBarCircleButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Indietro",
                        onClick = onBackClick
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StaveTopBarCircleButton(
                            icon = Icons.Default.Search,
                            contentDescription = "Cerca nella playlist",
                            onClick = { isSearchActive = true }
                        )
                        StaveTopBarCircleButton(
                            icon = Icons.AutoMirrored.Filled.Sort,
                            contentDescription = "Ordina playlist",
                            isHighlighted = selectedSort != PlaylistSortOrder.CUSTOM,
                            onClick = { showSortSheet = true }
                        )
                        StaveTopBarCircleButton(
                            icon = Icons.Filled.MoreHoriz,
                            contentDescription = "Altre opzioni",
                            onClick = { showMoreSheet = true }
                        )
                    }
                }
            }

            // 4. Pinned Collapsing Header (Dock Surface + 0.5.dp Bottom Hairline, zero blur)
            androidx.compose.animation.AnimatedVisibility(
                visible = isHeaderCollapsed,
                enter = fadeIn(animationSpec = tween(150)),
                exit = fadeOut(animationSpec = tween(150)),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.dockBackground)
                        .statusBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onBackClick,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Indietro",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.surfaceSmokeElevated)
                                .hairlineBorder(cornerRadiusDp = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (coverUrl.isNotBlank()) {
                                val thumbRequest = remember(context, coverUrl) {
                                    ImageRequest.Builder(context)
                                        .data(coverUrl)
                                        .size(96, 96)
                                        .crossfade(true)
                                        .build()
                                }
                                AsyncImage(
                                    model = thumbRequest,
                                    contentDescription = playlist.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Text(
                            text = playlist.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        IconButton(
                            onClick = { isSearchActive = true },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Cerca nella playlist",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        IconButton(
                            onClick = { showMoreSheet = true },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreHoriz,
                                contentDescription = "Altre opzioni",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    StaveHairlineDivider()
                }
            }
        }
    }

    // Track Context Action Sheet
    val actionTrack = selectedActionTrack
    if (actionTrack != null) {
        val isTrackDownloaded = actionTrack.id in downloadedTrackIds
        val removeFromPlaylistAction: (() -> Unit)? = when {
            playlist.id == "stave_downloads" -> null
            isEditable -> {
                { onRemoveTrack(actionTrack.id) }
            }
            else -> null
        }
        val removeDownloadAction: (() -> Unit)? = when {
            playlist.id == "stave_downloads" -> {
                { (onRemoveDownload ?: onRemoveTrack).invoke(actionTrack.id) }
            }
            isTrackDownloaded && onRemoveDownload != null -> {
                { onRemoveDownload(actionTrack.id) }
            }
            else -> null
        }

        StaveTrackActionSheet(
            track = actionTrack,
            isLiked = actionTrack.id in likedTrackIds,
            onDismissRequest = { selectedActionTrack = null },
            onLikeToggle = { onLikeToggle(actionTrack) },
            onPlayNext = onPlayNextClick?.let { callback -> { callback(actionTrack) } },
            onAddToQueue = onAddToQueueClick?.let { callback -> { callback(actionTrack) } },
            onAddToPlaylist = onAddToPlaylistClick?.let { callback -> { callback(actionTrack) } },
            removeFromPlaylistLabel = "Rimuovi da questa playlist",
            onRemoveFromPlaylist = removeFromPlaylistAction,
            onRemoveDownload = removeDownloadAction
        )
    }

    // Sort Picker Sheet
    if (showSortSheet) {
        StaveBottomSheet(
            onDismissRequest = { showSortSheet = false },
            header = StaveSheetHeader(
                title = "Ordina brani",
                subtitle = playlist.title
            )
        ) {
            PlaylistSortOrder.entries.forEachIndexed { index, option ->
                StaveSheetActionRow(
                    icon = Icons.AutoMirrored.Filled.Sort,
                    label = option.label,
                    isSelected = selectedSort == option,
                    showDivider = index < PlaylistSortOrder.entries.lastIndex,
                    onClick = {
                        selectedSort = option
                        showSortSheet = false
                    }
                )
            }
        }
    }

    // Playlist More Actions Sheet
    if (showMoreSheet) {
        val menuItems = buildList {
            if (onSaveToLibrary != null) {
                add(
                    PlaylistSheetMenuItem(
                        icon = if (isSavedInLibrary) Icons.Default.BookmarkAdded else Icons.Default.BookmarkAdd,
                        label = if (isSavedInLibrary) "Rimuovi dalla libreria" else "Salva nella libreria",
                        isSelected = isSavedInLibrary,
                        onClick = onSaveToLibrary
                    )
                )
            }
            if (playlist.tracks.isNotEmpty()) {
                add(
                    PlaylistSheetMenuItem(
                        icon = Icons.Default.FileUpload,
                        label = "Esporta M3U8",
                        onClick = {
                            exportM3uLauncher.launch(PlaylistM3uExporter.sanitizeFileName(playlist.title))
                        }
                    )
                )
            }
            if (isUserManagedPlaylist) {
                add(
                    PlaylistSheetMenuItem(
                        icon = Icons.Default.Edit,
                        label = "Rinomina playlist",
                        onClick = {
                            playlistName = playlist.title
                            showRenameDialog = true
                        }
                    )
                )
                add(
                    PlaylistSheetMenuItem(
                        icon = Icons.Default.PhotoCamera,
                        label = "Cambia copertina",
                        onClick = onChangeCover
                    )
                )
                if (playlist.hasCustomCover) {
                    add(
                        PlaylistSheetMenuItem(
                            icon = Icons.Default.Restore,
                            label = "Ripristina copertina automatica",
                            onClick = onResetCover
                        )
                    )
                }
                if (onTogglePrivacy != null) {
                    add(
                        PlaylistSheetMenuItem(
                            icon = if (playlist.isPublic) Icons.Default.Lock else Icons.Default.Public,
                            label = if (playlist.isPublic) "Rendi privata" else "Rendi pubblica",
                            onClick = onTogglePrivacy
                        )
                    )
                }
            }
            if (onDownloadAll != null && playlist.id != "stave_local_audio" && playlist.tracks.isNotEmpty()) {
                add(
                    PlaylistSheetMenuItem(
                        icon = if (isAllDownloaded) Icons.Default.DownloadDone else Icons.Default.CloudDownload,
                        label = if (isAllDownloaded) "Playlist già scaricata" else "Scarica tutta la playlist",
                        isSelected = isAllDownloaded,
                        onClick = { onDownloadAll(playlist.tracks) }
                    )
                )
            }
            if (playlist.id.startsWith("spotify_")) {
                add(
                    PlaylistSheetMenuItem(
                        icon = Icons.AutoMirrored.Filled.OpenInNew,
                        label = "Apri su Spotify",
                        onClick = {
                            onOpenSource("https://open.spotify.com/playlist/${playlist.id.removePrefix("spotify_")}")
                        }
                    )
                )
            }
            if (isUserManagedPlaylist) {
                add(
                    PlaylistSheetMenuItem(
                        icon = Icons.Default.Delete,
                        label = "Elimina playlist",
                        isDestructive = true,
                        onClick = onDeletePlaylist
                    )
                )
            }
        }

        if (menuItems.isNotEmpty()) {
            StaveBottomSheet(
                onDismissRequest = { showMoreSheet = false },
                header = StaveSheetHeader(
                    title = playlist.title,
                    subtitle = "${playlist.tracks.size} ${if (playlist.tracks.size == 1) "brano" else "brani"}",
                    coverUrl = coverUrl
                )
            ) {
                menuItems.forEachIndexed { index, item ->
                    StaveSheetActionRow(
                        icon = item.icon,
                        label = item.label,
                        isSelected = item.isSelected,
                        isDestructive = item.isDestructive,
                        showDivider = index < menuItems.lastIndex,
                        onClick = {
                            showMoreSheet = false
                            item.onClick()
                        }
                    )
                }
            }
        } else {
            showMoreSheet = false
        }
    }

    // Monochrome Rename Playlist Dialog
    if (showRenameDialog) {
        StaveDialog(
            onDismissRequest = { showRenameDialog = false },
            title = "Rinomina playlist",
            confirmLabel = "Salva",
            onConfirm = {
                if (playlistName.isNotBlank()) {
                    onRenamePlaylist(playlistName)
                    showRenameDialog = false
                }
            },
            dismissLabel = "Annulla",
            onDismiss = { showRenameDialog = false }
        ) {
            Text(
                text = "Nome playlist",
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary
            )
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedTextField(
                value = playlistName,
                onValueChange = { playlistName = it.take(60) },
                placeholder = { Text("Nuovo nome playlist") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = colors.surfaceSmokeLow,
                    unfocusedContainerColor = colors.surfaceSmokeLow,
                    focusedBorderColor = colors.accentPrimary,
                    unfocusedBorderColor = colors.hairlineStrong,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedPlaceholderColor = colors.textSecondary,
                    unfocusedPlaceholderColor = colors.textSecondary,
                    cursorColor = colors.accentPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun PlaylistActionPill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
    isLoading: Boolean = false,
    enabled: Boolean = true
) {
    val colors = StaveTheme.colors
    val containerModifier = if (highlighted) {
        Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(colors.accentPrimary)
    } else {
        Modifier
            .heightIn(min = 40.dp)
            .smokeGlass(cornerRadiusDp = 999.dp, isFloating = false, elevation = 0.dp)
    }
    val fg = when {
        highlighted -> colors.onAccentPrimary
        enabled -> colors.textPrimary
        else -> colors.textTertiary
    }

    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = enabled && !isLoading, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = containerModifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = fg,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = fg,
                maxLines = 1
            )
        }
    }
}

// ==========================================
// Dark & Light Previews
// ==========================================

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
internal fun PlaylistDetailScreenPreview() {
    val sampleTracks = listOf(
        Track(id = "p1", title = "Midnight Telemetry", artist = "Monolith Ensemble", album = "Obsidian Sessions"),
        Track(id = "p2", title = "Concrete & Glass", artist = "Klangwerk", album = "Northern Geometry"),
        Track(id = "p3", title = "Silver Horizon", artist = "Vespera", album = "Nocturne"),
        Track(id = "p4", title = "Static Drift", artist = "Lukas Lind", album = "Parallel Lines"),
        Track(id = "p5", title = "Whiteout", artist = "Monolith Ensemble", album = "Obsidian Sessions")
    )
    val samplePlaylist = Playlist(
        id = "pl_obsidian",
        title = "Obsidian Late Night",
        description = "Tracce elettroniche minimali e sonorità essenziali per la notte.",
        tracks = sampleTracks,
        isPublic = false
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        CompositionLocalProvider(LocalBottomControlsPadding provides 24.dp) {
            PlaylistDetailScreen(
                playlist = samplePlaylist,
                likedTrackIds = setOf("p1", "p3"),
                downloadedTrackIds = setOf("p2"),
                currentTrackId = "p1",
                isEditable = true,
                isGloballyPlaying = true,
                isCurrentPlaylistPlaying = true,
                onBackClick = {},
                onTrackSelect = { _, _ -> },
                onDownloadAll = {},
                onLikeToggle = {},
                onRemoveTrack = {},
                onDeletePlaylist = {},
                onTogglePrivacy = {}
            )
        }
    }
}
