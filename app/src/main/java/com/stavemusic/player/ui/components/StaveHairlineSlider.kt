package com.stavemusic.player.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveTheme
import kotlin.math.roundToInt

internal fun sliderValueToFraction(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>
): Float {
    val span = valueRange.endInclusive - valueRange.start
    if (span <= 0f || value.isNaN() || span.isNaN()) return 0f
    return ((value - valueRange.start) / span).coerceIn(0f, 1f)
}

internal fun sliderFractionToSnappedValue(
    fraction: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0
): Float {
    val span = valueRange.endInclusive - valueRange.start
    if (span <= 0f || fraction.isNaN() || span.isNaN()) return valueRange.start
    val clamped = fraction.coerceIn(0f, 1f)
    val snappedFraction = if (steps > 0) {
        val intervals = steps + 1
        (clamped * intervals).roundToInt().coerceIn(0, intervals) / intervals.toFloat()
    } else {
        clamped
    }
    return (valueRange.start + snappedFraction * span).coerceIn(valueRange.start, valueRange.endInclusive)
}

/**
 * Monochrome hairline slider aligned with DESIGN.md §5E:
 * 4.dp track (6.dp on drag), zero Material 3 dotted ticks, 48.dp minimum touch target,
 * and high-contrast disabled track visibility on both Dark & Light Smoke Glass surfaces.
 */
@Composable
fun StaveHairlineSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    contentDescription: String? = null,
    onValueChangeFinished: (() -> Unit)? = null
) {
    val colors = StaveTheme.colors
    var isDragging by remember { mutableStateOf(false) }

    val currentEnabled by rememberUpdatedState(enabled)
    val currentRange by rememberUpdatedState(valueRange)
    val currentSteps by rememberUpdatedState(steps)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)

    val trackHeightState = animateDpAsState(
        targetValue = if (isDragging && enabled) 6.dp else 4.dp,
        animationSpec = tween(durationMillis = 120),
        label = "hairline_slider_track_h"
    )
    val thumbRadiusState = animateDpAsState(
        targetValue = if (isDragging && enabled) 9.dp else 7.dp,
        animationSpec = tween(durationMillis = 120),
        label = "hairline_slider_thumb_r"
    )

    val activeTrackColor = if (enabled) colors.accentPrimary else colors.disabledContent
    val inactiveTrackColor = colors.surfaceSmokeElevated
    val thumbColor = if (enabled) colors.accentPrimary else colors.disabledContent
    val thumbBorderColor = if (enabled) colors.onAccentPrimary.copy(alpha = 0.25f) else colors.hairlineStrong
    val fraction = sliderValueToFraction(value, valueRange)

    fun dispatchPosition(xPx: Float, widthPx: Float, thumbInsetPx: Float) {
        if (!currentEnabled) return
        val usableWidth = (widthPx - thumbInsetPx * 2f).coerceAtLeast(1f)
        val rawFraction = ((xPx - thumbInsetPx) / usableWidth).coerceIn(0f, 1f)
        val nextValue = sliderFractionToSnappedValue(rawFraction, currentRange, currentSteps)
        currentOnValueChange(nextValue)
    }

    Box(
        modifier = modifier
            .height(48.dp)
            .semantics(mergeDescendants = true) {
                if (!contentDescription.isNullOrBlank()) {
                    this.contentDescription = contentDescription
                }
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = value.coerceIn(valueRange.start, valueRange.endInclusive),
                    range = valueRange,
                    steps = steps
                )
                if (!enabled) {
                    disabled()
                } else {
                    setProgress { target ->
                        val clamped = sliderFractionToSnappedValue(
                            fraction = sliderValueToFraction(target, valueRange),
                            valueRange = valueRange,
                            steps = steps
                        )
                        currentOnValueChange(clamped)
                        currentOnValueChangeFinished?.invoke()
                        true
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val thumbInsetPx = 9.dp.toPx()
                    dispatchPosition(offset.x, size.width.toFloat(), thumbInsetPx)
                    if (currentEnabled) currentOnValueChangeFinished?.invoke()
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (currentEnabled) {
                            isDragging = true
                            val thumbInsetPx = 9.dp.toPx()
                            dispatchPosition(offset.x, size.width.toFloat(), thumbInsetPx)
                        }
                    },
                    onDragEnd = {
                        isDragging = false
                        if (currentEnabled) currentOnValueChangeFinished?.invoke()
                    },
                    onDragCancel = { isDragging = false },
                    onHorizontalDrag = { change, _ ->
                        if (currentEnabled) {
                            change.consume()
                            val thumbInsetPx = 9.dp.toPx()
                            dispatchPosition(change.position.x, size.width.toFloat(), thumbInsetPx)
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            val thumbInsetPx = 9.dp.toPx()
            val trackHeightPx = trackHeightState.value.toPx()
            val thumbRadiusPx = thumbRadiusState.value.toPx()
            val centerY = size.height / 2f
            val trackLeft = thumbInsetPx
            val trackRight = (size.width - thumbInsetPx).coerceAtLeast(trackLeft)
            val trackWidth = (trackRight - trackLeft).coerceAtLeast(1f)
            val cornerRadius = CornerRadius(trackHeightPx / 2f, trackHeightPx / 2f)

            // Inactive track (always visible on surfaceSmokeLow even when disabled)
            drawRoundRect(
                color = inactiveTrackColor,
                topLeft = Offset(trackLeft, centerY - trackHeightPx / 2f),
                size = Size(trackWidth, trackHeightPx),
                cornerRadius = cornerRadius
            )

            // Active track
            val activeWidth = (trackWidth * fraction).coerceIn(0f, trackWidth)
            if (activeWidth > 0f) {
                drawRoundRect(
                    color = activeTrackColor,
                    topLeft = Offset(trackLeft, centerY - trackHeightPx / 2f),
                    size = Size(activeWidth, trackHeightPx),
                    cornerRadius = cornerRadius
                )
            }

            // Thumb
            val thumbCenter = Offset(trackLeft + activeWidth, centerY)
            drawCircle(
                color = thumbColor,
                radius = thumbRadiusPx,
                center = thumbCenter
            )
            drawCircle(
                color = thumbBorderColor,
                radius = thumbRadiusPx,
                center = thumbCenter,
                style = Stroke(width = StaveHairline.Width.toPx())
            )
        }
    }
}
