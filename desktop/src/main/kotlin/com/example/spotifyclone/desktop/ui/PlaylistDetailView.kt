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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.spotifyclone.desktop.model.DesktopTrack
import com.example.spotifyclone.desktop.ui.theme.*
import com.example.spotifyclone.desktop.ui.viewmodel.Page
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

@Composable
fun PlaylistDetailView(
    playlistName: String,
    viewModel: SonoraViewModel
) {
    val playlists by viewModel.userPlaylists.collectAsState()
    val playlistCovers by viewModel.playlistCovers.collectAsState()

    val tracks = playlists[playlistName] ?: emptyList()
    val coverUrl = playlistCovers[playlistName]

    val totalDurationSeconds = tracks.sumOf { it.durationSeconds }
    val formatDuration = { sec: Int ->
        val m = sec / 60
        val s = sec % 60
        if (m > 60) "%d ore %d min".format(m / 60, m % 60) else "%d min %02d sec".format(m, s)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundDark)
            .padding(horizontal = 32.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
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
                Text("Playlist", color = Color(0xFFA0A0A0), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Hero Header
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF38235C), Color(0xFF19112B))
                        )
                    )
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(24.dp))
                    .padding(28.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(160.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF24163B))
                            .clickable {
                                val fd = FileDialog(null as Frame?, "Seleziona Copertina Playlist", FileDialog.LOAD)
                                fd.file = "*.png;*.jpg;*.jpeg;*.webp"
                                fd.isVisible = true
                                if (fd.directory != null && fd.file != null) {
                                    val path = File(fd.directory, fd.file).absolutePath
                                    val formattedUrl = "file:///${path.replace("\\", "/")}"
                                    viewModel.setPlaylistCover(playlistName, formattedUrl)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (coverUrl != null && coverUrl.isNotEmpty()) {
                            AsyncImage(url = coverUrl, modifier = Modifier.fillMaxSize())
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = Color(0xFFB388FF), modifier = Modifier.size(48.dp))
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("Cambia Cover", color = Color(0xFFA0A0A0), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(28.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text("PLAYLIST PERSONALE SONORA", color = Color(0xFFB388FF), fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 1.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = playlistName,
                            style = MaterialTheme.typography.headlineLarge.copy(
                                fontWeight = FontWeight.Black,
                                color = Color.White,
                                fontSize = 34.sp
                            )
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Creata da Luca • ${tracks.size} brani, ${formatDuration(totalDurationSeconds)}",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }

        // Action Buttons Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        if (tracks.isNotEmpty()) {
                            viewModel.playFromQueue(tracks, 0)
                        }
                    },
                    modifier = Modifier.height(48.dp),
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(24.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Riproduci", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }

                Spacer(modifier = Modifier.width(16.dp))

                OutlinedButton(
                    onClick = {
                        if (tracks.isNotEmpty()) {
                            viewModel.playFromQueue(tracks.shuffled(), 0)
                        }
                    },
                    modifier = Modifier.height(48.dp),
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f))
                ) {
                    Icon(Icons.Default.Shuffle, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Casuale", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }

                Spacer(modifier = Modifier.weight(1f))

                IconButton(
                    onClick = {
                        viewModel.deletePlaylist(playlistName)
                        viewModel.navigateBack()
                    }
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Elimina Playlist", tint = Color(0xFFEF4444))
                }
            }
        }

        // Tracks List
        if (tracks.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(SurfaceContainerDark),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.QueueMusic, contentDescription = null, tint = Color(0xFFA0A0A0), modifier = Modifier.size(48.dp))
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("Questa playlist è vuota", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text("Cerca brani e aggiungili usando l'icona + o dal menu", color = Color(0xFFA0A0A0), fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = { viewModel.navigateTo(Page.Search) },
                            colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Cerca Musica", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else {
            itemsIndexed(tracks) { index, track ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceContainerDark)
                        .clickable { viewModel.playFromQueue(tracks, index) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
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
                        Text(
                            track.artist,
                            color = Color(0xFFA0A0A0),
                            fontSize = 12.sp,
                            maxLines = 1,
                            modifier = Modifier.clickable { viewModel.navigateTo(Page.ArtistDetail(track.artist)) }
                        )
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
                        onClick = { viewModel.removeFromPlaylist(playlistName, track) },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Default.RemoveCircleOutline, contentDescription = "Rimuovi", tint = Color(0xFFEF4444), modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}
