package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import java.util.Calendar

@Composable
fun HomeView(viewModel: SonoraViewModel) {
    val topCharts by viewModel.topCharts.collectAsState()
    val quickPicks by viewModel.quickPicks.collectAsState()
    val playHistory by viewModel.playHistory.collectAsState()
    val likedTracks by viewModel.likedTracks.collectAsState()
    val isHomeLoading by viewModel.isHomeLoading.collectAsState()

    val greeting = remember {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        when (hour) {
            in 5..11 -> "Buongiorno"
            in 12..17 -> "Buon pomeriggio"
            in 18..22 -> "Buonasera"
            else -> "Buonanotte"
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundDark)
            .padding(horizontal = 32.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp)
    ) {
        // 1. Top Header with Greeting & VIP Status
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "$greeting, Luca",
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 28.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                    )
                    Text(
                        text = "Ascolta senza limiti in qualità HD Lossless 320kbps",
                        color = Color(0xFFA0A0A0),
                        fontSize = 13.sp
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { viewModel.openNotificationsDialog() },
                        modifier = Modifier.clip(CircleShape).background(SurfaceContainerDark)
                    ) {
                        Icon(Icons.Default.Notifications, contentDescription = "Notifiche", tint = Color.White)
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    IconButton(
                        onClick = { viewModel.openEditProfileDialog() },
                        modifier = Modifier.clip(CircleShape).background(SurfaceContainerDark)
                    ) {
                        Icon(Icons.Default.Person, contentDescription = "Profilo", tint = Color.White)
                    }
                }
            }
        }

        // 2. VIP Banner Card
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF0F381E), Color(0xFF1E1E26), Color(0xFF2D124D))
                        )
                    )
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(20.dp))
                    .padding(24.dp)
            ) {
                Column(modifier = Modifier.align(Alignment.CenterStart)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            androidx.compose.foundation.Canvas(modifier = Modifier.size(22.dp)) {
                                val w = size.width
                                val h = size.height
                                val barWidth = w * 0.14f
                                val gap = w * 0.12f
                                val startX = (w - (4 * barWidth + 3 * gap)) / 2f
                                val heights = listOf(0.40f, 0.95f, 0.65f, 0.35f)
                                heights.forEachIndexed { i, frac ->
                                    val barH = h * frac
                                    val x = startX + i * (barWidth + gap)
                                    val y = (h - barH) / 2f
                                    drawRoundRect(
                                        color = Color.White,
                                        topLeft = androidx.compose.ui.geometry.Offset(x, y),
                                        size = androidx.compose.ui.geometry.Size(barWidth, barH),
                                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2f, barWidth / 2f)
                                    )
                                }
                            }
                            Text(
                                text = "SONORA",
                                style = androidx.compose.ui.text.TextStyle(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 18.sp,
                                    letterSpacing = 3.sp,
                                    color = Color.White
                                )
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Surface(
                            color = SpotifyGreen,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                "VIP PREMIUM",
                                color = Color.Black,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Black,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        "Esperienza Sonora Completa",
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Black
                    )
                    Text(
                        "Streaming illimitato, Equalizzatore hardware e testi sincronizzati attivi.",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 13.sp
                    )
                }

                Button(
                    onClick = {
                        if (topCharts.isNotEmpty()) {
                            viewModel.playFromQueue(topCharts, 0)
                        }
                    },
                    modifier = Modifier.align(Alignment.BottomEnd).height(44.dp),
                    shape = RoundedCornerShape(22.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Riproduci Mix", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            }
        }

        // 3. Quick Picks Grid (2x3 or 2x4)
        if (quickPicks.isNotEmpty()) {
            item {
                Text(
                    text = "Scelti per te",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                )
                Spacer(modifier = Modifier.height(14.dp))

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    quickPicks.chunked(2).forEach { rowTracks ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            rowTracks.forEach { track ->
                                QuickPickCard(
                                    track = track,
                                    onClick = { viewModel.playTrack(track) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (rowTracks.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        // 4. Top Charts Carousel
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Top Brani del Momento",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                )
                Text(
                    text = "Vedi tutti",
                    color = SpotifyGreen,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { viewModel.navigateTo(Page.Search) }
                )
            }
            Spacer(modifier = Modifier.height(14.dp))

            if (isHomeLoading && topCharts.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = SpotifyGreen)
                }
            } else {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(topCharts) { track ->
                        MusicCard(
                            track = track,
                            onClick = { viewModel.playTrack(track) },
                            onArtistClick = { viewModel.navigateTo(Page.ArtistDetail(track.artist)) },
                            onAddToPlaylist = { viewModel.openAddToPlaylistDialog(track) }
                        )
                    }
                }
            }
        }

        // 5. Recently Played Carousel
        if (playHistory.isNotEmpty()) {
            item {
                Text(
                    text = "Ascoltati di recente",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                )
                Spacer(modifier = Modifier.height(14.dp))

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(playHistory.take(15)) { track ->
                        MusicCard(
                            track = track,
                            onClick = { viewModel.playTrack(track) },
                            onArtistClick = { viewModel.navigateTo(Page.ArtistDetail(track.artist)) },
                            onAddToPlaylist = { viewModel.openAddToPlaylistDialog(track) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickPickCard(
    track: DesktopTrack,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .height(56.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(SurfaceContainerDark)
            .clickable { onClick() }
            .padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .background(Color(0xFF2A2A35)),
            contentAlignment = Alignment.Center
        ) {
            if (track.coverUrl.isNotEmpty()) {
                AsyncImage(url = track.coverUrl, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Default.MusicNote, contentDescription = null, tint = SpotifyGreen)
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = track.artist,
                color = Color(0xFFA0A0A0),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(SpotifyGreen),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
fun MusicCard(
    track: DesktopTrack,
    onClick: () -> Unit,
    onArtistClick: () -> Unit = {},
    onAddToPlaylist: () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .width(150.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceContainerDark)
            .clickable { onClick() }
            .padding(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(130.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF2A2A35)),
            contentAlignment = Alignment.Center
        ) {
            if (track.coverUrl.isNotEmpty()) {
                AsyncImage(url = track.coverUrl, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Default.MusicNote, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(36.dp))
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = track.title,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = track.artist,
            color = Color(0xFFA0A0A0),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable { onArtistClick() }
        )
    }
}