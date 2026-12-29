package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.ui.components.SoundwaveBarIndicator
import com.stavemusic.player.ui.components.StaveBottomSheet
import com.stavemusic.player.ui.components.StaveSheetActionRow
import com.stavemusic.player.ui.components.StaveSheetHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass
import java.util.UUID
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

internal data class QueueUiItem(
    val key: String,
    val track: Track
)

private data class QueueSheetAction(
    val icon: ImageVector,
    val label: String,
    val isSelected: Boolean = false,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(
    currentTrack: Track?,
    queue: List<Track>,
    likedTrackIds: Set<String>,
    onCloseClick: () -> Unit,
    onTrackSelect: (Track) -> Unit,
    onLikeToggle: (Track) -> Unit,
    onRemoveFromQueue: (String) -> Unit = {},
    onClearQueue: () -> Unit = {},
    onReorder: (fromUpcomingIndex: Int, toUpcomingIndex: Int) -> Unit = { _, _ -> },
    onPlayNext: (Track) -> Unit = {},
    onAppendTrack: (Track) -> Unit = {},
    onBatchPlayNext: (Set<String>) -> Unit = {},
    onBatchMoveToBottom: (Set<String>) -> Unit = {},
    onBatchRemove: (Set<String>) -> Unit = {},
    isPlaying: Boolean = true,
    isShuffle: Boolean = false,
    repeatMode: Int = 0,
    isAutoplayEnabled: Boolean = true,
    onToggleShuffle: () -> Unit = {},
    onToggleRepeat: () -> Unit = {},
    onToggleAutoplay: () -> Unit = {},
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val currentIndex = remember(queue, currentTrack?.id) {
        queue.indexOfFirst { it.id == currentTrack?.id }
    }
    val upcomingTracks = remember(queue, currentIndex) {
        if (currentIndex >= 0) queue.drop(currentIndex + 1) else queue
    }
    val lazyListState = rememberLazyListState()

    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedTrackIds by remember { mutableStateOf(emptySet<String>()) }
    var selectedActionTrack by remember { mutableStateOf<Track?>(null) }

    var localItems by remember {
        mutableStateOf(
            upcomingTracks.mapIndexed { idx, track ->
                QueueUiItem(key = "queue_${track.id}_init_$idx", track = track)
            }
        )
    }

    LaunchedEffect(upcomingTracks) {
        val currentLocalTracks = localItems.map { it.track }
        if (currentLocalTracks != upcomingTracks) {
            val availableKeys = localItems.groupBy { it.track.id }
                .mapValues { it.value.map { item -> item.key }.toMutableList() }
            localItems = upcomingTracks.map { track ->
                val keyList = availableKeys[track.id]
                val existingKey = if (!keyList.isNullOrEmpty()) {
                    keyList.removeAt(0)
                } else {
                    "queue_${track.id}_${UUID.randomUUID()}"
                }
                QueueUiItem(key = existingKey, track = track)
            }
        }
    }

    val reorderableLazyListState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val fromKey = from.key as? String ?: return@rememberReorderableLazyListState
        val toKey = to.key as? String ?: return@rememberReorderableLazyListState
        val fromUpcoming = localItems.indexOfFirst { it.key == fromKey }
        val toUpcoming = localItems.indexOfFirst { it.key == toKey }
        if (fromUpcoming in localItems.indices && toUpcoming in localItems.indices && fromUpcoming != toUpcoming) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            localItems = localItems.toMutableList().apply {
                add(toUpcoming, removeAt(fromUpcoming))
            }
            onReorder(fromUpcoming, toUpcoming)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        LazyColumn(
            state = lazyListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 112.dp)
        ) {
            // Header 0: Top Bar
            item(key = "header_top", contentType = "queue_top_bar") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isSelectionMode) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            StaveTopBarCircleButton(
                                icon = Icons.Default.Close,
                                contentDescription = "Annulla selezione",
                                onClick = {
                                    isSelectionMode = false
                                    selectedTrackIds = emptySet()
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (selectedTrackIds.isEmpty()) {
                                    "Seleziona brani"
                                } else {
                                    "${selectedTrackIds.size} selezionat${if (selectedTrackIds.size == 1) "o" else "i"}"
                                },
                                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                                color = colors.textHero,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        QueueHeaderTextPill(
                            label = if (selectedTrackIds.size == upcomingTracks.size) "Deseleziona" else "Tutti",
                            highlighted = true,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                selectedTrackIds = if (selectedTrackIds.size == upcomingTracks.size) {
                                    emptySet()
                                } else {
                                    upcomingTracks.map { it.id }.toSet()
                                }
                            }
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            StaveTopBarCircleButton(
                                icon = Icons.Default.Close,
                                contentDescription = "Chiudi",
                                onClick = onCloseClick
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "In coda",
                                style = MaterialTheme.typography.titleLarge,
                                color = colors.textHero,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (upcomingTracks.size > 1) {
                                QueueHeaderTextPill(
                                    label = "Modifica",
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        isSelectionMode = true
                                        selectedTrackIds = emptySet()
                                    }
                                )
                            }

                            if (upcomingTracks.isNotEmpty()) {
                                QueueHeaderTextPill(
                                    label = "Svuota",
                                    icon = Icons.Default.DeleteSweep,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onClearQueue()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Header 1 (conditional): Currently Playing Card
            if (currentTrack != null) {
                item(key = "header_now_playing", contentType = "queue_now_playing") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "IN RIPRODUZIONE",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .smokeGlass(cornerRadiusDp = 14.dp, isFloating = false, elevation = 0.dp)
                                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.surfaceSmokeElevated)
                                    .hairlineBorder(cornerRadiusDp = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                val cover = currentTrack.displayCoverUrl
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
                                        contentDescription = currentTrack.title,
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
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.50f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    SoundwaveBarIndicator(
                                        isPlaying = isPlaying,
                                        color = Color.White
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = currentTrack.title,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textHero,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = currentTrack.artist,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            val isLiked = currentTrack.id in likedTrackIds
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onLikeToggle(currentTrack)
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                    contentDescription = if (isLiked) "Rimuovi dai preferiti" else "Aggiungi ai preferiti",
                                    tint = if (isLiked) colors.accentPrimary else colors.textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Header 2: Playing Next + Shuffle / Repeat / Autoplay Controls
            item(key = "header_upcoming", contentType = "queue_upcoming_header") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "Prossimi brani",
                                style = MaterialTheme.typography.headlineSmall,
                                color = colors.textHero,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.surfaceSmokeElevated)
                                    .hairlineBorder(cornerRadiusDp = 8.dp)
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = upcomingTracks.size.toString(),
                                    style = TabularNumericStyle.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textSecondary
                                )
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            QueueModePillButton(
                                icon = Icons.Default.Shuffle,
                                contentDescription = if (isShuffle) "Disattiva riproduzione casuale" else "Attiva riproduzione casuale",
                                isActive = isShuffle,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleShuffle()
                                }
                            )
                            QueueModePillButton(
                                icon = if (repeatMode == 2) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                contentDescription = when (repeatMode) {
                                    1 -> "Ripeti coda attivo"
                                    2 -> "Ripeti brano attivo"
                                    else -> "Ripeti disattivato"
                                },
                                isActive = repeatMode != 0,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleRepeat()
                                }
                            )
                            QueueModePillButton(
                                icon = Icons.Default.AllInclusive,
                                contentDescription = if (isAutoplayEnabled) "Disattiva autoplay" else "Attiva autoplay",
                                isActive = isAutoplayEnabled,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleAutoplay()
                                }
                            )
                        }
                    }
                    StaveHairlineDivider()
                }
            }

            // Empty State
            if (upcomingTracks.isEmpty()) {
                item(key = "empty_queue_state", contentType = "queue_empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = null,
                            tint = colors.textTertiary,
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Coda vuota",
                            style = MaterialTheme.typography.titleLarge,
                            color = colors.textPrimary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Non ci sono altri brani in coda. Aggiungi un brano dalle opzioni o attiva l'Autoplay.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                // Reorderable + Swipeable Upcoming Track List
                itemsIndexed(
                    items = localItems,
                    key = { _, item -> item.key },
                    contentType = { _, _ -> "queue_track_item" }
                ) { index, item ->
                    val track = item.track
                    ReorderableItem(
                        state = reorderableLazyListState,
                        key = item.key
                    ) { isDragging ->
                        LaunchedEffect(isDragging) {
                            if (isDragging) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        }

                        val dismissState = rememberSwipeToDismissBoxState(
                            confirmValueChange = { dismissValue ->
                                when (dismissValue) {
                                    SwipeToDismissBoxValue.EndToStart -> {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onRemoveFromQueue(track.id)
                                        true
                                    }
                                    SwipeToDismissBoxValue.StartToEnd -> {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onPlayNext(track)
                                        false
                                    }
                                    SwipeToDismissBoxValue.Settled -> false
                                }
                            },
                            positionalThreshold = { totalDistance -> totalDistance * 0.35f }
                        )

                        SwipeToDismissBox(
                            state = dismissState,
                            enableDismissFromStartToEnd = !isSelectionMode,
                            enableDismissFromEndToStart = !isSelectionMode,
                            gesturesEnabled = !isDragging && !isSelectionMode,
                            backgroundContent = {
                                val direction = dismissState.dismissDirection
                                val isEndToStart = direction == SwipeToDismissBoxValue.EndToStart
                                val isStartToEnd = direction == SwipeToDismissBoxValue.StartToEnd

                                val backgroundColor by animateColorAsState(
                                    targetValue = when {
                                        isEndToStart -> colors.destructive
                                        isStartToEnd -> colors.surfaceSmokeElevated
                                        else -> Color.Transparent
                                    },
                                    label = "queue_swipe_bg"
                                )

                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(backgroundColor)
                                        .then(
                                            if (isStartToEnd) Modifier.hairlineBorder(cornerRadiusDp = 0.dp, strong = true)
                                            else Modifier
                                        )
                                        .padding(horizontal = 20.dp),
                                    contentAlignment = if (isEndToStart) Alignment.CenterEnd else Alignment.CenterStart
                                ) {
                                    if (isEndToStart) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                text = "Rimuovi",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                                color = Color.White
                                            )
                                            Icon(
                                                imageVector = Icons.Default.DeleteOutline,
                                                contentDescription = "Rimuovi dalla coda",
                                                tint = Color.White,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    } else if (isStartToEnd) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                                contentDescription = "Riproduci subito dopo",
                                                tint = colors.textPrimary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = "Riproduci subito dopo",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                                color = colors.textPrimary
                                            )
                                        }
                                    }
                                }
                            },
                            content = {
                                val rowBg = if (isDragging) colors.surfaceSmokeElevated else colors.background
                                if (isSelectionMode) {
                                    QueueSelectionRow(
                                        track = track,
                                        isSelected = track.id in selectedTrackIds,
                                        showDivider = index < localItems.lastIndex,
                                        onToggle = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            selectedTrackIds = if (track.id in selectedTrackIds) {
                                                selectedTrackIds - track.id
                                            } else {
                                                selectedTrackIds + track.id
                                            }
                                        },
                                        modifier = Modifier.background(rowBg)
                                    )
                                } else {
                                    StaveTrackRow(
                                        title = track.title,
                                        subtitle = track.artist,
                                        leading = TrackRowLeading.Artwork(track.displayCoverUrl),
                                        isCurrent = false,
                                        isPlaying = false,
                                        onClick = { onTrackSelect(track) },
                                        onMoreClick = { selectedActionTrack = track },
                                        showDivider = index < localItems.lastIndex,
                                        dragHandleModifier = Modifier.draggableHandle(
                                            onDragStarted = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                                            onDragStopped = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                                        ),
                                        modifier = Modifier.background(rowBg)
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        // Floating Batch Action Bar in Selection Mode
        AnimatedVisibility(
            visible = isSelectionMode && selectedTrackIds.isNotEmpty(),
            enter = slideInVertically(initialOffsetY = { it * 2 }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it * 2 }) + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 20.dp, start = 16.dp, end = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .smokeGlass(cornerRadiusDp = 24.dp, isFloating = true)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                QueueBatchActionButton(
                    icon = Icons.Default.VerticalAlignTop,
                    label = "In cima",
                    isDestructive = false,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onBatchPlayNext(selectedTrackIds)
                        isSelectionMode = false
                        selectedTrackIds = emptySet()
                    }
                )
                QueueBatchActionButton(
                    icon = Icons.Default.VerticalAlignBottom,
                    label = "In fondo",
                    isDestructive = false,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onBatchMoveToBottom(selectedTrackIds)
                        isSelectionMode = false
                        selectedTrackIds = emptySet()
                    }
                )
                QueueBatchActionButton(
                    icon = Icons.Default.DeleteOutline,
                    label = "Rimuovi",
                    isDestructive = true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onBatchRemove(selectedTrackIds)
                        isSelectionMode = false
                        selectedTrackIds = emptySet()
                    }
                )
            }
        }
    }

    val actionTrack = selectedActionTrack
    if (actionTrack != null) {
        val isLiked = actionTrack.id in likedTrackIds
        val actions = listOf(
            QueueSheetAction(
                icon = Icons.Default.PlayArrow,
                label = "Riproduci subito",
                onClick = { onTrackSelect(actionTrack) }
            ),
            QueueSheetAction(
                icon = Icons.Default.VerticalAlignTop,
                label = "Riproduci subito dopo",
                onClick = { onPlayNext(actionTrack) }
            ),
            QueueSheetAction(
                icon = Icons.Default.VerticalAlignBottom,
                label = "Accoda alla fine",
                onClick = { onBatchMoveToBottom(setOf(actionTrack.id)) }
            ),
            QueueSheetAction(
                icon = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                label = if (isLiked) "Rimuovi dai preferiti" else "Aggiungi ai preferiti",
                isSelected = isLiked,
                onClick = { onLikeToggle(actionTrack) }
            ),
            QueueSheetAction(
                icon = Icons.Default.DeleteOutline,
                label = "Rimuovi dalla coda",
                isDestructive = true,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onRemoveFromQueue(actionTrack.id)
                }
            )
        )

        StaveBottomSheet(
            onDismissRequest = { selectedActionTrack = null },
            header = StaveSheetHeader(
                title = actionTrack.title,
                subtitle = actionTrack.artist,
                coverUrl = actionTrack.displayCoverUrl
            )
        ) {
            actions.forEachIndexed { index, spec ->
                StaveSheetActionRow(
                    icon = spec.icon,
                    label = spec.label,
                    isSelected = spec.isSelected,
                    isDestructive = spec.isDestructive,
                    showDivider = index < actions.lastIndex,
                    onClick = {
                        selectedActionTrack = null
                        spec.onClick()
                    }
                )
            }
        }
    }
}

@Composable
private fun QueueModePillButton(
    icon: ImageVector,
    contentDescription: String,
    isActive: Boolean,
    onClick: () -> Unit
) {
    val colors = StaveTheme.colors
    val pillModifier = if (isActive) {
        Modifier
            .size(width = 42.dp, height = 34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.accentPrimary)
    } else {
        Modifier
            .size(width = 42.dp, height = 34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceSmokeElevated)
            .hairlineBorder(cornerRadiusDp = 10.dp)
    }
    val tint = if (isActive) colors.onAccentPrimary else colors.textPrimary

    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .semantics {
                this.selected = isActive
                this.contentDescription = contentDescription
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = pillModifier,
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun QueueHeaderTextPill(
    label: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    highlighted: Boolean = false
) {
    val colors = StaveTheme.colors
    val innerModifier = if (highlighted) {
        Modifier
            .heightIn(min = 34.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(colors.accentPrimary)
    } else {
        Modifier
            .heightIn(min = 34.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(colors.surfaceSmokeElevated)
            .hairlineBorder(cornerRadiusDp = 999.dp)
    }
    val fg = if (highlighted) colors.onAccentPrimary else colors.textPrimary

    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = innerModifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun QueueSelectionRow(
    track: Track,
    isSelected: Boolean,
    showDivider: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(onClick = onToggle)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                    contentDescription = if (isSelected) "Deseleziona" else "Seleziona",
                    tint = if (isSelected) colors.accentPrimary else colors.textTertiary,
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.surfaceSmokeElevated)
                    .hairlineBorder(cornerRadiusDp = 6.dp),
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

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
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
        }
        if (showDivider) {
            StaveHairlineDivider(startIndent = 120.dp)
        }
    }
}

@Composable
private fun QueueBatchActionButton(
    icon: ImageVector,
    label: String,
    isDestructive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    val bg = if (isDestructive) colors.destructive.copy(alpha = 0.16f) else colors.surfaceSmokeElevated
    val fg = if (isDestructive) colors.destructive else colors.textPrimary

    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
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
internal fun QueueScreenPreview() {
    val current = Track(id = "q0", title = "Midnight Telemetry", artist = "Monolith Ensemble")
    val upcoming = listOf(
        Track(id = "q1", title = "Concrete & Glass", artist = "Klangwerk"),
        Track(id = "q2", title = "Silver Horizon", artist = "Vespera"),
        Track(id = "q3", title = "Static Drift", artist = "Lukas Lind"),
        Track(id = "q4", title = "Whiteout", artist = "Monolith Ensemble"),
        Track(id = "q5", title = "Low Frequency Horizon", artist = "Monolith Ensemble")
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        QueueScreen(
            currentTrack = current,
            queue = listOf(current) + upcoming,
            likedTrackIds = setOf("q0", "q2"),
            isPlaying = true,
            isShuffle = true,
            repeatMode = 0,
            isAutoplayEnabled = true,
            onCloseClick = {},
            onTrackSelect = {},
            onLikeToggle = {}
        )
    }
}

@Preview(
    name = "Compact13xDark",
    showBackground = true,
    widthDp = 360,
    heightDp = 800,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Compact13xLight",
    showBackground = true,
    widthDp = 360,
    heightDp = 800,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun QueueScreenCompact13xPreview() {
    QueueScreenPreview()
}
