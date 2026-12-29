package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.spotifyclone.desktop.data.EncryptedAudioCache
import com.example.spotifyclone.desktop.ui.theme.*
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel
import java.awt.FileDialog
import java.awt.Frame

@Composable
fun SettingsView(viewModel: SonoraViewModel) {
    val isEqEnabled by viewModel.isEqualizerEnabled.collectAsState()
    val audioQuality by viewModel.audioQuality.collectAsState()
    val volumeNorm by viewModel.volumeNormalization.collectAsState()
    val localTracks by viewModel.localTracks.collectAsState()

    var cacheClearedMessage by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundDark)
            .padding(horizontal = 32.dp, vertical = 24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // Header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(SurfaceContainerDark),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Settings, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(24.dp))
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column {
                Text(
                    text = "Impostazioni",
                    style = MaterialTheme.typography.displayLarge.copy(fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                )
                Text(
                    text = "Configura qualità audio, equalizzazione e preferenze di riproduzione",
                    color = Color(0xFFA0A0A0),
                    fontSize = 13.sp
                )
            }
        }

        // Section 1: Qualità Audio & DSP
        SettingsSection(title = "AUDIO & STREAMING") {
            SettingsRow(
                icon = Icons.Default.HighQuality,
                title = "Qualità di Streaming",
                subtitle = "Bitrate massimo per lo streaming musicale",
                trailing = {
                    Surface(
                        color = SpotifyGreen.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = audioQuality,
                            color = SpotifyGreen,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            )

            Divider(color = Color.White.copy(alpha = 0.05f))

            SettingsRow(
                icon = Icons.Default.GraphicEq,
                title = "Equalizzatore Hardware DSP",
                subtitle = "Regola frequenze a 5 bande, Bass Boost e preset",
                onClick = { viewModel.openEqualizerDialog() },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(
                            checked = isEqEnabled,
                            onCheckedChange = { viewModel.setEqualizerEnabled(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = SpotifyGreen,
                                uncheckedTrackColor = Color(0xFF2A2A35)
                            )
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color(0xFFA0A0A0))
                    }
                }
            )

            Divider(color = Color.White.copy(alpha = 0.05f))

            SettingsRow(
                icon = Icons.Default.VolumeUp,
                title = "Normalizzazione del Volume",
                subtitle = "Imposta lo stesso livello di volume per tutti i brani",
                trailing = {
                    Switch(
                        checked = volumeNorm,
                        onCheckedChange = { viewModel.volumeNormalization.value = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = SpotifyGreen,
                            uncheckedTrackColor = Color(0xFF2A2A35)
                        )
                    )
                }
            )
        }

        // Section 2: File Locali e Storage
        SettingsSection(title = "STORAGE E FILE LOCALI") {
            SettingsRow(
                icon = Icons.Default.FolderOpen,
                title = "Scansione Cartella Musica PC",
                subtitle = "${localTracks.size} brani trovati nel computer",
                onClick = {
                    val fd = FileDialog(null as Frame?, "Seleziona cartella musicale", FileDialog.LOAD)
                    fd.isVisible = true
                    if (fd.directory != null) {
                        viewModel.scanLocalFolder(fd.directory)
                    }
                },
                trailing = {
                    Button(
                        onClick = {
                            val fd = FileDialog(null as Frame?, "Seleziona cartella musicale", FileDialog.LOAD)
                            fd.isVisible = true
                            if (fd.directory != null) {
                                viewModel.scanLocalFolder(fd.directory)
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SurfaceContainerHighDark)
                    ) {
                        Text("Scegli Cartella", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            )

            Divider(color = Color.White.copy(alpha = 0.05f))

            SettingsRow(
                icon = Icons.Default.CleaningServices,
                title = "Svuota Cache Audio",
                subtitle = if (cacheClearedMessage) "Cache svuotata con successo!" else "Libera lo spazio su disco dei brani salvati temporaneamente",
                onClick = {
                    EncryptedAudioCache.clearCache()
                    cacheClearedMessage = true
                },
                trailing = {
                    OutlinedButton(
                        onClick = {
                            EncryptedAudioCache.clearCache()
                            cacheClearedMessage = true
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF4444)),
                        border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.4f))
                    ) {
                        Text("Svuota Cache", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            )
        }

        // Section 3: Info Applicazione
        SettingsSection(title = "INFORMAZIONI E LICENZE") {
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                androidx.compose.foundation.Image(
                    painter = androidx.compose.ui.res.painterResource("sonora_header_logo.png"),
                    contentDescription = "Sonora",
                    modifier = Modifier.height(36.dp),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit
                )
            }

            Divider(color = Color.White.copy(alpha = 0.05f))

            SettingsRow(
                icon = Icons.Default.Info,
                title = "Sonora Desktop",
                subtitle = "Versione 1.1.0 • Windows x64 Native Edition",
                trailing = {
                    Surface(color = SonicProPurpleContainer, shape = RoundedCornerShape(8.dp)) {
                        Text("VIP ATTIVO", color = SonicProPurple, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                }
            )

            Divider(color = Color.White.copy(alpha = 0.05f))

            SettingsRow(
                icon = Icons.Default.Computer,
                title = "Motore di Riproduzione",
                subtitle = "JavaFX 21 Media Foundation + Windows Native IPC Engine",
                trailing = {}
            )
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column {
        Text(
            text = title,
            color = Color(0xFF869585),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(SurfaceContainerDark)
                .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(16.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            content = content
        )
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Color(0xFF2A2A35)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(20.dp))
        }

        Spacer(modifier = Modifier.width(16.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Color(0xFFA0A0A0), fontSize = 12.sp)
        }

        trailing()
    }
}