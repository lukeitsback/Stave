package com.stavemusic.player.ui.components

import android.content.res.Configuration
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

@Composable
fun MiniPlayerProgressBar(
    track: Track,
    progressFlow: StateFlow<Int>,
    modifier: Modifier = Modifier
) {
    val progressSeconds by progressFlow.collectAsStateWithLifecycle()
    val effectiveDuration = if (track.durationSeconds > 0) track.durationSeconds else progressSeconds.coerceAtLeast(1)
    val targetFraction = (progressSeconds.toFloat() / effectiveDuration.toFloat()).coerceIn(0f, 1f)

    val smoothProgressFractionState = animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = 200, easing = LinearEasing),
        label = "smooth_mini_progress"
    )

    val colors = StaveTheme.colors
    val trackBgColor = colors.hairline
    val fillColor = colors.accentPrimary.copy(alpha = 0.90f)

    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(2.dp)
            .drawWithCache {
                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                onDrawBehind {
                    val fraction = smoothProgressFractionState.value.coerceIn(0f, 1f)
                    drawRoundRect(
                        color = trackBgColor,
                        cornerRadius = radius
                    )
                    if (fraction > 0f) {
                        drawRoundRect(
                            color = fillColor,
                            size = size.copy(width = size.width * fraction),
                            cornerRadius = radius
                        )
                    }
                }
            }
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MiniPlayer(
    track: Track,
    isPlaying: Boolean,
    isBuffering: Boolean = false,
    progressFlow: StateFlow<Int>,
    isLiked: Boolean,
    onPlayerClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onLikeClick: () -> Unit,
    onPrevClick: (() -> Unit)? = null,
    onNextClick: (() -> Unit)? = null,
    onOptionAddToPlaylist: () -> Unit = {},
    onOptionAddToQueue: () -> Unit = {},
    isPartyConnected: Boolean = false,
    onOptionAddToPartyQueue: (() -> Unit)? = null,
    onOptionViewAlbum: () -> Unit = {},
    isDownloaded: Boolean = false,
    onOptionRemoveDownload: (() -> Unit)? = null
) {
    var showSheet by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val colors = StaveTheme.colors

    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    val animatedDragOffsetX by animateFloatAsState(
        targetValue = dragOffsetX,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "mini_player_drag"
    )
    val density = LocalDensity.current
    val swipeThreshold = with(density) { 72.dp.toPx() }

    val currentOnPrev by rememberUpdatedState(onPrevClick)
    val currentOnNext by rememberUpdatedState(onNextClick)
    val currentOnPlayerClick by rememberUpdatedState(onPlayerClick)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .height(60.dp)
            .offset { IntOffset((animatedDragOffsetX * 0.6f).roundToInt(), 0) }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        dragOffsetX = (dragOffsetX + dragAmount).coerceIn(-swipeThreshold * 2f, swipeThreshold * 2f)
                    },
                    onDragEnd = {
                        if (dragOffsetX > swipeThreshold && currentOnPrev != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnPrev?.invoke()
                        } else if (dragOffsetX < -swipeThreshold && currentOnNext != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnNext?.invoke()
                        }
                        dragOffsetX = 0f
                    },
                    onDragCancel = {
                        dragOffsetX = 0f
                    }
                )
            }
            .smokeGlass(cornerRadiusDp = 14.dp, isFloating = true)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = { currentOnPlayerClick() },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showSheet = true
                }
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Artwork 44x44dp, corner radius 8.dp, 0.5.dp hairline
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.surfaceSmokeElevated)
                    .hairlineBorder(cornerRadiusDp = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                if (track.displayCoverUrl.isNotBlank()) {
                    val coverRequest = remember(context, track.displayCoverUrl) {
                        ImageRequest.Builder(context)
                            .data(track.displayCoverUrl)
                            .size(132, 132)
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = coverRequest,
                        contentDescription = track.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 4.dp)
            ) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .staveMarquee(
                            leadingEdge = 10.dp,
                            trailingEdge = 12.dp,
                            initialDelayMillis = 2500
                        )
                )
                if (track.artist.isNotBlank()) {
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 2 essential Apple Music-style controls with 48.dp touch targets
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onPlayPauseClick()
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    if (isBuffering && !isPlaying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = colors.textPrimary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pausa" else "Riproduci",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onNextClick?.invoke()
                    },
                    enabled = onNextClick != null,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipNext,
                        contentDescription = "Brano successivo",
                        tint = if (onNextClick != null) colors.textPrimary else colors.textTertiary,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        // Bottom edge monochrome 2.dp progress bar
        Box(modifier = Modifier.align(Alignment.BottomCenter)) {
            MiniPlayerProgressBar(track = track, progressFlow = progressFlow)
        }
    }

    if (showSheet) {
        val isSingle = track.album.isBlank() ||
            track.album.equals("Single", ignoreCase = true) ||
            track.album.equals("Brano Singolo", ignoreCase = true) ||
            track.album.equals(track.title, ignoreCase = true) ||
            track.album.startsWith("${track.title} - Single", ignoreCase = true)

        StaveBottomSheet(
            onDismissRequest = { showSheet = false },
            header = StaveSheetHeader(
                title = track.title,
                subtitle = track.artist,
                coverUrl = track.displayCoverUrl
            )
        ) {
            StaveSheetActionRow(
                icon = if (isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                label = if (isLiked) "Rimuovi dai Preferiti" else "Aggiungi ai Preferiti",
                isSelected = isLiked,
                onClick = {
                    showSheet = false
                    onLikeClick()
                }
            )
            StaveSheetActionRow(
                icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                label = "Aggiungi a playlist",
                onClick = {
                    showSheet = false
                    onOptionAddToPlaylist()
                }
            )
            StaveSheetActionRow(
                icon = Icons.AutoMirrored.Filled.QueueMusic,
                label = "Aggiungi alla coda",
                onClick = {
                    showSheet = false
                    onOptionAddToQueue()
                }
            )
            if (isPartyConnected && onOptionAddToPartyQueue != null) {
                StaveSheetActionRow(
                    icon = Icons.Filled.Groups,
                    label = "Aggiungi alla coda di Stave Party",
                    onClick = {
                        showSheet = false
                        onOptionAddToPartyQueue()
                    }
                )
            }
            val showRemoveDownload = isDownloaded && onOptionRemoveDownload != null
            StaveSheetActionRow(
                icon = Icons.Filled.Album,
                label = if (isSingle) "Mostra singolo" else "Mostra album",
                showDivider = showRemoveDownload,
                onClick = {
                    showSheet = false
                    onOptionViewAlbum()
                }
            )
            if (showRemoveDownload) {
                StaveSheetActionRow(
                    icon = Icons.Filled.DeleteOutline,
                    label = "Elimina dai download",
                    isDestructive = true,
                    showDivider = false,
                    onClick = {
                        showSheet = false
                        onOptionRemoveDownload?.invoke()
                    }
                )
            }
        }
    }
}

// ==========================================
// Dark & Light Previews
// ==========================================

@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
internal fun MiniPlayerPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        val sampleTrack = Track(
            id = "preview_1",
            title = "Midnight Telemetry (Extended Mix)",
            artist = "Monolith Ensemble",
            album = "Obsidian Sessions",
            durationSeconds = 214
        )
        val progress = remember { MutableStateFlow(92) }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
        ) {
            MiniPlayer(
                track = sampleTrack,
                isPlaying = true,
                progressFlow = progress,
                isLiked = true,
                onPlayerClick = {},
                onPlayPauseClick = {},
                onLikeClick = {},
                onNextClick = {}
            )
        }
    }
}
