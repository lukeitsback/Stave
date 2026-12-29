package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.spotifyclone.desktop.model.DesktopAlbum
import com.example.spotifyclone.desktop.model.DesktopArtist
import com.example.spotifyclone.desktop.model.DesktopTrack
import com.example.spotifyclone.desktop.ui.theme.*
import com.example.spotifyclone.desktop.ui.viewmodel.Page
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel

private data class BrowseGenre(
    val title: String,
    val gradient: Brush,
    val iconEmoji: String
)

private val browseGenres = listOf(
    BrowseGenre("Pop", Brush.linearGradient(listOf(Color(0xFF8D67AB), Color(0xFFE91E63))), "🎤"),
    BrowseGenre("Hip-Hop & Trap", Brush.linearGradient(listOf(Color(0xFFE66465), Color(0xFF9198E5))), "🎧"),
    BrowseGenre("Rock & Metal", Brush.linearGradient(listOf(Color(0xFFB71C1C), Color(0xFFE91E63))), "🎸"),
    BrowseGenre("Dance & Elettronica", Brush.linearGradient(listOf(Color(0xFF00B0FF), Color(0xFF00E676))), "⚡"),
    BrowseGenre("Relax & Chill", Brush.linearGradient(listOf(Color(0xFF455A64), Color(0xFF78909C))), "☕"),
    BrowseGenre("Allenamento & Gym", Brush.linearGradient(listOf(Color(0xFFFF9800), Color(0xFFFF5722))), "🔥"),
    BrowseGenre("In Viaggio", Brush.linearGradient(listOf(Color(0xFF3F51B5), Color(0xFF2196F3))), "🚗"),
    BrowseGenre("Focus & Studio", Brush.linearGradient(listOf(Color(0xFF00796B), Color(0xFF009688))), "📚"),
    BrowseGenre("Hit Italia", Brush.linearGradient(listOf(Color(0xFF43A047), Color(0xFF1B5E20))), "🇮🇹"),
    BrowseGenre("Notte & Sonno", Brush.linearGradient(listOf(Color(0xFF1A237E), Color(0xFF311B92))), "🌙")
)

@Composable
fun SearchView(viewModel: SonoraViewModel) {
    val searchQuery by viewModel.searchQuery.collectAsState()
    val isSearchLoading by viewModel.isSearchLoading.collectAsState()
    val searchResults by viewModel.searchResults.collectAsState()
    val artistResults by viewModel.artistResults.collectAsState()
    val albumResults by viewModel.albumResults.collectAsState()
    val selectedTab by viewModel.selectedSearchTab.collectAsState()
    val recentSearches by viewModel.recentSearches.collectAsState()

    val tabs = listOf("Tutti", "Brani", "Artisti", "Album")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundDark)
            .padding(horizontal = 32.dp, vertical = 24.dp)
    ) {
        // Search bar header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { viewModel.search(it) },
                placeholder = { Text("Cosa vuoi ascoltare? Artisti, brani, album...", color = Color.Gray, fontSize = 14.sp) },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = "Cerca", tint = if (searchQuery.isNotBlank()) SpotifyGreen else Color.Gray)
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.clearSearch() }) {
                            Icon(Icons.Default.Close, contentDescription = "Cancella", tint = Color.Gray)
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = SurfaceContainerDark,
                    unfocusedContainerColor = SurfaceContainerDark,
                    focusedBorderColor = SpotifyGreen,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.08f),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White
                ),
                modifier = Modifier.weight(1f).height(54.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (searchQuery.isBlank()) {
            // Recent Searches Chips
            if (recentSearches.isNotEmpty()) {
                Text("RICERCHE RECENTI", color = Color(0xFF869585), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Spacer(modifier = Modifier.height(8.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(recentSearches) { recent ->
                        AssistChip(
                            onClick = { viewModel.search(recent) },
                            label = { Text(recent, color = Color.White, fontSize = 12.sp) },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = SurfaceContainerDark
                            ),
                            shape = RoundedCornerShape(20.dp),
                            trailingIcon = {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Rimuovi",
                                    tint = Color(0xFFA0A0A0),
                                    modifier = Modifier.size(14.dp).clickable { viewModel.removeRecentSearch(recent) }
                                )
                            }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }

            // Browse All Categories Grid
            Text("Sfoglia tutto", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, color = Color.White))
            Spacer(modifier = Modifier.height(14.dp))

            LazyVerticalGrid(
                columns = GridCells.Adaptive(160.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(browseGenres) { genre ->
                    Box(
                        modifier = Modifier
                            .height(100.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(genre.gradient)
                            .clickable { viewModel.search(genre.title) }
                            .padding(14.dp)
                    ) {
                        Text(
                            text = genre.title,
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Black,
                            modifier = Modifier.align(Alignment.TopStart).width(100.dp)
                        )
                        Text(
                            text = genre.iconEmoji,
                            fontSize = 32.sp,
                            modifier = Modifier.align(Alignment.BottomEnd)
                        )
                    }
                }
            }
        } else {
            // Filter Tabs
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                tabs.forEach { tab ->
                    val isSelected = selectedTab == tab
                    FilterChip(
                        selected = isSelected,
                        onClick = { viewModel.selectSearchTab(tab) },
                        label = { Text(tab, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SpotifyGreen,
                            selectedLabelColor = Color.Black,
                            containerColor = SurfaceContainerDark,
                            labelColor = Color.White
                        ),
                        shape = RoundedCornerShape(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (isSearchLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = SpotifyGreen)
                }
            } else if (searchResults.isEmpty() && artistResults.isEmpty() && albumResults.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.SearchOff, contentDescription = null, tint = Color(0xFFA0A0A0), modifier = Modifier.size(54.dp))
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("Nessun risultato trovato per \"$searchQuery\"", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text("Verifica l'ortografia o prova a cercare qualcos'altro.", color = Color(0xFFA0A0A0), fontSize = 13.sp)
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Top Artists Section
                    if ((selectedTab == "Tutti" || selectedTab == "Artisti") && artistResults.isNotEmpty()) {
                        item {
                            Text("Artisti", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(10.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                items(artistResults) { artist ->
                                    ArtistCard(
                                        artist = artist,
                                        onClick = { viewModel.navigateTo(Page.ArtistDetail(artist.name, artist.id)) }
                                    )
                                }
                            }
                        }
                    }

                    // Albums Section
                    if ((selectedTab == "Tutti" || selectedTab == "Album") && albumResults.isNotEmpty()) {
                        item {
                            Text("Album", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(10.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                items(albumResults) { album ->
                                    AlbumCard(
                                        album = album,
                                        onClick = { viewModel.navigateTo(Page.AlbumDetail(album.id, album.coverUrl, album.title, album.artistName)) }
                                    )
                                }
                            }
                        }
                    }

                    // Tracks Section
                    if ((selectedTab == "Tutti" || selectedTab == "Brani") && searchResults.isNotEmpty()) {
                        item {
                            Text("Brani", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        }
                        items(searchResults) { track ->
                            SearchTrackRow(
                                track = track,
                                onPlay = { viewModel.playTrack(track) },
                                onArtistClick = { viewModel.navigateTo(Page.ArtistDetail(track.artist)) },
                                onLike = { viewModel.toggleLike(track) },
                                isLiked = viewModel.isLiked(track),
                                onAddToPlaylist = { viewModel.openAddToPlaylistDialog(track) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchTrackRow(
    track: DesktopTrack,
    onPlay: () -> Unit,
    onArtistClick: () -> Unit,
    onLike: () -> Unit,
    isLiked: Boolean,
    onAddToPlaylist: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(SurfaceContainerDark)
            .clickable { onPlay() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF2A2A35)),
            contentAlignment = Alignment.Center
        ) {
            if (track.coverUrl.isNotEmpty()) {
                AsyncImage(url = track.coverUrl, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Default.MusicNote, contentDescription = null, tint = SpotifyGreen)
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(track.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(
                track.artist,
                color = Color(0xFFA0A0A0),
                fontSize = 12.sp,
                maxLines = 1,
                modifier = Modifier.clickable { onArtistClick() }
            )
        }

        IconButton(onClick = onLike) {
            Icon(
                if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                contentDescription = "Like",
                tint = if (isLiked) Color(0xFFEF4444) else Color(0xFFA0A0A0),
                modifier = Modifier.size(20.dp)
            )
        }

        IconButton(onClick = onAddToPlaylist) {
            Icon(
                Icons.Default.PlaylistAdd,
                contentDescription = "Aggiungi a Playlist",
                tint = Color(0xFFA0A0A0),
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun ArtistCard(
    artist: DesktopArtist,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(120.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceContainerDark)
            .clickable { onClick() }
            .padding(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(90.dp)
                .clip(CircleShape)
                .background(Color(0xFF2A2A35)),
            contentAlignment = Alignment.Center
        ) {
            if (artist.pictureUrl.isNotEmpty()) {
                AsyncImage(url = artist.pictureUrl, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Default.Person, contentDescription = null, tint = Color.White, modifier = Modifier.size(36.dp))
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(artist.name, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("Artista", color = Color(0xFF869585), fontSize = 11.sp)
    }
}

@Composable
private fun AlbumCard(
    album: DesktopAlbum,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(130.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceContainerDark)
            .clickable { onClick() }
            .padding(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(110.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF2A2A35)),
            contentAlignment = Alignment.Center
        ) {
            if (album.coverUrl.isNotEmpty()) {
                AsyncImage(url = album.coverUrl, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Default.Album, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(36.dp))
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(album.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(album.artistName.ifBlank { "Album" }, color = Color(0xFFA0A0A0), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}