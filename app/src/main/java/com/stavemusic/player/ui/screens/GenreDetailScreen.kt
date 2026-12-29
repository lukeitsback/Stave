package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.stavemusic.player.LocalBottomControlsPadding
import com.stavemusic.player.explore.ExploreCoordinator
import com.stavemusic.player.model.CuratedPlaylist
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.network.DeezerApiService
import com.stavemusic.player.ui.components.DualPlaybackCtaBar
import com.stavemusic.player.ui.components.FramelessMediaCard
import com.stavemusic.player.ui.components.StaveEmptyState
import com.stavemusic.player.ui.components.StaveSectionHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackActionSheet
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackItemSkeleton
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.util.formatItalianCount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

@Composable
fun GenreDetailScreen(
    genreName: String,
    likedTrackIds: Set<String>,
    currentTrackId: String?,
    onBackClick: () -> Unit,
    onPlaylistSelect: (Playlist) -> Unit,
    onTrackSelect: (Track, List<Track>) -> Unit,
    onPlayPause: (() -> Unit)? = null,
    onLikeToggle: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onAddToQueueClick: ((Track) -> Unit)? = null,
    onPlayNextClick: ((Track) -> Unit)? = null,
    isPlaying: Boolean = true
) {
    var playlists by remember { mutableStateOf<List<CuratedPlaylist>>(emptyList()) }
    var topTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var retryNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(genreName, retryNonce) {
        isLoading = true
        errorMessage = null
        try {
            coroutineScope {
                val livePlaylistsDeferred = async {
                    DeezerApiService.searchPlaylists(genreName, limit = 20)
                }
                val topTracksDeferred = async {
                    DeezerApiService.searchTracks(genreName, limit = 30)
                }

                val livePlaylists = livePlaylistsDeferred.await()
                val fetchedTracks = topTracksDeferred.await()

                val localCurated = ExploreCoordinator.DEFAULT_CURATED_SECTIONS
                    .flatMap { it.playlists }
                    .filter {
                        it.category.contains(genreName, ignoreCase = true) ||
                            it.title.contains(genreName, ignoreCase = true) ||
                            genreName.contains(it.category, ignoreCase = true)
                    }

                val combined = (localCurated + livePlaylists)
                    .distinctBy { it.title.lowercase() }

                playlists = combined.ifEmpty { livePlaylists }
                topTracks = fetchedTracks
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            errorMessage = "Impossibile caricare i contenuti per $genreName. Controlla la connessione e riprova."
        } finally {
            isLoading = false
        }
    }

    GenreDetailScreenContent(
        genreName = genreName,
        playlists = playlists,
        topTracks = topTracks,
        isLoading = isLoading,
        errorMessage = errorMessage,
        onRetry = { retryNonce++ },
        likedTrackIds = likedTrackIds,
        currentTrackId = currentTrackId,
        isPlaying = isPlaying,
        onBackClick = onBackClick,
        onPlaylistSelect = onPlaylistSelect,
        onTrackSelect = onTrackSelect,
        onPlayPause = onPlayPause,
        onLikeToggle = onLikeToggle,
        onAddToPlaylistClick = onAddToPlaylistClick,
        onAddToQueueClick = onAddToQueueClick,
        onPlayNextClick = onPlayNextClick
    )
}

@Composable
internal fun GenreDetailScreenContent(
    genreName: String,
    playlists: List<CuratedPlaylist>,
    topTracks: List<Track>,
    isLoading: Boolean,
    likedTrackIds: Set<String>,
    currentTrackId: String?,
    isPlaying: Boolean,
    onBackClick: () -> Unit,
    onPlaylistSelect: (Playlist) -> Unit,
    onTrackSelect: (Track, List<Track>) -> Unit,
    onPlayPause: (() -> Unit)? = null,
    onLikeToggle: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onAddToQueueClick: ((Track) -> Unit)?,
    onPlayNextClick: ((Track) -> Unit)?,
    errorMessage: String? = null,
    onRetry: (() -> Unit)? = null
) {
    val colors = StaveTheme.colors
    var selectedActionTrack by remember { mutableStateOf<Track?>(null) }
    val playlistPairs = remember(playlists) {
        playlists.distinctBy { it.id.ifBlank { it.title.lowercase() } }.chunked(2)
    }
    val uniqueTopTracks = remember(topTracks) {
        topTracks.distinctBy { it.id.ifBlank { "${it.title.lowercase()}|${it.artist.lowercase()}" } }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
        contentPadding = PaddingValues(bottom = LocalBottomControlsPadding.current)
    ) {
        // 1. Top Navigation Bar
        item(key = "genre_top_bar", contentType = "genre_top_bar") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StaveTopBarCircleButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Indietro",
                    onClick = onBackClick
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Esplora",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textSecondary
                )
            }
        }

        // 2. Editorial Genre Header + Dual CTA Bar
        item(key = "genre_hero_header", contentType = "genre_hero_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            ) {
                Text(
                    text = "GENERE & MOOD",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = genreName,
                    style = MaterialTheme.typography.displayLarge,
                    color = colors.textHero
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Playlist selezionate e brani rappresentativi per $genreName",
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.textSecondary
                )
            }

            if (topTracks.isNotEmpty()) {
                Spacer(modifier = Modifier.height(20.dp))
                val isPlayingGenre = currentTrackId != null &&
                    topTracks.any { it.id == currentTrackId } &&
                    isPlaying
                DualPlaybackCtaBar(
                    onPlayClick = {
                        if (isPlayingGenre && onPlayPause != null) {
                            onPlayPause()
                        } else {
                            onTrackSelect(topTracks.first(), topTracks)
                        }
                    },
                    onShuffleClick = {
                        val shuffled = topTracks.shuffled()
                        if (shuffled.isNotEmpty()) {
                            onTrackSelect(shuffled.first(), shuffled)
                        }
                    },
                    isPlaying = isPlayingGenre
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
        }

        // 3. Loading Skeletons / Error & Empty States
        if (isLoading) {
            items(6, key = { "genre_skeleton_$it" }, contentType = { "genre_track_skeleton" }) {
                TrackItemSkeleton(modifier = Modifier.padding(vertical = 4.dp))
            }
        } else if (errorMessage != null && playlists.isEmpty() && topTracks.isEmpty()) {
            item(key = "genre_error", contentType = "genre_error") {
                StaveEmptyState(
                    title = "Errore di caricamento",
                    message = errorMessage,
                    icon = Icons.Default.WifiOff,
                    actionLabel = if (onRetry != null) "Riprova" else null,
                    onActionClick = onRetry
                )
            }
        } else if (playlists.isEmpty() && topTracks.isEmpty()) {
            item(key = "genre_empty", contentType = "genre_empty") {
                StaveEmptyState(
                    title = "Nessun contenuto disponibile",
                    message = "Non sono stati trovati brani o playlist per $genreName al momento.",
                    icon = Icons.Default.MusicNote,
                    actionLabel = if (onRetry != null) "Riprova" else null,
                    onActionClick = onRetry
                )
            }
        } else {
            // 4. 2-Column Frameless Playlists Grid
            if (playlists.isNotEmpty()) {
                item(key = "genre_playlists_header", contentType = "genre_section_header") {
                    StaveSectionHeader(title = "Playlist $genreName")
                    Spacer(modifier = Modifier.height(8.dp))
                }

                itemsIndexed(
                    items = playlistPairs,
                    key = { _, pair -> "genre_pair_${pair.first().id.ifBlank { pair.first().title.lowercase() }}" },
                    contentType = { _, _ -> "genre_playlist_pair" }
                ) { _, pair ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        pair.forEach { curated ->
                            val subtitle = if (curated.trackCount > 0) {
                                formatItalianCount(curated.trackCount, "brano", "brani")
                            } else {
                                curated.description
                            }
                            FramelessMediaCard(
                                title = curated.title,
                                subtitle = subtitle,
                                coverUrl = curated.coverUrl,
                                onClick = {
                                    onPlaylistSelect(
                                        Playlist(
                                            id = curated.id,
                                            title = curated.title,
                                            description = curated.description,
                                            coverUrl = curated.coverUrl,
                                            trackCount = curated.trackCount
                                        )
                                    )
                                },
                                cardWidth = null,
                                subtitleMaxLines = 1,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }

                item(key = "genre_sections_spacer", contentType = "genre_spacer") {
                    Spacer(modifier = Modifier.height(20.dp))
                }
            }

            // 5. Top Tracks Hairline List
            if (topTracks.isNotEmpty()) {
                item(key = "genre_tracks_header", contentType = "genre_section_header") {
                    StaveSectionHeader(title = "Brani più ascoltati")
                    Spacer(modifier = Modifier.height(4.dp))
                }

                itemsIndexed(
                    items = uniqueTopTracks,
                    key = { _, track -> "genre_track_${track.id.ifBlank { "${track.title.lowercase()}|${track.artist.lowercase()}" }}" },
                    contentType = { _, _ -> "genre_top_track" }
                ) { index, track ->
                    val isCurrent = currentTrackId == track.id
                    StaveTrackRow(
                        title = track.title,
                        subtitle = track.artist,
                        leading = TrackRowLeading.Artwork(track.displayCoverUrl),
                        isCurrent = isCurrent,
                        isPlaying = isCurrent && isPlaying,
                        onClick = { onTrackSelect(track, uniqueTopTracks) },
                        onMoreClick = { selectedActionTrack = track },
                        showDivider = index < uniqueTopTracks.lastIndex
                    )
                }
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
internal fun GenreDetailScreenPreview() {
    val samplePlaylists = listOf(
        CuratedPlaylist(
            id = "cp1",
            title = "Late Night Electronic",
            description = "Minimal, Ambient & Techno",
            coverUrl = "",
            category = "Electronic",
            trackCount = 32
        ),
        CuratedPlaylist(
            id = "cp2",
            title = "Obsidian Club",
            description = "Deep Bass & Modular",
            coverUrl = "",
            category = "Electronic",
            trackCount = 24
        )
    )
    val sampleTracks = listOf(
        Track(id = "gt1", title = "Midnight Telemetry", artist = "Monolith Ensemble", durationSeconds = 224),
        Track(id = "gt2", title = "Silver Horizon", artist = "Klangwerk", durationSeconds = 198),
        Track(id = "gt3", title = "Concrete Studies", artist = "Vespera", durationSeconds = 240)
    )
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        GenreDetailScreenContent(
            genreName = "Dance & Elettronica",
            playlists = samplePlaylists,
            topTracks = sampleTracks,
            isLoading = false,
            likedTrackIds = setOf("gt1"),
            currentTrackId = "gt1",
            isPlaying = true,
            onBackClick = {},
            onPlaylistSelect = {},
            onTrackSelect = { _, _ -> },
            onLikeToggle = {},
            onAddToPlaylistClick = {},
            onAddToQueueClick = {},
            onPlayNextClick = {}
        )
    }
}

@Preview(
    name = "Dark Error",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Light Error",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun GenreDetailErrorPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        GenreDetailScreenContent(
            genreName = "Dance & Elettronica",
            playlists = emptyList(),
            topTracks = emptyList(),
            isLoading = false,
            errorMessage = "Impossibile caricare i contenuti per Dance & Elettronica. Controlla la connessione e riprova.",
            onRetry = {},
            likedTrackIds = emptySet(),
            currentTrackId = null,
            isPlaying = false,
            onBackClick = {},
            onPlaylistSelect = {},
            onTrackSelect = { _, _ -> },
            onLikeToggle = {},
            onAddToPlaylistClick = {},
            onAddToQueueClick = {},
            onPlayNextClick = {}
        )
    }
}
