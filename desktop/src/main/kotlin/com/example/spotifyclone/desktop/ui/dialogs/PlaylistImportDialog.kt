package com.example.spotifyclone.desktop.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Link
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
import com.example.spotifyclone.desktop.network.DesktopDeezerService
import com.example.spotifyclone.desktop.ui.theme.SpotifyGreen
import com.example.spotifyclone.desktop.ui.theme.SurfaceContainerDark
import com.example.spotifyclone.desktop.ui.theme.SurfaceContainerHighDark
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

@Composable
fun PlaylistImportDialog(viewModel: SonoraViewModel) {
    val scope = rememberCoroutineScope()
    var playlistName by remember { mutableStateOf("") }
    var spotifyUrl by remember { mutableStateOf("") }
    var selectedFile by remember { mutableStateOf<File?>(null) }
    var isImporting by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("") }

    Dialog(onDismissRequest = { if (!isImporting) viewModel.closeImportPlaylistDialog() }) {
        Box(
            modifier = Modifier
                .width(480.dp)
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
                            Icon(Icons.Default.FileUpload, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(22.dp))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Text("Importa Playlist", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                    if (!isImporting) {
                        IconButton(onClick = { viewModel.closeImportPlaylistDialog() }) {
                            Icon(Icons.Default.Close, contentDescription = "Chiudi", tint = Color(0xFFA0A0A0))
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    "Importa le tue tracce preferite direttamente da file CSV / M3U esportati da Spotify o da altre piattaforme.",
                    color = Color(0xFFA0A0A0),
                    fontSize = 12.sp
                )

                Spacer(modifier = Modifier.height(20.dp))

                // Playlist Name
                Text("Nome Playlist Destinazione", color = Color(0xFF869585), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = playlistName,
                    onValueChange = { playlistName = it },
                    placeholder = { Text("es. Playlist Importata", color = Color.Gray, fontSize = 13.sp) },
                    singleLine = true,
                    enabled = !isImporting,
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

                Spacer(modifier = Modifier.height(16.dp))

                // File Selection Card
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(SurfaceContainerDark)
                        .border(1.dp, if (selectedFile != null) SpotifyGreen else Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                        .clickable(enabled = !isImporting) {
                            val fd = FileDialog(null as Frame?, "Seleziona File Playlist CSV o M3U", FileDialog.LOAD)
                            fd.file = "*.csv;*.m3u;*.m3u8;*.txt"
                            fd.isVisible = true
                            if (fd.directory != null && fd.file != null) {
                                val file = File(fd.directory, fd.file)
                                selectedFile = file
                                if (playlistName.isBlank()) {
                                    playlistName = file.nameWithoutExtension
                                }
                            }
                        }
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.QueueMusic,
                            contentDescription = null,
                            tint = if (selectedFile != null) SpotifyGreen else Color(0xFFA0A0A0),
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = selectedFile?.name ?: "Clicca qui per selezionare file .CSV o .M3U",
                            color = if (selectedFile != null) Color.White else Color(0xFFA0A0A0),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (selectedFile != null) {
                            Text(
                                text = "File pronto per l'importazione",
                                color = SpotifyGreen,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                if (statusMessage.isNotBlank()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = statusMessage,
                        color = SpotifyGreen,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                if (isImporting) {
                    Spacer(modifier = Modifier.height(12.dp))
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = SpotifyGreen,
                        trackColor = Color(0xFF2A2A35)
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.closeImportPlaylistDialog() },
                        enabled = !isImporting,
                        modifier = Modifier.weight(1f).height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                    ) {
                        Text("Annulla")
                    }
                    Button(
                        onClick = {
                            val targetFile = selectedFile ?: return@Button
                            val name = if (playlistName.isNotBlank()) playlistName.trim() else targetFile.nameWithoutExtension
                            isImporting = true
                            statusMessage = "Analisi del file..."

                            scope.launch {
                                val importedTracks = parsePlaylistFile(targetFile)
                                withContext(Dispatchers.Main) {
                                    statusMessage = "Risoluzione tracce (${importedTracks.size} brani)..."
                                }

                                viewModel.createPlaylist(name)
                                for (query in importedTracks) {
                                    try {
                                        val results = DesktopDeezerService.searchTracks(query, 1)
                                        if (results.isNotEmpty()) {
                                            viewModel.addToPlaylist(name, results.first())
                                        }
                                    } catch (_: Exception) {}
                                }

                                withContext(Dispatchers.Main) {
                                    isImporting = false
                                    viewModel.closeImportPlaylistDialog()
                                }
                            }
                        },
                        enabled = selectedFile != null && !isImporting,
                        modifier = Modifier.weight(1f).height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen)
                    ) {
                        Text(if (isImporting) "Importazione..." else "Avvia Import", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private suspend fun parsePlaylistFile(file: File): List<String> = withContext(Dispatchers.IO) {
    val lines = file.readLines()
    val queries = mutableListOf<String>()

    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.isBlank() || trimmed.startsWith("#")) continue

        if (trimmed.contains(",")) {
            // CSV format: Track name, Artist name, Album
            val parts = trimmed.split(",")
            if (parts.size >= 2) {
                val title = parts[0].replace("\"", "").trim()
                val artist = parts[1].replace("\"", "").trim()
                if (title.isNotBlank() && !title.equals("Track Name", ignoreCase = true)) {
                    queries.add("$title $artist")
                }
            }
        } else {
            // Plain text or M3U path
            val cleanName = File(trimmed).nameWithoutExtension
            if (cleanName.isNotBlank()) {
                queries.add(cleanName)
            }
        }
    }
    queries
}
