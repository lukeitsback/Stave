package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Diversity3
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Person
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.LocalBottomControlsPadding
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.UserProfile
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.ui.components.EditProfileDialog
import com.stavemusic.player.ui.components.FramelessMediaCard
import com.stavemusic.player.ui.components.GroupedSettingsCard
import com.stavemusic.player.ui.components.GroupedSettingsNavigationRow
import com.stavemusic.player.ui.components.StaveEmptyState
import com.stavemusic.player.ui.components.StaveSectionHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackActionSheet
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveExtendedColors
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass
import com.stavemusic.player.ui.util.rememberAvatarImageModel

@Composable
fun ProfileScreen(
    userProfile: UserProfile,
    recentlyPlayedTracks: List<Track>,
    userPlaylists: List<Playlist>,
    likedTracksCount: Int,
    downloadedTracksCount: Int,
    currentTrackId: String? = null,
    likedTrackIds: Set<String> = emptySet(),
    isPro: Boolean = false,
    onBackClick: () -> Unit,
    onEditProfileClick: () -> Unit = {},
    onListeningStatsClick: () -> Unit,
    onTrackSelect: (Track) -> Unit,
    onLikeToggle: (Track) -> Unit,
    onPlaylistClick: (Playlist) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit = {},
    onAddToQueueClick: ((Track) -> Unit)? = null,
    onPlayNextClick: ((Track) -> Unit)? = null,
    onSaveProfile: (name: String, avatarUrl: String, bio: String) -> Unit = { _, _, _ -> },
    isPlaying: Boolean = true,
) {
    var showEditProfileDialog by remember { mutableStateOf(false) }

    val avatarModel = rememberAvatarImageModel(userProfile.avatarUrl)

    ProfileScreenContent(
        userProfile = userProfile,
        avatarModel = avatarModel,
        recentlyPlayedTracks = recentlyPlayedTracks,
        userPlaylists = userPlaylists,
        likedTracksCount = likedTracksCount,
        downloadedTracksCount = downloadedTracksCount,
        currentTrackId = currentTrackId,
        isPlaying = isPlaying,
        likedTrackIds = likedTrackIds,
        isPro = isPro,
        onBackClick = onBackClick,
        onEditProfileClick = {
            showEditProfileDialog = true
            onEditProfileClick()
        },
        onListeningStatsClick = onListeningStatsClick,
        onTrackSelect = onTrackSelect,
        onLikeToggle = onLikeToggle,
        onPlaylistClick = onPlaylistClick,
        onAddToPlaylistClick = onAddToPlaylistClick,
        onAddToQueueClick = onAddToQueueClick,
        onPlayNextClick = onPlayNextClick
    )

    if (showEditProfileDialog) {
        EditProfileDialog(
            currentProfile = userProfile,
            onDismiss = { showEditProfileDialog = false },
            onSave = { name, avatar, bio ->
                showEditProfileDialog = false
                onSaveProfile(name, avatar, bio)
            }
        )
    }
}

@Composable
internal fun ProfileScreenContent(
    userProfile: UserProfile,
    avatarModel: Any?,
    recentlyPlayedTracks: List<Track>,
    userPlaylists: List<Playlist>,
    likedTracksCount: Int,
    downloadedTracksCount: Int,
    currentTrackId: String?,
    isPlaying: Boolean,
    likedTrackIds: Set<String>,
    isPro: Boolean,
    onBackClick: () -> Unit,
    onEditProfileClick: () -> Unit,
    onListeningStatsClick: () -> Unit,
    onTrackSelect: (Track) -> Unit,
    onLikeToggle: (Track) -> Unit,
    onPlaylistClick: (Playlist) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onAddToQueueClick: ((Track) -> Unit)?,
    onPlayNextClick: ((Track) -> Unit)?
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    var selectedActionTrack by remember { mutableStateOf<Track?>(null) }

    val recentDistinctTracks = remember(recentlyPlayedTracks) {
        recentlyPlayedTracks.distinctBy { it.id }.take(10)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
        contentPadding = PaddingValues(bottom = LocalBottomControlsPadding.current)
    ) {
        // 1. Top Bar
        item(key = "profile_top_bar", contentType = "profile_top_bar") {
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
                StaveTopBarCircleButton(
                    icon = Icons.Default.Edit,
                    contentDescription = "Modifica Profilo",
                    onClick = onEditProfileClick
                )
            }
        }

        // 2. Centered Editorial Profile Hero + Metrics + Shortcuts
        item(key = "profile_hero", contentType = "profile_hero") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(96.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceSmokeElevated)
                        .hairlineBorder(cornerRadiusDp = 999.dp, strong = true)
                        .clickable(onClick = onEditProfileClick),
                    contentAlignment = Alignment.Center
                ) {
                    if (avatarModel != null) {
                        val isInspectionMode = LocalInspectionMode.current
                        val imageRequest = remember(context, avatarModel, isInspectionMode) {
                            ImageRequest.Builder(context)
                                .data(avatarModel)
                                .size(256, 256)
                                .crossfade(true)
                                .apply {
                                    if (isInspectionMode && avatarModel is Drawable) {
                                        placeholder(avatarModel)
                                    }
                                }
                                .build()
                        }
                        AsyncImage(
                            model = imageRequest,
                            contentDescription = userProfile.name,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = "Avatar",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(44.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = userProfile.name.ifBlank { "Utente Stave" },
                    style = MaterialTheme.typography.headlineLarge,
                    color = colors.textHero,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(8.dp))

                val (badgeBg, badgeFg) = profileBadgeColors(colors = colors, isPro = isPro)
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(badgeBg)
                        .then(
                            if (isPro) Modifier else Modifier.hairlineBorder(cornerRadiusDp = 999.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "PROFILO LOCALE",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = badgeFg
                    )
                }

                if (userProfile.bio.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = userProfile.bio,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Monochrome 3-Column Metrics Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .smokeGlass(cornerRadiusDp = 14.dp, isFloating = false, elevation = 0.dp)
                        .padding(vertical = 16.dp, horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ProfileMetricColumn(
                        value = userPlaylists.size.toString(),
                        label = "Playlist",
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .width(StaveHairline.Width)
                            .height(28.dp)
                            .background(colors.hairline)
                    )
                    ProfileMetricColumn(
                        value = likedTracksCount.toString(),
                        label = "Preferiti",
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .width(StaveHairline.Width)
                            .height(28.dp)
                            .background(colors.hairline)
                    )
                    ProfileMetricColumn(
                        value = downloadedTracksCount.toString(),
                        label = "Scaricati",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            GroupedSettingsCard(sectionTitle = "Attività") {
                GroupedSettingsNavigationRow(
                    icon = Icons.Default.BarChart,
                    title = "Il tuo Stave",
                    subtitle = "Replay, statistiche di ascolto e classifiche",
                    onClick = onListeningStatsClick,
                    showDivider = false
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
        }

        // 3. Playlists Section
        item(key = "profile_playlists_header", contentType = "profile_section_header") {
            StaveSectionHeader(title = "Le tue playlist")
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (userPlaylists.isEmpty()) {
            item(key = "profile_playlists_empty", contentType = "profile_empty") {
                StaveEmptyState(
                    title = "Nessuna playlist",
                    message = "Non hai ancora creato alcuna playlist.",
                    icon = Icons.AutoMirrored.Filled.QueueMusic,
                    compact = true
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
        } else {
            item(key = "profile_playlists_row", contentType = "profile_playlists_carousel") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(
                        items = userPlaylists.distinctBy { it.id },
                        key = { _, pl -> "profile_pl_${pl.id}" },
                        contentType = { _, _ -> "profile_playlist_card" }
                    ) { _, playlist ->
                        val countLabel = if (playlist.tracks.size == 1) "1 brano" else "${playlist.tracks.size} brani"
                        FramelessMediaCard(
                            title = playlist.title,
                            subtitle = countLabel,
                            coverUrl = playlist.displayCoverUrl,
                            onClick = { onPlaylistClick(playlist) },
                            cardWidth = 148.dp
                        )
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        // 4. Recently Played Section
        item(key = "profile_recent_header", contentType = "profile_section_header") {
            StaveSectionHeader(title = "Ascoltati di recente")
            Spacer(modifier = Modifier.height(4.dp))
        }

        if (recentDistinctTracks.isEmpty()) {
            item(key = "profile_recent_empty", contentType = "profile_empty") {
                StaveEmptyState(
                    title = "Nessun ascolto recente",
                    message = "I brani che ascolti appariranno qui.",
                    icon = Icons.Default.History,
                    compact = true
                )
            }
        } else {
            itemsIndexed(
                items = recentDistinctTracks,
                key = { _, track -> "profile_recent_${track.id}" },
                contentType = { _, _ -> "profile_recent_track" }
            ) { index, track ->
                val isCurrent = track.id == currentTrackId
                StaveTrackRow(
                    title = track.title,
                    subtitle = track.artist,
                    leading = TrackRowLeading.Artwork(track.displayCoverUrl),
                    isCurrent = isCurrent,
                    isPlaying = isCurrent && isPlaying,
                    onClick = { onTrackSelect(track) },
                    onMoreClick = { selectedActionTrack = track },
                    showDivider = index < recentDistinctTracks.lastIndex
                )
            }
        }
    }

    selectedActionTrack?.let { track ->
        StaveTrackActionSheet(
            track = track,
            isLiked = likedTrackIds.contains(track.id),
            onDismissRequest = { selectedActionTrack = null },
            onLikeToggle = { onLikeToggle(track) },
            onPlayNext = onPlayNextClick?.let { { it(track) } },
            onAddToQueue = onAddToQueueClick?.let { { it(track) } },
            onAddToPlaylist = { onAddToPlaylistClick(track) }
        )
    }
}

@Composable
private fun ProfileMetricColumn(
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            style = TabularNumericStyle.copy(
                fontSize = MaterialTheme.typography.titleLarge.fontSize,
                lineHeight = MaterialTheme.typography.titleLarge.lineHeight,
                fontWeight = FontWeight.Bold
            ),
            color = colors.textHero,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

internal fun profileBadgeColors(colors: StaveExtendedColors, isPro: Boolean): Pair<Color, Color> =
    if (isPro) colors.accentPrimary to colors.onAccentPrimary
    else colors.surfaceSmokeElevated to colors.textPrimary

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
internal fun ProfileScreenPreview() {
    val sampleTracks = listOf(
        Track(id = "pr1", title = "Midnight Telemetry", artist = "Monolith Ensemble", durationSeconds = 224),
        Track(id = "pr2", title = "Silver Horizon", artist = "Klangwerk", durationSeconds = 198)
    )
    val samplePlaylists = listOf(
        Playlist(id = "ppl1", title = "Obsidian Late Night", tracks = sampleTracks),
        Playlist(id = "ppl2", title = "Minimal Studio", tracks = sampleTracks.take(1))
    )
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        ProfileScreenContent(
            userProfile = UserProfile(
                name = "Luca",
                bio = "Hi-Res, analogico e notti elettroniche."
            ),
            avatarModel = null,
            recentlyPlayedTracks = sampleTracks,
            userPlaylists = samplePlaylists,
            likedTracksCount = 48,
            downloadedTracksCount = 19,
            currentTrackId = "pr1",
            isPlaying = true,
            likedTrackIds = setOf("pr1"),
            isPro = true,
            onBackClick = {},
            onEditProfileClick = {},
            onListeningStatsClick = {},
            onTrackSelect = {},
            onLikeToggle = {},
            onPlaylistClick = {},
            onAddToPlaylistClick = {},
            onAddToQueueClick = {},
            onPlayNextClick = {}
        )
    }
}

@Preview(
    name = "WithAvatar Dark",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "WithAvatar Light",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun ProfileScreenWithAvatarPreview() {
    val context = LocalContext.current
    val previewAvatar = remember(context) {
        val size = 192
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                intArrayOf(0xFF2B5876.toInt(), 0xFF4E4376.toInt(), 0xFFE58C8A.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)
        val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE6FFFFFF.toInt()
        }
        canvas.drawCircle(size / 2f, size * 0.40f, size * 0.19f, fgPaint)
        canvas.drawCircle(size / 2f, size * 0.90f, size * 0.34f, fgPaint)
        BitmapDrawable(context.resources, bitmap)
    }
    val sampleTracks = listOf(
        Track(id = "pr1", title = "Midnight Telemetry", artist = "Monolith Ensemble", durationSeconds = 224),
        Track(id = "pr2", title = "Silver Horizon", artist = "Klangwerk", durationSeconds = 198)
    )
    val samplePlaylists = listOf(
        Playlist(id = "ppl1", title = "Obsidian Late Night", tracks = sampleTracks),
        Playlist(id = "ppl2", title = "Minimal Studio", tracks = sampleTracks.take(1))
    )
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        ProfileScreenContent(
            userProfile = UserProfile(
                name = "Luca",
                avatarUrl = "file:///data/user/0/com.stavemusic.player/files/user_avatar_preview.jpg",
                bio = "Hi-Res, analogico e notti elettroniche."
            ),
            avatarModel = previewAvatar,
            recentlyPlayedTracks = sampleTracks,
            userPlaylists = samplePlaylists,
            likedTracksCount = 48,
            downloadedTracksCount = 19,
            currentTrackId = "pr1",
            isPlaying = true,
            likedTrackIds = setOf("pr1"),
            isPro = true,
            onBackClick = {},
            onEditProfileClick = {},
            onListeningStatsClick = {},
            onTrackSelect = {},
            onLikeToggle = {},
            onPlaylistClick = {},
            onAddToPlaylistClick = {},
            onAddToQueueClick = {},
            onPlayNextClick = {}
        )
    }
}
