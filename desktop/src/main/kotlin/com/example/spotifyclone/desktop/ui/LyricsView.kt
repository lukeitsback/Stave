package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.example.spotifyclone.desktop.network.LyricLine
import com.example.spotifyclone.desktop.network.LyricsService
import com.example.spotifyclone.desktop.ui.theme.BackgroundDark
import com.example.spotifyclone.desktop.ui.theme.SpotifyGreen
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel

@Composable
fun LyricsView(viewModel: SonoraViewModel) {
    val currentTrack by viewModel.currentTrack.collectAsState()
    val progressSeconds by viewModel.progressSeconds.collectAsState()

    var lyrics by remember { mutableStateOf<List<LyricLine>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }

    LaunchedEffect(currentTrack) {
        val track = currentTrack
        if (track != null) {
            isLoading = true
            lyrics = LyricsService.fetchSyncedLyrics(artist = track.artist, track = track.title)
            isLoading = false
        } else {
            lyrics = emptyList()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundDark)
    ) {
        if (isLoading) {
            CircularProgressIndicator(color = SpotifyGreen, modifier = Modifier.align(Alignment.Center))
        } else {
            SincronizedLyricsView(
                lyrics = lyrics,
                currentSeconds = progressSeconds,
                onLineClick = { viewModel.seekTo(it) },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
