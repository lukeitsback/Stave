package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.spotifyclone.desktop.ui.theme.*
import com.example.spotifyclone.desktop.ui.viewmodel.Page
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel

@Composable
fun PlayerView(viewModel: SonoraViewModel) {
    val currentTrack by viewModel.currentTrack.collectAsState()
    val isPlaying by viewModel.isPlaying.collectAsState()
    val progressSeconds by viewModel.progressSeconds.collectAsState()
    val volume by viewModel.volume.collectAsState()
    val isShuffle by viewModel.isShuffle.collectAsState()
    val repeatMode by viewModel.repeatMode.collectAsState()
    val currentPage by viewModel.currentPage.collectAsState()

    val track = currentTrack
    val isLiked = track?.let { viewModel.isLiked(it) } ?: false
    val duration = track?.durationSeconds ?: 0

    val formatTime = { sec: Int ->
        val m = sec / 60
        val s = sec % 60
        "%d:%02d".format(m, s)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(88.dp),
        color = Color(0xFF0E1010),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // ===== LEFT SECTION: Track Info & Like =====
            Row(
                modifier = Modifier.width(300.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (track != null) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF2A2A35)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (track.coverUrl.isNotEmpty()) {
                            AsyncImage(url = track.coverUrl, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(Icons.Default.MusicNote, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(28.dp))
                        }
                    }

                    Spacer(modifier = Modifier.width(14.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = track.artist,
                            color = Color(0xFFA0A0A0),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { viewModel.navigateTo(Page.ArtistDetail(track.artist)) }
                        )
                    }

                    IconButton(
                        onClick = { viewModel.toggleLike(track) },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            contentDescription = "Preferiti",
                            tint = if (isLiked) Color(0xFFEF4444) else Color(0xFFA0A0A0),
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    IconButton(
                        onClick = { viewModel.openAddToPlaylistDialog(track) },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Default.PlaylistAdd,
                            contentDescription = "Aggiungi a playlist",
                            tint = Color(0xFFA0A0A0),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1A1C1C)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = Color.Gray)
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Text("Nessun brano in riproduzione", color = Color(0xFF6B7280), fontSize = 13.sp)
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            // ===== CENTER SECTION: Controls & Progress Scrubber =====
            Column(
                modifier = Modifier.width(520.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Controls Row
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    IconButton(
                        onClick = { viewModel.toggleShuffle() },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Default.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (isShuffle) SpotifyGreen else Color(0xFFA0A0A0),
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    IconButton(
                        onClick = { viewModel.playPrevious() },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Default.SkipPrevious,
                            contentDescription = "Precedente",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(SpotifyGreen)
                            .clickable { viewModel.togglePlayPause() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play/Pausa",
                            tint = Color.Black,
                            modifier = Modifier.size(26.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    IconButton(
                        onClick = { viewModel.playNext() },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Default.SkipNext,
                            contentDescription = "Successivo",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    IconButton(
                        onClick = { viewModel.toggleRepeat() },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = when (repeatMode) {
                                2 -> Icons.Default.RepeatOne
                                else -> Icons.Default.Repeat
                            },
                            contentDescription = "Repeat",
                            tint = if (repeatMode > 0) SpotifyGreen else Color(0xFFA0A0A0),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Scrubber Slider
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formatTime(progressSeconds),
                        color = Color(0xFFA0A0A0),
                        fontSize = 11.sp,
                        modifier = Modifier.width(36.dp)
                    )

                    Slider(
                        value = if (duration > 0) progressSeconds.toFloat() else 0f,
                        onValueChange = { viewModel.seekTo(it.toInt()) },
                        valueRange = 0f..(if (duration > 0) duration.toFloat() else 100f),
                        modifier = Modifier.weight(1f).height(20.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = SpotifyGreen,
                            inactiveTrackColor = Color(0xFF2A2A35)
                        )
                    )

                    Text(
                        text = formatTime(duration),
                        color = Color(0xFFA0A0A0),
                        fontSize = 11.sp,
                        modifier = Modifier.width(36.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            // ===== RIGHT SECTION: Lyrics, Equalizer & Volume =====
            Row(
                modifier = Modifier.width(280.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                IconButton(
                    onClick = {
                        if (currentPage is Page.Lyrics) {
                            viewModel.navigateBack()
                        } else {
                            viewModel.navigateTo(Page.Lyrics)
                        }
                    },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Default.Mic,
                        contentDescription = "Testi",
                        tint = if (currentPage is Page.Lyrics) SpotifyGreen else Color(0xFFA0A0A0),
                        modifier = Modifier.size(20.dp)
                    )
                }

                IconButton(
                    onClick = { viewModel.openEqualizerDialog() },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Default.GraphicEq,
                        contentDescription = "Equalizzatore",
                        tint = if (viewModel.isEqualizerEnabled.value) SpotifyGreen else Color(0xFFA0A0A0),
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Icon(
                    imageVector = when {
                        volume <= 0.01f -> Icons.Default.VolumeMute
                        volume < 0.5f -> Icons.Default.VolumeDown
                        else -> Icons.Default.VolumeUp
                    },
                    contentDescription = "Volume",
                    tint = Color(0xFFA0A0A0),
                    modifier = Modifier.size(20.dp)
                )

                Slider(
                    value = volume,
                    onValueChange = { viewModel.setVolume((it * 100).toInt()) },
                    valueRange = 0f..1f,
                    modifier = Modifier.width(110.dp).height(20.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = SpotifyGreen,
                        inactiveTrackColor = Color(0xFF2A2A35)
                    )
                )
            }
        }
    }
}