package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.LocalBottomControlsPadding
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Track
import com.stavemusic.player.ui.components.DualPlaybackCtaBar
import com.stavemusic.player.ui.components.HeroHeaderSkeleton
import com.stavemusic.player.ui.components.StaveBottomSheet
import com.stavemusic.player.ui.components.StaveSheetActionRow
import com.stavemusic.player.ui.components.StaveSheetHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackActionSheet
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackItemSkeleton
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.util.formatItalianCount

internal fun isAlbumTrackActivelyPlaying(
    currentTrackId: String?,
    trackId: String,
    isPlaying: Boolean
): Boolean = currentTrackId == trackId && isPlaying

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    album: Album?,
    isLoading: Boolean = false,
    errorMessage: String? = null,
    onRetry: () -> Unit = {},
    likedTrackIds: Set<String>,
    downloadedTrackIds: Set<String> = emptySet(),
    downloadingTrackIds: Set<String> = emptySet(),
    currentTrackId: String?,
    isPlaying: Boolean = false,
    onBackClick: () -> Unit,
    onTrackSelect: (Track) -> Unit,
    onShuffle: () -> Unit = {},
    onDownloadAll: ((List<Track>) -> Unit)? = null,
    onLikeToggle: (Track) -> Unit,
    isSaved: Boolean = false,
    onSaveToggle: (Album) -> Unit = {},
    onAddToPlaylistClick: ((Track) -> Unit)? = null,
    onAddToQueueClick: ((Track) -> Unit)? = null,
    onPlayNextClick: ((Track) -> Unit)? = null,
    onAddAllToPlaylist: (() -> Unit)? = null,
    onArtistClick: ((String) -> Unit)? = null,
) {
    val colors = StaveTheme.colors
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current

    if (album == null) {
        if (isLoading) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.background)
                    .statusBarsPadding()
            ) {
                Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    StaveTopBarCircleButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Indietro",
                        onClick = onBackClick
                    )
                }
                HeroHeaderSkeleton()
                repeat(5) {
                    TrackItemSkeleton(modifier = Modifier.padding(vertical = 4.dp))
                }
            }
            return
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .statusBarsPadding()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = errorMessage ?: "Album non disponibile.",
                color = colors.textSecondary,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onRetry,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentPrimary,
                    contentColor = colors.onAccentPrimary
                ),
                modifier = Modifier.height(48.dp)
            ) {
                Text(
                    text = "Riprova",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            StaveTopBarCircleButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Indietro",
                onClick = onBackClick
            )
        }
        return
    }

    val listState = rememberLazyListState()
    val configuration = LocalConfiguration.current
    val heroArtworkSize = if (configuration.screenWidthDp < 360 || configuration.screenHeightDp < 660) 220.dp else 240.dp

    val isHeaderCollapsed by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 300
        }
    }

    val totalDurationSeconds = remember(album.tracks) {
        album.tracks.sumOf { it.durationSeconds }
    }
    val totalMinutes = totalDurationSeconds / 60

    val isAllDownloaded = remember(album.tracks, downloadedTrackIds) {
        album.tracks.isNotEmpty() && album.tracks.all { it.id in downloadedTrackIds }
    }
    val isDownloadingAny = remember(album.tracks, downloadingTrackIds) {
        album.tracks.any { it.id in downloadingTrackIds }
    }

    val metadataLine = remember(album.releaseYear, album.tracks.size, totalMinutes) {
        buildList {
            album.releaseYear.takeIf { it.isNotBlank() }?.let { add(it) }
            add("${album.tracks.size} ${if (album.tracks.size == 1) "brano" else "brani"}")
            if (totalMinutes > 0) add("$totalMinutes min")
        }.joinToString(" · ").uppercase()
    }

    var selectedActionTrack by remember { mutableStateOf<Track?>(null) }
    var showAlbumOptionsSheet by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = LocalBottomControlsPadding.current)
        ) {
            // 1. Centered Editorial Hero Header
            item(key = "album_hero_header", contentType = "album_hero") {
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
                        if (album.coverUrl.isNotBlank()) {
                            val imageRequest = remember(context, album.coverUrl) {
                                ImageRequest.Builder(context)
                                    .data(album.coverUrl)
                                    .size(640, 640)
                                    .crossfade(true)
                                    .build()
                            }
                            AsyncImage(
                                model = imageRequest,
                                contentDescription = album.title,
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
                        text = album.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textHero,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 24.dp)
                    )

                    if (album.artist.isNotBlank() && onArtistClick != null) {
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 24.dp)
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = "Apri profilo artista",
                                    onClick = { onArtistClick(album.artist) }
                                )
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Artista: ${album.artist}"
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = album.artist,
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = album.artist,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 24.dp)
                        )
                    }

                    if (metadataLine.isNotBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = metadataLine,
                            style = MaterialTheme.typography.labelMedium.merge(
                                TabularNumericStyle.copy(fontWeight = FontWeight.SemiBold)
                            ),
                            color = colors.textSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 24.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    DualPlaybackCtaBar(
                        onPlayClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (album.tracks.isNotEmpty()) {
                                onTrackSelect(album.tracks.first())
                            }
                        },
                        onShuffleClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onShuffle()
                        },
                        enabled = album.tracks.isNotEmpty()
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    StaveHairlineDivider()
                }
            }

            // 2. Numbered Hairline Tracklist
            itemsIndexed(
                items = album.tracks,
                key = { index, track -> "${album.id}_${track.id}_$index" },
                contentType = { _, _ -> "album_track" }
            ) { index, track ->
                val showArtistSubtitle = !track.artist.equals(album.artist, ignoreCase = true) && track.artist.isNotBlank()
                StaveTrackRow(
                    title = track.title,
                    subtitle = if (showArtistSubtitle) track.artist else "",
                    leading = TrackRowLeading.TrackNumber(number = index + 1),
                    isCurrent = currentTrackId == track.id,
                    isPlaying = isAlbumTrackActivelyPlaying(currentTrackId, track.id, isPlaying),
                    isDownloaded = track.id in downloadedTrackIds,
                    onClick = { onTrackSelect(track) },
                    onMoreClick = { selectedActionTrack = track },
                    showDivider = index < album.tracks.lastIndex
                )
            }

            // 3. Editorial Footer Metadata
            item(key = "album_footer", contentType = "album_footer") {
                val footerText = buildList {
                    if (album.tracks.isNotEmpty()) {
                        add(formatItalianCount(album.tracks.size, "brano", "brani"))
                    }
                    if (totalMinutes > 0) add(formatItalianCount(totalMinutes, "minuto", "minuti"))
                    album.releaseYear.takeIf { it.isNotBlank() }?.let { add(it) }
                }.joinToString(" · ")

                if (footerText.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 20.dp)
                    ) {
                        StaveHairlineDivider()
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = footerText,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = colors.textTertiary
                        )
                    }
                }
            }
        }

        // 4. Transparent Top Bar (Visible before scroll collapse)
        AnimatedVisibility(
            visible = !isHeaderCollapsed,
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
                        icon = if (isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                        contentDescription = if (isSaved) "Rimuovi album dalla Libreria" else "Salva album nella Libreria",
                        isHighlighted = isSaved,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSaveToggle(album)
                        }
                    )

                    if (onDownloadAll != null) {
                        StaveTopBarCircleButton(
                            icon = if (isAllDownloaded) Icons.Default.DownloadDone else Icons.Default.CloudDownload,
                            contentDescription = if (isAllDownloaded) "Tutti i brani scaricati" else "Scarica tutto l'album",
                            isHighlighted = isAllDownloaded,
                            isLoading = isDownloadingAny,
                            enabled = album.tracks.isNotEmpty(),
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (album.tracks.isNotEmpty()) {
                                    onDownloadAll(album.tracks)
                                }
                            }
                        )
                    }

                    StaveTopBarCircleButton(
                        icon = Icons.Filled.MoreHoriz,
                        contentDescription = "Opzioni album",
                        onClick = { showAlbumOptionsSheet = true }
                    )
                }
            }
        }

        // 5. Pinned Collapsing Header (Dock Surface + 0.5.dp Bottom Hairline, zero blur)
        AnimatedVisibility(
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
                        if (album.coverUrl.isNotBlank()) {
                            val thumbRequest = remember(context, album.coverUrl) {
                                ImageRequest.Builder(context)
                                    .data(album.coverUrl)
                                    .size(96, 96)
                                    .crossfade(true)
                                    .build()
                            }
                            AsyncImage(
                                model = thumbRequest,
                                contentDescription = album.title,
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
                        text = album.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    IconButton(
                        onClick = { showAlbumOptionsSheet = true },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreHoriz,
                            contentDescription = "Opzioni album",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                StaveHairlineDivider()
            }
        }
    }

    val actionTrack = selectedActionTrack
    if (actionTrack != null) {
        StaveTrackActionSheet(
            track = actionTrack,
            isLiked = actionTrack.id in likedTrackIds,
            onDismissRequest = { selectedActionTrack = null },
            onLikeToggle = { onLikeToggle(actionTrack) },
            onPlayNext = onPlayNextClick?.let { callback -> { callback(actionTrack) } },
            onAddToQueue = onAddToQueueClick?.let { callback -> { callback(actionTrack) } },
            onAddToPlaylist = onAddToPlaylistClick?.let { callback -> { callback(actionTrack) } }
        )
    }

    if (showAlbumOptionsSheet) {
        val albumOptions = buildList {
            add(
                Triple(
                    if (isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                    if (isSaved) "Rimuovi album dalla Libreria" else "Salva album nella Libreria"
                ) {
                    onSaveToggle(album)
                }
            )
            if (onDownloadAll != null && album.tracks.isNotEmpty()) {
                add(
                    Triple(
                        if (isAllDownloaded) Icons.Default.DownloadDone else Icons.Default.CloudDownload,
                        if (isAllDownloaded) "Album già scaricato" else "Scarica tutto l'album"
                    ) {
                        onDownloadAll(album.tracks)
                    }
                )
            }
            if (onAddAllToPlaylist != null && album.tracks.isNotEmpty()) {
                add(
                    Triple(
                        Icons.AutoMirrored.Filled.PlaylistAdd,
                        "Aggiungi tutti i brani a una playlist"
                    ) {
                        onAddAllToPlaylist()
                    }
                )
            }
            if (album.tracks.isNotEmpty()) {
                add(
                    Triple(
                        Icons.Default.Shuffle,
                        "Riproduci in ordine casuale"
                    ) {
                        onShuffle()
                    }
                )
            }
        }

        StaveBottomSheet(
            onDismissRequest = { showAlbumOptionsSheet = false },
            header = StaveSheetHeader(
                title = album.title,
                subtitle = album.artist,
                coverUrl = album.coverUrl
            )
        ) {
            albumOptions.forEachIndexed { index, (icon, label, action) ->
                StaveSheetActionRow(
                    icon = icon,
                    label = label,
                    isSelected = (index == 0 && isSaved),
                    showDivider = index < albumOptions.lastIndex,
                    onClick = {
                        showAlbumOptionsSheet = false
                        action()
                    }
                )
            }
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
internal fun AlbumDetailScreenPreview() {
    val sampleAlbum = Album(
        id = "album_obsidian",
        title = "Obsidian Sessions (Deluxe Edition)",
        artist = "Monolith Ensemble",
        releaseYear = "2026",
        tracks = listOf(
            Track(id = "t1", title = "Introduzione Armonica", artist = "Monolith Ensemble", durationSeconds = 195),
            Track(id = "t2", title = "Midnight Telemetry", artist = "Monolith Ensemble", durationSeconds = 242),
            Track(id = "t3", title = "Concrete & Glass", artist = "Monolith Ensemble, Klangwerk", durationSeconds = 268),
            Track(id = "t4", title = "Low Frequency Horizon", artist = "Monolith Ensemble", durationSeconds = 215),
            Track(id = "t5", title = "Static Drift", artist = "Monolith Ensemble", durationSeconds = 304),
            Track(id = "t6", title = "Finale in Re Minore", artist = "Monolith Ensemble", durationSeconds = 289)
        )
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        CompositionLocalProvider(LocalBottomControlsPadding provides 24.dp) {
            AlbumDetailScreen(
                album = sampleAlbum,
                likedTrackIds = setOf("t2"),
                downloadedTrackIds = setOf("t1", "t2"),
                currentTrackId = "t2",
                isPlaying = false,
                isSaved = true,
                onBackClick = {},
                onTrackSelect = {},
                onDownloadAll = {},
                onLikeToggle = {},
                onAddAllToPlaylist = {}
            )
        }
    }
}
