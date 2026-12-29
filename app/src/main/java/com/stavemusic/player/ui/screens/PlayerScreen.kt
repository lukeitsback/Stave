package com.stavemusic.player.ui.screens

import android.content.Intent
import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.BuildConfig
import com.stavemusic.player.account.Entitlements
import com.stavemusic.player.audio.ModifierPreset
import com.stavemusic.player.lyrics.LyricsUiState
import com.stavemusic.player.model.LyricLine
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.model.highResCoverUrl
import com.stavemusic.player.playback.AudioQuality
import com.stavemusic.player.ui.components.AuroraBackground
import com.stavemusic.player.ui.components.DlnaButton
import com.stavemusic.player.ui.components.EqualizerDialog
import com.stavemusic.player.ui.components.HeartLikeButton
import com.stavemusic.player.ui.components.StaveBottomSheet
import com.stavemusic.player.ui.components.StaveSheetActionRow
import com.stavemusic.player.ui.components.StaveSheetHeader
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.staveMarquee
import com.stavemusic.player.ui.theme.AuroraPalette
import com.stavemusic.player.ui.theme.DarkStaveExtendedColors
import com.stavemusic.player.ui.theme.LocalStaveColors
import com.stavemusic.player.ui.theme.StaveBackgroundDark
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StavePlatinum
import com.stavemusic.player.ui.theme.StaveSurfaceSmokeDark
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass
import com.stavemusic.player.ui.util.PaletteManager
import com.stavemusic.player.util.HapticFeedbackManager
import com.stavemusic.player.util.rememberWindowWidthSizeClass
import com.stavemusic.player.viewmodel.EqualizerViewModel
import com.stavemusic.player.viewmodel.MusicViewModel
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal fun audioQualityBadgeLabel(quality: AudioQuality): String = when (quality) {
    AudioQuality.HI_RES -> "HI-RES 24-BIT"
    AudioQuality.LOSSLESS -> "LOSSLESS FLAC"
    AudioQuality.ULTRA_HQ -> "320 KBPS"
    AudioQuality.HIGH -> "256 KBPS"
    AudioQuality.NORMAL -> "128 KBPS"
    AudioQuality.AUTO -> "ADAPTIVE HQ"
}

internal fun formatPlaybackTime(totalSeconds: Int): String {
    val sec = totalSeconds.coerceAtLeast(0)
    val m = sec / 60
    val s = sec % 60
    return if (s < 10) "$m:0$s" else "$m:$s"
}

@Composable
private fun PlayerTimeLabels(
    currentSec: Int,
    duration: Int,
    qualityBadgeLabel: String?,
    onQualityBadgeClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val currentFormatted = remember(currentSec) { formatPlaybackTime(currentSec) }
    val remainingSec = (duration - currentSec).coerceAtLeast(0)
    val remainingFormatted = remember(remainingSec, duration) {
        if (duration > 0) "-${formatPlaybackTime(remainingSec)}" else "--:--"
    }

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = currentFormatted,
                style = TabularNumericStyle,
                color = Color.White.copy(alpha = 0.58f)
            )
            Text(
                text = remainingFormatted,
                style = TabularNumericStyle,
                color = Color.White.copy(alpha = 0.58f)
            )
        }

        if (!qualityBadgeLabel.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .then(
                        if (onQualityBadgeClick != null) {
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = "Cambia qualità audio",
                                    onClick = onQualityBadgeClick
                                )
                        } else {
                            Modifier
                        }
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Qualità audio: $qualityBadgeLabel"
                    },
                contentAlignment = Alignment.TopCenter
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(StaveHairline.Width, Color.White.copy(alpha = 0.16f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = qualityBadgeLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.7.sp,
                            fontFeatureSettings = "tnum"
                        ),
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun PlayerProgressBar(
    progressFlow: StateFlow<Int>,
    duration: Int,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
    qualityBadgeLabel: String? = null,
    onQualityBadgeClick: (() -> Unit)? = null
) {
    val haptic = LocalHapticFeedback.current
    val progressSeconds by progressFlow.collectAsStateWithLifecycle()

    Column(modifier = modifier.fillMaxWidth()) {
        // Usa la durata reale se disponibile; fallback al progresso corrente per non bloccare lo slider
        // su tracce da album/playlist dove la durata arriva leggermente in ritardo.
        val effectiveDuration = if (duration > 0) duration else progressSeconds.coerceAtLeast(1)
        val hasKnownDuration = duration > 0 || progressSeconds > 0
        val maxDuration = effectiveDuration.toFloat()
        var isDragging by remember { mutableStateOf(false) }
        val dragProgressState = remember { mutableFloatStateOf(0f) }

        val targetProgress = if (hasKnownDuration) progressSeconds.toFloat().coerceIn(0f, maxDuration) else 0f

        // Teniamo gli State senza delega `by` così i valori vengono letti SOLO nella
        // fase di Draw dentro Canvas (zero ricomposizioni della barra a 60/120Hz).
        val smoothProgressState = animateFloatAsState(
            targetValue = targetProgress,
            animationSpec = tween(durationMillis = 200, easing = LinearEasing),
            label = "smooth_slider"
        )
        val trackHeightDpState = animateFloatAsState(
            targetValue = if (isDragging) 6f else 4f,
            animationSpec = tween(durationMillis = 120),
            label = "slider_height"
        )
        val thumbRadiusDpState = animateFloatAsState(
            targetValue = if (isDragging) 7f else 0f,
            animationSpec = tween(durationMillis = 120),
            label = "slider_thumb"
        )

        val latestMaxDuration by rememberUpdatedState(maxDuration)
        val latestOnSeek by rememberUpdatedState(onSeek)

        val interactionModifier = if (hasKnownDuration) {
            Modifier
                .pointerInput(hasKnownDuration) {
                    detectTapGestures { offset ->
                        val widthPx = size.width.toFloat().coerceAtLeast(1f)
                        val fraction = (offset.x / widthPx).coerceIn(0f, 1f)
                        val targetSec = (fraction * latestMaxDuration).toInt()
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnSeek(targetSec)
                    }
                }
                .pointerInput(hasKnownDuration) {
                    detectHorizontalDragGestures(
                        onDragStart = { startOffset ->
                            isDragging = true
                            val widthPx = size.width.toFloat().coerceAtLeast(1f)
                            val fraction = (startOffset.x / widthPx).coerceIn(0f, 1f)
                            dragProgressState.floatValue = fraction * latestMaxDuration
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val widthPx = size.width.toFloat().coerceAtLeast(1f)
                            val fraction = (change.position.x / widthPx).coerceIn(0f, 1f)
                            dragProgressState.floatValue = fraction * latestMaxDuration
                        },
                        onDragEnd = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnSeek(dragProgressState.floatValue.toInt())
                            isDragging = false
                        },
                        onDragCancel = {
                            isDragging = false
                        }
                    )
                }
        } else {
            Modifier
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .then(interactionModifier)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Posizione riproduzione"
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = targetProgress,
                        range = 0f..maxDuration
                    )
                    if (hasKnownDuration) {
                        setProgress { value ->
                            onSeek(value.coerceIn(0f, maxDuration).toInt())
                            true
                        }
                    }
                }
        ) {
            val activeValue = if (isDragging) dragProgressState.floatValue else smoothProgressState.value
            val fraction = if (maxDuration > 0f) (activeValue / maxDuration).coerceIn(0f, 1f) else 0f
            val trackHeightPx = trackHeightDpState.value.dp.toPx()
            val trackRadius = CornerRadius(trackHeightPx / 2f, trackHeightPx / 2f)
            val centerY = size.height / 2f
            val topY = centerY - trackHeightPx / 2f
            val thumbRadiusPx = thumbRadiusDpState.value.dp.toPx()
            val usableWidth = size.width.coerceAtLeast(1f)
            val fillWidth = (usableWidth * fraction).coerceIn(0f, usableWidth)

            drawRoundRect(
                color = Color.White.copy(alpha = 0.22f),
                topLeft = Offset(0f, topY),
                size = Size(usableWidth, trackHeightPx),
                cornerRadius = trackRadius
            )

            if (fillWidth > 0f) {
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(0f, topY),
                    size = Size(fillWidth, trackHeightPx),
                    cornerRadius = trackRadius
                )
            }

            if (thumbRadiusPx > 0.5f) {
                val thumbX = fillWidth.coerceIn(thumbRadiusPx, (usableWidth - thumbRadiusPx).coerceAtLeast(thumbRadiusPx))
                drawCircle(
                    color = Color.White,
                    radius = thumbRadiusPx,
                    center = Offset(thumbX, centerY)
                )
            }
        }

        val currentSec by remember(isDragging, progressSeconds) {
            derivedStateOf { if (isDragging) dragProgressState.floatValue.toInt() else progressSeconds }
        }

        PlayerTimeLabels(
            currentSec = currentSec,
            duration = duration,
            qualityBadgeLabel = qualityBadgeLabel,
            onQualityBadgeClick = onQualityBadgeClick
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF121414)
@Composable
fun PlayerProgressBarPreview() {
    StaveTheme(darkTheme = true) {
        Box(modifier = Modifier.padding(24.dp)) {
            PlayerProgressBar(
                progressFlow = MutableStateFlow(84),
                duration = 210,
                onSeek = {},
                qualityBadgeLabel = "LOSSLESS FLAC"
            )
        }
    }
}

private data class PlayerSheetOption(
    val icon: ImageVector,
    val label: String,
    val isSelected: Boolean = false,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    track: Track,
    viewModel: MusicViewModel,
    onBackClick: () -> Unit,
    onLyricsClick: () -> Unit,
    onQueueClick: () -> Unit,
    onOptionAddToPlaylist: () -> Unit = {},
    onOptionViewAlbum: () -> Unit = {},
    onArtistClick: () -> Unit = {},
    onAlbumClick: () -> Unit = {},
) {
    val context = LocalContext.current

    var showOptionsSheet by remember { mutableStateOf(false) }
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var showEqualizerDialog by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showModifierSheet by remember { mutableStateOf(false) }

    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    val activeTrack = (currentTrack ?: track).let { live ->
        if (live.durationSeconds <= 0 && track.durationSeconds > 0) {
            live.copy(durationSeconds = track.durationSeconds)
        } else {
            live
        }
    }

    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val isBuffering by viewModel.isBuffering.collectAsStateWithLifecycle()
    val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()
    val downloadedTrackIds by viewModel.downloadedTrackIds.collectAsStateWithLifecycle()
    val downloadingTrackIds by viewModel.downloadingTrackIds.collectAsStateWithLifecycle()
    val isActivated by viewModel.isActivated.collectAsStateWithLifecycle()
    val isDlnaCasting by viewModel.isDlnaCasting.collectAsStateWithLifecycle()
    val isPartyConnected by viewModel.isPartyConnected.collectAsStateWithLifecycle()
    val activeAudioQuality by viewModel.audioQuality.collectAsStateWithLifecycle()
    val playbackSpeed by viewModel.playbackSpeed.collectAsStateWithLifecycle()
    val equalizerState by viewModel.equalizerViewModel.equalizerState.collectAsStateWithLifecycle()
    val currentModifierPreset by viewModel.currentModifierPreset.collectAsStateWithLifecycle()
    val lyricsState by viewModel.lyricsState.collectAsStateWithLifecycle()

    val isLiked = activeTrack.id in likedTrackIds
    val isDownloaded = activeTrack.id in downloadedTrackIds
    val isDownloading = activeTrack.id in downloadingTrackIds

    LaunchedEffect(activeTrack.id) {
        viewModel.loadLyrics(activeTrack, false)
    }

    // Palette Aurora Multi-Color & Contrast
    val defaultPlayerAccent = StavePlatinum
    var auroraPalette by remember { mutableStateOf(AuroraPalette.Default) }
    LaunchedEffect(activeTrack.displayCoverUrl) {
        if (activeTrack.displayCoverUrl.isNotBlank()) {
            auroraPalette = PaletteManager.getAuroraPalette(
                context = context,
                imageUrl = activeTrack.displayCoverUrl,
                fallback = defaultPlayerAccent
            )
        }
    }

    val hapticManager = remember(context) { HapticFeedbackManager.from(context) }

    // Swipe-to-dismiss
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 200.dp.toPx() }
    val draggableState = remember(dismissThresholdPx) {
        AnchoredDraggableState(
            initialValue = 0,
            anchors = DraggableAnchors {
                0 at 0f
                1 at dismissThresholdPx
            },
            positionalThreshold = { distance: Float -> distance * 0.4f },
            velocityThreshold = { with(density) { 400.dp.toPx() } },
            snapAnimationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            decayAnimationSpec = exponentialDecay()
        )
    }
    LaunchedEffect(draggableState.currentValue) {
        if (draggableState.currentValue == 1) {
            onBackClick()
            draggableState.animateTo(0)
        }
    }

    val widthSizeClass = rememberWindowWidthSizeClass()
    val isCompact = widthSizeClass == WindowWidthSizeClass.Compact
    val configuration = LocalConfiguration.current
    val windowInfo = LocalWindowInfo.current
    val fontScale = density.fontScale
    val containerHeightDp = if (windowInfo.containerSize.height > 0) {
        windowInfo.containerSize.height / density.density
    } else {
        configuration.screenHeightDp.toFloat()
    }
    val isCompactScreen = containerHeightDp < 660f || fontScale >= 1.25f

    PlayerEqualizerDialog(
        show = showEqualizerDialog,
        onDismiss = { showEqualizerDialog = false },
        equalizerViewModel = viewModel.equalizerViewModel
    )

    val rootModifier = Modifier
        .fillMaxSize()
        .anchoredDraggable(
            state = draggableState,
            orientation = Orientation.Vertical
        )
        .offset {
            val rawOffset = runCatching { draggableState.requireOffset() }.getOrDefault(0f)
            val safeOffset = if (rawOffset.isFinite() && rawOffset > 0f) rawOffset.roundToInt() else 0
            IntOffset(0, safeOffset)
        }

    Row(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(if (isCompact) 1f else 1.15f).fillMaxHeight()) {
            PlayerScreenContent(
                track = activeTrack,
                auroraPalette = auroraPalette,
                progressFlow = viewModel.playbackProgress,
                isPlaying = isPlaying,
                isBuffering = isBuffering,
                isLiked = isLiked,
                hasSyncedLyrics = lyricsState.trackId == activeTrack.id && lyricsState.isSynced,
                isEqualizerEnabled = equalizerState.enabled,
                isDlnaCasting = isDlnaCasting,
                qualityBadgeLabel = audioQualityBadgeLabel(activeAudioQuality),
                isCompactScreen = isCompactScreen,
                onBackClick = {
                    hapticManager.onTap()
                    onBackClick()
                },
                onArtistClick = onArtistClick,
                onAlbumClick = onAlbumClick,
                onLikeToggle = { viewModel.toggleLike(activeTrack) },
                onMoreClick = { showOptionsSheet = true },
                onQualityBadgeClick = { showQualitySheet = true },
                onSeek = { viewModel.seekTo(it) },
                onSeekRelative = { deltaSec ->
                    hapticManager.onSeek()
                    val currentSec = viewModel.playbackProgress.value
                    val maxSec = activeTrack.durationSeconds.coerceAtLeast(currentSec + deltaSec)
                    viewModel.seekTo((currentSec + deltaSec).coerceIn(0, maxSec))
                },
                onPreviousClick = {
                    hapticManager.onSkip()
                    viewModel.playPreviousTrack()
                },
                onPlayPauseClick = {
                    hapticManager.onPlayPause()
                    viewModel.togglePlayPause()
                },
                onNextClick = {
                    hapticManager.onSkip()
                    viewModel.playNextTrack()
                },
                onLyricsClick = onLyricsClick,
                onEqualizerClick = {
                    showEqualizerDialog = true
                },
                onQueueClick = onQueueClick,
                castButtonContent = {
                    DlnaButton(
                        viewModel = viewModel,
                        modifier = Modifier.size(48.dp),
                        tintColor = Color.White.copy(alpha = 0.72f),
                        activeTintColor = Color.White
                    )
                },
                modifier = rootModifier
            )
        }

        if (!isCompact) {
            PlayerSidePanel(
                track = activeTrack,
                viewModel = viewModel,
                modifier = Modifier
                    .weight(0.85f)
                    .fillMaxHeight()
                    .background(StaveBackgroundDark)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(end = 24.dp, top = 12.dp, bottom = 12.dp)
            )
        }
    }

    // Player Options Bottom Sheet (replaces DropdownMenu)
    if (showOptionsSheet) {
        val sleepTimerRemainingMs by viewModel.sleepTimerRemainingMs.collectAsStateWithLifecycle()
        val sleepTimerRemainingSeconds by viewModel.sleepTimerRemainingSeconds.collectAsStateWithLifecycle()
        val activeSleepRemaining = sleepTimerRemainingMs?.let { ms ->
            formatPlaybackTime((ms / 1000).toInt())
        } ?: sleepTimerRemainingSeconds?.let { formatPlaybackTime(it) }
        val isSingle = activeTrack.album.isBlank() ||
            activeTrack.album.equals("Single", ignoreCase = true) ||
            activeTrack.album.equals("Brano Singolo", ignoreCase = true) ||
            activeTrack.album.equals(activeTrack.title, ignoreCase = true) ||
            activeTrack.album.startsWith("${activeTrack.title} - Single", ignoreCase = true)

        val options = buildList {
            add(
                PlayerSheetOption(
                    icon = when {
                        isDownloading -> Icons.Default.Download
                        isDownloaded -> Icons.Default.DownloadDone
                        else -> Icons.Default.CloudDownload
                    },
                    label = when {
                        isDownloading -> "Annulla download"
                        isDownloaded -> "Elimina dai download"
                        else -> "Scarica brano"
                    },
                    isSelected = isDownloaded,
                    isDestructive = isDownloaded,
                    onClick = {
                        when {
                            isDownloading -> viewModel.cancelDownload(activeTrack.id)
                            isDownloaded -> viewModel.removeDownload(activeTrack.id)
                            else -> viewModel.downloadTrack(activeTrack)
                        }
                    }
                )
            )
            add(
                PlayerSheetOption(
                    icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                    label = "Aggiungi a playlist",
                    onClick = onOptionAddToPlaylist
                )
            )
            add(
                PlayerSheetOption(
                    icon = Icons.AutoMirrored.Filled.QueueMusic,
                    label = "Aggiungi alla coda",
                    onClick = { viewModel.addTrackToQueue(activeTrack) }
                )
            )
            if (isPartyConnected) {
                add(
                    PlayerSheetOption(
                        icon = Icons.Default.Groups,
                        label = "Aggiungi alla coda di Stave Party",
                        onClick = { viewModel.addTrackToParty(activeTrack) }
                    )
                )
            }
            add(
                PlayerSheetOption(
                    icon = Icons.Default.Album,
                    label = if (isSingle) "Mostra singolo" else "Mostra album",
                    onClick = onOptionViewAlbum
                )
            )
            add(
                PlayerSheetOption(
                    icon = Icons.Default.Radio,
                    label = "Avvia Radio da questo brano",
                    onClick = { viewModel.startRadioFromTrack(activeTrack) }
                )
            )
            add(
                PlayerSheetOption(
                    icon = Icons.Default.HighQuality,
                    label = "Qualità Audio (${audioQualityBadgeLabel(activeAudioQuality)})",
                    onClick = { showQualitySheet = true }
                )
            )
            add(
                PlayerSheetOption(
                    icon = Icons.Default.Bedtime,
                    label = if (activeSleepRemaining != null) {
                        "Timer di spegnimento ($activeSleepRemaining)"
                    } else {
                        "Timer di spegnimento"
                    },
                    isSelected = activeSleepRemaining != null,
                    onClick = { showSleepTimerSheet = true }
                )
            )
            add(
                PlayerSheetOption(
                    icon = Icons.Default.Speed,
                    label = "Velocità riproduzione (${formatSpeedLabel(playbackSpeed)})",
                    isSelected = kotlin.math.abs(playbackSpeed - 1.0f) > 0.01f,
                    onClick = { showSpeedSheet = true }
                )
            )
            if (BuildConfig.DEBUG) {
                add(
                    PlayerSheetOption(
                        icon = Icons.Default.Speed,
                        label = "Preset remix debug (${currentModifierPreset.label})",
                        onClick = { showModifierSheet = true }
                    )
                )
            }
            add(
                PlayerSheetOption(
                    icon = Icons.Default.Share,
                    label = "Condividi",
                    onClick = {
                        val shareText = "${activeTrack.title} - ${activeTrack.artist}"
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, shareText)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Condividi brano"))
                    }
                )
            )
        }

        StaveBottomSheet(
            onDismissRequest = { showOptionsSheet = false },
            header = StaveSheetHeader(
                title = activeTrack.title,
                subtitle = activeTrack.artist,
                coverUrl = activeTrack.displayCoverUrl
            )
        ) {
            options.forEachIndexed { index, option ->
                StaveSheetActionRow(
                    icon = option.icon,
                    label = option.label,
                    isSelected = option.isSelected,
                    isDestructive = option.isDestructive,
                    showDivider = index < options.lastIndex,
                    onClick = {
                        showOptionsSheet = false
                        option.onClick()
                    }
                )
            }
        }
    }

    // Audio Quality Bottom Sheet (replaces AlertDialog)
    if (showQualitySheet) {
        StaveBottomSheet(
            onDismissRequest = { showQualitySheet = false },
            header = StaveSheetHeader(
                title = "Qualità Streaming Audio",
                subtitle = audioQualityBadgeLabel(activeAudioQuality)
            )
        ) {
            AudioQuality.entries.forEachIndexed { index, qualityOption ->
                StaveSheetActionRow(
                    icon = Icons.Default.HighQuality,
                    label = qualityOption.label,
                    isSelected = activeAudioQuality == qualityOption,
                    showDivider = index < AudioQuality.entries.lastIndex,
                    onClick = {
                        viewModel.setAudioQuality(qualityOption)
                        showQualitySheet = false
                    }
                )
            }
        }
    }

    // Sleep Timer Bottom Sheet (replaces AlertDialog)
    if (showSleepTimerSheet) {
        val sleepTimerRemainingMs by viewModel.sleepTimerRemainingMs.collectAsStateWithLifecycle()
        val sleepTimerRemainingSeconds by viewModel.sleepTimerRemainingSeconds.collectAsStateWithLifecycle()
        val activeSleepRemaining = sleepTimerRemainingMs?.let { ms ->
            formatPlaybackTime((ms / 1000).toInt())
        } ?: sleepTimerRemainingSeconds?.let { formatPlaybackTime(it) }
        val timerSubtitle = if (activeSleepRemaining != null) {
            "Musica in pausa tra $activeSleepRemaining (dissolvenza)"
        } else {
            "Scegli dopo quanto tempo fermare la musica"
        }
        val durations = listOf(5, 15, 30, 45, 60)

        StaveBottomSheet(
            onDismissRequest = { showSleepTimerSheet = false },
            header = StaveSheetHeader(
                title = "Timer di spegnimento",
                subtitle = timerSubtitle
            )
        ) {
            durations.forEach { minutes ->
                StaveSheetActionRow(
                    icon = Icons.Default.Bedtime,
                    label = "$minutes minuti",
                    showDivider = true,
                    onClick = {
                        viewModel.setSleepTimer(minutes)
                        showSleepTimerSheet = false
                    }
                )
            }
            val hasActiveTimer = sleepTimerRemainingMs != null || sleepTimerRemainingSeconds != null
            StaveSheetActionRow(
                icon = Icons.Default.MusicNote,
                label = "A fine brano attuale",
                showDivider = hasActiveTimer,
                onClick = {
                    viewModel.setSleepTimer(null, endOfTrack = true)
                    showSleepTimerSheet = false
                }
            )
            if (hasActiveTimer) {
                StaveSheetActionRow(
                    icon = Icons.Default.DeleteOutline,
                    label = "Disattiva timer",
                    isDestructive = true,
                    showDivider = false,
                    onClick = {
                        viewModel.setSleepTimer(null)
                        showSleepTimerSheet = false
                    }
                )
            }
        }
    }

    // Playback Speed Bottom Sheet (available in release & debug, parity with Desktop)
    if (showSpeedSheet) {
        val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        StaveBottomSheet(
            onDismissRequest = { showSpeedSheet = false },
            header = StaveSheetHeader(
                title = "Velocità di riproduzione",
                subtitle = formatSpeedLabel(playbackSpeed)
            )
        ) {
            speeds.forEachIndexed { index, speed ->
                val isSelected = kotlin.math.abs(playbackSpeed - speed) < 0.01f
                StaveSheetActionRow(
                    icon = Icons.Default.Speed,
                    label = formatSpeedLabel(speed),
                    isSelected = isSelected,
                    showDivider = index < speeds.lastIndex,
                    onClick = {
                        viewModel.setPlaybackSpeed(speed)
                        showSpeedSheet = false
                    }
                )
            }
        }
    }

    // Debug Speed Preset Sheet
    if (showModifierSheet && BuildConfig.DEBUG) {
        StaveBottomSheet(
            onDismissRequest = { showModifierSheet = false },
            header = StaveSheetHeader(
                title = "Preset Audio Remix",
                subtitle = currentModifierPreset.label
            )
        ) {
            ModifierPreset.entries.forEachIndexed { index, preset ->
                StaveSheetActionRow(
                    icon = Icons.Default.Speed,
                    label = preset.label,
                    isSelected = currentModifierPreset == preset,
                    showDivider = index < ModifierPreset.entries.lastIndex,
                    onClick = {
                        viewModel.setModifierPreset(preset)
                        showModifierSheet = false
                    }
                )
            }
        }
    }
}

private fun formatSpeedLabel(speed: Float): String {
    val clean = if (kotlin.math.abs(speed - speed.toInt()) < 0.01f) {
        "${speed.toInt()}.0x"
    } else {
        "${speed}x"
    }
    return clean
}

@Composable
internal fun PlayerScreenContent(
    track: Track,
    auroraPalette: AuroraPalette,
    progressFlow: StateFlow<Int>,
    isPlaying: Boolean,
    isBuffering: Boolean,
    isLiked: Boolean,
    hasSyncedLyrics: Boolean,
    isEqualizerEnabled: Boolean,
    isDlnaCasting: Boolean,
    qualityBadgeLabel: String,
    isCompactScreen: Boolean,
    onBackClick: () -> Unit,
    onArtistClick: () -> Unit,
    onAlbumClick: () -> Unit,
    onLikeToggle: () -> Unit,
    onMoreClick: () -> Unit,
    onQualityBadgeClick: () -> Unit,
    onSeek: (Int) -> Unit,
    onSeekRelative: (Int) -> Unit,
    onPreviousClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    onLyricsClick: () -> Unit,
    onEqualizerClick: () -> Unit,
    onQueueClick: () -> Unit,
    castButtonContent: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val contentScrollModifier = if (isCompactScreen) {
        Modifier.verticalScroll(rememberScrollState())
    } else {
        Modifier
    }

    val playButtonScale by animateFloatAsState(
        targetValue = if (isPlaying) 1.0f else 0.94f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "player_play_scale"
    )

    // Player remains strictly dark & immersive over artwork even in Light Mode (Apple Music style)
    AuroraBackground(
        palette = auroraPalette,
        isPlaying = isPlaying,
        isPlayerVisible = true,
        modifier = modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(StaveBackgroundDark.copy(alpha = 0.25f))
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .then(contentScrollModifier)
                .padding(bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. Minimal Top Drag Handle (36x4.dp visual in 48.dp touch target)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Chiudi player",
                        onClick = onBackClick
                    )
                    .semantics {
                        contentDescription = "Chiudi player"
                        role = Role.Button
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.30f))
                )
            }

            // 2. Hero Artwork (24.dp horizontal padding, 12.dp radius, spring scale in graphicsLayer)
            val artworkContainerModifier = if (isCompactScreen) {
                Modifier
                    .padding(horizontal = 24.dp)
                    .sizeIn(minWidth = 160.dp, minHeight = 160.dp, maxHeight = 250.dp)
                    .aspectRatio(1f)
            } else {
                Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .aspectRatio(1f)
            }

            PlayerArtworkHero(
                track = track,
                isPlaying = isPlaying,
                onAlbumClick = onAlbumClick,
                onSeekRelative = onSeekRelative,
                onLikeToggle = onLikeToggle,
                onPreviousClick = onPreviousClick,
                onNextClick = onNextClick,
                modifier = artworkContainerModifier
            )

            Spacer(modifier = Modifier.height(16.dp))

            // 3. Metadata (Title marquee + Clickable Artist) + Like & More (32.dp visual in 48.dp touch target)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = if (isCompactScreen) 20.sp else 22.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .staveMarquee(
                                leadingEdge = 12.dp,
                                trailingEdge = 12.dp,
                                initialDelayMillis = 4500
                            )
                    )
                    Box(
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Apri profilo artista",
                                onClick = onArtistClick
                            )
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Artista: ${track.artist}"
                            },
                        contentAlignment = Alignment.TopStart
                    ) {
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White.copy(alpha = 0.60f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }

                HeartLikeButton(
                    isLiked = isLiked,
                    onLikeToggle = onLikeToggle,
                    iconSize = 24.dp,
                    likedColor = Color.White,
                    unlikedColor = Color.White.copy(alpha = 0.60f),
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(48.dp)
                )

                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onMoreClick()
                    },
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(48.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreHoriz,
                            contentDescription = "Altre opzioni",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // 4. Seekbar + Tabular Timestamps + Dynamic Quality Badge
            PlayerProgressBar(
                progressFlow = progressFlow,
                duration = track.durationSeconds,
                onSeek = onSeek,
                qualityBadgeLabel = qualityBadgeLabel,
                onQualityBadgeClick = onQualityBadgeClick,
                modifier = Modifier.padding(horizontal = 24.dp)
            )

            Spacer(modifier = Modifier.height(4.dp))

            // 5. Centered Transport Row (Prev 34.dp · Play/Pause 48.dp naked · Next 34.dp, gap = 40.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(40.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onPreviousClick,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.SkipPrevious,
                        contentDescription = "Precedente",
                        tint = Color.White,
                        modifier = Modifier.size(34.dp)
                    )
                }

                IconButton(
                    onClick = onPlayPauseClick,
                    modifier = Modifier
                        .size(64.dp)
                        .graphicsLayer {
                            scaleX = playButtonScale
                            scaleY = playButtonScale
                        }
                ) {
                    if (isBuffering && !isPlaying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(32.dp),
                            color = Color.White,
                            strokeWidth = 3.dp
                        )
                    } else {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pausa" else "Riproduci",
                            tint = Color.White,
                            modifier = Modifier.size(48.dp)
                        )
                    }
                }

                IconButton(
                    onClick = onNextClick,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.SkipNext,
                        contentDescription = "Successivo",
                        tint = Color.White,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 6. Bottom Utility Bar (Testi · EQ DSP · Cast/DLNA · Coda)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                PlayerUtilityIconButton(
                    icon = Icons.Default.FormatQuote,
                    contentDescription = "Testi",
                    isActive = hasSyncedLyrics,
                    onClick = onLyricsClick
                )

                PlayerUtilityIconButton(
                    icon = Icons.Default.GraphicEq,
                    contentDescription = "Equalizzatore DSP",
                    isActive = isEqualizerEnabled,
                    onClick = onEqualizerClick
                )

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (isDlnaCasting) Color.White.copy(alpha = 0.14f) else Color.Transparent
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    castButtonContent()
                }

                PlayerUtilityIconButton(
                    icon = Icons.AutoMirrored.Filled.QueueMusic,
                    contentDescription = "Coda di riproduzione",
                    isActive = false,
                    onClick = onQueueClick
                )
            }
        }
    }
}

@Composable
private fun PlayerUtilityIconButton(
    icon: ImageVector,
    contentDescription: String,
    isActive: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (isActive) Color.White.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (isActive) Color.White else Color.White.copy(alpha = 0.65f),
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun PlayerArtworkHero(
    track: Track,
    isPlaying: Boolean,
    onAlbumClick: () -> Unit,
    onSeekRelative: (Int) -> Unit,
    onLikeToggle: () -> Unit,
    onPreviousClick: () -> Unit,
    onNextClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val artSwipeThresholdPx = with(density) { 72.dp.toPx() }

    var seekOverlayText by remember { mutableStateOf<String?>(null) }
    var showSeekOverlay by remember { mutableStateOf(false) }
    var showHeartBurst by remember { mutableStateOf(false) }
    var artDragOffset by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(showSeekOverlay) {
        if (showSeekOverlay) {
            delay(800L)
            showSeekOverlay = false
        }
    }

    LaunchedEffect(showHeartBurst) {
        if (showHeartBurst) {
            delay(800L)
            showHeartBurst = false
        }
    }

    val animatedArtDragOffset by animateFloatAsState(
        targetValue = artDragOffset,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "art_drag_anim"
    )

    val albumScale by animateFloatAsState(
        targetValue = if (isPlaying) 1.0f else 0.88f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "album_scale"
    )

    AnimatedContent(
        targetState = track,
        contentKey = { it.id },
        transitionSpec = {
            fadeIn(animationSpec = tween(260)) togetherWith fadeOut(animationSpec = tween(260))
        },
        label = "album_art_transition",
        modifier = modifier
    ) { animatedTrack ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(animatedTrack.id) {
                    detectTapGestures(
                        onTap = { onAlbumClick() },
                        onDoubleTap = { offset ->
                            val width = size.width
                            if (offset.x < width * 0.35f) {
                                onSeekRelative(-10)
                                seekOverlayText = "-10s"
                                showSeekOverlay = true
                            } else if (offset.x > width * 0.65f) {
                                onSeekRelative(10)
                                seekOverlayText = "+10s"
                                showSeekOverlay = true
                            } else {
                                onLikeToggle()
                                showHeartBurst = true
                            }
                        }
                    )
                }
                .pointerInput(animatedTrack.id) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (artDragOffset < -artSwipeThresholdPx) {
                                onNextClick()
                            } else if (artDragOffset > artSwipeThresholdPx) {
                                onPreviousClick()
                            }
                            artDragOffset = 0f
                        },
                        onDragCancel = { artDragOffset = 0f },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            artDragOffset = (artDragOffset + dragAmount).coerceIn(
                                -artSwipeThresholdPx * 2f,
                                artSwipeThresholdPx * 2f
                            )
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            val coverShape = RoundedCornerShape(12.dp)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = albumScale
                        scaleY = albumScale
                        translationX = animatedArtDragOffset * 0.6f
                    }
                    .shadow(
                        elevation = if (isPlaying) 20.dp else 8.dp,
                        shape = coverShape,
                        ambientColor = Color.Black.copy(alpha = 0.60f),
                        spotColor = Color.Black.copy(alpha = 0.75f)
                    )
                    .clip(coverShape)
                    .background(StaveSurfaceSmokeDark)
                    .border(StaveHairline.Width, Color.White.copy(alpha = 0.12f), coverShape),
                contentAlignment = Alignment.Center
            ) {
                val highResUrl = animatedTrack.highResCoverUrl
                if (highResUrl.isNotBlank()) {
                    val imageRequest = remember(context, highResUrl) {
                        ImageRequest.Builder(context)
                            .data(highResUrl)
                            .size(900, 900)
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = animatedTrack.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.30f),
                        modifier = Modifier.size(64.dp)
                    )
                }
            }

            AnimatedVisibility(
                visible = showSeekOverlay,
                enter = fadeIn(tween(150)) + scaleIn(initialScale = 0.85f),
                exit = fadeOut(tween(200)) + scaleOut(targetScale = 1.05f)
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Black.copy(alpha = 0.80f),
                    border = androidx.compose.foundation.BorderStroke(StaveHairline.Width, Color.White.copy(alpha = 0.25f))
                ) {
                    Text(
                        text = seekOverlayText.orEmpty(),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }

            AnimatedVisibility(
                visible = showHeartBurst,
                enter = fadeIn(tween(150)) + scaleIn(initialScale = 0.5f),
                exit = fadeOut(tween(300)) + scaleOut(targetScale = 1.35f)
            ) {
                Icon(
                    imageVector = Icons.Default.Favorite,
                    contentDescription = "Like",
                    tint = Color.White,
                    modifier = Modifier.size(72.dp)
                )
            }
        }
    }
}

@Composable
private fun PlayerEqualizerDialog(
    show: Boolean,
    onDismiss: () -> Unit,
    equalizerViewModel: EqualizerViewModel
) {
    if (!show) return
    val equalizerState by equalizerViewModel.equalizerState.collectAsStateWithLifecycle()
    EqualizerDialog(
        state = equalizerState,
        onToggleEnable = equalizerViewModel::toggleEqualizer,
        onSelectPreset = equalizerViewModel::selectPreset,
        onBandGainChange = equalizerViewModel::setBandGain,
        onBassBoostChange = equalizerViewModel::setBassBoost,
        onVirtualizerChange = equalizerViewModel::setVirtualizer,
        onResetToFlat = equalizerViewModel::resetToFlat,
        onDismissRequest = onDismiss
    )
}

@Composable
fun PlayerSidePanel(
    track: Track,
    viewModel: MusicViewModel,
    modifier: Modifier = Modifier
) {
    val lyricsState by viewModel.lyricsState.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    var selectedTab by remember { mutableIntStateOf(0) }

    LaunchedEffect(track.id) {
        viewModel.loadLyrics(track, false)
    }

    PlayerSidePanelContent(
        track = track,
        lyricsState = lyricsState,
        progressFlow = viewModel.playbackProgress,
        queue = queue,
        isPlaying = isPlaying,
        selectedTab = selectedTab,
        onSelectTab = { selectedTab = it },
        onSeekTo = { viewModel.seekTo(it) },
        onPlayTrack = { viewModel.playTrack(it) },
        modifier = modifier
    )
}

@Composable
internal fun PlayerSidePanelContent(
    track: Track,
    lyricsState: LyricsUiState,
    progressFlow: StateFlow<Int>,
    queue: List<Track>,
    isPlaying: Boolean,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    onSeekTo: (Int) -> Unit,
    onPlayTrack: (Track) -> Unit,
    modifier: Modifier = Modifier
) {
    // PlayerScreen stays permanently dark; force dark Stave tokens so smokeGlass(),
    // StaveTrackRow (queue tab), and TabRow divider never flip white-on-white in Light Mode.
    CompositionLocalProvider(LocalStaveColors provides DarkStaveExtendedColors) {
        Column(
            modifier = modifier
                .fillMaxHeight()
                .smokeGlass(cornerRadiusDp = 18.dp, isFloating = false, elevation = 0.dp)
                .padding(16.dp)
        ) {
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.Transparent,
                contentColor = Color.White,
                divider = { StaveHairlineDivider() },
                indicator = { tabPositions ->
                    if (selectedTab < tabPositions.size) {
                        TabRowDefaults.SecondaryIndicator(
                            Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                            color = Color.White
                        )
                    }
                }
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { onSelectTab(0) },
                    text = {
                        Text(
                            text = "TESTO LIVE",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selectedTab == 0) Color.White else Color.White.copy(alpha = 0.55f)
                        )
                    }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { onSelectTab(1) },
                    text = {
                        Text(
                            text = "CODA (${queue.size})",
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = if (selectedTab == 1) Color.White else Color.White.copy(alpha = 0.55f)
                        )
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            when (selectedTab) {
                0 -> {
                    PlayerSidePanelLiveLyricsTab(
                        trackId = track.id,
                        lyricsState = lyricsState,
                        progressFlow = progressFlow,
                        onSeekTo = onSeekTo
                    )
                }

                1 -> {
                    if (queue.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("La coda è vuota", color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodyLarge)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            itemsIndexed(
                                items = queue,
                                key = { index, item -> "queue_${item.id}_$index" },
                                contentType = { _, _ -> "player_queue_track" }
                            ) { index, qTrack ->
                                val isCurrent = qTrack.id == track.id
                                StaveTrackRow(
                                    title = qTrack.title,
                                    subtitle = qTrack.artist,
                                    leading = TrackRowLeading.Artwork(qTrack.displayCoverUrl),
                                    isCurrent = isCurrent,
                                    isPlaying = isCurrent && isPlaying,
                                    onClick = { onPlayTrack(qTrack) },
                                    showDivider = index < queue.lastIndex
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerSidePanelLiveLyricsTab(
    trackId: String,
    lyricsState: LyricsUiState,
    progressFlow: StateFlow<Int>,
    onSeekTo: (Int) -> Unit
) {
    val progressSec by progressFlow.collectAsStateWithLifecycle()
    val progressMs = progressSec * 1000L
    val lines = remember(lyricsState.trackId, lyricsState.lines, trackId) {
        if (lyricsState.trackId == trackId) lyricsState.lines else emptyList()
    }

    if (lyricsState.isLoading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(32.dp))
        }
    } else if (lines.isEmpty()) {
        val emptyLabel = if (lyricsState.isInstrumental) {
            "Brano strumentale"
        } else {
            "Nessun testo disponibile"
        }
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(emptyLabel, color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.bodyLarge)
        }
    } else {
        val listState = rememberLazyListState()
        val activeIndex = remember(lines, progressMs) {
            lines.indexOfLast { it.actualTimestampMs <= progressMs }.coerceAtLeast(0)
        }

        LaunchedEffect(activeIndex) {
            if (activeIndex in lines.indices) {
                listState.animateScrollToItem((activeIndex - 2).coerceAtLeast(0))
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            itemsIndexed(
                items = lines,
                key = { index, line -> "lyric_${line.actualTimestampMs}_$index" },
                contentType = { _, _ -> "player_lyric_line" }
            ) { index, line ->
                val isActive = index == activeIndex
                Text(
                    text = line.text,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = if (isActive) 20.sp else 17.sp,
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium
                    ),
                    color = if (isActive) Color.White else Color.White.copy(alpha = 0.35f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onSeekTo((line.actualTimestampMs / 1000).toInt())
                        }
                        .padding(vertical = 4.dp)
                )
            }
        }
    }
}

// ==========================================
// Dark & Light Previews (Player stays dark & immersive in both themes)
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
internal fun PlayerScreenPreview() {
    val sampleTrack = Track(
        id = "preview_track",
        title = "Midnight Telemetry (Extended Studio Mix)",
        artist = "Monolith Ensemble",
        album = "Obsidian Sessions",
        durationSeconds = 242
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        PlayerScreenContent(
            track = sampleTrack,
            auroraPalette = AuroraPalette.Default,
            progressFlow = MutableStateFlow(94),
            isPlaying = true,
            isBuffering = false,
            isLiked = true,
            hasSyncedLyrics = true,
            isEqualizerEnabled = true,
            isDlnaCasting = false,
            qualityBadgeLabel = audioQualityBadgeLabel(AudioQuality.LOSSLESS),
            isCompactScreen = false,
            onBackClick = {},
            onArtistClick = {},
            onAlbumClick = {},
            onLikeToggle = {},
            onMoreClick = {},
            onQualityBadgeClick = {},
            onSeek = {},
            onSeekRelative = {},
            onPreviousClick = {},
            onPlayPauseClick = {},
            onNextClick = {},
            onLyricsClick = {},
            onEqualizerClick = {},
            onQueueClick = {},
            castButtonContent = {
                Icon(
                    imageVector = Icons.Default.Devices,
                    contentDescription = "DLNA Cast",
                    tint = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.size(22.dp)
                )
            }
        )
    }
}

@Preview(
    name = "Dark",
    showBackground = true,
    widthDp = 390,
    heightDp = 640,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Light",
    showBackground = true,
    widthDp = 390,
    heightDp = 640,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun PlayerSidePanelPreview() {
    val sampleTrack = Track(
        id = "preview_track",
        title = "Midnight Telemetry",
        artist = "Monolith Ensemble",
        album = "Obsidian Sessions",
        durationSeconds = 242
    )
    val sampleLyrics = LyricsUiState(
        trackId = sampleTrack.id,
        isSynced = true,
        lines = listOf(
            LyricLine(timestampMs = 0L, text = "Luci ferme sul vetro scuro"),
            LyricLine(timestampMs = 15_000L, text = "Segnale pulito nella notte"),
            LyricLine(timestampMs = 30_000L, text = "Ogni nota rimane sospesa")
        )
    )
    val sampleQueue = listOf(
        sampleTrack,
        Track(id = "q2", title = "Concrete & Glass", artist = "Klangwerk", durationSeconds = 198)
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(StaveBackgroundDark)
                .padding(16.dp)
        ) {
            PlayerSidePanelContent(
                track = sampleTrack,
                lyricsState = sampleLyrics,
                progressFlow = MutableStateFlow(16),
                queue = sampleQueue,
                isPlaying = true,
                selectedTab = 0,
                onSelectTab = {},
                onSeekTo = {},
                onPlayTrack = {}
            )
        }
    }
}
