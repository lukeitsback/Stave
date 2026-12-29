package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.spotifyclone.desktop.network.LyricLine
import com.example.spotifyclone.desktop.ui.theme.SpotifyGreen

@Composable
fun SincronizedLyricsView(
    lyrics: List<LyricLine>,
    currentSeconds: Int,
    onLineClick: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    // Find currently active line
    val activeIndex = lyrics.indexOfLast { it.timestampSeconds <= currentSeconds }

    // Auto-scroll to active index when it changes
    LaunchedEffect(activeIndex) {
        if (activeIndex >= 0) {
            val centerOffset = 3
            val targetIndex = (activeIndex - centerOffset).coerceAtLeast(0)
            listState.animateScrollToItem(targetIndex, scrollOffset = 0)
        }
    }

    if (lyrics.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Testo non disponibile per questo brano",
                    color = Color(0xFFA0A0A0),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "I testi sincronizzati vengono caricati automaticamente quando disponibili.",
                    color = Color(0xFF6B7280),
                    fontSize = 13.sp
                )
            }
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 120.dp, horizontal = 48.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        itemsIndexed(lyrics) { index, line ->
            val isActive = index == activeIndex
            val isPassed = index < activeIndex

            val color = when {
                isActive -> SpotifyGreen
                isPassed -> Color.White
                else -> Color.White.copy(alpha = 0.35f)
            }

            val fontSize = if (isActive) 32.sp else 24.sp
            val fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.Bold

            Text(
                text = line.text,
                color = color,
                fontSize = fontSize,
                fontWeight = fontWeight,
                lineHeight = if (isActive) 40.sp else 32.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (onLineClick != null) Modifier.clickable { onLineClick(line.timestampSeconds) }
                        else Modifier
                    )
            )
        }
    }
}
