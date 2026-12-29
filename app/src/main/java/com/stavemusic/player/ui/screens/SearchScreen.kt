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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.rememberEffectiveBottomContentPadding
import com.stavemusic.player.model.Album
import com.stavemusic.player.model.Artist
import com.stavemusic.player.model.CuratedSection
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.RecentSearchItem
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.search.toSearchNormalized
import com.stavemusic.player.ui.components.FramelessMediaCard
import com.stavemusic.player.ui.components.StaveEmptyState
import com.stavemusic.player.ui.components.StaveMonochromeChip
import com.stavemusic.player.ui.components.StaveSearchBarField
import com.stavemusic.player.ui.components.StaveSectionHeader
import com.stavemusic.player.ui.components.StaveTrackActionSheet
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackItemSkeleton
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass
import kotlinx.coroutines.flow.distinctUntilChanged

private data class SearchCategorySpec(
    val id: String,
    val title: String,
    val tag: String,
    val genreRouteArg: String,
    val fallbackQuery: String,
    val icon: ImageVector
)

private val editorialBrowseCategories = listOf(
    SearchCategorySpec("cat_new", "Nuove Uscite", "NOVITÀ", "Nuove Uscite", "Nuove Uscite 2026", Icons.Default.CalendarToday),
    SearchCategorySpec("cat_top", "Top Hits", "CLASSIFICHE", "Top Hits", "Top Hits 2026", Icons.Default.EmojiEvents),
    SearchCategorySpec("cat_hires", "Hi-Res Masters", "AUDIOFILO", "Hi-Res Masters", "Hi-Res Lossless Masters", Icons.Default.GraphicEq),
    SearchCategorySpec("cat_mix", "Daily Mix", "PER TE", "Daily Mix", "Daily Mix Stave", Icons.Default.AutoAwesome),
    SearchCategorySpec("cat_hiphop", "Hip Hop", "GENERE", "Hip Hop", "Hip Hop", Icons.Default.Bolt),
    SearchCategorySpec("cat_pop", "Pop", "GENERE", "Pop", "Pop", Icons.Default.MusicNote),
    SearchCategorySpec("cat_rnb", "R&B / Soul", "GENERE", "R&B / Soul", "R&B Soul", Icons.Default.Headphones),
    SearchCategorySpec("cat_rock", "Rock & Indie", "GENERE", "Rock & Indie", "Rock Indie", Icons.Default.Radio),
    SearchCategorySpec("cat_dance", "Dance & Elettronica", "GENERE", "Musica dance ed elettronica", "Electronic Dance", Icons.Default.Tune),
    SearchCategorySpec("cat_ita", "Italiana", "GENERE", "Italiana", "Musica Italiana", Icons.Default.MusicNote),
    SearchCategorySpec("cat_jazz", "Jazz", "GENERE", "Jazz", "Jazz", Icons.Default.MusicNote),
    SearchCategorySpec("cat_classic", "Classica", "GENERE", "Classica", "Musica Classica", Icons.Default.MusicNote),
    SearchCategorySpec("cat_relax", "Relax", "MOOD", "Relax", "Relax Ambient", Icons.Default.Spa),
    SearchCategorySpec("cat_workout", "Allenamento", "MOOD", "Allenamento", "Workout Mix", Icons.Default.Bolt),
    SearchCategorySpec("cat_focus", "Focus & Studio", "MOOD", "Focus & Studio", "Focus Instrumental", Icons.Default.NightlightRound),
    SearchCategorySpec("cat_party", "Party Dance", "PARTY", "Party Dance", "Party Dance Mix", Icons.Default.Groups)
)

private val browseMoodAndDecadeTags = listOf(
    "K-Pop",
    "Latin",
    "Afrobeats",
    "Metal",
    "Blues",
    "Reggae",
    "Country",
    "Dormire",
    "In Viaggio",
    "2020s",
    "2010s",
    "2000s",
    "1990s",
    "1980s",
    "1970s"
)

@Composable
fun SearchScreen(
    searchQuery: String,
    searchResults: List<Track>,
    searchAlbumResults: List<Album> = emptyList(),
    searchArtistResults: List<Artist> = emptyList(),
    curatedSections: List<CuratedSection> = emptyList(),
    recentSearches: List<RecentSearchItem> = emptyList(),
    likedTrackIds: Set<String>,
    currentTrackId: String?,
    isSearching: Boolean = false,
    onQueryChange: (String) -> Unit,
    onExecuteSearch: ((String) -> Unit)? = null,
    onRemoveRecentSearch: (String) -> Unit = {},
    onClearRecentSearches: () -> Unit = {},
    onTrackSelect: (Track) -> Unit,
    onAlbumSelect: (Album) -> Unit,
    onArtistSelect: (Artist) -> Unit = {},
    onPlaylistSelect: ((Playlist) -> Unit)? = null,
    onGenreSelect: ((String) -> Unit)? = null,
    onLikeToggle: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onAddToQueueClick: ((Track) -> Unit)? = null,
    onPlayNextClick: ((Track) -> Unit)? = null,
    onBackClick: (() -> Unit)? = null,
    isPlaying: Boolean = true,
) {
    SearchScreenContent(
        searchQuery = searchQuery,
        searchResults = searchResults,
        searchAlbumResults = searchAlbumResults,
        searchArtistResults = searchArtistResults,
        recentSearches = recentSearches,
        likedTrackIds = likedTrackIds,
        currentTrackId = currentTrackId,
        isPlaying = isPlaying,
        isSearching = isSearching,
        onQueryChange = onQueryChange,
        onExecuteSearch = onExecuteSearch,
        onRemoveRecentSearch = onRemoveRecentSearch,
        onClearRecentSearches = onClearRecentSearches,
        onTrackSelect = onTrackSelect,
        onAlbumSelect = onAlbumSelect,
        onArtistSelect = onArtistSelect,
        onGenreSelect = onGenreSelect,
        onLikeToggle = onLikeToggle,
        onAddToPlaylistClick = onAddToPlaylistClick,
        onAddToQueueClick = onAddToQueueClick,
        onPlayNextClick = onPlayNextClick
    )
}

@Composable
internal fun SearchScreenContent(
    searchQuery: String,
    searchResults: List<Track>,
    searchAlbumResults: List<Album>,
    searchArtistResults: List<Artist>,
    recentSearches: List<RecentSearchItem>,
    likedTrackIds: Set<String>,
    currentTrackId: String?,
    isPlaying: Boolean,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onExecuteSearch: ((String) -> Unit)?,
    onRemoveRecentSearch: (String) -> Unit,
    onClearRecentSearches: () -> Unit,
    onTrackSelect: (Track) -> Unit,
    onAlbumSelect: (Album) -> Unit,
    onArtistSelect: (Artist) -> Unit,
    onGenreSelect: ((String) -> Unit)?,
    onLikeToggle: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onAddToQueueClick: ((Track) -> Unit)?,
    onPlayNextClick: ((Track) -> Unit)?
) {
    val colors = StaveTheme.colors
    var selectedTab by remember { mutableStateOf("Tutti") }
    val tabs = remember { listOf("Tutti", "Brani", "Artisti", "Album") }
    var selectedActionTrack by remember { mutableStateOf<Track?>(null) }

    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    val artistRowState = rememberLazyListState()

    LaunchedEffect(searchQuery, searchArtistResults.firstOrNull()?.id) {
        if (searchArtistResults.isNotEmpty()) {
            artistRowState.scrollToItem(0)
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                if (scrolling) {
                    keyboardController?.hide()
                    focusManager.clearFocus()
                }
            }
    }

    val uniqueSearchArtists = remember(searchArtistResults) {
        searchArtistResults.distinctBy { it.id.ifBlank { it.name.lowercase() } }
    }
    val uniqueSearchAlbums = remember(searchAlbumResults) {
        searchAlbumResults.distinctBy { it.id.ifBlank { "${it.title.lowercase()}|${it.artist.lowercase()}" } }
    }
    val uniqueSearchTracks = remember(searchResults) {
        searchResults.distinctBy { it.id.ifBlank { "${it.title.lowercase()}|${it.artist.lowercase()}" } }
    }
    val uniqueRecentSearches = remember(recentSearches) {
        recentSearches.distinctBy { it.id }
    }
    val searchAlbumChunks = remember(uniqueSearchAlbums) {
        uniqueSearchAlbums.chunked(2)
    }
    val browseCategoryChunks = remember {
        editorialBrowseCategories.chunked(2)
    }
    val topArtist = uniqueSearchArtists.firstOrNull()
    val isTopArtistMatch = remember(searchQuery, selectedTab, topArtist) {
        val normQ = searchQuery.toSearchNormalized()
        selectedTab == "Tutti" && topArtist != null && normQ.isNotBlank() && run {
            val normTop = topArtist.name.toSearchNormalized()
            normTop == normQ ||
                normTop.startsWith(normQ) ||
                normTop.split(" ").any { it == normQ } ||
                normTop.contains(normQ)
        }
    }
    val displayArtists = remember(isTopArtistMatch, uniqueSearchArtists) {
        if (isTopArtistMatch) uniqueSearchArtists.drop(1) else uniqueSearchArtists
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
        contentPadding = PaddingValues(bottom = rememberEffectiveBottomContentPadding())
    ) {
        // Subtle monochrome progress bar while network search is in flight
        if (isSearching) {
            item(key = "search_loading", contentType = "search_loading") {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = colors.accentPrimary,
                    trackColor = colors.hairline
                )
            }
        }

        // 1. Large Title ("Cerca") + Rounded Smoke Glass Search Bar + Result Tabs
        item(key = "search_header", contentType = "search_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
            ) {
                Text(
                    text = "Cerca",
                    style = MaterialTheme.typography.displayLarge,
                    color = colors.textHero,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))
                StaveSearchBarField(
                    query = searchQuery,
                    onQueryChange = onQueryChange,
                    placeholder = "Artisti, brani, album e altro",
                    onSearch = {
                        keyboardController?.hide()
                        focusManager.clearFocus()
                        onExecuteSearch?.invoke(searchQuery)
                    },
                    onClear = {
                        onQueryChange("")
                        onExecuteSearch?.invoke("")
                    },
                    modifier = Modifier.padding(horizontal = 16.dp)
                )

                if (searchQuery.isNotBlank()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(tabs, key = { it }, contentType = { "search_tab_chip" }) { tab ->
                            StaveMonochromeChip(
                                label = tab,
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                } else {
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }

        // 2. Results Mode vs Browse + Recents Mode
        if (searchQuery.isNotBlank()) {
            if (isTopArtistMatch && topArtist != null) {
                item(key = "top_result_header", contentType = "section_header") {
                    Spacer(modifier = Modifier.height(12.dp))
                    StaveSectionHeader(title = "Miglior risultato")
                }
                item(key = "top_result_artist_${topArtist.id}", contentType = "top_result_artist") {
                    SearchTopArtistCard(
                        artist = topArtist,
                        onClick = { onArtistSelect(topArtist) }
                    )
                }
            }

            if (selectedTab == "Artisti") {
                if (uniqueSearchArtists.isNotEmpty()) {
                    item(key = "artists_tab_header", contentType = "section_header") {
                        Spacer(modifier = Modifier.height(12.dp))
                        StaveSectionHeader(title = "Artisti")
                    }
                    itemsIndexed(
                        items = uniqueSearchArtists,
                        key = { _, artist -> "artist_tab_${artist.id.ifBlank { artist.name.lowercase() }}" },
                        contentType = { _, _ -> "artist_list_item" }
                    ) { index, artist ->
                        SearchArtistHairlineRow(
                            artist = artist,
                            onClick = { onArtistSelect(artist) },
                            showDivider = index < uniqueSearchArtists.lastIndex
                        )
                    }
                } else if (isSearching) {
                    items(6, key = { "artist_skeleton_$it" }, contentType = { "search_skeleton" }) {
                        TrackItemSkeleton(modifier = Modifier.padding(vertical = 4.dp))
                    }
                } else {
                    item(key = "no_artists_result", contentType = "empty_state") {
                        StaveEmptyState(
                            title = "Nessun artista trovato",
                            message = "Non abbiamo trovato artisti per \"$searchQuery\". Prova con un termine diverso.",
                            icon = Icons.Default.SearchOff,
                            actionLabel = "Cancella ricerca",
                            onActionClick = { onQueryChange("") }
                        )
                    }
                }
            } else {
                val showArtists = (selectedTab == "Tutti") && displayArtists.isNotEmpty()
                val showAlbums = (selectedTab == "Tutti" || selectedTab == "Album") && uniqueSearchAlbums.isNotEmpty()
                val showTracks = (selectedTab == "Tutti" || selectedTab == "Brani") && uniqueSearchTracks.isNotEmpty()

                if (showArtists) {
                    item(key = "artists_header", contentType = "section_header") {
                        Spacer(modifier = Modifier.height(20.dp))
                        StaveSectionHeader(
                            title = if (isTopArtistMatch) "Altri artisti" else "Artisti",
                            onClick = { selectedTab = "Artisti" }
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    item(key = "artists_carousel", contentType = "artists_carousel") {
                        LazyRow(
                            state = artistRowState,
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            itemsIndexed(
                                items = displayArtists,
                                key = { _, artist -> "carousel_artist_${artist.id.ifBlank { artist.name.lowercase() }}" },
                                contentType = { _, _ -> "artist_search_card" }
                            ) { _, artist ->
                                FramelessMediaCard(
                                    title = artist.name,
                                    subtitle = "Artista",
                                    coverUrl = artist.imageUrl,
                                    onClick = { onArtistSelect(artist) },
                                    cardWidth = 128.dp,
                                    isCircularArtwork = true
                                )
                            }
                        }
                    }
                }

                if (showAlbums) {
                    item(key = "albums_header", contentType = "section_header") {
                        Spacer(modifier = Modifier.height(20.dp))
                        StaveSectionHeader(
                            title = "Album",
                            onClick = if (selectedTab == "Tutti") ({ selectedTab = "Album" }) else null
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    if (selectedTab == "Album") {
                        itemsIndexed(
                            items = searchAlbumChunks,
                            key = { _, chunk -> "album_grid_${chunk.first().id.ifBlank { chunk.first().title.lowercase() }}" },
                            contentType = { _, _ -> "album_search_grid_row" }
                        ) { _, chunk ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                FramelessMediaCard(
                                    title = chunk[0].title,
                                    subtitle = chunk[0].artist,
                                    coverUrl = chunk[0].displayCoverUrl,
                                    onClick = { onAlbumSelect(chunk[0]) },
                                    cardWidth = null,
                                    modifier = Modifier.weight(1f)
                                )
                                if (chunk.size > 1) {
                                    FramelessMediaCard(
                                        title = chunk[1].title,
                                        subtitle = chunk[1].artist,
                                        coverUrl = chunk[1].displayCoverUrl,
                                        onClick = { onAlbumSelect(chunk[1]) },
                                        cardWidth = null,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    } else {
                        item(key = "albums_carousel", contentType = "albums_carousel") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                itemsIndexed(
                                    items = uniqueSearchAlbums,
                                    key = { _, album -> "carousel_album_${album.id.ifBlank { album.title.lowercase() }}" },
                                    contentType = { _, _ -> "album_search_card" }
                                ) { _, album ->
                                    FramelessMediaCard(
                                        title = album.title,
                                        subtitle = album.artist,
                                        coverUrl = album.displayCoverUrl,
                                        onClick = { onAlbumSelect(album) },
                                        cardWidth = 160.dp
                                    )
                                }
                            }
                        }
                    }
                }

                if (showTracks) {
                    item(key = "tracks_header", contentType = "section_header") {
                        Spacer(modifier = Modifier.height(20.dp))
                        StaveSectionHeader(title = "Brani")
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    itemsIndexed(
                        items = uniqueSearchTracks,
                        key = { _, track -> "search_track_${track.id.ifBlank { "${track.title.lowercase()}|${track.artist.lowercase()}" }}" },
                        contentType = { _, _ -> "track_search_item" }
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
                            showDivider = index < uniqueSearchTracks.lastIndex
                        )
                    }
                }

                val hasNoMatchesForTab = when (selectedTab) {
                    "Brani" -> !showTracks
                    "Album" -> !showAlbums
                    else -> !isTopArtistMatch && !showArtists && !showAlbums && !showTracks
                }

                if (hasNoMatchesForTab) {
                    if (isSearching) {
                        items(6, key = { "search_skeleton_$it" }, contentType = { "search_skeleton" }) {
                            TrackItemSkeleton(modifier = Modifier.padding(vertical = 4.dp))
                        }
                    } else {
                        item(key = "no_results", contentType = "empty_state") {
                            StaveEmptyState(
                                title = when (selectedTab) {
                                    "Album" -> "Nessun album trovato"
                                    "Brani" -> "Nessun brano trovato"
                                    else -> "Nessun risultato"
                                },
                                message = "Non abbiamo trovato corrispondenze per \"$searchQuery\". Prova con un termine diverso.",
                                icon = Icons.Default.SearchOff,
                                actionLabel = "Cancella ricerca",
                                onActionClick = { onQueryChange("") }
                            )
                        }
                    }
                }
            }
        } else {
            // Recent Searches Section
            if (recentSearches.isNotEmpty()) {
                item(key = "recent_header", contentType = "recent_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Ricerche recenti",
                            style = MaterialTheme.typography.headlineMedium,
                            color = colors.textHero,
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onClearRecentSearches)
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Cancella",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = colors.textSecondary
                            )
                        }
                    }
                }
                itemsIndexed(
                    items = uniqueRecentSearches,
                    key = { _, item -> "recent_${item.id}" },
                    contentType = { _, _ -> "recent_search_item" }
                ) { index, item ->
                    SearchRecentItemRow(
                        item = item,
                        showDivider = index < uniqueRecentSearches.lastIndex,
                        onQueryClick = { queryText ->
                            onQueryChange(queryText)
                            onExecuteSearch?.invoke(queryText)
                        },
                        onTrackClick = onTrackSelect,
                        onAlbumClick = onAlbumSelect,
                        onArtistClick = onArtistSelect,
                        onRemoveClick = { onRemoveRecentSearch(item.id) }
                    )
                }
                item(key = "recent_spacer", contentType = "spacer") {
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }

            // Editorial 2-Column Browse Categories Grid (Obsidian Monolith)
            item(key = "browse_categories_header", contentType = "section_header") {
                StaveSectionHeader(
                    title = "Esplora categorie",
                    onClick = {
                        if (onGenreSelect != null) {
                            onGenreSelect("Tutti i Generi")
                        } else {
                            onQueryChange("Tutti i Generi")
                            onExecuteSearch?.invoke("Generi")
                        }
                    }
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            itemsIndexed(
                items = browseCategoryChunks,
                key = { _, chunk -> "browse_cat_row_${chunk.first().id}" },
                contentType = { _, _ -> "browse_category_grid_row" }
            ) { _, chunk ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SearchCategoryTile(
                        spec = chunk[0],
                        onClick = {
                            if (onGenreSelect != null) {
                                onGenreSelect(chunk[0].genreRouteArg)
                            } else {
                                onQueryChange(chunk[0].fallbackQuery)
                                onExecuteSearch?.invoke(chunk[0].fallbackQuery)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    if (chunk.size > 1) {
                        SearchCategoryTile(
                            spec = chunk[1],
                            onClick = {
                                if (onGenreSelect != null) {
                                    onGenreSelect(chunk[1].genreRouteArg)
                                } else {
                                    onQueryChange(chunk[1].fallbackQuery)
                                    onExecuteSearch?.invoke(chunk[1].fallbackQuery)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }

            // Secondary Mood & Decade Tags
            item(key = "moods_decades_header", contentType = "section_header") {
                Spacer(modifier = Modifier.height(20.dp))
                StaveSectionHeader(
                    title = "Mood e decenni",
                    onClick = {
                        if (onGenreSelect != null) {
                            onGenreSelect("Decenni musicali")
                        } else {
                            onQueryChange("Decenni musicali")
                            onExecuteSearch?.invoke("Decenni")
                        }
                    }
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            item(key = "moods_decades_row", contentType = "moods_decades_row") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(browseMoodAndDecadeTags, key = { it }, contentType = { "browse_mood_decade_chip" }) { tag ->
                        StaveMonochromeChip(
                            label = tag,
                            selected = false,
                            onClick = {
                                if (onGenreSelect != null) {
                                    onGenreSelect(tag)
                                } else {
                                    onQueryChange(tag)
                                    onExecuteSearch?.invoke(tag)
                                }
                            }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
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
private fun SearchTopArtistCard(
    artist: Artist,
    onClick: () -> Unit
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .smokeGlass(cornerRadiusDp = 14.dp, isFloating = false, elevation = 0.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(colors.surfaceSmokeElevated)
                .hairlineBorder(cornerRadiusDp = 999.dp),
            contentAlignment = Alignment.Center
        ) {
            if (artist.imageUrl.isNotBlank()) {
                val imageRequest = remember(context, artist.imageUrl) {
                    ImageRequest.Builder(context)
                        .data(artist.imageUrl)
                        .size(168, 168)
                        .crossfade(true)
                        .build()
                }
                AsyncImage(
                    model = imageRequest,
                    contentDescription = artist.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artist.name,
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Artista",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary
            )
        }
        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = colors.textTertiary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun SearchArtistHairlineRow(
    artist: Artist,
    onClick: () -> Unit,
    showDivider: Boolean
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceSmokeElevated)
                    .hairlineBorder(cornerRadiusDp = 999.dp),
                contentAlignment = Alignment.Center
            ) {
                if (artist.imageUrl.isNotBlank()) {
                    val imageRequest = remember(context, artist.imageUrl) {
                        ImageRequest.Builder(context)
                            .data(artist.imageUrl)
                            .size(144, 144)
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = artist.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Person,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = artist.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Artista",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )
            }
            Icon(
                imageVector = Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = colors.textTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
        if (showDivider) {
            StaveHairlineDivider(startIndent = 76.dp)
        }
    }
}

@Composable
private fun SearchRecentItemRow(
    item: RecentSearchItem,
    showDivider: Boolean,
    onQueryClick: (String) -> Unit,
    onTrackClick: (Track) -> Unit,
    onAlbumClick: (Album) -> Unit,
    onArtistClick: (Artist) -> Unit,
    onRemoveClick: () -> Unit
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current

    when (item) {
        is RecentSearchItem.Query -> {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp)
                        .clickable { onQueryClick(item.text) }
                        .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.surfaceSmokeElevated)
                            .hairlineBorder(cornerRadiusDp = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = item.text,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onRemoveClick,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Rimuovi",
                            tint = colors.textTertiary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (showDivider) {
                    StaveHairlineDivider(startIndent = 76.dp)
                }
            }
        }

        else -> {
            val (title, subtitle, coverUrl, isCircular, fallbackIcon, onRowClick) = when (item) {
                is RecentSearchItem.TrackItem -> RecentRowData(
                    title = item.track.title,
                    subtitle = if (item.track.album.isNotBlank() && !item.track.album.equals(item.track.artist, ignoreCase = true)) {
                        "${item.track.artist} · ${item.track.album}"
                    } else {
                        item.track.artist
                    },
                    coverUrl = item.track.displayCoverUrl,
                    isCircular = false,
                    fallbackIcon = Icons.Default.MusicNote,
                    onClick = { onTrackClick(item.track) }
                )
                is RecentSearchItem.AlbumItem -> RecentRowData(
                    title = item.album.title,
                    subtitle = if (item.album.artist.isNotBlank()) "Album · ${item.album.artist}" else "Album",
                    coverUrl = item.album.displayCoverUrl,
                    isCircular = false,
                    fallbackIcon = Icons.Default.Album,
                    onClick = { onAlbumClick(item.album) }
                )
                is RecentSearchItem.ArtistItem -> RecentRowData(
                    title = item.artist.name,
                    subtitle = "Artista",
                    coverUrl = item.artist.imageUrl,
                    isCircular = true,
                    fallbackIcon = Icons.Default.Person,
                    onClick = { onArtistClick(item.artist) }
                )
                is RecentSearchItem.Query -> RecentRowData("", "", "", false, Icons.Default.Search) {}
            }
            val artworkShape = if (isCircular) CircleShape else RoundedCornerShape(6.dp)
            val artworkCorner = if (isCircular) 999.dp else 6.dp

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp)
                        .clickable(onClick = onRowClick)
                        .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(artworkShape)
                            .background(colors.surfaceSmokeElevated)
                            .hairlineBorder(cornerRadiusDp = artworkCorner),
                        contentAlignment = Alignment.Center
                    ) {
                        if (coverUrl.isNotBlank()) {
                            val imageRequest = remember(context, coverUrl) {
                                ImageRequest.Builder(context)
                                    .data(coverUrl)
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
                                imageVector = fallbackIcon,
                                contentDescription = null,
                                tint = colors.textTertiary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = onRemoveClick,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Rimuovi",
                            tint = colors.textTertiary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (showDivider) {
                    StaveHairlineDivider(startIndent = 76.dp)
                }
            }
        }
    }
}

private data class RecentRowData(
    val title: String,
    val subtitle: String,
    val coverUrl: String,
    val isCircular: Boolean,
    val fallbackIcon: ImageVector,
    val onClick: () -> Unit
)

@Composable
private fun SearchCategoryTile(
    spec: SearchCategorySpec,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors

    Column(
        modifier = modifier
            .heightIn(min = 92.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceSmoke)
            .hairlineBorder(cornerRadiusDp = 12.dp)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = spec.tag,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = spec.icon,
                contentDescription = null,
                tint = colors.textPrimary.copy(alpha = 0.22f),
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = spec.title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = colors.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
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
internal fun SearchScreenPreview() {
    val sampleRecents = listOf(
        RecentSearchItem.Query(text = "Obsidian Sessions"),
        RecentSearchItem.TrackItem(
            Track(
                id = "t1",
                title = "Midnight Telemetry",
                artist = "Monolith Ensemble",
                album = "Obsidian Sessions"
            )
        ),
        RecentSearchItem.ArtistItem(
            Artist(id = "a1", name = "Klangwerk")
        )
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        SearchScreenContent(
            searchQuery = "",
            searchResults = emptyList(),
            searchAlbumResults = emptyList(),
            searchArtistResults = emptyList(),
            recentSearches = sampleRecents,
            likedTrackIds = setOf("t1"),
            currentTrackId = "t1",
            isPlaying = true,
            isSearching = false,
            onQueryChange = {},
            onExecuteSearch = {},
            onRemoveRecentSearch = {},
            onClearRecentSearches = {},
            onTrackSelect = {},
            onAlbumSelect = {},
            onArtistSelect = {},
            onGenreSelect = {},
            onLikeToggle = {},
            onAddToPlaylistClick = {},
            onAddToQueueClick = {},
            onPlayNextClick = {}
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
internal fun SearchScreenResultsPreview() {
    val sampleArtists = listOf(
        Artist(id = "a1", name = "Monolith Ensemble"),
        Artist(id = "a2", name = "Monolith Club")
    )
    val sampleAlbums = listOf(
        Album(id = "al1", title = "Obsidian Sessions", artist = "Monolith Ensemble"),
        Album(id = "al2", title = "Concrete Echoes", artist = "Monolith Ensemble")
    )
    val sampleTracks = listOf(
        Track(id = "t1", title = "Midnight Telemetry", artist = "Monolith Ensemble", album = "Obsidian Sessions"),
        Track(id = "t2", title = "Silver Horizon", artist = "Monolith Ensemble", album = "Concrete Echoes"),
        Track(id = "t3", title = "Nocturne 04", artist = "Monolith Ensemble", album = "Obsidian Sessions")
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        SearchScreenContent(
            searchQuery = "Monolith",
            searchResults = sampleTracks,
            searchAlbumResults = sampleAlbums,
            searchArtistResults = sampleArtists,
            recentSearches = emptyList(),
            likedTrackIds = setOf("t1"),
            currentTrackId = "t1",
            isPlaying = true,
            isSearching = false,
            onQueryChange = {},
            onExecuteSearch = {},
            onRemoveRecentSearch = {},
            onClearRecentSearches = {},
            onTrackSelect = {},
            onAlbumSelect = {},
            onArtistSelect = {},
            onGenreSelect = {},
            onLikeToggle = {},
            onAddToPlaylistClick = {},
            onAddToQueueClick = {},
            onPlayNextClick = {}
        )
    }
}
