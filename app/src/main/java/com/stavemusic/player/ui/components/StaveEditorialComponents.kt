package com.stavemusic.player.ui.components

import android.content.res.Configuration
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.TabularTrackNumberStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass

/**
 * Leading slot model for [StaveTrackRow].
 */
sealed interface TrackRowLeading {
    data class Artwork(val coverUrl: String) : TrackRowLeading
    data class TrackNumber(val number: Int, val isPopular: Boolean = false) : TrackRowLeading
}

/**
 * Editorial frameless album/playlist/artist card aligned with Stave Obsidian Monolith × Apple Music.
 * Zero outer container fill, zero overlay play badge, zero 1.dp box borders around text.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FramelessMediaCard(
    title: String,
    subtitle: String,
    coverUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cardWidth: Dp? = 160.dp,
    subtitleMaxLines: Int = 1,
    isCircularArtwork: Boolean = false,
    onLongClick: (() -> Unit)? = null
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val widthModifier = if (cardWidth != null) modifier.width(cardWidth) else modifier.fillMaxWidth()
    val artworkShape = if (isCircularArtwork) CircleShape else RoundedCornerShape(10.dp)
    val artworkCorner = if (isCircularArtwork) 999.dp else 10.dp
    val textAlign = if (isCircularArtwork) TextAlign.Center else TextAlign.Start
    val clickModifier = if (onLongClick != null) {
        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
    } else {
        Modifier.clickable(onClick = onClick)
    }

    Column(
        modifier = widthModifier
            .clip(RoundedCornerShape(10.dp))
            .then(clickModifier),
        horizontalAlignment = if (isCircularArtwork) Alignment.CenterHorizontally else Alignment.Start
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(artworkShape)
                .background(colors.surfaceSmokeLow)
                .hairlineBorder(cornerRadiusDp = artworkCorner),
            contentAlignment = Alignment.Center
        ) {
            if (coverUrl.isNotBlank()) {
                val imageRequest = remember(context, coverUrl) {
                    ImageRequest.Builder(context)
                        .data(coverUrl)
                        .size(360, 360)
                        .crossfade(true)
                        .build()
                }
                AsyncImage(
                    model = imageRequest,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    imageVector = if (isCircularArtwork) Icons.Default.Person else Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(32.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = colors.textPrimary,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )

        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = colors.textSecondary,
                textAlign = textAlign,
                maxLines = subtitleMaxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * Apple Music-inspired hairline track row with 48.dp minimum trailing touch target
 * and indented 0.5.dp divider. Supports both thumbnail artwork and numbered album track modes,
 * optional download badge, and optional drag-and-drop reorder handle.
 */
@Composable
fun StaveTrackRow(
    title: String,
    leading: TrackRowLeading,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    isPlaying: Boolean = false,
    onMoreClick: (() -> Unit)? = null,
    showDivider: Boolean = true,
    isCurrent: Boolean = isPlaying,
    isDownloaded: Boolean = false,
    dragHandleModifier: Modifier? = null
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val minHeight = if (leading is TrackRowLeading.Artwork) 56.dp else 52.dp
    val dividerIndent = if (leading is TrackRowLeading.Artwork) 76.dp else 56.dp
    val hasTrailing = onMoreClick != null || dragHandleModifier != null

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minHeight),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = minHeight)
                    .clickable(onClick = onClick)
                    .padding(
                        start = 16.dp,
                        end = if (hasTrailing) 8.dp else 16.dp,
                        top = 8.dp,
                        bottom = 8.dp
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (leading) {
                    is TrackRowLeading.Artwork -> {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.surfaceSmokeElevated)
                                .hairlineBorder(cornerRadiusDp = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (leading.coverUrl.isNotBlank()) {
                                val imageRequest = remember(context, leading.coverUrl) {
                                    ImageRequest.Builder(context)
                                        .data(leading.coverUrl)
                                        .size(144, 144)
                                        .crossfade(true)
                                        .build()
                                }
                                AsyncImage(
                                    model = imageRequest,
                                    contentDescription = title,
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
                            if (isCurrent) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.55f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    SoundwaveBarIndicator(
                                        isPlaying = isPlaying,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }

                    is TrackRowLeading.TrackNumber -> {
                        Box(
                            modifier = Modifier.width(28.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isCurrent) {
                                SoundwaveBarIndicator(
                                    isPlaying = isPlaying,
                                    color = colors.accentPrimary
                                )
                            } else {
                                Text(
                                    text = leading.number.toString(),
                                    style = TabularTrackNumberStyle,
                                    color = if (leading.isPopular) colors.textPrimary else colors.textSecondary
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (isCurrent) colors.accentPrimary else colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isDownloaded) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Default.DownloadDone,
                                contentDescription = "Scaricato",
                                tint = colors.textTertiary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (dragHandleModifier != null) {
                Box(
                    modifier = dragHandleModifier.size(48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.DragHandle,
                        contentDescription = "Trascina per riordinare",
                        tint = colors.textTertiary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (onMoreClick != null) {
                IconButton(
                    onClick = onMoreClick,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreHoriz,
                        contentDescription = "Altre opzioni",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (hasTrailing) {
                Spacer(modifier = Modifier.width(4.dp))
            }
        }

        if (showDivider) {
            StaveHairlineDivider(startIndent = dividerIndent)
        }
    }
}

/**
 * Twin 50/50 Play / Shuffle action bar replacing Spotify-style circular FABs on detail screens.
 */
@Composable
fun DualPlaybackCtaBar(
    onPlayClick: () -> Unit,
    onShuffleClick: () -> Unit,
    modifier: Modifier = Modifier,
    playLabel: String? = null,
    shuffleLabel: String = "Casuale",
    enabled: Boolean = true,
    isPlaying: Boolean = false
) {
    val colors = StaveTheme.colors
    val shape = RoundedCornerShape(12.dp)
    val secondaryContainer = if (colors.isDark) colors.surfaceSmokeElevated else colors.surfaceSmoke
    val effectivePlayLabel = playLabel ?: if (isPlaying) "Pausa" else "Riproduci"

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Button(
            onClick = onPlayClick,
            enabled = enabled,
            shape = shape,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = colors.onAccentPrimary,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = effectivePlayLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Button(
            onClick = onShuffleClick,
            enabled = enabled,
            shape = shape,
            colors = ButtonDefaults.buttonColors(
                containerColor = secondaryContainer,
                contentColor = colors.textPrimary,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent
            ),
            border = BorderStroke(StaveHairline.Width, colors.hairline),
            elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Shuffle,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = shuffleLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Editorial hero card (264.dp) inspired by Apple Music Top Picks.
 * Shows optional caption above and a unified 12.dp hairline-bordered artwork + compact Smoke footer.
 */
@Composable
fun TopPicksEditorialCard(
    title: String,
    subtitle: String,
    coverUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    caption: String = "",
    metadata: String = "",
    cardWidth: Dp = 264.dp
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val shape = RoundedCornerShape(12.dp)

    Column(modifier = modifier.width(cardWidth)) {
        if (caption.isNotBlank()) {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surfaceSmoke)
                .hairlineBorder(cornerRadiusDp = 12.dp)
                .clickable(onClick = onClick)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .background(colors.surfaceSmokeLow),
                contentAlignment = Alignment.Center
            ) {
                if (coverUrl.isNotBlank()) {
                    val imageRequest = remember(context, coverUrl) {
                        ImageRequest.Builder(context)
                            .data(coverUrl)
                            .size(540, 540)
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(40.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceSmoke)
                    .padding(12.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (metadata.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = metadata,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Editorial section header (22.sp Satoshi Bold) with optional subtitle and subtle chevron.
 */
@Composable
fun StaveSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null
) {
    val colors = StaveTheme.colors
    val headerModifier = modifier
        .fillMaxWidth()
        .then(
            if (onClick != null) {
                Modifier
                    .heightIn(min = 48.dp)
                    .clickable(onClick = onClick)
            } else {
                Modifier
            }
        )
        .padding(horizontal = 16.dp, vertical = 4.dp)

    Column(modifier = headerModifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = colors.textHero,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (onClick != null) {
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Top bar action button wrapping a crisp 36.dp circular visual in a 48.dp minimum touch target.
 */
@Composable
fun StaveTopBarCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onImageOverlay: Boolean = false,
    isHighlighted: Boolean = false,
    isLoading: Boolean = false,
    enabled: Boolean = true
) {
    val colors = StaveTheme.colors
    val baseTint = when {
        onImageOverlay -> Color.White
        isHighlighted -> colors.accentPrimary
        else -> colors.textPrimary
    }
    val tint = if (enabled) baseTint else baseTint.copy(alpha = 0.40f)
    val circleModifier = if (onImageOverlay) {
        Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.48f))
            .border(StaveHairline.Width, Color.White.copy(alpha = 0.18f), CircleShape)
    } else {
        Modifier
            .size(36.dp)
            .smokeGlass(cornerRadiusDp = 999.dp, isFloating = false, elevation = 0.dp)
    }

    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled && !isLoading, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = circleModifier,
            contentAlignment = Alignment.Center
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = tint,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/**
 * Grouped iOS/Apple Music-style settings section with external uppercase overline
 * and hairline-bordered monochrome card container.
 */
@Composable
fun GroupedSettingsCard(
    modifier: Modifier = Modifier,
    sectionTitle: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = StaveTheme.colors
    Column(modifier = modifier.fillMaxWidth()) {
        if (!sectionTitle.isNullOrBlank()) {
            Text(
                text = sectionTitle.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary,
                modifier = Modifier.padding(start = 32.dp, end = 16.dp, top = 20.dp, bottom = 8.dp)
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surfaceSmoke)
                .hairlineBorder(cornerRadiusDp = 14.dp),
            content = content
        )
    }
}

/**
 * Navigation row inside [GroupedSettingsCard] with optional trailing summary and aligned 0.5.dp divider.
 */
@Composable
fun GroupedSettingsNavigationRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailingValue: String? = null,
    showDivider: Boolean = true,
    showChevron: Boolean = true,
    isDestructive: Boolean = false,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    useTabularTrailing: Boolean = false
) {
    val colors = StaveTheme.colors
    val contentTint = when {
        isDestructive -> colors.destructive
        !enabled -> colors.textTertiary
        else -> colors.textPrimary
    }
    val iconTint = when {
        isDestructive -> colors.destructive
        !enabled -> colors.textTertiary
        else -> colors.textPrimary.copy(alpha = 0.75f)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .then(
                    if (enabled && !isLoading) {
                        Modifier.clickable(onClick = onClick)
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = contentTint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = if (enabled) colors.textSecondary else colors.textTertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (isLoading) {
                Spacer(modifier = Modifier.width(8.dp))
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = colors.accentPrimary,
                    strokeWidth = 2.dp
                )
            } else {
                if (!trailingValue.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = trailingValue,
                        style = if (useTabularTrailing) TabularNumericStyle else MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 124.dp)
                    )
                }
                if (showChevron) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        if (showDivider) {
            StaveHairlineDivider(startIndent = 52.dp)
        }
    }
}

/**
 * Monochrome switch row inside [GroupedSettingsCard].
 */
@Composable
fun GroupedSettingsToggleRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    showDivider: Boolean = true
) {
    val colors = StaveTheme.colors
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable { onCheckedChange(!checked) }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.textPrimary.copy(alpha = 0.75f),
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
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
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = colors.accentPrimary,
                    checkedThumbColor = colors.onAccentPrimary,
                    uncheckedTrackColor = colors.surfaceSmokeElevated,
                    uncheckedThumbColor = colors.textSecondary,
                    uncheckedBorderColor = colors.hairlineStrong
                )
            )
        }
        if (showDivider) {
            StaveHairlineDivider(startIndent = 52.dp)
        }
    }
}

/**
 * Apple Music-style Library quick category row with 20.dp monochrome icon,
 * optional tabular count, 40% alpha chevron, and 52.dp indented hairline divider.
 */
@Composable
fun StaveCategoryListRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingCount: String? = null,
    showDivider: Boolean = true
) {
    val colors = StaveTheme.colors
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.accentPrimary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (!trailingCount.isNullOrBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = trailingCount,
                    style = TabularNumericStyle,
                    color = colors.textSecondary,
                    maxLines = 1
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = colors.textTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
        if (showDivider) {
            StaveHairlineDivider(startIndent = 52.dp)
        }
    }
}

/**
 * Monochrome editorial filter/tab chip with clean 40.dp pill geometry inside 48.dp touch height.
 */
@Composable
fun StaveMonochromeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    val containerColor = if (selected) colors.accentPrimary else colors.surfaceSmokeElevated
    val textColor = if (selected) colors.onAccentPrimary else colors.textPrimary

    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .heightIn(min = 36.dp)
                .clip(CircleShape)
                .background(containerColor)
                .then(
                    if (!selected) {
                        Modifier.border(StaveHairline.Width, colors.hairline, CircleShape)
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                ),
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Rounded Smoke Glass search field (14.dp radius, 0.5.dp hairline, zero thick borders)
 * with a full 48.dp clear button touch target.
 */
@Composable
fun StaveSearchBarField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null,
    onClear: (() -> Unit)? = null
) {
    val colors = StaveTheme.colors
    val shape = RoundedCornerShape(14.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .smokeGlass(cornerRadiusDp = 14.dp, isFloating = false, elevation = 0.dp)
            .padding(start = 16.dp, end = if (query.isNotBlank()) 0.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Search,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accentPrimary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { onSearch?.invoke() }
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (query.isNotBlank()) {
            IconButton(
                onClick = {
                    if (onClear != null) {
                        onClear()
                    } else {
                        onQueryChange("")
                    }
                },
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Cancella",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp)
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
internal fun FramelessAndCtaPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FramelessMediaCard(
                    title = "Obsidian Sessions",
                    subtitle = "Stave Editorial · 2026",
                    coverUrl = "",
                    onClick = {},
                    cardWidth = null,
                    modifier = Modifier.weight(1f)
                )
                FramelessMediaCard(
                    title = "Late Night Monolith",
                    subtitle = "Electronic · Minimal",
                    coverUrl = "",
                    onClick = {},
                    cardWidth = null,
                    modifier = Modifier.weight(1f)
                )
            }
            DualPlaybackCtaBar(
                onPlayClick = {},
                onShuffleClick = {}
            )
        }
    }
}

@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
internal fun StaveTrackRowPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(vertical = 8.dp)
        ) {
            StaveTrackRow(
                title = "Midnight Telemetry",
                subtitle = "Monolith Ensemble",
                leading = TrackRowLeading.Artwork(""),
                isPlaying = true,
                onClick = {},
                onMoreClick = {},
                showDivider = true
            )
            StaveTrackRow(
                title = "Silver Horizon",
                subtitle = "Klangwerk",
                leading = TrackRowLeading.Artwork(""),
                isPlaying = false,
                onClick = {},
                onMoreClick = {},
                showDivider = true
            )
            StaveTrackRow(
                title = "1. Introduzione (Harmonic)",
                leading = TrackRowLeading.TrackNumber(1, isPopular = true),
                isPlaying = true,
                onClick = {},
                onMoreClick = {},
                showDivider = true
            )
            StaveTrackRow(
                title = "2. Concrete & Glass",
                leading = TrackRowLeading.TrackNumber(2),
                isPlaying = false,
                onClick = {},
                onMoreClick = {},
                showDivider = false
            )
        }
    }
}

@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
internal fun GroupedSettingsCardPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(bottom = 20.dp)
        ) {
            GroupedSettingsCard(sectionTitle = "Audio & Qualità") {
                GroupedSettingsNavigationRow(
                    icon = Icons.Default.HighQuality,
                    title = "Qualità Streaming",
                    subtitle = "Adaptive FLAC fino a 24-bit/96kHz",
                    trailingValue = "Hi-Res",
                    onClick = {},
                    showDivider = true
                )
                GroupedSettingsToggleRow(
                    icon = Icons.Default.GraphicEq,
                    title = "Normalizzazione Loudness",
                    subtitle = "AES TD1008 · True-Peak -1.0 dBTP",
                    checked = true,
                    onCheckedChange = {},
                    showDivider = false
                )
            }
        }
    }
}

@Preview(name = "Dark", showBackground = true, widthDp = 390, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, widthDp = 390, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
internal fun TopPicksEditorialCardPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    StaveSectionHeader(
                        title = "Scelti per te",
                        subtitle = "Aggiornati in base ai tuoi ascolti",
                        onClick = {}
                    )
                }
                StaveTopBarCircleButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Indietro",
                    onClick = {}
                )
                Spacer(modifier = Modifier.width(8.dp))
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TopPicksEditorialCard(
                    caption = "Mix del giorno",
                    title = "Obsidian Sessions",
                    subtitle = "Monolith Ensemble · Klangwerk",
                    metadata = "24 brani · Hi-Res Lossless",
                    coverUrl = "",
                    onClick = {},
                    cardWidth = 220.dp
                )
                TopPicksEditorialCard(
                    caption = "In rotazione",
                    title = "Nocturne Echoes",
                    subtitle = "Ambient & Deep Minimal",
                    metadata = "18 brani · FLAC",
                    coverUrl = "",
                    onClick = {},
                    cardWidth = 220.dp
                )
            }
        }
    }
}

/**
 * Draw-deferred 4-bar audio activity indicator (migrated from legacy Cards.kt for Wave 6 cleanup).
 */
@Composable
fun SoundwaveBarIndicator(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    color: Color = Color.White
) {
    if (!isPlaying) {
        Spacer(
            modifier = modifier
                .size(width = 18.dp, height = 14.dp)
                .drawWithCache {
                    val barWidthPx = 3.dp.toPx()
                    val spacingPx = 2.dp.toPx()
                    val cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx())
                    val availableHeight = size.height
                    val fractions = floatArrayOf(0.4f, 0.7f, 0.35f, 0.55f)

                    onDrawBehind {
                        for (i in 0..3) {
                            val barHeight = availableHeight * fractions[i]
                            val left = i * (barWidthPx + spacingPx)
                            val top = availableHeight - barHeight
                            drawRoundRect(
                                color = color,
                                topLeft = Offset(left, top),
                                size = Size(barWidthPx, barHeight),
                                cornerRadius = cornerRadius
                            )
                        }
                    }
                }
        )
        return
    }

    val infiniteTransition = rememberInfiniteTransition(label = "soundwave_bars")
    val anim1State = infiniteTransition.animateFloat(
        initialValue = 0.35f, targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(480, easing = LinearEasing), RepeatMode.Reverse),
        label = "bar1"
    )
    val anim2State = infiniteTransition.animateFloat(
        initialValue = 0.85f, targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(560, easing = LinearEasing), RepeatMode.Reverse),
        label = "bar2"
    )
    val anim3State = infiniteTransition.animateFloat(
        initialValue = 0.4f, targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(420, easing = LinearEasing), RepeatMode.Reverse),
        label = "bar3"
    )
    val anim4State = infiniteTransition.animateFloat(
        initialValue = 0.7f, targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(510, easing = LinearEasing), RepeatMode.Reverse),
        label = "bar4"
    )

    Spacer(
        modifier = modifier
            .size(width = 18.dp, height = 14.dp)
            .drawWithCache {
                val barWidthPx = 3.dp.toPx()
                val spacingPx = 2.dp.toPx()
                val stepPx = barWidthPx + spacingPx
                val cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx())
                val availableHeight = size.height

                onDrawBehind {
                    val h0 = availableHeight * anim1State.value
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(0f, availableHeight - h0),
                        size = Size(barWidthPx, h0),
                        cornerRadius = cornerRadius
                    )
                    val h1 = availableHeight * anim2State.value
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(stepPx, availableHeight - h1),
                        size = Size(barWidthPx, h1),
                        cornerRadius = cornerRadius
                    )
                    val h2 = availableHeight * anim3State.value
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(stepPx * 2f, availableHeight - h2),
                        size = Size(barWidthPx, h2),
                        cornerRadius = cornerRadius
                    )
                    val h3 = availableHeight * anim4State.value
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(stepPx * 3f, availableHeight - h3),
                        size = Size(barWidthPx, h3),
                        cornerRadius = cornerRadius
                    )
                }
            }
    )
}

@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
internal fun SoundwaveBarIndicatorPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .background(StaveTheme.colors.background)
                .padding(16.dp)
        ) {
            SoundwaveBarIndicator(
                isPlaying = true,
                color = StaveTheme.colors.accentPrimary
            )
        }
    }
}
