package com.stavemusic.player.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.hairlineBorder

/**
 * Optional metadata header displayed at the top of [StaveBottomSheet].
 */
data class StaveSheetHeader(
    val title: String,
    val subtitle: String = "",
    val coverUrl: String? = null
)

/**
 * Monochrome Apple Music-inspired Modal Bottom Sheet replacing M3 DropdownMenus and picker AlertDialogs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StaveBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    header: StaveSheetHeader? = null,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = StaveTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = colors.surfaceSmoke,
        contentColor = colors.textPrimary,
        scrimColor = colors.scrim,
        dragHandle = null,
        modifier = modifier
    ) {
        StaveBottomSheetContent(
            header = header,
            scrollable = scrollable,
            content = content
        )
    }
}

/**
 * Inner sheet surface layout exposed separately for static Compose previews and embedded sheets.
 */
@Composable
fun StaveBottomSheetContent(
    modifier: Modifier = Modifier,
    header: StaveSheetHeader? = null,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = StaveTheme.colors
    val topEdgeColor = colors.hairlineStrong
    val sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val maxSheetHeight = (LocalConfiguration.current.screenHeightDp * 0.90f).dp

    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = maxSheetHeight)
            .clip(sheetShape)
            .background(colors.surfaceSmoke)
            .drawBehind {
                val strokePx = StaveHairline.Width.toPx()
                drawLine(
                    color = topEdgeColor,
                    start = Offset(0f, strokePx / 2f),
                    end = Offset(size.width, strokePx / 2f),
                    strokeWidth = strokePx
                )
            }
            .navigationBarsPadding()
            .padding(bottom = 16.dp)
    ) {
        // Drag handle
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(colors.textTertiary.copy(alpha = 0.55f))
            )
        }

        if (header != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (header.coverUrl != null) {
                    val context = LocalContext.current
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.surfaceSmokeElevated)
                            .hairlineBorder(cornerRadiusDp = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (header.coverUrl.isNotBlank()) {
                            val imageRequest = remember(context, header.coverUrl) {
                                ImageRequest.Builder(context)
                                    .data(header.coverUrl)
                                    .size(128, 128)
                                    .crossfade(true)
                                    .build()
                            }
                            AsyncImage(
                                model = imageRequest,
                                contentDescription = header.title,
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
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = header.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (header.subtitle.isNotBlank()) {
                        Text(
                            text = header.subtitle,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            StaveHairlineDivider()
        }

        if (scrollable) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                content = content
            )
        } else {
            content()
        }
    }
}

/**
 * Full-width 52.dp action row inside [StaveBottomSheet].
 */
@Composable
fun StaveSheetActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    isSelected: Boolean = false,
    isDestructive: Boolean = false,
    showDivider: Boolean = true
) {
    val colors = StaveTheme.colors
    val contentColor = when {
        isDestructive -> colors.destructive
        isSelected -> colors.accentPrimary
        else -> colors.textPrimary
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        fontFeatureSettings = "tnum"
                    ),
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (isSelected) {
                Spacer(modifier = Modifier.width(12.dp))
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = "Selezionato",
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        if (showDivider) {
            StaveHairlineDivider(startIndent = 52.dp)
        }
    }
}

private data class TrackSheetActionSpec(
    val icon: ImageVector,
    val label: String,
    val isSelected: Boolean = false,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit
)

/**
 * Shared Apple Music-inspired action sheet for track context menus across Home, Album, Playlist, and Artist screens.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StaveTrackActionSheet(
    track: Track,
    isLiked: Boolean,
    onDismissRequest: () -> Unit,
    onLikeToggle: () -> Unit,
    onPlayNext: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    onAddToPartyQueue: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    removeFromPlaylistLabel: String? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onRemoveDownload: (() -> Unit)? = null
) {
    val subtitle = buildString {
        append(track.artist)
        if (track.album.isNotBlank() && !track.album.equals(track.artist, ignoreCase = true)) {
            append(" · ")
            append(track.album)
        }
    }

    val actions = buildList {
        add(
            TrackSheetActionSpec(
                icon = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                label = if (isLiked) "Rimuovi dai preferiti" else "Aggiungi ai preferiti",
                isSelected = isLiked,
                onClick = onLikeToggle
            )
        )
        if (onPlayNext != null) {
            add(
                TrackSheetActionSpec(
                    icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                    label = "Riproduci come prossimo",
                    onClick = onPlayNext
                )
            )
        }
        if (onAddToQueue != null) {
            add(
                TrackSheetActionSpec(
                    icon = Icons.AutoMirrored.Filled.QueueMusic,
                    label = "Aggiungi alla coda",
                    onClick = onAddToQueue
                )
            )
        }
        if (onAddToPartyQueue != null) {
            add(
                TrackSheetActionSpec(
                    icon = Icons.Default.Groups,
                    label = "Aggiungi al Party",
                    onClick = onAddToPartyQueue
                )
            )
        }
        if (onAddToPlaylist != null) {
            add(
                TrackSheetActionSpec(
                    icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                    label = "Aggiungi a playlist",
                    onClick = onAddToPlaylist
                )
            )
        }
        if (onRemoveFromPlaylist != null) {
            add(
                TrackSheetActionSpec(
                    icon = Icons.Default.DeleteOutline,
                    label = removeFromPlaylistLabel ?: "Rimuovi da questa playlist",
                    isDestructive = true,
                    onClick = onRemoveFromPlaylist
                )
            )
        }
        if (onRemoveDownload != null) {
            add(
                TrackSheetActionSpec(
                    icon = Icons.Default.DeleteOutline,
                    label = "Elimina dai download",
                    isDestructive = true,
                    onClick = onRemoveDownload
                )
            )
        }
    }

    StaveBottomSheet(
        onDismissRequest = onDismissRequest,
        header = StaveSheetHeader(
            title = track.title,
            subtitle = subtitle,
            coverUrl = track.displayCoverUrl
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
                    onDismissRequest()
                    spec.onClick()
                }
            )
        }
    }
}

/**
 * Text confirmation dialog using Stave Obsidian Monolith hairline card & dual buttons.
 */
@Composable
fun StaveDialog(
    onDismissRequest: () -> Unit,
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    dismissLabel: String = "Annulla",
    onDismiss: () -> Unit = onDismissRequest,
    isDestructive: Boolean = false,
    confirmEnabled: Boolean = true,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false)
) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        StaveDialogCard(
            title = title,
            confirmLabel = confirmLabel,
            onConfirm = onConfirm,
            dismissLabel = dismissLabel,
            onDismiss = onDismiss,
            isDestructive = isDestructive,
            confirmEnabled = confirmEnabled,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 480.dp)
                .imePadding()
                .padding(vertical = 16.dp)
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = StaveTheme.colors.textSecondary
            )
        }
    }
}

/**
 * Custom content dialog overload (kept separate from text overload to avoid nullable @Composable lambda).
 */
@Composable
fun StaveDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    dismissLabel: String = "Annulla",
    onDismiss: () -> Unit = onDismissRequest,
    isDestructive: Boolean = false,
    confirmEnabled: Boolean = true,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false),
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        StaveDialogCard(
            title = title,
            confirmLabel = confirmLabel,
            onConfirm = onConfirm,
            dismissLabel = dismissLabel,
            onDismiss = onDismiss,
            isDestructive = isDestructive,
            confirmEnabled = confirmEnabled,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 480.dp)
                .imePadding()
                .padding(vertical = 16.dp),
            content = content
        )
    }
}

@Composable
fun StaveDialogCard(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    dismissLabel: String = "Annulla",
    onDismiss: () -> Unit = {},
    isDestructive: Boolean = false,
    confirmEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = StaveTheme.colors
    val shape = RoundedCornerShape(20.dp)
    val confirmBg = if (isDestructive) colors.destructive else colors.accentPrimary
    val confirmFg = if (isDestructive) Color.White else colors.onAccentPrimary
    val secondaryBg = colors.surfaceSmokeElevated
    val maxDialogHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).dp

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = maxDialogHeight),
        shape = shape,
        color = colors.surfaceSmoke,
        border = BorderStroke(StaveHairline.Width, colors.hairlineStrong)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary
            )
            Spacer(modifier = Modifier.height(12.dp))
            content()
            Spacer(modifier = Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = secondaryBg,
                        contentColor = colors.textPrimary
                    ),
                    border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Text(
                        text = dismissLabel,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Button(
                    onClick = onConfirm,
                    enabled = confirmEnabled,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = confirmBg,
                        contentColor = confirmFg,
                        disabledContainerColor = colors.disabledContainer,
                        disabledContentColor = colors.disabledContent
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Text(
                        text = confirmLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Custom-layout modal dialog container matching Stave Obsidian Monolith Smoke Glass & 0.5.dp hairline.
 */
@Composable
fun StaveModalDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false),
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        StaveModalDialogSurface(
            modifier = modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 560.dp)
                .imePadding()
                .padding(vertical = 16.dp),
            content = content
        )
    }
}

/**
 * Inner surface container for custom-footer Stave modals (also used directly in static previews).
 */
@Composable
fun StaveModalDialogSurface(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = StaveTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceSmoke,
        border = BorderStroke(StaveHairline.Width, colors.hairlineStrong)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            content = content
        )
    }
}

/**
 * Monochrome Apple Music-inspired segmented tab control inside a Smoke Glass track.
 */
@Composable
fun StaveSegmentedTabs(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    val trackShape = RoundedCornerShape(12.dp)
    val pillShape = RoundedCornerShape(9.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(trackShape)
            .background(colors.surfaceSmokeLow)
            .hairlineBorder(cornerRadiusDp = 12.dp)
            .selectableGroup()
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(pillShape)
                    .background(if (selected) colors.accentPrimary else Color.Transparent)
                    .selectable(
                        selected = selected,
                        role = Role.Tab,
                        onClick = { onSelect(index) }
                    )
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                    ),
                    color = if (selected) colors.onAccentPrimary else colors.textSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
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
internal fun StaveBottomSheetPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(top = 16.dp)
        ) {
            StaveBottomSheetContent(
                header = StaveSheetHeader(
                    title = "Midnight Telemetry",
                    subtitle = "Monolith Ensemble · Obsidian Sessions",
                    coverUrl = ""
                )
            ) {
                StaveSheetActionRow(
                    icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                    label = "Aggiungi a playlist",
                    onClick = {},
                    isSelected = true
                )
                StaveSheetActionRow(
                    icon = Icons.AutoMirrored.Filled.QueueMusic,
                    label = "Aggiungi alla coda",
                    onClick = {}
                )
                StaveSheetActionRow(
                    icon = Icons.Default.Album,
                    label = "Mostra album",
                    onClick = {}
                )
                StaveSheetActionRow(
                    icon = Icons.Default.DeleteOutline,
                    label = "Elimina dai download",
                    onClick = {},
                    isDestructive = true,
                    showDivider = false
                )
            }
        }
    }
}

@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
internal fun StaveDialogPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(16.dp)
        ) {
            StaveDialogCard(
                title = "Pulisci Smart Cache",
                confirmLabel = "Pulisci",
                onConfirm = {},
                dismissLabel = "Annulla",
                onDismiss = {},
                isDestructive = true
            ) {
                Text(
                    text = "Vuoi liberare lo spazio occupato dalla cache audio locale?",
                    style = MaterialTheme.typography.bodyLarge,
                    color = StaveTheme.colors.textSecondary
                )
            }
        }
    }
}

@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
internal fun StaveDialogDisabledPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(16.dp)
        ) {
            StaveDialogCard(
                title = "Crea nuova playlist",
                confirmLabel = "Crea",
                onConfirm = {},
                dismissLabel = "Annulla",
                onDismiss = {},
                confirmEnabled = false
            ) {
                Text(
                    text = "Inserisci un titolo per abilitare la creazione della playlist.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = StaveTheme.colors.textSecondary
                )
            }
        }
    }
}

@Preview(
    name = "Dark 360dp 1.3x",
    showBackground = true,
    widthDp = 360,
    heightDp = 600,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Light 360dp 1.3x",
    showBackground = true,
    widthDp = 360,
    heightDp = 600,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun StaveBottomSheetLongPreview() {
    val rows = listOf(
        Icons.AutoMirrored.Filled.PlaylistAdd to "Aggiungi a playlist",
        Icons.AutoMirrored.Filled.QueueMusic to "Aggiungi alla coda",
        Icons.AutoMirrored.Filled.PlaylistPlay to "Riproduci come prossimo",
        Icons.Default.Album to "Mostra album",
        Icons.Default.FavoriteBorder to "Aggiungi ai preferiti",
        Icons.Default.Groups to "Avvia radio dal brano",
        Icons.Default.Check to "Qualità audio: Lossless",
        Icons.Default.Favorite to "Timer di spegnimento",
        Icons.Default.DeleteOutline to "Elimina dai download"
    )
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(StaveTheme.colors.background),
            contentAlignment = Alignment.BottomCenter
        ) {
            StaveBottomSheetContent(
                header = StaveSheetHeader(
                    title = "Midnight Telemetry",
                    subtitle = "Monolith Ensemble · Obsidian Sessions",
                    coverUrl = ""
                )
            ) {
                rows.forEachIndexed { index, (icon, label) ->
                    StaveSheetActionRow(
                        icon = icon,
                        label = label,
                        isDestructive = index == rows.lastIndex,
                        showDivider = index < rows.lastIndex,
                        onClick = {}
                    )
                }
            }
        }
    }
}
