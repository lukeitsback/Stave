package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

private val imageClient = OkHttpClient.Builder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.SECONDS)
    .build()

// Thread-safe in-memory cache (written from Dispatchers.IO, read from the UI thread).
private val imageCache = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

@Composable
fun AsyncImage(
    url: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholderColor: Color = Color(0xFF2A2A35),
    iconTint: Color = Color(0xFF1DB954)
) {
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(imageCache[url]) }

    if (url.isNotBlank() && bitmap == null) {
        LaunchedEffect(url) {
            withContext(Dispatchers.IO) {
                try {
                    val request = Request.Builder().url(url).build()
                    // .use {} ensures the response (and its underlying connection) is always
                    // released back to the OkHttp pool, even on exception — otherwise the pool
                    // leaks connections under load.
                    imageClient.newCall(request).execute().use { response ->
                        val bytes = response.body?.bytes()
                        if (bytes != null) {
                            val bmp = loadImageBitmap(bytes.inputStream())
                            imageCache[url] = bmp
                            bitmap = bmp
                        }
                    }
                } catch (e: Exception) {
                    System.err.println("AsyncImage Load Error for $url: ${e.message}")
                }
            }
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
            contentDescription = null,
            modifier = modifier,
            contentScale = contentScale
        )
    } else {
        Box(
            modifier = modifier.background(placeholderColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.MusicNote,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.matchParentSize().padding(12.dp)
            )
        }
    }
}
