package com.stavemusic.player.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.stavemusic.player.ui.theme.StaveTheme
import kotlinx.coroutines.launch

/**
 * Animated heart like button with elastic bounce scale effect (1.0f -> 0.75f -> 1.25f -> 1.0f)
 * and native haptic feedback.
 */
@Composable
fun HeartLikeButton(
    isLiked: Boolean,
    onLikeToggle: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Dp = 24.dp,
    likedColor: Color = StaveTheme.colors.accentPrimary,
    unlikedColor: Color = StaveTheme.colors.textSecondary
) {
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val scaleAnim = remember { Animatable(1.0f) }

    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .graphicsLayer {
                val s = scaleAnim.value
                scaleX = s
                scaleY = s
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onLikeToggle()
                coroutineScope.launch {
                    // Elastic bounce: 1.0f -> 0.75f -> 1.25f -> 1.0f
                    scaleAnim.animateTo(0.75f, tween(durationMillis = 80, easing = LinearEasing))
                    scaleAnim.animateTo(
                        1.25f,
                        spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    )
                    scaleAnim.animateTo(
                        1.0f,
                        spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium
                        )
                    )
                }
            }
            .semantics(mergeDescendants = true) {
                stateDescription = if (isLiked) "Nei preferiti" else "Non nei preferiti"
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            contentDescription = if (isLiked) "Rimuovi dai preferiti" else "Aggiungi ai preferiti",
            tint = if (isLiked) likedColor else unlikedColor,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * Horizontal marquee with cached alpha fading edges (zero per-frame allocations).
 * Expands the fade buffer leftward into the parent's leading margin by [leadingEdge]
 * and insets the text by the same amount so stationary/short titles remain flush-left
 * and 100% opaque while scrolling titles fade smoothly at both edges.
 */
fun Modifier.staveMarquee(
    leadingEdge: Dp = 10.dp,
    trailingEdge: Dp = 12.dp,
    initialDelayMillis: Int = 2500
): Modifier = this
    .layout { measurable, constraints ->
        val leadingPx = leadingEdge.roundToPx().coerceAtLeast(0)
        val expandedMaxWidth = if (constraints.hasBoundedWidth) {
            (constraints.maxWidth + leadingPx).coerceAtLeast(constraints.minWidth)
        } else {
            constraints.maxWidth
        }
        val expandedMinWidth = if (constraints.hasBoundedWidth && constraints.minWidth == constraints.maxWidth) {
            expandedMaxWidth
        } else {
            constraints.minWidth
        }
        val placeable = measurable.measure(
            constraints.copy(minWidth = expandedMinWidth, maxWidth = expandedMaxWidth)
        )
        val reportedWidth = (placeable.width - leadingPx).coerceIn(constraints.minWidth, constraints.maxWidth)
        layout(width = reportedWidth, height = placeable.height) {
            placeable.placeRelative(x = -leadingPx, y = 0)
        }
    }
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val isRtl = layoutDirection == LayoutDirection.Rtl
        val leftPx = (if (isRtl) trailingEdge else leadingEdge).toPx().coerceAtLeast(0f)
        val rightPx = (if (isRtl) leadingEdge else trailingEdge).toPx().coerceAtLeast(0f)
        val fadeBrush = if (size.width > 0f && (leftPx > 0f || rightPx > 0f)) {
            val leftFraction = (leftPx / size.width).coerceIn(0f, 0.45f)
            val rightFraction = (rightPx / size.width).coerceIn(0f, 0.45f)
            Brush.horizontalGradient(
                colorStops = buildList {
                    if (leftFraction > 0f) {
                        add(0f to Color.Transparent)
                        add(leftFraction to Color.Black)
                    } else {
                        add(0f to Color.Black)
                    }
                    if (rightFraction > 0f) {
                        add((1f - rightFraction) to Color.Black)
                        add(1f to Color.Transparent)
                    } else {
                        add(1f to Color.Black)
                    }
                }.toTypedArray()
            )
        } else {
            null
        }
        onDrawWithContent {
            drawContent()
            if (fadeBrush != null) {
                drawRect(brush = fadeBrush, blendMode = BlendMode.DstIn)
            }
        }
    }
    .basicMarquee(initialDelayMillis = initialDelayMillis)
    .padding(start = leadingEdge, end = trailingEdge)
