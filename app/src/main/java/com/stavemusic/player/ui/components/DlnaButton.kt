package com.stavemusic.player.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stavemusic.player.dlna.DlnaDevice
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.viewmodel.MusicViewModel
import kotlinx.coroutines.launch

/**
 * DLNA cast button.
 *
 * Tapping it requests the local-network permission (Android 13+ NEARBY_WIFI_DEVICES, or
 * ACCESS_FINE_LOCATION on Android <=12), then opens a dialog listing the DLNA renderers
 * discovered on the network. Selecting one casts the current track; while connected, tapping
 * the button opens the device dialog showing the active connection with options to switch device
 * or disconnect and resume local playback.
 *
 * This is the zero-cost alternative to the Google Cast SDK.
 */
@Composable
fun DlnaButton(
    viewModel: MusicViewModel,
    modifier: Modifier = Modifier,
    tintColor: Color = StaveTheme.colors.textPrimary,
    activeTintColor: Color = StaveTheme.colors.accentPrimary
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = StaveTheme.colors
    val secondaryBg = colors.surfaceSmokeElevated

    val isCasting by viewModel.isDlnaCasting.collectAsStateWithLifecycle()
    val currentDevice by viewModel.dlnaCurrentDevice.collectAsStateWithLifecycle()

    var showDeviceDialog by remember { mutableStateOf(false) }
    var devices by remember { mutableStateOf<List<DlnaDevice>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }

    // The permission required to discover devices on the local network.
    val requiredPermission = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
    }

    fun hasPermission(): Boolean = ContextCompat.checkSelfPermission(
        context, requiredPermission
    ) == PackageManager.PERMISSION_GRANTED

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            permissionDenied = false
            showDeviceDialog = true
            startSearch(scope, viewModel, devicesSetter = { devices = it }, searchingSetter = { searching = it })
        } else {
            permissionDenied = true
            showDeviceDialog = true
        }
    }

    val triggerClick: () -> Unit = {
        if (hasPermission()) {
            permissionDenied = false
            showDeviceDialog = true
            startSearch(scope, viewModel, { devices = it }, { searching = it })
        } else if (isCasting) {
            showDeviceDialog = true
        } else {
            permissionLauncher.launch(requiredPermission)
        }
    }

    IconButton(
        onClick = triggerClick,
        modifier = modifier
    ) {
        Icon(
            imageVector = if (isCasting) Icons.Default.CastConnected else Icons.Default.Devices,
            contentDescription = if (isCasting) "DLNA Cast attivo" else "DLNA Cast",
            tint = if (isCasting) activeTintColor else tintColor,
            modifier = Modifier.size(22.dp)
        )
    }

    if (showDeviceDialog) {
        StaveModalDialog(onDismissRequest = { showDeviceDialog = false }) {
            Text(
                text = if (isCasting) "Connesso a ${currentDevice?.name.orEmpty()}" else "Dispositivi DLNA",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textHero
            )

            if (isCasting) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Audio in trasmissione su ${currentDevice?.name ?: "dispositivo DLNA"}. Seleziona un altro dispositivo o disconnetti.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (permissionDenied) {
                Text(
                    text = "Permesso negato. Concedi l'accesso ai dispositivi Wi-Fi vicini per cercare i dispositivi DLNA.",
                    color = colors.destructive,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }

            if (searching) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = colors.accentPrimary
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "Ricerca dispositivi...",
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.textSecondary
                    )
                }
            }

            if (devices.isNotEmpty()) {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    itemsIndexed(devices, key = { _, d -> d.id }, contentType = { _, _ -> "dlna_device_row" }) { index, device ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .clickable {
                                        viewModel.castToDlnaDevice(device)
                                        showDeviceDialog = false
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (device.isTv) Icons.Default.Tv else Icons.Default.Devices,
                                    contentDescription = if (device.isTv) "Dispositivo TV" else "Dispositivo audio",
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = device.name,
                                        color = colors.textPrimary,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = device.address,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary
                                    )
                                }
                            }
                            if (index < devices.lastIndex) {
                                StaveHairlineDivider(startIndent = 32.dp)
                            }
                        }
                    }
                }
            } else if (!searching) {
                Text(
                    text = "Nessun dispositivo trovato. Assicurati che la TV/cassa sia accesa e connessa alla stessa rete Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { showDeviceDialog = false },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = secondaryBg,
                        contentColor = colors.textPrimary
                    ),
                    border = BorderStroke(StaveHairline.Width, colors.hairline),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Text("Chiudi", style = MaterialTheme.typography.labelLarge)
                }

                if (isCasting) {
                    Button(
                        onClick = {
                            viewModel.stopDlna()
                            showDeviceDialog = false
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.destructive,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text(
                            text = "Disconnetti",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else if (!searching && devices.isEmpty()) {
                    Button(
                        onClick = {
                            startSearch(scope, viewModel, { devices = it }, { searching = it })
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = colors.onAccentPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text("Riprova", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                    }
                }
            }
        }
    }
}

private fun startSearch(
    scope: kotlinx.coroutines.CoroutineScope,
    viewModel: MusicViewModel,
    devicesSetter: (List<DlnaDevice>) -> Unit,
    searchingSetter: (Boolean) -> Unit
) {
    scope.launch {
        searchingSetter(true)
        devicesSetter(emptyList())
        val found = viewModel.discoverDlnaDevices()
        devicesSetter(found)
        searchingSetter(false)
    }
}
