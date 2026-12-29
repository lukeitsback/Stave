package com.stavemusic.player.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.viewmodel.EqualizerUiState
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerDialog(
    state: EqualizerUiState,
    onToggleEnable: (Boolean) -> Unit,
    onSelectPreset: (String) -> Unit,
    onBandGainChange: (Int, Int) -> Unit,
    onBassBoostChange: (Int) -> Unit,
    onVirtualizerChange: (Int) -> Unit = {},
    onResetToFlat: () -> Unit = {},
    onDismissRequest: () -> Unit
) {
    StaveBottomSheet(
        onDismissRequest = onDismissRequest,
        header = null,
        scrollable = false
    ) {
        EqualizerSheetContent(
            state = state,
            onToggleEnable = onToggleEnable,
            onSelectPreset = onSelectPreset,
            onBandGainChange = onBandGainChange,
            onBassBoostChange = onBassBoostChange,
            onVirtualizerChange = onVirtualizerChange,
            onResetToFlat = onResetToFlat,
            onDismissRequest = onDismissRequest
        )
    }
}

@Composable
internal fun EqualizerSheetContent(
    state: EqualizerUiState,
    onToggleEnable: (Boolean) -> Unit,
    onSelectPreset: (String) -> Unit,
    onBandGainChange: (Int, Int) -> Unit,
    onBassBoostChange: (Int) -> Unit,
    onVirtualizerChange: (Int) -> Unit = {},
    onResetToFlat: () -> Unit = {},
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    val primaryColor = colors.accentPrimary

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 4.dp)
    ) {
        // 1. Monochrome Header Bar: Icon + Title + Master Switch + Close
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (state.enabled) colors.accentPrimary else colors.surfaceSmokeElevated
                        )
                        .hairlineBorder(cornerRadiusDp = 999.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = "Equalizzatore DSP",
                        tint = if (state.enabled) colors.onAccentPrimary else colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Equalizzatore DSP",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textHero,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (state.enabled) {
                            "Attivo · ${state.selectedPresetName}"
                        } else {
                            "Equalizzatore disattivato"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.enabled) colors.textPrimary else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = state.enabled,
                    onCheckedChange = onToggleEnable,
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = colors.accentPrimary,
                        checkedThumbColor = colors.onAccentPrimary,
                        uncheckedTrackColor = colors.surfaceSmokeElevated,
                        uncheckedThumbColor = colors.textSecondary,
                        uncheckedBorderColor = colors.hairlineStrong
                    )
                )
                IconButton(
                    onClick = onDismissRequest,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Chiudi",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 2. Frequency Response Curve (Zero-allocation drawWithCache Canvas)
        Text(
            text = "CURVA DI RISPOSTA IN FREQUENZA",
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary
        )
        Spacer(modifier = Modifier.height(8.dp))

        EqualizerFrequencyCurve(
            bandGains = state.bandGainsDb,
            enabled = state.enabled,
            primaryColor = primaryColor,
            modifier = Modifier
                .fillMaxWidth()
                .height(92.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surfaceSmokeLow)
                .hairlineBorder(cornerRadiusDp = 14.dp)
        )

        Spacer(modifier = Modifier.height(12.dp))

        // 3. Presets Carousel (Smoke Glass chips)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "PRESET AUDIO",
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary
            )
            if (state.enabled && state.selectedPresetName != "Flat") {
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClick = onResetToFlat)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Azzera (Flat)",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = colors.accentPrimary
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
        ) {
            items(
                items = state.presets,
                key = { it.name },
                contentType = { "equalizer_preset" }
            ) { preset ->
                val isSelected = state.selectedPresetName == preset.name
                val chipBg = when {
                    !state.enabled -> colors.surfaceSmokeLow
                    isSelected -> colors.accentPrimary
                    else -> colors.surfaceSmokeElevated
                }
                val chipTextColor = when {
                    !state.enabled -> colors.textTertiary
                    isSelected -> colors.onAccentPrimary
                    else -> colors.textPrimary
                }

                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .selectable(
                            selected = isSelected,
                            enabled = state.enabled,
                            role = Role.Tab,
                            onClick = { onSelectPreset(preset.name) }
                        )
                        .semantics(mergeDescendants = true) {
                            stateDescription = if (isSelected) "Selezionato" else "Non selezionato"
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(chipBg)
                            .then(
                                if (isSelected && state.enabled) Modifier
                                else Modifier.hairlineBorder(cornerRadiusDp = 10.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = preset.name,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = chipTextColor,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 4. 5 Frequency Bands Sliders (Monochrome + TabularNumericStyle)
        Text(
            text = "REGOLAZIONE BANDE (±12 DB)",
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary
        )
        Spacer(modifier = Modifier.height(8.dp))

        val labels = remember { listOf("60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz") }
        state.bandGainsDb.forEachIndexed { index, gainDb ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(min = 64.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.surfaceSmokeLow)
                        .hairlineBorder(cornerRadiusDp = 8.dp)
                        .padding(vertical = 4.dp, horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = labels.getOrElse(index) { "B${index + 1}" },
                        style = TabularNumericStyle.copy(fontWeight = FontWeight.SemiBold),
                        color = if (state.enabled) colors.textPrimary else colors.textTertiary,
                        maxLines = 1
                    )
                }

                val bandLabel = labels.getOrElse(index) { "B${index + 1}" }
                StaveHairlineSlider(
                    value = gainDb.toFloat(),
                    onValueChange = { newValue ->
                        if (state.enabled) onBandGainChange(index, newValue.roundToInt())
                    },
                    valueRange = -12f..12f,
                    steps = 23,
                    enabled = state.enabled,
                    contentDescription = "Banda $bandLabel",
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                )

                Text(
                    text = if (gainDb > 0) "+${gainDb} dB" else "${gainDb} dB",
                    style = TabularNumericStyle.copy(fontWeight = FontWeight.Bold),
                    textAlign = TextAlign.End,
                    color = when {
                        !state.enabled -> colors.textTertiary
                        gainDb != 0 -> colors.textPrimary
                        else -> colors.textSecondary
                    },
                    modifier = Modifier.widthIn(min = 56.dp),
                    maxLines = 1
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 5. Bass Boost & 3D Spatial Surround Card (Monochrome Smoke Glass)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surfaceSmokeLow)
                .hairlineBorder(cornerRadiusDp = 14.dp)
                .padding(12.dp)
        ) {
            // Bass Boost
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceSmokeElevated)
                            .hairlineBorder(cornerRadiusDp = 999.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Speaker,
                            contentDescription = "Bass Boost",
                            tint = if (state.enabled && state.bassBoostStrength > 0) colors.accentPrimary else colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Bass Boost Subwoofer",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Enfasi sulle basse frequenze",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary
                        )
                    }
                }
                Text(
                    text = "${state.bassBoostStrength}%",
                    style = TabularNumericStyle.copy(fontWeight = FontWeight.Bold),
                    color = if (state.enabled && state.bassBoostStrength > 0) colors.textPrimary else colors.textSecondary
                )
            }

            StaveHairlineSlider(
                value = state.bassBoostStrength.toFloat(),
                onValueChange = { newValue ->
                    if (state.enabled) onBassBoostChange(newValue.roundToInt())
                },
                valueRange = 0f..100f,
                enabled = state.enabled,
                contentDescription = "Bass Boost Subwoofer",
                modifier = Modifier.fillMaxWidth()
            )

            StaveHairlineDivider(modifier = Modifier.padding(vertical = 4.dp))

            // 3D Spatial Surround
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceSmokeElevated)
                            .hairlineBorder(cornerRadiusDp = 999.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Headphones,
                            contentDescription = "3D Spatial Surround",
                            tint = if (state.enabled && state.virtualizerStrength > 0) colors.accentPrimary else colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "3D Spatial Surround",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Ampiezza scena sonora per cuffie",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary
                        )
                    }
                }
                Text(
                    text = "${state.virtualizerStrength}%",
                    style = TabularNumericStyle.copy(fontWeight = FontWeight.Bold),
                    color = if (state.enabled && state.virtualizerStrength > 0) colors.textPrimary else colors.textSecondary
                )
            }

            StaveHairlineSlider(
                value = state.virtualizerStrength.toFloat(),
                onValueChange = { newValue ->
                    if (state.enabled) onVirtualizerChange(newValue.roundToInt())
                },
                valueRange = 0f..100f,
                enabled = state.enabled,
                contentDescription = "3D Spatial Surround",
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 6. Primary Monochrome CTA Button
        Button(
            onClick = onDismissRequest,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = colors.onAccentPrimary
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Text(
                text = "Applica Equalizzazione",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Disegna su Canvas la curva spline continua di risposta in frequenza dell'Equalizzatore.
 * Ottimizzato tramite [drawWithCache] a zero allocazioni per frame.
 */
@Composable
fun EqualizerFrequencyCurve(
    bandGains: List<Int>,
    enabled: Boolean,
    primaryColor: Color,
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    val gridMainColor = colors.hairlineStrong
    val gridSubColor = colors.hairline
    val inactiveColor = colors.textTertiary
    val nodeCoreColor = if (enabled) colors.accentPrimary else colors.textTertiary

    Box(
        modifier = modifier.drawWithCache {
            val width = size.width
            val height = size.height
            val paddingHorizontal = 24.dp.toPx()
            val paddingVertical = 14.dp.toPx()
            val usableWidth = width - (paddingHorizontal * 2)
            val usableHeight = height - (paddingVertical * 2)
            val centerY = height / 2f

            val curvePath = Path()
            val fillPath = Path()
            val numPoints = bandGains.size
            val nodeCenters = ArrayList<Offset>(numPoints)

            var firstX = 0f
            var lastX = 0f

            if (numPoints > 0) {
                for (i in 0 until numPoints) {
                    val x = paddingHorizontal + (i.toFloat() / (numPoints - 1).coerceAtLeast(1)) * usableWidth
                    val gain = if (enabled) bandGains[i].coerceIn(-12, 12) else 0
                    val y = centerY - (gain.toFloat() / 12f) * (usableHeight / 2f)
                    nodeCenters.add(Offset(x, y))

                    if (i == 0) {
                        curvePath.moveTo(x, y)
                        firstX = x
                    } else {
                        val prevX = paddingHorizontal + ((i - 1).toFloat() / (numPoints - 1)) * usableWidth
                        val prevGain = if (enabled) bandGains[i - 1].coerceIn(-12, 12) else 0
                        val prevY = centerY - (prevGain.toFloat() / 12f) * (usableHeight / 2f)
                        val cx = (prevX + x) / 2f
                        curvePath.cubicTo(cx, prevY, cx, y, x, y)
                    }
                    if (i == numPoints - 1) {
                        lastX = x
                    }
                }

                if (numPoints >= 2) {
                    fillPath.addPath(curvePath)
                    fillPath.lineTo(lastX, height)
                    fillPath.lineTo(firstX, height)
                    fillPath.close()
                }
            }

            val activeColor = if (enabled) primaryColor else inactiveColor.copy(alpha = 0.55f)
            val fillGradient = Brush.verticalGradient(
                colors = listOf(
                    activeColor.copy(alpha = if (enabled) 0.24f else 0.06f),
                    Color.Transparent
                ),
                startY = 0f,
                endY = height
            )
            val curveStroke = Stroke(
                width = if (enabled) 2.5.dp.toPx() else 1.5.dp.toPx(),
                cap = StrokeCap.Round
            )
            val gridStroke = StaveHairline.Width.toPx()
            val haloColor = primaryColor.copy(alpha = 0.20f)
            val haloRadius = 6.dp.toPx()
            val nodeRadius = 3.5.dp.toPx()

            onDrawBehind {
                drawLine(
                    color = gridMainColor,
                    start = Offset(paddingHorizontal, centerY),
                    end = Offset(width - paddingHorizontal, centerY),
                    strokeWidth = gridStroke
                )
                drawLine(
                    color = gridSubColor,
                    start = Offset(paddingHorizontal, centerY - (usableHeight / 4f)),
                    end = Offset(width - paddingHorizontal, centerY - (usableHeight / 4f)),
                    strokeWidth = gridStroke
                )
                drawLine(
                    color = gridSubColor,
                    start = Offset(paddingHorizontal, centerY + (usableHeight / 4f)),
                    end = Offset(width - paddingHorizontal, centerY + (usableHeight / 4f)),
                    strokeWidth = gridStroke
                )

                if (numPoints >= 2) {
                    drawPath(path = fillPath, brush = fillGradient)
                    drawPath(path = curvePath, color = activeColor, style = curveStroke)
                }

                for (center in nodeCenters) {
                    if (enabled) {
                        drawCircle(color = haloColor, radius = haloRadius, center = center)
                    }
                    drawCircle(color = nodeCoreColor, radius = nodeRadius, center = center)
                }
            }
        }
    )
}

@Preview(
    name = "Dark",
    showBackground = true,
    widthDp = 390,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Light",
    showBackground = true,
    widthDp = 390,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun EqualizerDialogPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(top = 12.dp)
        ) {
            StaveBottomSheetContent(scrollable = false) {
                EqualizerSheetContent(
                    state = EqualizerUiState(
                        enabled = true,
                        selectedPresetName = "Bass Boost",
                        bandGainsDb = listOf(7, 4, 1, 2, 4),
                        bassBoostStrength = 75,
                        virtualizerStrength = 40
                    ),
                    onToggleEnable = {},
                    onSelectPreset = {},
                    onBandGainChange = { _, _ -> },
                    onBassBoostChange = {},
                    onVirtualizerChange = {},
                    onResetToFlat = {},
                    onDismissRequest = {}
                )
            }
        }
    }
}

@Preview(
    name = "DisabledCompact13xDark",
    showBackground = true,
    widthDp = 360,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "DisabledCompact13xLight",
    showBackground = true,
    widthDp = 360,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun EqualizerDialogDisabledCompact13xPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(top = 12.dp)
        ) {
            StaveBottomSheetContent(scrollable = false) {
                EqualizerSheetContent(
                    state = EqualizerUiState(
                        enabled = false,
                        selectedPresetName = "Flat",
                        bandGainsDb = listOf(0, 0, 0, 0, 0),
                        bassBoostStrength = 35,
                        virtualizerStrength = 20
                    ),
                    onToggleEnable = {},
                    onSelectPreset = {},
                    onBandGainChange = { _, _ -> },
                    onBassBoostChange = {},
                    onVirtualizerChange = {},
                    onResetToFlat = {},
                    onDismissRequest = {}
                )
            }
        }
    }
}

@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
fun EqualizerFrequencyCurvePreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        val colors = StaveTheme.colors
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .padding(16.dp)
        ) {
            EqualizerFrequencyCurve(
                bandGains = listOf(7, 4, 1, 3, 5),
                enabled = true,
                primaryColor = colors.accentPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceSmokeLow)
                    .hairlineBorder(cornerRadiusDp = 14.dp)
            )
        }
    }
}
