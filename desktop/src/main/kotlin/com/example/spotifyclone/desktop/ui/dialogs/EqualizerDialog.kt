package com.example.spotifyclone.desktop.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.spotifyclone.desktop.ui.theme.SpotifyGreen
import com.example.spotifyclone.desktop.ui.theme.SurfaceContainerDark
import com.example.spotifyclone.desktop.ui.theme.SurfaceContainerHighDark
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel

@Composable
fun EqualizerDialog(viewModel: SonoraViewModel) {
    val isEnabled by viewModel.isEqualizerEnabled.collectAsState()
    val selectedPreset by viewModel.selectedEqPreset.collectAsState()
    val bandGains by viewModel.eqBandGains.collectAsState()
    val bassBoost by viewModel.eqBassBoost.collectAsState()

    val bandLabels = listOf("60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz")
    val presets = listOf("Flat", "Bass Boost", "Rock", "Pop", "Acoustic", "Electronic", "Vocal")

    Dialog(onDismissRequest = { viewModel.closeEqualizerDialog() }) {
        Box(
            modifier = Modifier
                .width(540.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF161818))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(24.dp))
                .padding(24.dp)
        ) {
            Column {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(SpotifyGreen.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.GraphicEq, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(22.dp))
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text("Equalizzatore DSP", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Text("Calibrazione audio hardware a 5 bande", color = Color(0xFFA0A0A0), fontSize = 12.sp)
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(
                            checked = isEnabled,
                            onCheckedChange = { viewModel.setEqualizerEnabled(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = SpotifyGreen,
                                uncheckedTrackColor = Color(0xFF2A2A35)
                            )
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        IconButton(onClick = { viewModel.closeEqualizerDialog() }) {
                            Icon(Icons.Default.Close, contentDescription = "Chiudi", tint = Color(0xFFA0A0A0))
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Presets row
                Text("PRESET RAPIDI", color = Color(0xFF869585), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    presets.take(4).forEach { preset ->
                        val isSelected = selectedPreset == preset
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) SpotifyGreen else SurfaceContainerHighDark)
                                .clickable(enabled = isEnabled) { viewModel.applyEqPreset(preset) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = preset,
                                color = if (isSelected) Color.Black else if (isEnabled) Color.White else Color.Gray,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    presets.drop(4).forEach { preset ->
                        val isSelected = selectedPreset == preset
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) SpotifyGreen else SurfaceContainerHighDark)
                                .clickable(enabled = isEnabled) { viewModel.applyEqPreset(preset) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = preset,
                                color = if (isSelected) Color.Black else if (isEnabled) Color.White else Color.Gray,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                // 5 Frequency Band Sliders
                Text("BANDE DI FREQUENZA (dB)", color = Color(0xFF869585), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(SurfaceContainerDark)
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    bandLabels.forEachIndexed { index, label ->
                        val gain = bandGains.getOrElse(index) { 0 }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "${if (gain > 0) "+$gain" else "$gain"} dB",
                                color = if (isEnabled) SpotifyGreen else Color.Gray,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            
                            // Desktop vertical sliders representation or buttons
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { if (gain > -10) viewModel.setEqBandGain(index, gain - 1) },
                                    enabled = isEnabled,
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Text("-", color = if (isEnabled) Color.White else Color.Gray, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                }
                                Box(
                                    modifier = Modifier
                                        .width(28.dp)
                                        .height(48.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF121414))
                                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(8.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "$gain",
                                        color = if (isEnabled) Color.White else Color.Gray,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                }
                                IconButton(
                                    onClick = { if (gain < 12) viewModel.setEqBandGain(index, gain + 1) },
                                    enabled = isEnabled,
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Text("+", color = if (isEnabled) Color.White else Color.Gray, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(label, color = Color(0xFFA0A0A0), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Bass Boost Section
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(SurfaceContainerDark)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Bass Boost Dinamico", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text("Enfatizza frequenze ultra-basse (20-80 Hz)", color = Color(0xFF869585), fontSize = 11.sp)
                    }
                    Slider(
                        value = bassBoost.toFloat(),
                        onValueChange = { viewModel.setEqBassBoost(it.toInt()) },
                        valueRange = 0f..100f,
                        enabled = isEnabled,
                        modifier = Modifier.width(160.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = SpotifyGreen,
                            activeTrackColor = SpotifyGreen,
                            inactiveTrackColor = Color(0xFF2A2A35)
                        )
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "$bassBoost%",
                        color = if (isEnabled) SpotifyGreen else Color.Gray,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(40.dp)
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    onClick = { viewModel.closeEqualizerDialog() },
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen)
                ) {
                    Text("Applica e Chiudi", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        }
    }
}
