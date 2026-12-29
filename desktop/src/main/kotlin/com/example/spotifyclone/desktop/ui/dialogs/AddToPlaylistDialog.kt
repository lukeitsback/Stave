package com.example.spotifyclone.desktop.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.spotifyclone.desktop.model.DesktopTrack
import com.example.spotifyclone.desktop.ui.theme.SpotifyGreen
import com.example.spotifyclone.desktop.ui.theme.SurfaceContainerDark
import com.example.spotifyclone.desktop.ui.theme.SurfaceContainerHighDark
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel

@Composable
fun AddToPlaylistDialog(
    track: DesktopTrack,
    viewModel: SonoraViewModel
) {
    val playlists by viewModel.userPlaylists.collectAsState()

    Dialog(onDismissRequest = { viewModel.closeAddToPlaylistDialog() }) {
        Box(
            modifier = Modifier
                .width(420.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF161818))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(24.dp))
                .padding(24.dp)
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(SpotifyGreen.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.PlaylistAdd, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(22.dp))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text("Aggiungi a Playlist", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Text(track.title, color = Color(0xFFA0A0A0), fontSize = 12.sp, maxLines = 1)
                        }
                    }
                    IconButton(onClick = { viewModel.closeAddToPlaylistDialog() }) {
                        Icon(Icons.Default.Close, contentDescription = "Chiudi", tint = Color(0xFFA0A0A0))
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Create new playlist shortcut
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(SurfaceContainerDark)
                        .clickable {
                            viewModel.closeAddToPlaylistDialog()
                            viewModel.openCreatePlaylistDialog()
                        }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(SpotifyGreen),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = Color.Black, modifier = Modifier.size(20.dp))
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Text("Crea nuova playlist", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (playlists.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Nessuna playlist creata", color = Color(0xFFA0A0A0), fontSize = 13.sp)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(playlists.keys.toList()) { playlistName ->
                            val tracksInPlaylist = playlists[playlistName] ?: emptyList()
                            val isAlreadyIn = tracksInPlaylist.any { it.id == track.id }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(SurfaceContainerHighDark)
                                    .clickable {
                                        if (isAlreadyIn) {
                                            viewModel.removeFromPlaylist(playlistName, track)
                                        } else {
                                            viewModel.addToPlaylist(playlistName, track)
                                        }
                                        viewModel.closeAddToPlaylistDialog()
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF2A2A35)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.QueueMusic, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(playlistName, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    Text("${tracksInPlaylist.size} brani", color = Color(0xFFA0A0A0), fontSize = 11.sp)
                                }
                                if (isAlreadyIn) {
                                    Icon(Icons.Default.Check, contentDescription = "Aggiunto", tint = SpotifyGreen, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
