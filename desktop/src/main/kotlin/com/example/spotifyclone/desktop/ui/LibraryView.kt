package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import com.example.spotifyclone.desktop.model.DesktopTrack
import com.example.spotifyclone.desktop.ui.theme.*
import com.example.spotifyclone.desktop.ui.viewmodel.Page
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel
import java.awt.FileDialog
import java.awt.Frame

@Composable
fun LibraryView(viewModel: SonoraViewModel) {
    val playlists by viewModel.userPlaylists.collectAsState()
    val playlistCovers by viewModel.playlistCovers.collectAsState()
    val likedTracks by viewModel.likedTracks.collectAsState()
    val followedArtists by viewModel.followedArtists.collectAsState()
    val localTracks by viewModel.localTracks.collectAsState()

    var selectedFilter by remember { mutableStateOf("Tutti") }
    val filters = listOf("Tutti", "Playlist", "Artisti", "Preferiti", "File Locali")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundDark)
            .padding(horizontal = 32.dp, vertical = 24.dp)
    ) {
        // Header with Action Buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "La Tua Libreria",
                    style = MaterialTheme.typography.displayLarge.copy(fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                )
                Text(
                    text = "Tutte le tue playlist, brani salvati e artisti preferiti",
                    color = Color(0xFFA0A0A0),
                    fontSize = 13.sp
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { viewModel.openImportPlaylistDialog() },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.15f))
                ) {
                    Icon(Icons.Default.FileUpload, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Importa", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = { viewModel.openCreatePlaylistDialog() },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = Color.Black, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Nuova Playlist", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Filter chips
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            filters.forEach { filter ->
                val isSelected = selectedFilter == filter
                FilterChip(
                    selected = isSelected,
                    onClick = { selectedFilter = filter },
                    label = { Text(filter, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal) },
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

        Spacer(modifier = Modifier.height(20.dp))

        LazyVerticalGrid(
            columns = GridCells.Adaptive(180.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            // 1. Liked Songs Card (Always shown in "Tutti" or "Preferiti")
            if (selectedFilter == "Tutti" || selectedFilter == "Preferiti") {
                item {
                    Box(
                        modifier = Modifier
                            .height(220.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF450AF5), Color(0xFF8E8EE5), Color(0xFF1DB954))
                                )
                            )
                            .clickable {
                                if (likedTracks.isNotEmpty()) {
                                    viewModel.playFromQueue(likedTracks, 0)
                                }
                            }
                            .padding(18.dp)
                    ) {
                        Column(modifier = Modifier.align(Alignment.TopStart)) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.2f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Favorite, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Brani che ti piacciono",
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Black,
                                lineHeight = 22.sp
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "${likedTracks.size} brani preferiti",
                                color = Color.White.copy(alpha = 0.9f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        if (likedTracks.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(SpotifyGreen)
                                    .align(Alignment.BottomEnd),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = Color.Black, modifier = Modifier.size(26.dp))
                            }
                        }
                    }
                }
            }

            // 2. Playlists Cards
            if (selectedFilter == "Tutti" || selectedFilter == "Playlist") {
                items(playlists.keys.toList()) { name ->
                    val tracks = playlists[name] ?: emptyList()
                    val cover = playlistCovers[name]
                    var menuExpanded by remember { mutableStateOf(false) }

                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(SurfaceContainerDark)
                            .clickable { viewModel.navigateTo(Page.PlaylistDetail(name)) }
                            .padding(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(140.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF24163B)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (cover != null && cover.isNotEmpty()) {
                                AsyncImage(url = cover, modifier = Modifier.fillMaxSize())
                            } else {
                                Icon(Icons.Default.QueueMusic, contentDescription = null, tint = Color(0xFFB388FF), modifier = Modifier.size(54.dp))
                            }

                            Box(modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                                IconButton(
                                    onClick = { menuExpanded = true },
                                    modifier = Modifier.size(28.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f))
                                ) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Opzioni", tint = Color.White, modifier = Modifier.size(16.dp))
                                }
                                DropdownMenu(
                                    expanded = menuExpanded,
                                    onDismissRequest = { menuExpanded = false },
                                    modifier = Modifier.background(SurfaceContainerHighDark)
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Elimina Playlist", color = Color(0xFFEF4444)) },
                                        onClick = {
                                            viewModel.deletePlaylist(name)
                                            menuExpanded = false
                                        },
                                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = Color(0xFFEF4444)) }
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = name,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${tracks.size} brani • Playlist",
                            color = Color(0xFFA0A0A0),
                            fontSize = 12.sp
                        )
                    }
                }
            }

            // 3. Followed Artists
            if (selectedFilter == "Tutti" || selectedFilter == "Artisti") {
                items(followedArtists.toList()) { artistName ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(SurfaceContainerDark)
                            .clickable { viewModel.navigateTo(Page.ArtistDetail(artistName)) }
                            .padding(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(110.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF2A2A35)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Person, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(48.dp))
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(artistName, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Artista Seguito", color = Color(0xFF869585), fontSize = 11.sp)
                    }
                }
            }

            // 4. Local Files
            if (selectedFilter == "File Locali") {
                item {
                    Box(
                        modifier = Modifier
                            .height(200.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(SurfaceContainerDark)
                            .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(16.dp))
                            .clickable {
                                val fd = FileDialog(null as Frame?, "Seleziona cartella musicale", FileDialog.LOAD)
                                fd.isVisible = true
                                if (fd.directory != null) {
                                    viewModel.scanLocalFolder(fd.directory)
                                }
                            }
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(44.dp))
                            Spacer(modifier = Modifier.height(10.dp))
                            Text("Scansiona Cartella PC", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text("${localTracks.size} brani locali trovati", color = Color(0xFFA0A0A0), fontSize = 12.sp)
                        }
                    }
                }

                items(localTracks) { track ->
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(SurfaceContainerDark)
                            .clickable { viewModel.playTrack(track) }
                            .padding(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF1E2824)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.AudioFile, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(40.dp))
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(track.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text(track.artist, color = Color(0xFFA0A0A0), fontSize = 11.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}