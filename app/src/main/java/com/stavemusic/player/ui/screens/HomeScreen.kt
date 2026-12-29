package com.stavemusic.player.ui.screens

import android.content.res.Configuration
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Diversity3
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stars
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.LocalBottomControlsPadding
import com.stavemusic.player.account.Entitlements
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.CuratedPlaylist
import com.stavemusic.player.model.CuratedSection
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.deduplicateAlbums
import com.stavemusic.player.model.deduplicateTracks
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.model.trackCanonicalKey
import com.stavemusic.player.ui.components.AlbumCardSkeleton
import com.stavemusic.player.ui.components.FramelessMediaCard
import com.stavemusic.player.ui.components.StaveSectionHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackActionSheet
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.StaveEmptyState
import com.stavemusic.player.ui.components.TopPicksEditorialCard
import com.stavemusic.player.ui.components.TrackItemSkeleton
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.util.formatItalianCount
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass
import com.stavemusic.player.ui.util.rememberAvatarImageModel
import com.stavemusic.player.viewmodel.MusicViewModel

private data class HomeTopPickItem(
    val id: String,
    val caption: String,
    val title: String,
    val subtitle: String,
    val metadata: String,
    val coverUrl: String,
    val playlist: Playlist? = null,
    val album: Album? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: MusicViewModel,
    currentTrack: Track? = null,
    currentTrackId: String? = null,
    isPlaying: Boolean = false,
    onTrackSelect: (Track) -> Unit,
    onPlayPause: () -> Unit = {},
    onLikeToggle: (Track) -> Unit = {},
    onPlaylistSelect: (Playlist) -> Unit,
    onArtistSelect: (Artist) -> Unit,
    onAlbumSelect: (Album) -> Unit = {},
    onAddToQueueClick: ((Track) -> Unit)? = null,
    onPlayNextClick: ((Track) -> Unit)? = null,
    onAddToPartyQueueClick: ((Track) -> Unit)? = null,
    onAddToPlaylistClick: ((Track) -> Unit)? = null,
    onSearchNavigate: () -> Unit = {},
    onPartyClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onProfileClick: () -> Unit = {},
    onRefreshHome: () -> Unit = {}
) {
    val context = LocalContext.current

    val userProfile by viewModel.userProfile.collectAsStateWithLifecycle()
    val authUser by viewModel.authUser.collectAsStateWithLifecycle()
    val effectiveAvatarUrl = remember(userProfile, authUser) {
        authUser?.avatar_url?.ifBlank { null } ?: userProfile.avatarUrl
    }
    val playlists by viewModel.userPlaylists.collectAsStateWithLifecycle()
    val recentlyPlayedTracks by viewModel.recentlyPlayedTracks.collectAsStateWithLifecycle()
    val recentlyPlayedAlbums by viewModel.recentlyPlayedAlbums.collectAsStateWithLifecycle()
    val savedAlbums by viewModel.savedAlbums.collectAsStateWithLifecycle()
    val homeRecommendations by viewModel.homeRecommendations.collectAsStateWithLifecycle()
    val artists by viewModel.followedArtists.collectAsStateWithLifecycle()
    val likedTrackIds by viewModel.likedTrackIds.collectAsStateWithLifecycle()

    val topChartsItalia by viewModel.topChartsItalia.collectAsStateWithLifecycle()
    val topChartsGlobal by viewModel.topChartsGlobal.collectAsStateWithLifecycle()
    val curatedSections by viewModel.curatedSections.collectAsStateWithLifecycle()
    val dailyMixes by viewModel.dailyMixes.collectAsStateWithLifecycle()
    val isDailyMixLoading by viewModel.isDailyMixLoading.collectAsStateWithLifecycle()
    val isExploreLoading by viewModel.isExploreLoading.collectAsStateWithLifecycle()
    var selectedChartCountry by remember { mutableStateOf("IT") }

    LaunchedEffect(selectedChartCountry, topChartsItalia.firstOrNull()?.id, topChartsGlobal.firstOrNull()?.id) {
        val currentTracks = if (selectedChartCountry == "IT") topChartsItalia else topChartsGlobal
        if (currentTracks.isNotEmpty()) {
            viewModel.prewarmScreenTracks(currentTracks, limit = 2)
        }
    }

    val avatarModel = rememberAvatarImageModel(effectiveAvatarUrl)

    HomeScreenContent(
        avatarModel = avatarModel,
        currentTrack = currentTrack,
        currentTrackId = currentTrackId,
        isPlaying = isPlaying,
        likedTrackIds = likedTrackIds,
        recentlyPlayedTracks = recentlyPlayedTracks,
        recentlyPlayedAlbums = recentlyPlayedAlbums,
        savedAlbums = savedAlbums,
        homeRecommendations = homeRecommendations,
        dailyMixes = dailyMixes,
        curatedSections = curatedSections,
        topChartsItalia = topChartsItalia,
        topChartsGlobal = topChartsGlobal,
        selectedChartCountry = selectedChartCountry,
        onSelectChartCountry = { selectedChartCountry = it },
        artists = artists,
        playlists = playlists,
        isDailyMixLoading = isDailyMixLoading,
        isExploreLoading = isExploreLoading,
        onTrackSelect = onTrackSelect,
        onPlayPause = onPlayPause,
        onLikeToggle = onLikeToggle,
        onPlaylistSelect = onPlaylistSelect,
        onArtistSelect = onArtistSelect,
        onAlbumSelect = onAlbumSelect,
        onAddToQueueClick = onAddToQueueClick,
        onPlayNextClick = onPlayNextClick,
        onAddToPartyQueueClick = onAddToPartyQueueClick,
        onAddToPlaylistClick = onAddToPlaylistClick,
        onSearchNavigate = onSearchNavigate,
        onPartyClick = onPartyClick,
        onSettingsClick = onSettingsClick,
        onProfileClick = onProfileClick,
        onRefreshHome = onRefreshHome,
        onPrewarmCuratedPlaylist = { id, source ->
            viewModel.prewarmCuratedPlaylist(id, source)
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreenContent(
    avatarModel: Any?,
    currentTrack: Track?,
    currentTrackId: String?,
    isPlaying: Boolean,
    likedTrackIds: Set<String>,
    recentlyPlayedTracks: List<Track>,
    recentlyPlayedAlbums: List<Album>,
    savedAlbums: List<Album>,
    homeRecommendations: List<Track>,
    dailyMixes: List<Playlist>,
    curatedSections: List<CuratedSection>,
    topChartsItalia: List<Track>,
    topChartsGlobal: List<Track>,
    selectedChartCountry: String,
    onSelectChartCountry: (String) -> Unit,
    artists: List<Artist>,
    playlists: List<Playlist>,
    isDailyMixLoading: Boolean,
    isExploreLoading: Boolean,
    onTrackSelect: (Track) -> Unit,
    onPlayPause: () -> Unit,
    onLikeToggle: (Track) -> Unit,
    onPlaylistSelect: (Playlist) -> Unit,
    onArtistSelect: (Artist) -> Unit,
    onAlbumSelect: (Album) -> Unit,
    onAddToQueueClick: ((Track) -> Unit)? = null,
    onPlayNextClick: ((Track) -> Unit)? = null,
    onAddToPartyQueueClick: ((Track) -> Unit)? = null,
    onAddToPlaylistClick: ((Track) -> Unit)? = null,
    onSearchNavigate: () -> Unit = {},
    onPartyClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onProfileClick: () -> Unit = {},
    onRefreshHome: () -> Unit = {},
    onPrewarmCuratedPlaylist: (id: String, source: String) -> Unit = { _, _ -> }
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    var selectedActionTrack by remember { mutableStateOf<Track?>(null) }

    val recentTracks = remember(recentlyPlayedTracks) {
        deduplicateTracks(recentlyPlayedTracks).take(12)
    }

    val displayAlbums = remember(recentlyPlayedAlbums, savedAlbums) {
        deduplicateAlbums(recentlyPlayedAlbums + savedAlbums).take(12)
    }

    val suggestedTracks = remember(homeRecommendations, recentlyPlayedTracks) {
        val recentlyPlayedKeys = recentlyPlayedTracks.mapTo(mutableSetOf()) { trackCanonicalKey(it) }
        deduplicateTracks(homeRecommendations)
            .filterNot { trackCanonicalKey(it) in recentlyPlayedKeys }
            .take(16)
    }

    val filteredCuratedSections = remember(curatedSections) {
        curatedSections.filterNot { it.id == "sec_charts" }
    }

    val uniqueMixes = remember(dailyMixes) {
        dailyMixes.distinctBy { it.id }
    }

    val uniqueArtists = remember(artists) {
        artists.distinctBy { it.id }
    }

    val uniquePlaylists = remember(playlists) {
        playlists.distinctBy { it.id }
    }

    val topPickItems = remember(uniqueMixes, filteredCuratedSections, displayAlbums) {
        buildList {
            uniqueMixes.take(2).forEach { mix ->
                add(
                    HomeTopPickItem(
                        id = "mix_${mix.id}",
                        caption = "Mix del giorno",
                        title = mix.title,
                        subtitle = mix.featuredArtists.ifBlank { mix.description.ifBlank { "Aggiornato ogni giorno" } },
                        metadata = if (mix.tracks.isNotEmpty()) formatItalianCount(mix.tracks.size, "brano", "brani") else "Creato per te",
                        coverUrl = mix.displayCoverUrl,
                        playlist = mix
                    )
                )
            }
            filteredCuratedSections.take(3).forEach { section ->
                val curated = section.playlists.firstOrNull() ?: return@forEach
                add(
                    HomeTopPickItem(
                        id = "curated_${curated.id}",
                        caption = section.title,
                        title = curated.title,
                        subtitle = curated.featuredArtists.ifBlank { curated.description },
                        metadata = if (curated.trackCount > 0) formatItalianCount(curated.trackCount, "brano", "brani") else "",
                        coverUrl = curated.coverUrl,
                        playlist = curated.toPlaylist()
                    )
                )
            }
            if (isEmpty()) {
                displayAlbums.take(3).forEach { album ->
                    add(
                        HomeTopPickItem(
                            id = "album_${album.id}",
                            caption = "In evidenza",
                            title = album.title,
                            subtitle = album.artist,
                            metadata = album.releaseYear,
                            coverUrl = album.displayCoverUrl,
                            album = album
                        )
                    )
                }
            }
        }
    }

    val currentChartTracks = if (selectedChartCountry == "IT") topChartsItalia else topChartsGlobal
    val isCompletelyEmpty = topPickItems.isEmpty() &&
        recentTracks.isEmpty() &&
        displayAlbums.isEmpty() &&
        currentChartTracks.isEmpty() &&
        suggestedTracks.isEmpty() &&
        uniqueArtists.isEmpty() &&
        uniquePlaylists.isEmpty() &&
        !isDailyMixLoading &&
        !isExploreLoading

    val pullState = rememberPullToRefreshState()

    PullToRefreshBox(
        isRefreshing = isExploreLoading,
        onRefresh = onRefreshHome,
        state = pullState,
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = LocalBottomControlsPadding.current)
        ) {
            // 1. Large Title Header ("Home") + Monochrome Utility Icons + Circular Avatar
            item(key = "home_large_title", contentType = "home_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Home",
                        style = MaterialTheme.typography.displayLarge,
                        color = colors.textHero,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    StaveTopBarCircleButton(
                        icon = Icons.Default.Groups,
                        contentDescription = "Stave Party",
                        onClick = onPartyClick
                    )

                    StaveTopBarCircleButton(
                        icon = Icons.Default.Settings,
                        contentDescription = "Impostazioni",
                        onClick = onSettingsClick
                    )

                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onProfileClick),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(colors.surfaceSmokeElevated)
                                .hairlineBorder(cornerRadiusDp = 999.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (avatarModel != null) {
                                val imageRequest = remember(context, avatarModel) {
                                    ImageRequest.Builder(context)
                                        .data(avatarModel)
                                        .size(120, 120)
                                        .crossfade(true)
                                        .build()
                                }
                                AsyncImage(
                                    model = imageRequest,
                                    contentDescription = "Profilo Utente",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Person,
                                    contentDescription = "Profilo Utente",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 2. Hero Editorial Section ("Scelti per te")
            if (topPickItems.isNotEmpty() || isDailyMixLoading) {
                item(key = "home_top_picks_section", contentType = "home_top_picks") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StaveSectionHeader(title = "Scelti per te")
                        Spacer(modifier = Modifier.height(12.dp))

                        if (topPickItems.isEmpty() && isDailyMixLoading) {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(
                                    count = 2,
                                    key = { idx -> "top_pick_skeleton_$idx" },
                                    contentType = { "home_top_pick_skeleton" }
                                ) {
                                    AlbumCardSkeleton()
                                }
                            }
                        } else {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(
                                    items = topPickItems,
                                    key = { item -> "top_pick_${item.id}" },
                                    contentType = { "home_top_pick" }
                                ) { item ->
                                    TopPicksEditorialCard(
                                        caption = item.caption,
                                        title = item.title,
                                        subtitle = item.subtitle,
                                        metadata = item.metadata,
                                        coverUrl = item.coverUrl,
                                        onClick = {
                                            when {
                                                item.playlist != null -> onPlaylistSelect(item.playlist)
                                                item.album != null -> onAlbumSelect(item.album)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }

            // 3. Recently Played ("Ascoltati di recente")
            if (recentTracks.isNotEmpty()) {
                item(key = "home_recent_tracks_section", contentType = "home_recent_tracks") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StaveSectionHeader(title = "Ascoltati di recente")
                        Spacer(modifier = Modifier.height(12.dp))
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(
                                items = recentTracks,
                                key = { track -> "recent_${track.id}" },
                                contentType = { "home_recent_track" }
                            ) { track ->
                                FramelessMediaCard(
                                    title = track.title,
                                    subtitle = track.artist,
                                    coverUrl = track.displayCoverUrl,
                                    onClick = {
                                        if (currentTrackId == track.id) onPlayPause() else onTrackSelect(track)
                                    }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }

            // 4. Recent & Saved Albums ("Album recenti e salvati")
            if (displayAlbums.isNotEmpty()) {
                item(key = "home_albums_section", contentType = "home_albums") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StaveSectionHeader(title = "Album recenti e salvati")
                        Spacer(modifier = Modifier.height(12.dp))
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(
                                items = displayAlbums,
                                key = { album -> "album_${album.id}" },
                                contentType = { "home_album_card" }
                            ) { album ->
                                FramelessMediaCard(
                                    title = album.title,
                                    subtitle = album.artist,
                                    coverUrl = album.displayCoverUrl,
                                    onClick = { onAlbumSelect(album) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }

            // 5. Daily Mixes ("Fatto per te")
            if (uniqueMixes.isNotEmpty() || isDailyMixLoading) {
                item(key = "daily_mixes_section", contentType = "home_daily_mixes") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StaveSectionHeader(
                            title = "Fatto per te",
                            subtitle = "Creato per te e aggiornato ogni giorno"
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        if (uniqueMixes.isEmpty() && isDailyMixLoading) {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(
                                    count = 3,
                                    key = { idx -> "daily_mix_skeleton_$idx" },
                                    contentType = { "home_daily_mix_skeleton" }
                                ) {
                                    AlbumCardSkeleton()
                                }
                            }
                        } else {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(
                                    items = uniqueMixes,
                                    key = { mix -> "daily_mix_${mix.id}" },
                                    contentType = { "home_daily_mix" }
                                ) { mix ->
                                    FramelessMediaCard(
                                        title = mix.title,
                                        subtitle = mix.featuredArtists.ifBlank {
                                            mix.description.ifBlank { "Aggiornato ogni giorno" }
                                        },
                                        coverUrl = mix.displayCoverUrl,
                                        onClick = { onPlaylistSelect(mix) }
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }

            // 6. Monochrome Top Charts ("Classifiche Top")
            item(key = "charts_header", contentType = "home_charts_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Classifiche Top",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.textHero,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    Spacer(modifier = Modifier.width(12.dp))

                    ChartCountryToggle(
                        selectedCountry = selectedChartCountry,
                        onSelectCountry = onSelectChartCountry
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (currentChartTracks.isNotEmpty()) {
                val previewTracks = currentChartTracks.take(5)
                itemsIndexed(
                    items = previewTracks,
                    key = { index, track -> "chart_${selectedChartCountry}_${track.id}_${index + 1}" },
                    contentType = { _, _ -> "home_chart_track" }
                ) { index, track ->
                    val rank = index + 1
                    StaveTrackRow(
                        title = track.title,
                        subtitle = track.artist,
                        leading = TrackRowLeading.TrackNumber(number = rank, isPopular = rank <= 3),
                        isCurrent = currentTrackId == track.id,
                        isPlaying = isPlaying && currentTrackId == track.id,
                        onClick = { onTrackSelect(track) },
                        onMoreClick = { selectedActionTrack = track },
                        showDivider = index < previewTracks.lastIndex
                    )
                }

                item(key = "charts_footer_$selectedChartCountry", contentType = "home_charts_footer") {
                    val chartPlaylistId = if (selectedChartCountry == "IT") "chart_it" else "chart_global"
                    val chartPlaylistTitle = if (selectedChartCountry == "IT") "Top 50 Italia" else "Top 50 Global"
                    val chartCoverUrl = if (selectedChartCountry == "IT") {
                        "https://cdn-images.dzcdn.net/images/playlist/99a09b06bcabba31bafbe095740085c4/1000x1000-000000-80-0-0.jpg"
                    } else {
                        "https://cdn-images.dzcdn.net/images/playlist/0b92c2f9e94a1a3650f0de769c4fc07c/1000x1000-000000-80-0-0.jpg"
                    }
                    val chartDescription = if (selectedChartCountry == "IT") {
                        "I 50 brani più ascoltati in Italia oggi · Classifica Ufficiale"
                    } else {
                        "Le 50 hit planetarie più ascoltate nel mondo"
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .heightIn(min = 48.dp)
                            .smokeGlass(cornerRadiusDp = 12.dp, isFloating = false, elevation = 0.dp)
                            .clickable {
                                onPlaylistSelect(
                                    Playlist(
                                        id = chartPlaylistId,
                                        title = chartPlaylistTitle,
                                        description = chartDescription,
                                        coverUrl = chartCoverUrl,
                                        trackCount = currentChartTracks.size,
                                        tracks = currentChartTracks
                                    )
                                )
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (selectedChartCountry == "IT") {
                                "Vedi tutta la Top 50 Italia"
                            } else {
                                "Vedi tutta la Top 50 Global"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Filled.ChevronRight,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }
            } else if (isExploreLoading) {
                items(
                    count = 4,
                    key = { idx -> "chart_skeleton_$idx" },
                    contentType = { "home_chart_skeleton" }
                ) {
                    TrackItemSkeleton(modifier = Modifier.padding(vertical = 4.dp))
                }
                item(key = "chart_skeleton_spacer", contentType = "home_spacer") {
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }

            // 7. Suggested Tracks ("Consigliati per te")
            if (suggestedTracks.isNotEmpty()) {
                item(key = "home_suggested_section", contentType = "home_suggested_tracks") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StaveSectionHeader(title = "Consigliati per te")
                        Spacer(modifier = Modifier.height(12.dp))
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(
                                items = suggestedTracks,
                                key = { track -> "suggested_${track.id}" },
                                contentType = { "home_suggested_track" }
                            ) { track ->
                                FramelessMediaCard(
                                    title = track.title,
                                    subtitle = track.artist,
                                    coverUrl = track.displayCoverUrl,
                                    onClick = { onTrackSelect(track) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }

            // 8. Curated Thematic Sections
            items(
                items = filteredCuratedSections,
                key = { section -> "curated_section_${section.id}" },
                contentType = { "home_curated_section" }
            ) { section ->
                val uniqueCurated = remember(section.playlists) {
                    section.playlists.distinctBy { it.id }
                }
                Column(modifier = Modifier.fillMaxWidth()) {
                    StaveSectionHeader(
                        title = section.title,
                        subtitle = section.subtitle.ifBlank { null }
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(
                            items = uniqueCurated,
                            key = { curated -> "curated_${section.id}_${curated.id}" },
                            contentType = { "home_curated_playlist" }
                        ) { curated ->
                            LaunchedEffect(curated.id) {
                                onPrewarmCuratedPlaylist(curated.id, curated.source)
                            }
                            FramelessMediaCard(
                                title = curated.title,
                                subtitle = curated.featuredArtists.ifBlank { curated.description },
                                coverUrl = curated.coverUrl,
                                onClick = { onPlaylistSelect(curated.toPlaylist()) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }

            // 9. Followed Artists ("I tuoi artisti")
            if (uniqueArtists.isNotEmpty()) {
                item(key = "home_artists_section", contentType = "home_artists") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StaveSectionHeader(title = "I tuoi artisti")
                        Spacer(modifier = Modifier.height(12.dp))
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            itemsIndexed(
                                items = uniqueArtists,
                                key = { index, artist -> "artist_${artist.id}_$index" },
                                contentType = { _, _ -> "home_artist_card" }
                            ) { _, artist ->
                                FramelessMediaCard(
                                    title = artist.name,
                                    subtitle = "",
                                    coverUrl = artist.imageUrl,
                                    onClick = { onArtistSelect(artist) },
                                    cardWidth = 132.dp,
                                    isCircularArtwork = true
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }

            // 10. User Playlists ("Le tue playlist")
            if (uniquePlaylists.isNotEmpty()) {
                item(key = "home_user_playlists_section", contentType = "home_user_playlists") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StaveSectionHeader(title = "Le tue playlist")
                        Spacer(modifier = Modifier.height(12.dp))
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(
                                items = uniquePlaylists,
                                key = { playlist -> "playlist_${playlist.id}" },
                                contentType = { "home_user_playlist" }
                            ) { playlist ->
                                val count = if (playlist.tracks.isNotEmpty()) playlist.tracks.size else playlist.trackCount
                                FramelessMediaCard(
                                    title = playlist.title,
                                    subtitle = "$count ${if (count == 1) "brano" else "brani"}",
                                    coverUrl = playlist.displayCoverUrl,
                                    onClick = { onPlaylistSelect(playlist) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }

            // 11. Empty Discovery State
            if (isCompletelyEmpty) {
                item(key = "home_empty_state", contentType = "home_empty") {
                    StaveEmptyState(
                        title = "Inizia ad ascoltare",
                        message = "Cerca un brano, un album o un artista per popolare la tua Home.",
                        icon = Icons.Default.MusicNote,
                        actionLabel = "Cerca musica",
                        onActionClick = onSearchNavigate
                    )
                }
            }

            // Standalone 100% locale: tutte le funzioni sono attive senza banner di upgrade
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
            onAddToPartyQueue = onAddToPartyQueueClick?.let { callback -> { callback(actionTrack) } },
            onAddToPlaylist = onAddToPlaylistClick?.let { callback -> { callback(actionTrack) } }
        )
    }
}

@Composable
private fun ChartCountryToggle(
    selectedCountry: String,
    onSelectCountry: (String) -> Unit
) {
    val colors = StaveTheme.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceSmoke)
            .hairlineBorder(cornerRadiusDp = 10.dp)
            .selectableGroup()
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChartCountryOption(
            label = "Italia",
            selected = selectedCountry == "IT",
            onClick = { onSelectCountry("IT") }
        )
        ChartCountryOption(
            label = "Global",
            selected = selectedCountry == "GLOBAL",
            onClick = { onSelectCountry("GLOBAL") }
        )
    }
}

@Composable
private fun ChartCountryOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = StaveTheme.colors
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) colors.accentPrimary else Color.Transparent)
            .selectable(
                selected = selected,
                role = Role.Tab,
                onClick = onClick
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            ),
            color = if (selected) colors.onAccentPrimary else colors.textSecondary,
            maxLines = 1
        )
    }
}

private fun CuratedPlaylist.toPlaylist(): Playlist = Playlist(
    id = id,
    title = title,
    description = description,
    coverUrl = coverUrl,
    trackCount = trackCount,
    featuredArtists = featuredArtists
)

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
internal fun HomeScreenPreview() {
    val sampleTracks = listOf(
        Track(id = "t1", title = "Midnight Telemetry", artist = "Monolith Ensemble", album = "Obsidian Sessions"),
        Track(id = "t2", title = "Concrete & Glass", artist = "Klangwerk", album = "Northern Geometry"),
        Track(id = "t3", title = "Silver Horizon", artist = "Vespera", album = "Nocturne"),
        Track(id = "t4", title = "Static Drift", artist = "Lukas Lind", album = "Parallel Lines"),
        Track(id = "t5", title = "Whiteout", artist = "Monolith Ensemble", album = "Obsidian Sessions")
    )
    val sampleMixes = listOf(
        Playlist(
            id = "mix1",
            title = "Obsidian Mix 1",
            description = "Selezioni elettroniche minimal e synth",
            featuredArtists = "Monolith Ensemble, Klangwerk, Vespera",
            tracks = sampleTracks
        ),
        Playlist(
            id = "mix2",
            title = "Focus & Studio",
            description = "Suoni essenziali per concentrazione",
            featuredArtists = "Lukas Lind, Alva Noto",
            tracks = sampleTracks
        )
    )
    val sampleAlbums = listOf(
        Album(id = "a1", title = "Obsidian Sessions", artist = "Monolith Ensemble", releaseYear = "2026"),
        Album(id = "a2", title = "Northern Geometry", artist = "Klangwerk", releaseYear = "2025"),
        Album(id = "a3", title = "Nocturne", artist = "Vespera", releaseYear = "2025")
    )
    val sampleArtists = listOf(
        Artist(id = "ar1", name = "Monolith Ensemble"),
        Artist(id = "ar2", name = "Klangwerk"),
        Artist(id = "ar3", name = "Vespera")
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        CompositionLocalProvider(LocalBottomControlsPadding provides 24.dp) {
            HomeScreenContent(
                avatarModel = null,
                currentTrack = sampleTracks.first(),
                currentTrackId = "t1",
                isPlaying = true,
                likedTrackIds = setOf("t1"),
                recentlyPlayedTracks = sampleTracks,
                recentlyPlayedAlbums = sampleAlbums,
                savedAlbums = emptyList(),
                homeRecommendations = emptyList(),
                dailyMixes = sampleMixes,
                curatedSections = emptyList(),
                topChartsItalia = sampleTracks,
                topChartsGlobal = sampleTracks.reversed(),
                selectedChartCountry = "IT",
                onSelectChartCountry = {},
                artists = sampleArtists,
                playlists = sampleMixes,
                isDailyMixLoading = false,
                isExploreLoading = false,
                onTrackSelect = {},
                onPlayPause = {},
                onLikeToggle = {},
                onPlaylistSelect = {},
                onArtistSelect = {},
                onAlbumSelect = {}
            )
        }
    }
}
