package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import com.example.spotifyclone.desktop.model.DesktopTrack
import com.example.spotifyclone.desktop.network.DesktopDeezerService
import com.example.spotifyclone.desktop.ui.theme.*
import com.example.spotifyclone.desktop.ui.viewmodel.Page
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel
import kotlinx.coroutines.async

@Composable
fun ArtistView(
    artistName: String,
    artistId: String = "",
    viewModel: SonoraViewModel
) {
    var artistTracks by remember(artistName) { mutableStateOf<List<DesktopTrack>>(emptyList()) }
    var albums by remember(artistName) { mutableStateOf<List<DesktopAlbum>>(emptyList()) }
    var isLoading by remember(artistName) { mutableStateOf(true) }
    var isFollowed by remember(artistName) { mutableStateOf(viewModel.isArtistFollowed(artistName)) }

    val monthlyListeners = remember(artistName) {
        val seed = artistName.hashCode()
        val rnd = kotlin.math.abs(seed % 5000000) + 1200000
        rnd
    }

    LaunchedEffect(artistName, artistId) {
        isLoading = true
        if (artistId.isNotBlank()) {
            val tRes = async { DesktopDeezerService.getArtistTopTracks(artistId, 25) }
            val aRes = async { DesktopDeezerService.getArtistAlbums(artistId, 20) }
            artistTracks = tRes.await()
            albums = aRes.await()
        } else {
            val foundArtist = DesktopDeezerService.searchArtists(artistName, 1).firstOrNull()
            if (foundArtist != null) {
                val tRes = async { DesktopDeezerService.getArtistTopTracks(foundArtist.id, 25) }
                val aRes = async { DesktopDeezerService.getArtistAlbums(foundArtist.id, 20) }
                artistTracks = tRes.await()
                albums = aRes.await()
            } else {
                artistTracks = DesktopDeezerService.searchTracks("artist:\"$artistName\"", 25)
                if (artistTracks.isEmpty()) {
                    artistTracks = DesktopDeezerService.searchTracks(artistName, 25)
                }
                albums = emptyList()
            }
        }
        isLoading = false
    }

    val heroPictureUrl = artistTracks.firstOrNull()?.coverUrl ?: ""

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundDark)
            .padding(horizontal = 32.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp)
    ) {
        item {
            // Back Button
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { viewModel.navigateBack() },
                    modifier = Modifier.size(40.dp).clip(CircleShape).background(SurfaceContainerDark)
                ) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Indietro", tint = Color.White)
                }
                Spacer(modifier = Modifier.width(16.dp))
                Text("Profilo Artista", color = Color(0xFFA0A0A0), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Hero Header
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xFF2C3E50), Color(0xFF161818))
                        )
                    )
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(24.dp))
                    .padding(28.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(160.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF2A2A35)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (heroPictureUrl.isNotEmpty()) {
                            AsyncImage(url = heroPictureUrl, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(Icons.Default.Person, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(72.dp))
                        }
                    }

                    Spacer(modifier = Modifier.width(28.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Verified, contentDescription = "Verificato", tint = SpotifyGreen, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("ARTISTA VERIFICATO", color = SpotifyGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = artistName,
                            style = MaterialTheme.typography.headlineLarge.copy(
                                fontWeight = FontWeight.Black,
                                color = Color.White,
                                fontSize = 36.sp
                            )
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "%,d ascoltatori mensili su Sonora".format(monthlyListeners),
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 14.sp
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Button(
                                onClick = {
                                    if (artistTracks.isNotEmpty()) {
                                        viewModel.playFromQueue(artistTracks, 0)
                                    }
                                },
                                shape = RoundedCornerShape(20.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                                modifier = Modifier.height(40.dp)
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Riproduci", color = Color.Black, fontWeight = FontWeight.Bold)
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            OutlinedButton(
                                onClick = {
                                    isFollowed = viewModel.toggleFollowArtist(artistName)
                                },
                                shape = RoundedCornerShape(20.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = if (isFollowed) SpotifyGreen else Color.White
                                ),
                                border = BorderStroke(1.dp, if (isFollowed) SpotifyGreen else Color.White.copy(alpha = 0.3f)),
                                modifier = Modifier.height(40.dp)
                            ) {
                                Text(if (isFollowed) "Seguito" else "Segui", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // Popular Tracks
        item {
            Text("Brani più popolari", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, color = Color.White))
        }

        if (isLoading) {
            item {
                Box(modifier = Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = SpotifyGreen)
                }
            }
        } else {
            itemsIndexed(artistTracks.take(10)) { index, track ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceContainerDark)
                        .clickable { viewModel.playFromQueue(artistTracks, index) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${index + 1}",
                        color = Color(0xFFA0A0A0),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(28.dp)
                    )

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
                        Text(track.album.ifBlank { artistName }, color = Color(0xFFA0A0A0), fontSize = 12.sp, maxLines = 1)
                    }

                    val durationStr = "%d:%02d".format(track.durationSeconds / 60, track.durationSeconds % 60)
                    Text(durationStr, color = Color(0xFFA0A0A0), fontSize = 13.sp)

                    Spacer(modifier = Modifier.width(12.dp))

                    IconButton(
                        onClick = { viewModel.toggleLike(track) },
                        modifier = Modifier.size(36.dp)
                    ) {
                        val isLiked = viewModel.isLiked(track)
                        Icon(
                            if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            contentDescription = null,
                            tint = if (isLiked) Color(0xFFEF4444) else Color(0xFFA0A0A0),
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = { viewModel.openAddToPlaylistDialog(track) },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Default.PlaylistAdd, contentDescription = null, tint = Color(0xFFA0A0A0), modifier = Modifier.size(20.dp))
                    }
                }
            }
        }

        // Discography / Albums
        if (albums.isNotEmpty()) {
            item {
                Text("Discografia e Album", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, color = Color.White))
                Spacer(modifier = Modifier.height(12.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(albums) { album ->
                        Column(
                            modifier = Modifier
                                .width(140.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SurfaceContainerDark)
                                .clickable {
                                    viewModel.navigateTo(Page.AlbumDetail(album.id, album.coverUrl, album.title, artistName))
                                }
                                .padding(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(120.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF2A2A35)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (album.coverUrl.isNotEmpty()) {
                                    AsyncImage(url = album.coverUrl, modifier = Modifier.fillMaxSize())
                                } else {
                                    Icon(Icons.Default.Album, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(40.dp))
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(album.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Album", color = Color(0xFFA0A0A0), fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}
