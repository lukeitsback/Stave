package com.stavemusic.player.ui.components

import android.content.res.Configuration
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.stavemusic.player.ui.theme.StaveTheme

/**
 * Theme-aware shimmer brush: allocates the gradient once per size/theme change in [drawWithCache]
 * and reads the animated progress exclusively inside the draw phase (zero recompositions at 120Hz).
 */
@Composable
fun Modifier.shimmerEffect(shape: Shape = RoundedCornerShape(8.dp)): Modifier {
    val colors = StaveTheme.colors
    val baseColor = if (colors.isDark) colors.surfaceSmokeLow else colors.surfaceSmokeElevated
    val highlightColor = if (colors.isDark) colors.surfaceSmokeElevated else colors.surfaceSmokeLow

    val transition = rememberInfiniteTransition(label = "shimmer_transition")
    val progressState = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_progress"
    )

    return this
        .clip(shape)
        .drawWithCache {
            val bandWidth = (size.width.coerceAtLeast(1f)) * 0.65f
            val slope = 0.45f
            val brush = Brush.linearGradient(
                colors = listOf(baseColor, highlightColor, baseColor),
                start = Offset.Zero,
                end = Offset(bandWidth, bandWidth * slope)
            )
            // Extend draw bounds past the diagonal fade region so TileMode.Clamp fills with baseColor
            // on both sides without clipping a sharp vertical seam inside the skeleton.
            val padX = bandWidth + size.height * slope + size.width
            val totalWidth = size.width + padX * 2f
            onDrawBehind {
                val dx = progressState.value * (size.width + bandWidth + size.height * slope) -
                    (bandWidth + size.height * slope)
                translate(left = dx) {
                    drawRect(
                        brush = brush,
                        topLeft = Offset(-padX, 0f),
                        size = Size(totalWidth, size.height)
                    )
                }
            }
        }
}

/**
 * Skeleton placeholder for a standard track row in lists (Library, Album, Likes).
 */
@Composable
fun TrackItemSkeleton(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .shimmerEffect(RoundedCornerShape(8.dp))
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.65f)
                    .height(14.dp)
                    .shimmerEffect(RoundedCornerShape(4.dp))
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.38f)
                    .height(11.dp)
                    .shimmerEffect(RoundedCornerShape(4.dp))
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Box(
            modifier = Modifier
                .size(18.dp)
                .shimmerEffect(CircleShape)
        )
    }
}

/**
 * Skeleton placeholder for an album or playlist card in grid layouts.
 */
@Composable
fun AlbumCardSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.width(140.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .shimmerEffect(RoundedCornerShape(12.dp))
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(0.85f)
                .height(12.dp)
                .shimmerEffect(RoundedCornerShape(4.dp))
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(0.5f)
                .height(10.dp)
                .shimmerEffect(RoundedCornerShape(4.dp))
        )
    }
}

/**
 * Skeleton placeholder for the hero header in AlbumDetailScreen or ArtistProfileScreen.
 */
@Composable
fun HeroHeaderSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 24.dp, start = 20.dp, end = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(190.dp)
                .shimmerEffect(RoundedCornerShape(16.dp))
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(0.60f)
                .height(22.dp)
                .shimmerEffect(RoundedCornerShape(6.dp))
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(0.35f)
                .height(14.dp)
                .shimmerEffect(RoundedCornerShape(4.dp))
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .shimmerEffect(RoundedCornerShape(12.dp))
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .shimmerEffect(RoundedCornerShape(12.dp))
            )
        }
    }
}

/**
 * Skeleton placeholder for synchronized lyric lines in LyricsScreen.
 */
@Composable
fun LyricsLoadingSkeleton(modifier: Modifier = Modifier) {
    val lineWidths = listOf(0.76f, 0.54f, 0.86f, 0.62f, 0.72f, 0.46f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 36.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        lineWidths.forEach { widthFraction ->
            Box(
                modifier = Modifier
                    .fillMaxWidth(widthFraction)
                    .height(24.dp)
                    .shimmerEffect(RoundedCornerShape(6.dp))
            )
        }
    }
}

/**
 * Skeleton placeholder for genre cards in GenreDetailScreen.
 */
@Composable
fun GenreCardSkeleton(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(96.dp)
            .shimmerEffect(RoundedCornerShape(14.dp))
    )
}

@Preview(
    name = "Dark",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Light",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun ShimmerSkeletonsPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HeroHeaderSkeleton()
            TrackItemSkeleton()
            TrackItemSkeleton()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AlbumCardSkeleton(modifier = Modifier.weight(1f))
                AlbumCardSkeleton(modifier = Modifier.weight(1f))
            }
            GenreCardSkeleton(modifier = Modifier.padding(horizontal = 16.dp))
        }
    }
}
