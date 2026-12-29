package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.stavemusic.player.rememberEffectiveBottomContentPadding
import com.stavemusic.player.library.OnDeviceAudioItem
import com.stavemusic.player.library.OnDeviceAudioSource
import com.stavemusic.player.library.hasAudioReadPermission
import com.stavemusic.player.library.requiredAudioReadPermission
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.ui.components.DualPlaybackCtaBar
import com.stavemusic.player.ui.components.StaveEmptyState
import com.stavemusic.player.ui.components.StaveSearchBarField
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackActionSheet
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder

@Composable
fun OnDeviceAudioScreen(
    items: List<OnDeviceAudioItem>,
    isScanning: Boolean,
    likedTrackIds: Set<String>,
    currentTrackId: String?,
    isPlaying: Boolean,
    onBackClick: () -> Unit,
    onRefreshScan: () -> Unit,
    onImportFilesClick: () -> Unit,
    onTrackSelect: (Track, List<Track>) -> Unit,
    onShufflePlay: (List<Track>) -> Unit,
    onPlayPause: () -> Unit,
    onLikeToggle: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onAddToQueueClick: (Track) -> Unit,
    onPlayNextClick: (Track) -> Unit,
) {
    val context = LocalContext.current
    var hasPermission by remember(context) { mutableStateOf(hasAudioReadPermission(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted || hasAudioReadPermission(context)
        if (hasPermission) {
            onRefreshScan()
        }
    }

    LaunchedEffect(Unit) {
        hasPermission = hasAudioReadPermission(context)
        onRefreshScan()
    }

    OnDeviceAudioScreenContent(
        items = items,
        isScanning = isScanning,
        hasPermission = hasPermission,
        likedTrackIds = likedTrackIds,
        currentTrackId = currentTrackId,
        isPlaying = isPlaying,
        onBackClick = onBackClick,
        onRequestPermissionClick = { permissionLauncher.launch(requiredAudioReadPermission()) },
        onRefreshScan = onRefreshScan,
        onImportFilesClick = onImportFilesClick,
        onTrackSelect = onTrackSelect,
        onShufflePlay = onShufflePlay,
        onPlayPause = onPlayPause,
        onLikeToggle = onLikeToggle,
        onAddToPlaylistClick = onAddToPlaylistClick,
        onAddToQueueClick = onAddToQueueClick,
        onPlayNextClick = onPlayNextClick,
    )
}

@Composable
internal fun OnDeviceAudioScreenContent(
    items: List<OnDeviceAudioItem>,
    isScanning: Boolean,
    hasPermission: Boolean,
    likedTrackIds: Set<String>,
    currentTrackId: String?,
    isPlaying: Boolean,
    onBackClick: () -> Unit,
    onRequestPermissionClick: () -> Unit,
    onRefreshScan: () -> Unit,
    onImportFilesClick: () -> Unit,
    onTrackSelect: (Track, List<Track>) -> Unit,
    onShufflePlay: (List<Track>) -> Unit,
    onPlayPause: () -> Unit,
    onLikeToggle: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onAddToQueueClick: (Track) -> Unit,
    onPlayNextClick: (Track) -> Unit,
) {
    val colors = StaveTheme.colors
    var searchQuery by remember { mutableStateOf("") }
    var selectedActionTrack by remember { mutableStateOf<Track?>(null) }

    val normalizedQuery = searchQuery.trim()
    val filteredItems = remember(items, normalizedQuery) {
        if (normalizedQuery.isBlank()) {
            items
        } else {
            items.filter { item ->
                item.track.title.contains(normalizedQuery, ignoreCase = true) ||
                    item.track.artist.contains(normalizedQuery, ignoreCase = true) ||
                    item.track.album.contains(normalizedQuery, ignoreCase = true)
            }
        }
    }
    val filteredTracks = remember(filteredItems) { filteredItems.map { it.track } }
    val countLabel = if (items.size == 1) "1 BRANO" else "${items.size} BRANI"
    val isCurrentlyPlayingFromList = currentTrackId != null &&
        filteredTracks.any { it.id == currentTrackId } &&
        isPlaying

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
        contentPadding = PaddingValues(bottom = rememberEffectiveBottomContentPadding())
    ) {
        item(key = "on_device_top_bar", contentType = "top_bar") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StaveTopBarCircleButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Indietro",
                    onClick = onBackClick
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Sul dispositivo",
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = colors.textHero,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = countLabel,
                        style = TabularNumericStyle,
                        color = colors.textTertiary,
                        maxLines = 1
                    )
                }
                StaveTopBarCircleButton(
                    icon = Icons.Default.Refresh,
                    contentDescription = "Riesegui scansione",
                    isLoading = isScanning,
                    enabled = !isScanning,
                    onClick = onRefreshScan
                )
                Spacer(modifier = Modifier.width(4.dp))
                StaveTopBarCircleButton(
                    icon = Icons.Default.FolderOpen,
                    contentDescription = "Importa file",
                    onClick = onImportFilesClick
                )
            }
        }

        if (!hasPermission) {
            item(key = "on_device_permission_card", contentType = "permission_card") {
                PermissionRationaleCard(
                    onRequestPermissionClick = onRequestPermissionClick,
                    onImportFilesClick = onImportFilesClick,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }

        if (items.isNotEmpty()) {
            item(key = "on_device_search", contentType = "search") {
                StaveSearchBarField(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    placeholder = "Cerca nei brani sul dispositivo",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }

            item(key = "on_device_cta", contentType = "cta") {
                Spacer(modifier = Modifier.height(8.dp))
                DualPlaybackCtaBar(
                    onPlayClick = {
                        if (isCurrentlyPlayingFromList) {
                            onPlayPause()
                        } else {
                            filteredTracks.firstOrNull()?.let { onTrackSelect(it, filteredTracks) }
                        }
                    },
                    onShuffleClick = { onShufflePlay(filteredTracks) },
                    enabled = filteredTracks.isNotEmpty(),
                    isPlaying = isCurrentlyPlayingFromList
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
        }

        if (filteredItems.isEmpty()) {
            if (normalizedQuery.isNotBlank()) {
                item(key = "on_device_empty_search", contentType = "empty") {
                    StaveEmptyState(
                        title = "Nessuna corrispondenza",
                        message = "Nessun brano sul dispositivo corrisponde a \"$normalizedQuery\".",
                        icon = Icons.Default.AudioFile,
                        actionLabel = "Cancella filtro",
                        onActionClick = { searchQuery = "" }
                    )
                }
            } else if (hasPermission && !isScanning) {
                item(key = "on_device_empty", contentType = "empty") {
                    StaveEmptyState(
                        title = "Nessun brano trovato",
                        message = "Non abbiamo trovato file audio sul dispositivo. Puoi anche importarli manualmente.",
                        icon = Icons.Default.AudioFile,
                        actionLabel = "Importa file",
                        onActionClick = onImportFilesClick
                    )
                }
            } else if (!hasPermission && items.isEmpty()) {
                item(key = "on_device_empty_saf", contentType = "empty") {
                    StaveEmptyState(
                        title = "Nessun file importato",
                        message = "Concedi l'accesso audio oppure importa brani dal file manager.",
                        icon = Icons.Default.AudioFile
                    )
                }
            }
        } else {
            itemsIndexed(
                items = filteredItems,
                key = { index, item -> "on_device_${item.source.name}_${item.track.id}_$index" },
                contentType = { _, _ -> "on_device_track_row" }
            ) { index, item ->
                val track = item.track
                val sourceLabel = when (item.source) {
                    OnDeviceAudioSource.MEDIA_STORE -> "Dispositivo"
                    OnDeviceAudioSource.SAF_IMPORT -> "Importato"
                }
                val isCurrent = currentTrackId == track.id
                StaveTrackRow(
                    title = track.title,
                    subtitle = "${track.artist} · $sourceLabel",
                    leading = TrackRowLeading.Artwork(track.displayCoverUrl),
                    isCurrent = isCurrent,
                    isPlaying = isCurrent && isPlaying,
                    isDownloaded = true,
                    onClick = { onTrackSelect(track, filteredTracks) },
                    onMoreClick = { selectedActionTrack = track },
                    showDivider = index < filteredItems.lastIndex
                )
            }
        }
    }

    selectedActionTrack?.let { track ->
        StaveTrackActionSheet(
            track = track,
            isLiked = track.id in likedTrackIds,
            onDismissRequest = { selectedActionTrack = null },
            onLikeToggle = { onLikeToggle(track) },
            onPlayNext = { onPlayNextClick(track) },
            onAddToQueue = { onAddToQueueClick(track) },
            onAddToPlaylist = { onAddToPlaylistClick(track) }
        )
    }
}

@Composable
private fun PermissionRationaleCard(
    onRequestPermissionClick: () -> Unit,
    onImportFilesClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StaveTheme.colors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceSmoke)
            .hairlineBorder(cornerRadiusDp = 16.dp, strong = true)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Accesso ai file audio",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textHero
        )
        Text(
            text = "Consenti l'accesso ai file audio per trovare automaticamente la musica salvata sul telefono.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary
        )
        Button(
            onClick = onRequestPermissionClick,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = colors.onAccentPrimary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Text(
                text = "Consenti accesso audio",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "L'importazione manuale funziona anche senza permesso.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textTertiary,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onImportFilesClick,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceSmokeElevated,
                    contentColor = colors.textPrimary
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(
                    text = "Importa file",
                    style = MaterialTheme.typography.labelMedium
                )
            }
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
internal fun OnDeviceAudioScreenPreview() {
    val sampleItems = listOf(
        OnDeviceAudioItem(
            track = Track(
                id = "local_audio_ms_1",
                title = "Midnight Telemetry",
                artist = "Monolith Ensemble",
                album = "Obsidian Sessions",
                durationSeconds = 224
            ),
            source = OnDeviceAudioSource.MEDIA_STORE,
            mediaStoreId = 1L
        ),
        OnDeviceAudioItem(
            track = Track(
                id = "local_audio_saf_2",
                title = "Silver Horizon",
                artist = "Klangwerk",
                album = "Concrete Acoustics",
                durationSeconds = 198
            ),
            source = OnDeviceAudioSource.SAF_IMPORT
        )
    )
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        OnDeviceAudioScreenContent(
            items = sampleItems,
            isScanning = false,
            hasPermission = false,
            likedTrackIds = setOf("local_audio_ms_1"),
            currentTrackId = "local_audio_ms_1",
            isPlaying = true,
            onBackClick = {},
            onRequestPermissionClick = {},
            onRefreshScan = {},
            onImportFilesClick = {},
            onTrackSelect = { _, _ -> },
            onShufflePlay = {},
            onPlayPause = {},
            onLikeToggle = {},
            onAddToPlaylistClick = {},
            onAddToQueueClick = {},
            onPlayNextClick = {},
        )
    }
}
