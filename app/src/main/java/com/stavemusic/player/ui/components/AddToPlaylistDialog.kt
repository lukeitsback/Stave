package com.stavemusic.player.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistDialog(
    track: Track,
    playlists: List<Playlist>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (playlistId: String) -> Unit,
    onCreateNewPlaylistClick: () -> Unit,
    onAddToQueueClick: () -> Unit = {},
    isPartyConnected: Boolean = false,
    onAddToPartyQueueClick: (() -> Unit)? = null
) {
    StaveBottomSheet(
        onDismissRequest = onDismiss,
        header = StaveSheetHeader(
            title = track.title,
            subtitle = track.artist,
            coverUrl = track.displayCoverUrl
        )
    ) {
        AddToPlaylistSheetContent(
            track = track,
            playlists = playlists,
            onDismiss = onDismiss,
            onSelectPlaylist = onSelectPlaylist,
            onCreateNewPlaylistClick = onCreateNewPlaylistClick,
            onAddToQueueClick = onAddToQueueClick,
            isPartyConnected = isPartyConnected,
            onAddToPartyQueueClick = onAddToPartyQueueClick
        )
    }
}

@Composable
internal fun AddToPlaylistSheetContent(
    track: Track,
    playlists: List<Playlist>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (playlistId: String) -> Unit,
    onCreateNewPlaylistClick: () -> Unit,
    onAddToQueueClick: () -> Unit,
    isPartyConnected: Boolean = false,
    onAddToPartyQueueClick: (() -> Unit)? = null
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current

    Column(modifier = Modifier.fillMaxWidth()) {
        StaveSheetActionRow(
            icon = Icons.AutoMirrored.Filled.QueueMusic,
            label = "Metti in coda di riproduzione",
            onClick = {
                onAddToQueueClick()
                onDismiss()
            }
        )

        if (isPartyConnected && onAddToPartyQueueClick != null) {
            StaveSheetActionRow(
                icon = Icons.Default.Groups,
                label = "Aggiungi alla coda di Stave Party",
                onClick = {
                    onAddToPartyQueueClick()
                    onDismiss()
                }
            )
        }

        StaveSheetActionRow(
            icon = Icons.Default.Add,
            label = "Nuova playlist",
            showDivider = false,
            onClick = onCreateNewPlaylistClick
        )

        StaveHairlineDivider()

        Text(
            text = "AGGIUNGI A UNA PLAYLIST",
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp)
        )

        if (playlists.isEmpty()) {
            StaveEmptyState(
                title = "Nessuna playlist",
                message = "Non hai ancora creato nessuna playlist.",
                icon = Icons.AutoMirrored.Filled.QueueMusic,
                compact = true
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
            ) {
                itemsIndexed(
                    items = playlists,
                    key = { _, playlist -> "sheet_pl_${playlist.id}" },
                    contentType = { _, _ -> "dialog_playlist_row" }
                ) { index, playlist ->
                    val containsTrack = playlist.tracks.any { it.id == track.id }
                    val coverUrl = playlist.displayCoverUrl
                    val trackCountLabel = if (playlist.tracks.size == 1) "1 brano" else "${playlist.tracks.size} brani"

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 60.dp)
                                .clickable { onSelectPlaylist(playlist.id) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(colors.surfaceSmokeElevated)
                                    .hairlineBorder(cornerRadiusDp = 6.dp),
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
                                        contentDescription = playlist.title,
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                        contentDescription = null,
                                        tint = colors.textTertiary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = playlist.title,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = if (containsTrack) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = trackCountLabel,
                                    style = TabularNumericStyle,
                                    color = colors.textSecondary,
                                    maxLines = 1
                                )
                            }

                            if (containsTrack) {
                                Spacer(modifier = Modifier.width(12.dp))
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Già aggiunta",
                                    tint = colors.accentPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        if (index < playlists.lastIndex) {
                            StaveHairlineDivider(startIndent = 76.dp)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Preview(
    name = "Dark",
    showBackground = true,
    widthDp = 390,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Light",
    showBackground = true,
    widthDp = 390,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun AddToPlaylistDialogPreview() {
    val sampleTrack = Track(
        id = "t1",
        title = "Midnight Telemetry",
        artist = "Monolith Ensemble",
        album = "Obsidian Sessions"
    )
    val samplePlaylists = listOf(
        Playlist(id = "p1", title = "Obsidian Late Night", tracks = listOf(sampleTrack)),
        Playlist(id = "p2", title = "Minimal Studio", tracks = emptyList()),
        Playlist(id = "p3", title = "Rotazione Settimanale", tracks = listOf(sampleTrack, Track(id = "t2", title = "B")))
    )
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(top = 16.dp)
        ) {
            StaveBottomSheetContent(
                header = StaveSheetHeader(
                    title = sampleTrack.title,
                    subtitle = sampleTrack.artist,
                    coverUrl = ""
                )
            ) {
                AddToPlaylistSheetContent(
                    track = sampleTrack,
                    playlists = samplePlaylists,
                    onDismiss = {},
                    onSelectPlaylist = {},
                    onCreateNewPlaylistClick = {},
                    onAddToQueueClick = {}
                )
            }
        }
    }
}
