package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.spotifyclone.desktop.data.DesktopDataRepository
import com.example.spotifyclone.desktop.network.DesktopDeezerService
import com.example.spotifyclone.desktop.model.DesktopTrack
@Composable
fun AlbumView(
    albumTitle: String,
    albumId: String,
    artistName: String,
    onBack: () -> Unit,
    onTrackSelect: (DesktopTrack, List<DesktopTrack>) -> Unit,
    onArtistSelect: (String, String) -> Unit
) {
    var albumTracks by remember { mutableStateOf<List<DesktopTrack>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(albumTitle, albumId, artistName) {
        isLoading = true
        if (albumId.isNotBlank()) {
            albumTracks = DesktopDeezerService.getAlbumTracks(albumId)
        } else {
            val results = DesktopDeezerService.searchTracks("album:\"$albumTitle\"", 25)
            albumTracks = if (results.isNotEmpty()) results else DesktopDeezerService.searchTracks("$artistName $albumTitle", 20)
        }
        isLoading = false
    }

    val releaseYear = remember { (2014..2025).random() }
    val albumCover = albumTracks.firstOrNull()?.coverUrl ?: ""

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(42.dp).clip(CircleShape).background(Color(0xFF2A2A35))
                ) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Indietro", tint = Color.White)
                }
                Spacer(modifier = Modifier.width(16.dp))
                Text("Dettaglio Album", color = Color(0xFFA0A0A0), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(modifier = Modifier.height(20.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF2B3A4A), Color(0xFF161E27))
                        )
                    )
                    .padding(28.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(170.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF111116)),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            url = albumCover,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Spacer(modifier = Modifier.width(28.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("ALBUM D'STUDIO • $releaseYear", color = Color(0xFF1DB954), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = albumTitle,
                            style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Black, color = Color.White)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Di $artistName • ${if (albumTracks.isNotEmpty()) "${albumTracks.size} brani" else "Audio 320 kbps"}",
                            style = MaterialTheme.typography.bodyLarge.copy(color = Color(0xFFB0B0B0)),
                            modifier = Modifier.clickable { onArtistSelect(artistName, "") }
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        Row {
                            Button(
                                onClick = { if (albumTracks.isNotEmpty()) onTrackSelect(albumTracks[0], albumTracks) },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1DB954), contentColor = Color.White),
                                shape = RoundedCornerShape(22.dp),
                                contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp)
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Riproduci Album", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            }
                        }
                    }
                }
            }
        }

        item {
            Text("Tracce dell'Album", style = MaterialTheme.typography.titleLarge.copy(color = Color.White, fontWeight = FontWeight.Bold))
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (isLoading) {
            item {
                Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color(0xFF1DB954))
                }
            }
        } else if (albumTracks.isEmpty()) {
            item {
                Text("Nessuna traccia recuperata per questo album su Deezer.", color = Color.Gray)
            }
        } else {
            itemsIndexed(albumTracks) { index, track ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onTrackSelect(track, albumTracks) }
                        .background(if (index % 2 == 0) Color(0xFF181820) else Color.Transparent)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${index + 1}", color = Color(0xFF808080), modifier = Modifier.width(28.dp), fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.width(16.dp))
                    Box(
                        modifier = Modifier.size(42.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF2A2A35)),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            url = track.coverUrl,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(track.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artist, color = Color(0xFF909090), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    var liked by remember { mutableStateOf(DesktopDataRepository.isLiked(track)) }
                    IconButton(onClick = { liked = DesktopDataRepository.toggleLike(track) }) {
                        Icon(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder, contentDescription = "Preferito", tint = if (liked) Color(0xFF1DB954) else Color.Gray)
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(40.dp)) }
    }
}
