package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.spotifyclone.desktop.data.DesktopDataRepository
import com.example.spotifyclone.desktop.ui.theme.*
import com.example.spotifyclone.desktop.ui.viewmodel.Page
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel

@Composable
fun WrappedView(
    viewModel: SonoraViewModel,
    onNavigateHome: () -> Unit
) {
    val playHistory by viewModel.playHistory.collectAsState()
    val likedTracks by viewModel.likedTracks.collectAsState()
    val playlists by viewModel.userPlaylists.collectAsState()

    val totalMinutes = remember(playHistory) {
        (DesktopDataRepository.totalListenedSeconds / 60).coerceAtLeast(playHistory.size * 3)
    }

    val topArtist = remember(playHistory) {
        if (playHistory.isEmpty()) "Nessun artista"
        else playHistory.groupBy { it.artist }.maxByOrNull { it.value.size }?.key ?: "Nessun artista"
    }

    val topTrack = remember(playHistory) {
        if (playHistory.isEmpty()) "Nessun brano"
        else playHistory.groupBy { it.title }.maxByOrNull { it.value.size }?.key ?: "Nessun brano"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundDark)
            .padding(horizontal = 32.dp, vertical = 24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // Hero Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF8E2DE2), Color(0xFF4A00E0), Color(0xFF1DB954))
                    )
                )
                .border(1.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(24.dp))
                .padding(32.dp)
        ) {
            Column {
                Surface(color = Color.Black.copy(alpha = 0.4f), shape = RoundedCornerShape(8.dp)) {
                    Text("IL TUO ANNO IN MUSICA SU SONORA", color = Color(0xFF00FF66), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text("Sonora Wrapped 2026", color = Color.White, fontWeight = FontWeight.Black, fontSize = 38.sp)
                Spacer(modifier = Modifier.height(6.dp))
                Text("Le tue statistiche di ascolto HD calcolate in tempo reale.", color = Color.White.copy(alpha = 0.9f), fontSize = 15.sp)
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = onNavigateHome,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Text("Torna alla Home", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Stats Grid
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            WrappedStatCard(
                icon = Icons.Default.AccessTime,
                title = "Minuti Totali di Ascolto",
                value = "$totalMinutes min",
                subtitle = "Nel top 5% degli ascoltatori VIP",
                color = Color(0xFF1E1E28),
                modifier = Modifier.weight(1f)
            )
            WrappedStatCard(
                icon = Icons.Default.Mic,
                title = "Artista Più Ascoltato",
                value = topArtist,
                subtitle = "La tua colonna sonora preferita",
                color = Color(0xFF241F32),
                modifier = Modifier.weight(1f)
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            WrappedStatCard(
                icon = Icons.Default.QueueMusic,
                title = "Brano Più Ascoltato",
                value = topTrack,
                subtitle = "Il tuo pezzo indimenticabile del 2026",
                color = Color(0xFF1E2824),
                modifier = Modifier.weight(1f)
            )
            WrappedStatCard(
                icon = Icons.Default.Favorite,
                title = "Brani nella Tua Libreria",
                value = "${likedTracks.size} brani salvati",
                subtitle = "Playlist create: ${playlists.size}",
                color = Color(0xFF281E20),
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun WrappedStatCard(
    icon: ImageVector,
    title: String,
    value: String,
    subtitle: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(160.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(color)
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
            .padding(20.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(36.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.1f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(20.dp))
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(title, color = Color(0xFFA0A0A0), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(value, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Spacer(modifier = Modifier.height(4.dp))
            Text(subtitle, color = Color(0xFF869585), fontSize = 12.sp)
        }
    }
}