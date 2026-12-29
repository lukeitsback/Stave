package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.LocalBottomControlsPadding
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.ui.components.DualPlaybackCtaBar
import com.stavemusic.player.ui.components.FramelessMediaCard
import com.stavemusic.player.ui.components.HeroHeaderSkeleton
import com.stavemusic.player.ui.components.StaveSectionHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackActionSheet
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackItemSkeleton
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveBackgroundDark
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.hairlineBorder

@Composable
fun ArtistProfileScreen(
    artist: Artist?,
    artistTracks: List<Track>,
    artistAlbums: List<Album>,
    featuringTracks: List<Track> = emptyList(),
    likedTrackIds: Set<String>,
    currentTrackId: String?,
    onBackClick: () -> Unit,
    onTrackSelect: (Track) -> Unit,
    onShuffle: () -> Unit = {},
    onAlbumSelect: (Album) -> Unit,
    onLikeToggle: (Track) -> Unit,
    isFollowing: Boolean = false,
    onFollowToggle: (Artist) -> Unit = {},
    onAddToPlaylistClick: ((Track) -> Unit)? = null,
    onAddToQueueClick: ((Track) -> Unit)? = null,
    onPlayNextClick: ((Track) -> Unit)? = null,
    isPlaying: Boolean = false,
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    if (artist == null) {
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

    val listState = rememberLazyListState()

    val scrollOffset by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 600f
            else listState.firstVisibleItemScrollOffset.toFloat()
        }
    }

    val isHeaderCollapsed by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 260
        }
    }

    // Discography categorized (3-way: Tutti, Album, Singoli ed EP)
    var discographyTab by remember { mutableIntStateOf(0) }
    val fullAlbums = remember(artistAlbums) {
        artistAlbums.filter { album ->
            val rt = album.recordType.lowercase()
            when {
                rt == "album" || rt == "compilation" -> true
                rt == "single" || rt == "ep" -> false
                else -> album.tracks.size > 3 || (!album.title.contains("Single", ignoreCase = true) && !album.title.contains("EP", ignoreCase = true))
            }
        }
    }
    val singlesAndEps = remember(artistAlbums) {
        artistAlbums.filter { album ->
            val rt = album.recordType.lowercase()
            when {
                rt == "single" || rt == "ep" -> true
                rt == "album" || rt == "compilation" -> false
                else -> album.tracks.size in 1..3 || album.title.contains("Single", ignoreCase = true) || album.title.contains("EP", ignoreCase = true)
            }
        }
    }
    val filteredAlbums = remember(discographyTab, artistAlbums, fullAlbums, singlesAndEps) {
        when (discographyTab) {
            1 -> fullAlbums
            2 -> singlesAndEps
            else -> artistAlbums
        }
    }

    var showAllTracks by remember { mutableStateOf(false) }
    val displayedTracks = remember(showAllTracks, artistTracks) {
        if (showAllTracks || artistTracks.size <= 5) artistTracks else artistTracks.take(5)
    }
    var selectedActionTrack by remember { mutableStateOf<Track?>(null) }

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
            // 1. Full-Bleed Portrait Hero Banner with Guaranteed Dark/Light Readable Scrim
            item(key = "artist_hero_banner", contentType = "artist_hero") {
                val hasPhoto = artist.imageUrl.isNotBlank()
                val isLightNoPhoto = !colors.isDark && !hasPhoto
                val heroShape = if (!colors.isDark && hasPhoto) {
                    RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
                } else {
                    RoundedCornerShape(0.dp)
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .clip(heroShape)
                ) {
                    if (hasPhoto) {
                        val imageRequest = remember(context, artist.imageUrl) {
                            ImageRequest.Builder(context)
                                .data(artist.imageUrl)
                                .size(900, 900)
                                .crossfade(true)
                                .build()
                        }
                        AsyncImage(
                            model = imageRequest,
                            contentDescription = artist.name,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    translationY = scrollOffset * 0.40f
                                    val scale = 1f + (if (scrollOffset < 0) -scrollOffset / 1000f else 0f)
                                    scaleX = scale
                                    scaleY = scale
                                },
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (isLightNoPhoto) {
                                        Modifier.background(
                                            Brush.verticalGradient(
                                                colors = listOf(
                                                    colors.surfaceSmokeElevated,
                                                    colors.surfaceSmokeLow,
                                                    colors.background
                                                )
                                            )
                                        )
                                    } else {
                                        Modifier.background(colors.surfaceSmokeElevated)
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = null,
                                tint = colors.textTertiary.copy(alpha = 0.45f),
                                modifier = Modifier.size(84.dp)
                            )
                        }
                    }

                    // Multi-stop dark scrim over photo (or dark empty banner), skipped when Light Mode has no photo
                    if (!isLightNoPhoto) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        0.00f to Color.Black.copy(alpha = 0.42f),
                                        0.38f to Color.Transparent,
                                        0.64f to Color.Black.copy(alpha = 0.50f),
                                        0.88f to Color.Black.copy(alpha = 0.78f),
                                        1.00f to if (colors.isDark) colors.background else Color.Black.copy(alpha = 0.80f)
                                    )
                                )
                        )
                    }

                    // Top Overlay Bar (Back + Monochrome Follow Pill)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(start = 8.dp, end = 16.dp, top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StaveTopBarCircleButton(
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Indietro",
                            onClick = onBackClick,
                            onImageOverlay = !isLightNoPhoto
                        )

                        ArtistOverlayFollowButton(
                            isFollowing = isFollowing,
                            onImageOverlay = !isLightNoPhoto,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onFollowToggle(artist)
                            }
                        )
                    }

                    // Bottom Artist Name & Monthly Listeners
                    val heroTitleColor = if (isLightNoPhoto) colors.textHero else Color.White
                    val heroMetaColor = if (isLightNoPhoto) colors.textSecondary else Color.White.copy(alpha = 0.88f)
                    val verifiedTint = if (isLightNoPhoto) colors.accentPrimary else Color.White

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 16.dp)
                    ) {
                        Text(
                            text = artist.name,
                            style = MaterialTheme.typography.displayLarge,
                            color = heroTitleColor,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (artist.monthlyListeners.isNotBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = "Artista Verificato",
                                    tint = verifiedTint,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "${artist.monthlyListeners} ascoltatori mensili",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                    color = heroMetaColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // 2. Dual Play / Shuffle CTA Bar
            item(key = "artist_action_controls", contentType = "artist_actions") {
                Spacer(modifier = Modifier.height(16.dp))
                DualPlaybackCtaBar(
                    onPlayClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (artistTracks.isNotEmpty()) {
                            onTrackSelect(artistTracks.first())
                        }
                    },
                    onShuffleClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onShuffle()
                    },
                    enabled = artistTracks.isNotEmpty()
                )
                Spacer(modifier = Modifier.height(20.dp))
            }

            // 3. Popular Tracks ("Brani più ascoltati")
            if (artistTracks.isNotEmpty()) {
                item(key = "artist_popular_header", contentType = "artist_section_header") {
                    StaveSectionHeader(title = "Brani più ascoltati")
                    Spacer(modifier = Modifier.height(8.dp))
                }

                itemsIndexed(
                    items = displayedTracks,
                    key = { index, track -> "${track.id}_$index" },
                    contentType = { _, _ -> "artist_track_item" }
                ) { index, track ->
                    StaveTrackRow(
                        title = track.title,
                        subtitle = track.album.ifBlank { artist.name },
                        leading = TrackRowLeading.Artwork(track.displayCoverUrl),
                        isCurrent = track.id == currentTrackId,
                        isPlaying = track.id == currentTrackId && isPlaying,
                        onClick = { onTrackSelect(track) },
                        onMoreClick = { selectedActionTrack = track },
                        showDivider = index < displayedTracks.lastIndex
                    )
                }

                if (artistTracks.size > 5) {
                    item(key = "artist_tracks_expand_toggle", contentType = "artist_expand_toggle") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    showAllTracks = !showAllTracks
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (showAllTracks) "Mostra meno" else "Mostra tutti (${artistTracks.size})",
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                color = colors.textSecondary
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = if (showAllTracks) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // 4. Discography Carousel + Monochrome Filter Chips
            if (artistAlbums.isNotEmpty()) {
                item(key = "artist_discography_header", contentType = "artist_discography_header") {
                    Spacer(modifier = Modifier.height(24.dp))
                    StaveSectionHeader(title = "Discografia")

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DiscographyFilterChip(
                            title = "Tutti (${artistAlbums.size})",
                            isSelected = discographyTab == 0,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                discographyTab = 0
                            }
                        )
                        if (fullAlbums.isNotEmpty()) {
                            DiscographyFilterChip(
                                title = "Album (${fullAlbums.size})",
                                isSelected = discographyTab == 1,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    discographyTab = 1
                                }
                            )
                        }
                        if (singlesAndEps.isNotEmpty()) {
                            DiscographyFilterChip(
                                title = "Singoli ed EP (${singlesAndEps.size})",
                                isSelected = discographyTab == 2,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    discographyTab = 2
                                }
                            )
                        }
                    }
                }

                item(key = "artist_discography_carousel", contentType = "artist_discography_carousel") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        itemsIndexed(
                            items = filteredAlbums,
                            key = { index, album -> "${album.id}_$index" },
                            contentType = { _, _ -> "artist_album_card" }
                        ) { _, album ->
                            val subtitle = album.releaseYear.ifBlank {
                                album.recordType.replaceFirstChar { it.uppercase() }
                            }
                            FramelessMediaCard(
                                title = album.title,
                                subtitle = subtitle,
                                coverUrl = album.coverUrl,
                                onClick = { onAlbumSelect(album) }
                            )
                        }
                    }
                }
            }

            // 5. Featuring Section
            if (featuringTracks.isNotEmpty()) {
                item(key = "artist_featuring_header", contentType = "artist_featuring_header") {
                    Spacer(modifier = Modifier.height(24.dp))
                    StaveSectionHeader(title = "Con la partecipazione di ${artist.name}")
                    Spacer(modifier = Modifier.height(8.dp))
                }

                itemsIndexed(
                    items = featuringTracks,
                    key = { index, track -> "feat_${track.id}_$index" },
                    contentType = { _, _ -> "artist_featuring_track" }
                ) { index, track ->
                    StaveTrackRow(
                        title = track.title,
                        subtitle = track.artist,
                        leading = TrackRowLeading.Artwork(track.displayCoverUrl),
                        isCurrent = track.id == currentTrackId,
                        isPlaying = track.id == currentTrackId && isPlaying,
                        onClick = { onTrackSelect(track) },
                        onMoreClick = { selectedActionTrack = track },
                        showDivider = index < featuringTracks.lastIndex
                    )
                }
            }
        }

        // 6. Pinned Collapsing Header (Dock Surface + 0.5.dp Bottom Hairline, zero blur)
        AnimatedVisibility(
            visible = isHeaderCollapsed,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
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
                            .clip(CircleShape)
                            .background(colors.surfaceSmokeElevated)
                            .hairlineBorder(cornerRadiusDp = 999.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (artist.imageUrl.isNotBlank()) {
                            val avatarRequest = remember(context, artist.imageUrl) {
                                ImageRequest.Builder(context)
                                    .data(artist.imageUrl)
                                    .size(96, 96)
                                    .crossfade(true)
                                    .build()
                            }
                            AsyncImage(
                                model = avatarRequest,
                                contentDescription = artist.name,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = null,
                                tint = colors.textTertiary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Text(
                        text = artist.name,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    IconButton(
                        onClick = onShuffle,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shuffle,
                            contentDescription = "Riproduzione Casuale",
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
}

@Composable
private fun ArtistOverlayFollowButton(
    isFollowing: Boolean,
    onImageOverlay: Boolean = true,
    onClick: () -> Unit
) {
    val colors = StaveTheme.colors
    val bgColor = if (onImageOverlay) {
        if (isFollowing) Color.Black.copy(alpha = 0.52f) else Color.White
    } else {
        if (isFollowing) colors.surfaceSmokeElevated else colors.accentPrimary
    }
    val fgColor = if (onImageOverlay) {
        if (isFollowing) Color.White else StaveBackgroundDark
    } else {
        if (isFollowing) colors.textPrimary else colors.onAccentPrimary
    }
    val pillModifier = Modifier
        .heightIn(min = 34.dp)
        .clip(RoundedCornerShape(999.dp))
        .background(bgColor)
        .then(
            if (isFollowing) {
                Modifier.border(
                    StaveHairline.Width,
                    if (onImageOverlay) Color.White.copy(alpha = 0.28f) else colors.hairlineStrong,
                    RoundedCornerShape(999.dp)
                )
            } else {
                Modifier
            }
        )
        .padding(horizontal = 12.dp, vertical = 8.dp)

    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = pillModifier,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isFollowing) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = fgColor,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = if (isFollowing) "Seguito" else "Segui",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                color = fgColor,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun DiscographyFilterChip(
    title: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val colors = StaveTheme.colors
    val pillModifier = if (isSelected) {
        Modifier
            .heightIn(min = 34.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(colors.accentPrimary)
    } else {
        Modifier
            .heightIn(min = 34.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(colors.surfaceSmoke)
            .hairlineBorder(cornerRadiusDp = 999.dp)
    }

    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = pillModifier.padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    fontFeatureSettings = "tnum"
                ),
                color = if (isSelected) colors.onAccentPrimary else colors.textPrimary,
                maxLines = 1
            )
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
internal fun ArtistProfileScreenPreview() {
    val sampleArtist = Artist(
        id = "artist_monolith",
        name = "Monolith Ensemble",
        monthlyListeners = "1.420.000"
    )
    val sampleTracks = listOf(
        Track(id = "a1", title = "Midnight Telemetry", artist = "Monolith Ensemble", album = "Obsidian Sessions"),
        Track(id = "a2", title = "Concrete & Glass", artist = "Monolith Ensemble", album = "Northern Geometry"),
        Track(id = "a3", title = "Static Drift", artist = "Monolith Ensemble", album = "Parallel Lines"),
        Track(id = "a4", title = "Whiteout", artist = "Monolith Ensemble", album = "Obsidian Sessions"),
        Track(id = "a5", title = "Low Frequency Horizon", artist = "Monolith Ensemble", album = "Northern Geometry")
    )
    val sampleAlbums = listOf(
        Album(id = "al1", title = "Obsidian Sessions", artist = "Monolith Ensemble", releaseYear = "2026", recordType = "album"),
        Album(id = "al2", title = "Northern Geometry", artist = "Monolith Ensemble", releaseYear = "2025", recordType = "album"),
        Album(id = "al3", title = "Static Drift (Single)", artist = "Monolith Ensemble", releaseYear = "2024", recordType = "single")
    )
    val sampleFeaturing = listOf(
        Track(id = "f1", title = "Signal Flow", artist = "Klangwerk feat. Monolith Ensemble", album = "Vector Field")
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        CompositionLocalProvider(LocalBottomControlsPadding provides 24.dp) {
            ArtistProfileScreen(
                artist = sampleArtist,
                artistTracks = sampleTracks,
                artistAlbums = sampleAlbums,
                featuringTracks = sampleFeaturing,
                likedTrackIds = setOf("a1"),
                currentTrackId = "a1",
                isFollowing = true,
                onBackClick = {},
                onTrackSelect = {},
                onAlbumSelect = {},
                onLikeToggle = {}
            )
        }
    }
}
