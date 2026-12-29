package com.stavemusic.player.ui.screens

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.lyrics.LyricsUiState
import com.stavemusic.player.model.LyricLine
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.ui.components.AuroraBackground
import com.stavemusic.player.ui.components.LyricsLoadingSkeleton
import com.stavemusic.player.ui.components.StaveBottomSheet
import com.stavemusic.player.ui.components.StaveIcon
import com.stavemusic.player.ui.components.StaveModalDialog
import com.stavemusic.player.ui.components.StaveSheetActionRow
import com.stavemusic.player.ui.components.StaveSheetHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.theme.AuroraPalette
import com.stavemusic.player.ui.theme.DarkStaveExtendedColors
import com.stavemusic.player.ui.util.formatItalianCount
import com.stavemusic.player.ui.theme.LocalStaveColors
import com.stavemusic.player.ui.theme.Satoshi
import com.stavemusic.player.ui.theme.StaveBackgroundDark
import com.stavemusic.player.ui.theme.StaveDestructiveDark
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineStrongDark
import com.stavemusic.player.ui.theme.StaveSurfaceSmokeDark
import com.stavemusic.player.ui.theme.StaveSurfaceSmokeLowDark
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.util.PaletteManager
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val PREFS_NAME = "stave_prefs"
private const val OFFSET_KEY_PREFIX = "lyrics_offset_"
private const val FONT_SCALE_KEY = "lyrics_font_scale"

private data class LyricsOptionItem(
    val icon: ImageVector,
    val label: String,
    val isSelected: Boolean = false,
    val onClick: () -> Unit
)

@Composable
fun LyricsScreen(
    track: Track,
    progressFlow: StateFlow<Int>,
    progressMsFlow: StateFlow<Long>? = null,
    state: LyricsUiState,
    isPlaying: Boolean = true,
    onLoad: (Track, Boolean) -> Unit,
    onSeek: (Int) -> Unit,
    onSeekMs: ((Long) -> Unit)? = null,
    onCloseClick: () -> Unit,
    onArtistClick: () -> Unit = {},
    onPlayPause: (() -> Unit)? = null,
    onPreviousClick: (() -> Unit)? = null,
    onNextClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val prefsWriteMutex = remember { Mutex() }
    val pendingOffsets = remember { ConcurrentHashMap<String, Long>() }
    val latestFontScale = remember { AtomicInteger(0) }
    val hasUserUpdatedFontScale = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    var manualOffsetMs by remember(track.id) { mutableLongStateOf(0L) }
    var fontScaleIndex by remember(appContext) { mutableIntStateOf(0) }

    var auroraPalette by remember(track.displayCoverUrl) { mutableStateOf(AuroraPalette.Default) }
    LaunchedEffect(track.displayCoverUrl) {
        if (track.displayCoverUrl.isNotBlank()) {
            auroraPalette = PaletteManager.getAuroraPalette(context, track.displayCoverUrl)
        }
    }

    LaunchedEffect(appContext) {
        val loadedScale = withContext(Dispatchers.IO) {
            runCatching {
                appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getInt(FONT_SCALE_KEY, 0)
            }.getOrDefault(0)
        }
        if (!hasUserUpdatedFontScale.get()) {
            latestFontScale.set(loadedScale)
            fontScaleIndex = loadedScale
        }
    }

    LaunchedEffect(track.id, appContext) {
        onLoad(track, false)
        val loadedOffset = withContext(Dispatchers.IO) {
            runCatching {
                appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getLong("$OFFSET_KEY_PREFIX${track.id}", 0L)
            }.getOrDefault(0L)
        }
        manualOffsetMs = pendingOffsets[track.id] ?: loadedOffset
    }

    LyricsScreenContent(
        track = track,
        progressFlow = progressFlow,
        progressMsFlow = progressMsFlow,
        state = state,
        auroraPalette = auroraPalette,
        isPlaying = isPlaying,
        manualOffsetMs = manualOffsetMs,
        fontScaleIndex = fontScaleIndex,
        onUpdateOffset = { newOffset ->
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            val clamped = newOffset.coerceIn(-10000L, 10000L)
            val targetTrackId = track.id
            manualOffsetMs = clamped
            pendingOffsets[targetTrackId] = clamped
            coroutineScope.launch(Dispatchers.IO) {
                prefsWriteMutex.withLock {
                    val latest = pendingOffsets[targetTrackId] ?: return@withLock
                    runCatching {
                        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit()
                            .putLong("$OFFSET_KEY_PREFIX$targetTrackId", latest)
                            .apply()
                    }
                }
            }
        },
        onCycleFontScale = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            val next = (fontScaleIndex + 1) % 3
            hasUserUpdatedFontScale.set(true)
            fontScaleIndex = next
            latestFontScale.set(next)
            coroutineScope.launch(Dispatchers.IO) {
                prefsWriteMutex.withLock {
                    runCatching {
                        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit()
                            .putInt(FONT_SCALE_KEY, latestFontScale.get())
                            .apply()
                    }
                }
            }
        },
        onRetryLoad = { onLoad(track, true) },
        onSeek = onSeek,
        onSeekMs = onSeekMs,
        onCloseClick = onCloseClick,
        onArtistClick = onArtistClick,
        onPlayPause = onPlayPause,
        onPreviousClick = onPreviousClick,
        onNextClick = onNextClick
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsScreenContent(
    track: Track,
    progressFlow: StateFlow<Int>,
    progressMsFlow: StateFlow<Long>?,
    state: LyricsUiState,
    auroraPalette: AuroraPalette,
    isPlaying: Boolean,
    manualOffsetMs: Long,
    fontScaleIndex: Int,
    onUpdateOffset: (Long) -> Unit,
    onCycleFontScale: () -> Unit,
    onRetryLoad: () -> Unit,
    onSeek: (Int) -> Unit,
    onSeekMs: ((Long) -> Unit)?,
    onCloseClick: () -> Unit,
    onArtistClick: () -> Unit,
    onPlayPause: (() -> Unit)? = null,
    onPreviousClick: (() -> Unit)? = null,
    onNextClick: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val isCurrentTrackState = state.trackId == track.id
    val lyrics = if (isCurrentTrackState) state.lines else emptyList()
    val isSynced = isCurrentTrackState && state.isSynced

    val fontScale = when (fontScaleIndex) {
        1 -> 1.15f
        2 -> 1.30f
        else -> 1.00f
    }

    var isSharingMode by remember(track.id) { mutableStateOf(false) }
    var isFocusKaraokeMode by remember(track.id) { mutableStateOf(false) }
    var showCalibrationBar by remember { mutableStateOf(false) }
    var showOptionsSheet by remember { mutableStateOf(false) }
    val selectedLineIndices = remember(track.id) { mutableStateListOf<Int>() }
    var showPreviewDialog by remember { mutableStateOf(false) }

    // Immersive dark surface with AuroraBackground (drawWithCache) & dark readability scrim — no live blur
    AuroraBackground(
        palette = auroraPalette,
        isPlaying = isPlaying,
        isPlayerVisible = true,
        modifier = Modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(StaveBackgroundDark.copy(alpha = 0.45f))
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // 1. Compact Editorial Top Bar (Mini Cover, Title, Clickable Artist, Overflow & Close)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 0.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(StaveHairline.Width, Color.White.copy(alpha = 0.16f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    val cover = track.displayCoverUrl
                    if (cover.isNotBlank()) {
                        val imageRequest = remember(context, cover) {
                            ImageRequest.Builder(context)
                                .data(cover)
                                .size(120, 120)
                                .crossfade(true)
                                .build()
                        }
                        AsyncImage(
                            model = imageRequest,
                            contentDescription = track.title,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.MusicNote,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.55f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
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
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.65f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    val modeStatus = when {
                        isSharingMode -> "Seleziona versi (${selectedLineIndices.size}/4)"
                        isFocusKaraokeMode -> "Modalità Focus Karaoke"
                        isSynced && manualOffsetMs != 0L -> {
                            val sign = if (manualOffsetMs > 0) "+" else ""
                            "Offset $sign${manualOffsetMs}ms"
                        }
                        else -> ""
                    }
                    if (modeStatus.isNotBlank()) {
                        Text(
                            text = modeStatus,
                            style = TabularNumericStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                            color = Color.White.copy(alpha = 0.85f),
                            maxLines = 1
                        )
                    }
                }

                if (isSynced || lyrics.isNotEmpty()) {
                    StaveTopBarCircleButton(
                        icon = Icons.Filled.MoreHoriz,
                        contentDescription = "Opzioni testo",
                        onImageOverlay = true,
                        onClick = { showOptionsSheet = true }
                    )
                }

                StaveTopBarCircleButton(
                    icon = Icons.Default.Close,
                    contentDescription = "Chiudi",
                    onImageOverlay = true,
                    onClick = onCloseClick
                )
            }

            // 2. Expandable Sync Calibration Bar (Monochrome)
            AnimatedVisibility(visible = showCalibrationBar && isSynced && !isFocusKaraokeMode) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(StaveSurfaceSmokeDark.copy(alpha = 0.92f))
                        .border(StaveHairline.Width, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Calibrazione sincronia",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White
                        )
                        Text(
                            text = if (manualOffsetMs == 0L) {
                                "0.00s"
                            } else {
                                val sign = if (manualOffsetMs > 0) "+" else ""
                                "$sign${String.format(Locale.US, "%.2f", manualOffsetMs / 1000f)}s"
                            },
                            style = TabularNumericStyle.copy(fontWeight = FontWeight.Bold),
                            color = Color.White
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SyncOffsetPill(
                            label = "-0.5s",
                            accessibilityLabel = "Anticipa testo di 0,5 secondi",
                            onClick = { onUpdateOffset(manualOffsetMs - 500L) },
                            modifier = Modifier.weight(1f)
                        )
                        SyncOffsetPill(
                            label = "-0.25s",
                            accessibilityLabel = "Anticipa testo di 0,25 secondi",
                            onClick = { onUpdateOffset(manualOffsetMs - 250L) },
                            modifier = Modifier.weight(1f)
                        )
                        SyncOffsetPill(
                            label = "Reset",
                            accessibilityLabel = "Ripristina sincronizzazione testo",
                            isDestructive = true,
                            onClick = { onUpdateOffset(0L) },
                            modifier = Modifier.weight(1f)
                        )
                        SyncOffsetPill(
                            label = "+0.25s",
                            accessibilityLabel = "Ritarda testo di 0,25 secondi",
                            onClick = { onUpdateOffset(manualOffsetMs + 250L) },
                            modifier = Modifier.weight(1f)
                        )
                        SyncOffsetPill(
                            label = "+0.5s",
                            accessibilityLabel = "Ritarda testo di 0,5 secondi",
                            onClick = { onUpdateOffset(manualOffsetMs + 500L) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // 3. Main Content Stage
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when {
                    !isCurrentTrackState || state.isLoading -> {
                        CompositionLocalProvider(LocalStaveColors provides DarkStaveExtendedColors) {
                            LyricsLoadingSkeleton(modifier = Modifier.fillMaxSize())
                        }
                    }

                    state.errorMessage != null -> {
                        LyricsEmptyState(
                            message = "Impossibile recuperare il testo",
                            subtitle = state.errorMessage,
                            actionLabel = "Riprova",
                            onAction = onRetryLoad
                        )
                    }

                    state.isInstrumental -> {
                        LyricsEmptyState(
                            message = "Questo brano è strumentale",
                            subtitle = "Goditi la musica senza interruzioni vocali."
                        )
                    }

                    lyrics.isEmpty() -> {
                        LyricsEmptyState(
                            message = "Testo non disponibile",
                            subtitle = "Non abbiamo ancora trovato le parole per \"${track.title}\". Puoi riprovare tra poco.",
                            actionLabel = "Cerca di nuovo",
                            onAction = onRetryLoad
                        )
                    }

                    isFocusKaraokeMode -> {
                        FocusKaraokeView(
                            lyrics = lyrics,
                            isSynced = isSynced,
                            progressFlow = progressFlow,
                            progressMsFlow = progressMsFlow,
                            manualOffsetMs = manualOffsetMs,
                            fontScale = fontScale,
                            onSeek = onSeek,
                            onSeekMs = onSeekMs
                        )
                    }

                    else -> {
                        Box(modifier = Modifier.fillMaxSize()) {
                            LyricsList(
                                lyrics = lyrics,
                                isSynced = isSynced,
                                progressFlow = progressFlow,
                                progressMsFlow = progressMsFlow,
                                manualOffsetMs = manualOffsetMs,
                                isSharingMode = isSharingMode,
                                selectedIndices = selectedLineIndices,
                                fontScale = fontScale,
                                onToggleSelection = { index ->
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (index in selectedLineIndices) {
                                        selectedLineIndices.remove(index)
                                    } else if (selectedLineIndices.size < 4) {
                                        selectedLineIndices.add(index)
                                    }
                                },
                                onSeek = onSeek,
                                onSeekMs = onSeekMs
                            )

                            androidx.compose.animation.AnimatedVisibility(
                                visible = isSharingMode && selectedLineIndices.isNotEmpty(),
                                enter = slideInVertically { it } + fadeIn(),
                                exit = slideOutVertically { it } + fadeOut(),
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(horizontal = 20.dp, vertical = 16.dp)
                            ) {
                                Button(
                                    onClick = { showPreviewDialog = true },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.White,
                                        contentColor = StaveBackgroundDark
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Condividi ${formatItalianCount(selectedLineIndices.size, "verso", "versi")}",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontFeatureSettings = "tnum"
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. Minimal Floating Playback Controls at Bottom
            if (!isSharingMode && onPlayPause != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(36.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onPreviousClick != null) {
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onPreviousClick()
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipPrevious,
                                contentDescription = "Precedente",
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onPlayPause()
                        },
                        modifier = Modifier.size(56.dp)
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pausa" else "Riproduci",
                            tint = Color.White,
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    if (onNextClick != null) {
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onNextClick()
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipNext,
                                contentDescription = "Successivo",
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    // Lyrics Options Sheet
    if (showOptionsSheet) {
        val scaleLabel = when (fontScaleIndex) {
            1 -> "Dimensione testo: Grande"
            2 -> "Dimensione testo: Molto grande"
            else -> "Dimensione testo: Normale"
        }
        val options = buildList {
            if (isSynced && !isSharingMode) {
                add(
                    LyricsOptionItem(
                        icon = if (isFocusKaraokeMode) Icons.Default.FullscreenExit else Icons.Default.Mic,
                        label = if (isFocusKaraokeMode) "Torna all'elenco testi" else "Modalità Focus Karaoke",
                        isSelected = isFocusKaraokeMode,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            isFocusKaraokeMode = !isFocusKaraokeMode
                        }
                    )
                )
            }
            add(
                LyricsOptionItem(
                    icon = Icons.Default.FormatSize,
                    label = scaleLabel,
                    isSelected = fontScaleIndex > 0,
                    onClick = onCycleFontScale
                )
            )
            if (isSynced && !isSharingMode && !isFocusKaraokeMode) {
                add(
                    LyricsOptionItem(
                        icon = Icons.Default.Tune,
                        label = if (showCalibrationBar) "Nascondi calibrazione sincronia" else "Calibra sincronizzazione",
                        isSelected = showCalibrationBar || manualOffsetMs != 0L,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showCalibrationBar = !showCalibrationBar
                        }
                    )
                )
            }
            if (lyrics.isNotEmpty() && !isFocusKaraokeMode) {
                add(
                    LyricsOptionItem(
                        icon = Icons.Default.Share,
                        label = if (isSharingMode) "Esci da selezione quote" else "Condividi versi selezionati",
                        isSelected = isSharingMode,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            isSharingMode = !isSharingMode
                            if (!isSharingMode) selectedLineIndices.clear()
                        }
                    )
                )
            }
        }

        StaveBottomSheet(
            onDismissRequest = { showOptionsSheet = false },
            header = StaveSheetHeader(
                title = "Opzioni testo",
                subtitle = track.title,
                coverUrl = track.displayCoverUrl
            )
        ) {
            options.forEachIndexed { index, item ->
                StaveSheetActionRow(
                    icon = item.icon,
                    label = item.label,
                    isSelected = item.isSelected,
                    showDivider = index < options.lastIndex,
                    onClick = {
                        showOptionsSheet = false
                        item.onClick()
                    }
                )
            }
        }
    }

    if (showPreviewDialog) {
        StaveQuoteCardDialog(
            track = track,
            selectedLines = selectedLineIndices.sorted().mapNotNull { lyrics.getOrNull(it)?.text },
            auroraPalette = auroraPalette,
            onDismiss = { showPreviewDialog = false }
        )
    }
}

@Composable
private fun SyncOffsetPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accessibilityLabel: String = label,
    isDestructive: Boolean = false
) {
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityLabel
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .padding(horizontal = 4.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = TabularNumericStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                color = if (isDestructive) StaveDestructiveDark else Color.White,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun LyricsList(
    lyrics: List<LyricLine>,
    isSynced: Boolean,
    progressFlow: StateFlow<Int>,
    progressMsFlow: StateFlow<Long>? = null,
    manualOffsetMs: Long = 0L,
    isSharingMode: Boolean = false,
    selectedIndices: List<Int> = emptyList(),
    fontScale: Float = 1.0f,
    onToggleSelection: (Int) -> Unit = {},
    onSeek: (Int) -> Unit,
    onSeekMs: ((Long) -> Unit)? = null,
) {
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val progressSecondsState = progressFlow.collectAsStateWithLifecycle()
    val fallbackMsFlow = remember { MutableStateFlow(-1L) }
    val progressMsCollectedState = (progressMsFlow ?: fallbackMsFlow).collectAsStateWithLifecycle()

    val activeIndex by remember(lyrics, isSynced, manualOffsetMs) {
        derivedStateOf {
            val progressSeconds = progressSecondsState.value
            val progressMsCollected = progressMsCollectedState.value
            val currentRawMs = if (progressMsCollected >= 0L) progressMsCollected else progressSeconds * 1000L
            val effectiveSyncMs = currentRawMs + manualOffsetMs + 100L

            if (isSynced && lyrics.isNotEmpty()) {
                var lo = 0
                var hi = lyrics.size - 1
                var result = -1
                while (lo <= hi) {
                    val mid = (lo + hi) / 2
                    if (effectiveSyncMs >= lyrics[mid].actualTimestampMs) {
                        result = mid
                        lo = mid + 1
                    } else {
                        hi = mid - 1
                    }
                }
                result
            } else {
                -1
            }
        }
    }

    var userIsFreeScrolling by remember { mutableStateOf(false) }
    val isUserDraggingState = listState.interactionSource.collectIsDraggedAsState()

    LaunchedEffect(listState) {
        snapshotFlow { isUserDraggingState.value to listState.isScrollInProgress }
            .distinctUntilChanged()
            .collectLatest { (dragging, scrolling) ->
                if (dragging) {
                    userIsFreeScrolling = true
                } else if (userIsFreeScrolling && !scrolling) {
                    delay(8000L)
                    userIsFreeScrolling = false
                }
            }
    }

    LaunchedEffect(activeIndex, isSynced, isSharingMode, userIsFreeScrolling) {
        if (isSynced && !isSharingMode && !userIsFreeScrolling && activeIndex in lyrics.indices) {
            val viewportHeight = listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset
            val targetOffsetPx = if (viewportHeight > 0) -(viewportHeight * 0.28f).toInt() else -180
            listState.animateScrollToItem(index = activeIndex, scrollOffset = targetOffsetPx)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithCache {
                    val fadeBrush = Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.07f to Color.Black,
                        0.92f to Color.Black,
                        1.0f to Color.Transparent
                    )
                    onDrawWithContent {
                        drawContent()
                        drawRect(
                            brush = fadeBrush,
                            blendMode = BlendMode.DstIn
                        )
                    }
                }
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 24.dp,
                    end = 24.dp,
                    top = 36.dp,
                    bottom = if (isSharingMode) 120.dp else 140.dp
                ),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                itemsIndexed(
                    items = lyrics,
                    key = { index, line -> "${line.actualTimestampMs}_$index" },
                    contentType = { _, _ -> "lyric_line" }
                ) { index, line ->
                    val isActive = isSynced && index == activeIndex
                    val isSelected = index in selectedIndices

                    LyricLineItem(
                        line = line,
                        isSynced = isSynced,
                        isActive = isActive,
                        isSelected = isSelected,
                        isSharingMode = isSharingMode,
                        manualOffsetMs = manualOffsetMs,
                        fontScale = fontScale,
                        onToggleSelection = { onToggleSelection(index) },
                        onSeek = { pos ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            userIsFreeScrolling = false
                            onSeek(pos)
                        },
                        onSeekMs = { posMs ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            userIsFreeScrolling = false
                            onSeekMs?.invoke(posMs)
                        }
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = isSynced && userIsFreeScrolling && activeIndex in lyrics.indices && !isSharingMode,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp),
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 }
        ) {
            Surface(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    userIsFreeScrolling = false
                    coroutineScope.launch {
                        val viewportHeight = listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset
                        val targetOffsetPx = if (viewportHeight > 0) -(viewportHeight * 0.28f).toInt() else -180
                        listState.animateScrollToItem(index = activeIndex, scrollOffset = targetOffsetPx)
                    }
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { role = Role.Button },
                shape = RoundedCornerShape(999.dp),
                color = StaveSurfaceSmokeDark.copy(alpha = 0.94f),
                border = BorderStroke(StaveHairline.Width, Color.White.copy(alpha = 0.18f)),
                shadowElevation = 8.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Navigation,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Torna al sincrono",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = Color.White
                        )
                        val activeLineText = lyrics.getOrNull(activeIndex)?.text
                        if (!activeLineText.isNullOrBlank()) {
                            Text(
                                text = activeLineText,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.60f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 200.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricLineItem(
    line: LyricLine,
    isSynced: Boolean,
    isActive: Boolean,
    isSelected: Boolean,
    isSharingMode: Boolean,
    manualOffsetMs: Long,
    fontScale: Float,
    onToggleSelection: () -> Unit,
    onSeek: (Int) -> Unit,
    onSeekMs: ((Long) -> Unit)?
) {
    // Active verse = 100% white alpha, inactive verses = 30% white alpha
    val targetAlpha = when {
        isSharingMode && isSelected -> 1.00f
        isSharingMode -> 0.55f
        !isSynced -> 0.92f
        isActive -> 1.00f
        else -> 0.30f
    }

    val animatedAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "lineAlpha"
    )

    val targetScale = if (isActive && !isSharingMode) 1.03f else 1.0f
    val animatedScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
        label = "lineScale"
    )

    val selectionBg by animateColorAsState(
        targetValue = if (isSharingMode && isSelected) Color.White.copy(alpha = 0.12f) else Color.Transparent,
        animationSpec = tween(200),
        label = "selectionBg"
    )

    val selectionBorder by animateColorAsState(
        targetValue = if (isSharingMode && isSelected) Color.White.copy(alpha = 0.36f) else Color.Transparent,
        animationSpec = tween(200),
        label = "selectionBorder"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = animatedAlpha
                scaleX = animatedScale
                scaleY = animatedScale
                transformOrigin = TransformOrigin(0f, 0.5f)
            }
            .clip(RoundedCornerShape(12.dp))
            .background(selectionBg)
            .border(StaveHairline.Width, selectionBorder, RoundedCornerShape(12.dp))
            .then(
                when {
                    isSharingMode -> Modifier
                        .heightIn(min = 48.dp)
                        .clickable(
                            role = Role.Checkbox,
                            onClickLabel = if (isSelected) "Deseleziona verso" else "Seleziona verso",
                            onClick = onToggleSelection
                        )
                        .semantics { selected = isSelected }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                    isSynced -> Modifier
                        .heightIn(min = 48.dp)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "Vai a questo verso"
                        ) {
                            val targetMs = (line.actualTimestampMs - manualOffsetMs).coerceAtLeast(0L)
                            if (onSeekMs != null) {
                                onSeekMs(targetMs)
                            } else {
                                onSeek((targetMs / 1000L).toInt())
                            }
                        }
                        .padding(vertical = 4.dp)
                    else -> Modifier.padding(vertical = 4.dp)
                }
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isSharingMode) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) Color.White else Color.Transparent)
                    .border(
                        StaveHairline.Width,
                        if (isSelected) Color.White else Color.White.copy(alpha = 0.45f),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = StaveBackgroundDark,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
        }

        Text(
            text = line.text.ifBlank { "—" },
            color = Color.White,
            textAlign = TextAlign.Start,
            style = TextStyle(
                fontFamily = Satoshi,
                fontSize = 26.sp * fontScale,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
                lineHeight = 34.sp * fontScale
            )
        )
    }
}

@Composable
private fun FocusKaraokeView(
    lyrics: List<LyricLine>,
    isSynced: Boolean,
    progressFlow: StateFlow<Int>,
    progressMsFlow: StateFlow<Long>? = null,
    manualOffsetMs: Long = 0L,
    fontScale: Float = 1.0f,
    onSeek: (Int) -> Unit,
    onSeekMs: ((Long) -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    val progressSecondsState = progressFlow.collectAsStateWithLifecycle()
    val fallbackMsFlow = remember { MutableStateFlow(-1L) }
    val progressMsCollectedState = (progressMsFlow ?: fallbackMsFlow).collectAsStateWithLifecycle()

    val activeIndex by remember(lyrics, isSynced, manualOffsetMs) {
        derivedStateOf {
            val progressSeconds = progressSecondsState.value
            val progressMsCollected = progressMsCollectedState.value
            val currentRawMs = if (progressMsCollected >= 0L) progressMsCollected else progressSeconds * 1000L
            val effectiveSyncMs = currentRawMs + manualOffsetMs + 100L

            if (isSynced && lyrics.isNotEmpty()) {
                var lo = 0
                var hi = lyrics.size - 1
                var result = 0
                while (lo <= hi) {
                    val mid = (lo + hi) / 2
                    if (effectiveSyncMs >= lyrics[mid].actualTimestampMs) {
                        result = mid
                        lo = mid + 1
                    } else {
                        hi = mid - 1
                    }
                }
                result
            } else {
                0
            }
        }
    }

    val prevLine = lyrics.getOrNull(activeIndex - 1)
    val activeLine = lyrics.getOrNull(activeIndex) ?: lyrics.firstOrNull()
    val nextLine = lyrics.getOrNull(activeIndex + 1)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            if (prevLine != null) {
                Text(
                    text = prevLine.text.ifBlank { "—" },
                    style = TextStyle(
                        fontFamily = Satoshi,
                        fontSize = 20.sp * fontScale,
                        fontWeight = FontWeight.Bold,
                        color = Color.White.copy(alpha = 0.30f),
                        lineHeight = 28.sp * fontScale
                    ),
                    modifier = Modifier.clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val targetMs = (prevLine.actualTimestampMs - manualOffsetMs).coerceAtLeast(0L)
                        onSeekMs?.invoke(targetMs) ?: onSeek((targetMs / 1000L).toInt())
                    }
                )
            }

            Text(
                text = activeLine?.text?.ifBlank { "—" } ?: "—",
                style = TextStyle(
                    fontFamily = Satoshi,
                    fontSize = 28.sp * fontScale,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    lineHeight = 36.sp * fontScale,
                    letterSpacing = (-0.5).sp
                )
            )

            if (nextLine != null) {
                Text(
                    text = nextLine.text.ifBlank { "—" },
                    style = TextStyle(
                        fontFamily = Satoshi,
                        fontSize = 20.sp * fontScale,
                        fontWeight = FontWeight.Bold,
                        color = Color.White.copy(alpha = 0.30f),
                        lineHeight = 28.sp * fontScale
                    ),
                    modifier = Modifier.clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val targetMs = (nextLine.actualTimestampMs - manualOffsetMs).coerceAtLeast(0L)
                        onSeekMs?.invoke(targetMs) ?: onSeek((targetMs / 1000L).toInt())
                    }
                )
            }
        }
    }
}

/**
 * Stave Lyric Quote Card Dialog for social sharing (Monochrome Obsidian Monolith).
 * Captures the card via graphicsLayer and compresses PNG asynchronously on Dispatchers.IO,
 * keeping only the 3 latest exports in cacheDir/lyrics_share.
 */
@Composable
private fun StaveQuoteCardDialog(
    track: Track,
    selectedLines: List<String>,
    auroraPalette: AuroraPalette,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val coroutineScope = rememberCoroutineScope()
    val graphicsContext = LocalGraphicsContext.current
    val graphicsLayer = remember(graphicsContext) { graphicsContext.createGraphicsLayer() }
    DisposableEffect(graphicsContext, graphicsLayer) {
        onDispose {
            graphicsContext.releaseGraphicsLayer(graphicsLayer)
        }
    }
    var isCapturing by remember { mutableStateOf(false) }

    val maxDialogHeight = (LocalConfiguration.current.screenHeightDp * 0.80f).dp
    CompositionLocalProvider(LocalStaveColors provides DarkStaveExtendedColors) {
        StaveModalDialog(onDismissRequest = onDismiss) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxDialogHeight)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Anteprima Stave Quote",
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White
                )

                Spacer(modifier = Modifier.height(16.dp))

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = StaveSurfaceSmokeLowDark,
                    border = BorderStroke(StaveHairline.Width, StaveHairlineStrongDark),
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawWithContent {
                            graphicsLayer.record {
                                this@drawWithContent.drawContent()
                            }
                            drawLayer(graphicsLayer)
                        }
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        auroraPalette.primary.copy(alpha = 0.30f),
                                        StaveBackgroundDark
                                    )
                                )
                            )
                            .padding(20.dp)
                    ) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color.White.copy(alpha = 0.10f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val cover = track.displayCoverUrl
                                        if (cover.isNotBlank()) {
                                            val request = remember(context, cover) {
                                                ImageRequest.Builder(context)
                                                    .data(cover)
                                                    .size(144, 144)
                                                    .crossfade(true)
                                                    .build()
                                            }
                                            AsyncImage(
                                                model = request,
                                                contentDescription = null,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Default.MusicNote,
                                                contentDescription = null,
                                                tint = Color.White.copy(alpha = 0.50f),
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = track.title,
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = track.artist,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Color.White.copy(alpha = 0.65f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                StaveIcon(size = 20.dp, tint = Color.White)
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            selectedLines.forEach { line ->
                                Text(
                                    text = line,
                                    style = TextStyle(
                                        fontFamily = Satoshi,
                                        fontSize = 18.sp,
                                        lineHeight = 25.sp,
                                        fontStyle = FontStyle.Italic,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    ),
                                    modifier = Modifier.padding(vertical = 3.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "stave",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White.copy(alpha = 0.75f)
                                )
                                Text(
                                    text = "LYRICS QUOTE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.45f)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            val shareText = "\"${selectedLines.joinToString("\n")}\"\n\n${track.title} - ${track.artist}\nAscolta su Stave"
                            clipboard.setText(AnnotatedString(shareText))
                            onDismiss()
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        border = BorderStroke(StaveHairline.Width, Color.White.copy(alpha = 0.20f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Copia", style = MaterialTheme.typography.labelLarge)
                    }

                    Button(
                        onClick = {
                            if (isCapturing) return@Button
                            isCapturing = true
                            coroutineScope.launch {
                                try {
                                    val imageBitmap = graphicsLayer.toImageBitmap()
                                    val bitmap = imageBitmap.asAndroidBitmap()
                                    val appContext = context.applicationContext

                                    val contentUri = withContext(Dispatchers.IO) {
                                        val cacheDir = File(appContext.cacheDir, "lyrics_share").apply { mkdirs() }
                                        val imageFile = File(cacheDir, "quote_${System.currentTimeMillis()}.png")

                                        // Eviction cache condivisione testi: conserva solo gli ultimi 3 export PNG
                                        cacheDir.listFiles()
                                            ?.filter { it.isFile && it.name.startsWith("quote_") && it.name.endsWith(".png") }
                                            ?.sortedByDescending { it.lastModified() }
                                            ?.drop(2)
                                            ?.forEach { stale -> runCatching { stale.delete() } }

                                        FileOutputStream(imageFile).use { out ->
                                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                                        }

                                        FileProvider.getUriForFile(
                                            appContext,
                                            "${appContext.packageName}.fileprovider",
                                            imageFile
                                        )
                                    }

                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "image/png"
                                        putExtra(Intent.EXTRA_STREAM, contentUri)
                                        putExtra(
                                            Intent.EXTRA_TEXT,
                                            "\"${selectedLines.joinToString("\n")}\"\n${track.title} - ${track.artist}\nAscolta su Stave"
                                        )
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "Condividi card brano"))
                                    onDismiss()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Throwable) {
                                    val shareText = "\"${selectedLines.joinToString("\n")}\"\n\n${track.title} - ${track.artist}\nAscolta su Stave"
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, shareText)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "Condividi testo brano"))
                                    onDismiss()
                                } finally {
                                    isCapturing = false
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = StaveBackgroundDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1.25f)
                            .height(48.dp)
                    ) {
                        if (isCapturing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = StaveBackgroundDark,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Condividi",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricsEmptyState(
    message: String,
    subtitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                textAlign = TextAlign.Center
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White.copy(alpha = 0.65f),
                    textAlign = TextAlign.Center
                )
            }
            if (actionLabel != null && onAction != null) {
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = onAction,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = StaveBackgroundDark
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.height(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }
        }
    }
}

// ==========================================
// Dark & Light Previews (Lyrics stays dark & immersive in both themes)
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
internal fun LyricsScreenPreview() {
    val sampleTrack = Track(
        id = "lyr_1",
        title = "Midnight Telemetry",
        artist = "Monolith Ensemble",
        album = "Obsidian Sessions"
    )
    val sampleLines = listOf(
        LyricLine(timestampMs = 5_000L, text = "Oltre i vetri neri scorre la città"),
        LyricLine(timestampMs = 12_000L, text = "Ogni segnale resta fermo nel silenzio"),
        LyricLine(timestampMs = 20_000L, text = "Camminiamo sul confine tra suono e pietra"),
        LyricLine(timestampMs = 29_000L, text = "Nel battito costante della notte chiara"),
        LyricLine(timestampMs = 38_000L, text = "Le frequenze basse disegnano l'orizzonte"),
        LyricLine(timestampMs = 46_000L, text = "Resta solo il peso dell'eco finale")
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        LyricsScreenContent(
            track = sampleTrack,
            progressFlow = MutableStateFlow(22),
            progressMsFlow = MutableStateFlow(22_000L),
            state = LyricsUiState(
                trackId = "lyr_1",
                lines = sampleLines,
                isSynced = true,
                isLoading = false
            ),
            auroraPalette = AuroraPalette.Default,
            isPlaying = true,
            manualOffsetMs = 0L,
            fontScaleIndex = 0,
            onUpdateOffset = {},
            onCycleFontScale = {},
            onRetryLoad = {},
            onSeek = {},
            onSeekMs = null,
            onCloseClick = {},
            onArtistClick = {},
            onPlayPause = {},
            onPreviousClick = {},
            onNextClick = {}
        )
    }
}
