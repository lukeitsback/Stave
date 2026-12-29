package com.example.spotifyclone.desktop.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlaylistAdd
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
import com.example.spotifyclone.desktop.ui.AsyncImage
import com.example.spotifyclone.desktop.ui.theme.SpotifyGreen
import com.example.spotifyclone.desktop.ui.theme.SurfaceContainerDark
import com.example.spotifyclone.desktop.ui.theme.SurfaceContainerHighDark
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

@Composable
fun CreatePlaylistDialog(viewModel: SonoraViewModel) {
    var playlistName by remember { mutableStateOf("") }
    var coverPath by remember { mutableStateOf("") }

    Dialog(onDismissRequest = { viewModel.closeCreatePlaylistDialog() }) {
        Box(
            modifier = Modifier
                .width(440.dp)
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
                        Text("Nuova Playlist", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = { viewModel.closeCreatePlaylistDialog() }) {
                        Icon(Icons.Default.Close, contentDescription = "Chiudi", tint = Color(0xFFA0A0A0))
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Cover Image Selector
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(100.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(SurfaceContainerHighDark)
                            .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(14.dp))
                            .clickable {
                                val fd = FileDialog(null as Frame?, "Seleziona Immagine di Copertina", FileDialog.LOAD)
                                fd.file = "*.png;*.jpg;*.jpeg;*.webp"
                                fd.isVisible = true
                                if (fd.directory != null && fd.file != null) {
                                    val path = File(fd.directory, fd.file).absolutePath
                                    coverPath = "file:///${path.replace("\\", "/")}"
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (coverPath.isNotBlank()) {
                            AsyncImage(url = coverPath, modifier = Modifier.fillMaxSize())
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(28.dp))
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("Scegli Cover", color = Color(0xFFA0A0A0), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(16.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text("Nome della Playlist", color = Color(0xFF869585), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(6.dp))
                        OutlinedTextField(
                            value = playlistName,
                            onValueChange = { playlistName = it },
                            placeholder = { Text("La mia playlist #1", color = Color.Gray, fontSize = 13.sp) },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = SurfaceContainerDark,
                                unfocusedContainerColor = SurfaceContainerDark,
                                focusedBorderColor = SpotifyGreen,
                                unfocusedBorderColor = Color.White.copy(alpha = 0.1f),
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.closeCreatePlaylistDialog() },
                        modifier = Modifier.weight(1f).height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                    ) {
                        Text("Annulla")
                    }
                    Button(
                        onClick = {
                            if (playlistName.isNotBlank()) {
                                viewModel.createPlaylist(playlistName.trim(), coverPath)
                                viewModel.closeCreatePlaylistDialog()
                            }
                        },
                        enabled = playlistName.isNotBlank(),
                        modifier = Modifier.weight(1f).height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen)
                    ) {
                        Text("Crea Playlist", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
