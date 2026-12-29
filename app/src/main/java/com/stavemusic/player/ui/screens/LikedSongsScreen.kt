package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.stavemusic.player.LocalBottomControlsPadding
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.ui.components.DualPlaybackCtaBar
import com.stavemusic.player.ui.components.StaveEmptyState
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackActionSheet
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder

@Composable
fun LikedSongsScreen(
    likedTracks: List<Track>,
    downloadedTrackIds: Set<String> = emptySet(),
    downloadingTrackIds: Set<String> = emptySet(),
    currentTrackId: String?,
    onBackClick: () -> Unit,
    onTrackSelect: (Track) -> Unit,
    onShuffle: () -> Unit = {},
    onDownloadAll: ((List<Track>) -> Unit)? = null,
    onLikeToggle: (Track) -> Unit,
    onAddToPlaylistClick: ((Track) -> Unit)? = null,
    onAddToQueueClick: ((Track) -> Unit)? = null,
    onPlayNextClick: ((Track) -> Unit)? = null,
    isPlaying: Boolean = true,
    onPlayPause: (() -> Unit)? = null
) {
    val colors = StaveTheme.colors
    var selectedActionTrack by remember { mutableStateOf<Track?>(null) }

    val isAllDownloaded = remember(likedTracks, downloadedTrackIds) {
        likedTracks.isNotEmpty() && likedTracks.all { it.id in downloadedTrackIds }
    }
    val isDownloadingAny = remember(likedTracks, downloadingTrackIds) {
        likedTracks.any { it.id in downloadingTrackIds }
    }
    val countLabel = if (likedTracks.size == 1) "1 BRANO" else "${likedTracks.size} BRANI"
    val totalMinutes = remember(likedTracks) {
        (likedTracks.sumOf { it.durationSeconds.coerceAtLeast(0) } / 60).coerceAtLeast(0)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
        contentPadding = PaddingValues(bottom = LocalBottomControlsPadding.current)
    ) {
        // 1. Transparent Top Navigation Bar
        item(key = "liked_top_bar", contentType = "liked_top_bar") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                StaveTopBarCircleButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Indietro",
                    onClick = onBackClick
                )

                if (onDownloadAll != null) {
                    StaveTopBarCircleButton(
                        icon = if (isAllDownloaded) Icons.Default.DownloadDone else Icons.Default.CloudDownload,
                        contentDescription = if (isAllDownloaded) "Tutti i brani scaricati" else "Scarica tutti i brani piaciuti",
                        isHighlighted = isAllDownloaded,
                        isLoading = isDownloadingAny,
                        enabled = likedTracks.isNotEmpty(),
                        onClick = {
                            if (likedTracks.isNotEmpty()) {
                                onDownloadAll(likedTracks)
                            }
                        }
                    )
                }
            }
        }

        // 2. Centered Editorial Hero Header (Apple Music Playlist/Album Pattern)
        item(key = "liked_hero_header", contentType = "liked_hero_header") {
            val coverShape = RoundedCornerShape(12.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(220.dp)
                        .shadow(
                            elevation = if (colors.isDark) 16.dp else 6.dp,
                            shape = coverShape,
                            ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.45f else 0.12f),
                            spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.55f else 0.16f)
                        )
                        .clip(coverShape)
                        .background(colors.surfaceSmoke)
                        .hairlineBorder(cornerRadiusDp = 12.dp, strong = true),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Favorite,
                        contentDescription = "Brani che ti piacciono",
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(64.dp)
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = "Brani che ti piacciono",
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.textHero,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = "Raccolta personale",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(4.dp))

                val metaText = if (totalMinutes > 0) "$countLabel · $totalMinutes MIN" else countLabel
                Text(
                    text = metaText,
                    style = TabularNumericStyle,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center
                )
            }
        }

        // 3. Dual Playback CTA Bar (Riproduci / Casuale)
        item(key = "liked_dual_cta", contentType = "liked_dual_cta") {
            Spacer(modifier = Modifier.height(20.dp))
            val isCurrentlyPlayingLiked = currentTrackId != null &&
                likedTracks.any { it.id == currentTrackId } &&
                isPlaying
            DualPlaybackCtaBar(
                onPlayClick = {
                    if (isCurrentlyPlayingLiked && onPlayPause != null) {
                        onPlayPause()
                    } else {
                        likedTracks.firstOrNull()?.let { onTrackSelect(it) }
                    }
                },
                onShuffleClick = onShuffle,
                enabled = likedTracks.isNotEmpty(),
                isPlaying = isCurrentlyPlayingLiked
            )
            Spacer(modifier = Modifier.height(20.dp))
        }

        // 4. Hairline Tracklist or Monochrome Empty State
        if (likedTracks.isEmpty()) {
            item(key = "liked_empty_state", contentType = "liked_empty_state") {
                StaveEmptyState(
                    title = "Nessun brano nei preferiti",
                    message = "Tocca il cuore su qualsiasi brano per salvarlo nella tua raccolta personale.",
                    icon = Icons.Default.FavoriteBorder
                )
            }
        } else {
            itemsIndexed(
                items = likedTracks,
                key = { index, track -> "liked_${track.id}_$index" },
                contentType = { _, _ -> "liked_track_row" }
            ) { index, track ->
                val isCurrent = currentTrackId == track.id
                StaveTrackRow(
                    title = track.title,
                    subtitle = track.artist,
                    leading = TrackRowLeading.Artwork(track.displayCoverUrl),
                    isCurrent = isCurrent,
                    isPlaying = isCurrent && isPlaying,
                    isDownloaded = track.id in downloadedTrackIds,
                    onClick = { onTrackSelect(track) },
                    onMoreClick = { selectedActionTrack = track },
                    showDivider = index < likedTracks.lastIndex
                )
            }
        }
    }

    selectedActionTrack?.let { track ->
        StaveTrackActionSheet(
            track = track,
            isLiked = true,
            onDismissRequest = { selectedActionTrack = null },
            onLikeToggle = { onLikeToggle(track) },
            onPlayNext = onPlayNextClick?.let { { it(track) } },
            onAddToQueue = onAddToQueueClick?.let { { it(track) } },
            onAddToPlaylist = onAddToPlaylistClick?.let { { it(track) } }
        )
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
@Preview(
    name = "Stress 360dp 1.3x",
    showBackground = true,
    widthDp = 360,
    heightDp = 800,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun LikedSongsScreenPreview() {
    val sampleTracks = listOf(
        Track(
            id = "l1",
            title = "Midnight Telemetry",
            artist = "Monolith Ensemble",
            album = "Obsidian Sessions",
            durationSeconds = 224
        ),
        Track(
            id = "l2",
            title = "Silver Horizon",
            artist = "Klangwerk",
            album = "Concrete Acoustics",
            durationSeconds = 198
        ),
        Track(
            id = "l3",
            title = "Nocturne 04",
            artist = "Vespera",
            album = "Quiet Studies",
            durationSeconds = 252
        )
    )
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        LikedSongsScreen(
            likedTracks = sampleTracks,
            downloadedTrackIds = setOf("l1"),
            currentTrackId = "l1",
            isPlaying = true,
            onBackClick = {},
            onTrackSelect = {},
            onShuffle = {},
            onDownloadAll = {},
            onLikeToggle = {},
            onAddToPlaylistClick = {},
            onAddToQueueClick = {},
            onPlayNextClick = {}
        )
    }
}
