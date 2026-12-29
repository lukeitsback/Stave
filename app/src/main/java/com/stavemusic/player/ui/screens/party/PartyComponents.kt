package com.stavemusic.player.ui.screens.party

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.party.PartyUiState
import com.stavemusic.player.ui.components.GroupedSettingsCard
import com.stavemusic.player.ui.components.GroupedSettingsToggleRow
import com.stavemusic.player.ui.components.SoundwaveBarIndicator
import com.stavemusic.player.ui.components.StaveBottomSheet
import com.stavemusic.player.ui.components.StaveHairlineSlider
import com.stavemusic.player.ui.components.StaveSheetHeader
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass
import java.util.Locale

/**
 * Card Hero Stave Party con palette monocromatica Obsidian Monolith.
 */
@Composable
fun PartyHeroCard(
    state: PartyUiState,
    canControl: Boolean,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val currentItem = state.currentItem
    val currentTrack = currentItem?.track
    val isPlaying = if (state.isHost || state.allowGuestControls) {
        state.remoteIsPlaying
    } else {
        state.listenAlongEnabled && state.remoteIsPlaying
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .smokeGlass(cornerRadiusDp = 16.dp, isFloating = false, elevation = 0.dp)
            .padding(16.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceSmokeElevated)
                    .hairlineBorder(cornerRadiusDp = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                val cover = currentTrack?.displayCoverUrl.orEmpty()
                if (cover.isNotBlank()) {
                    val imageRequest = remember(context, cover) {
                        ImageRequest.Builder(context)
                            .data(cover)
                            .size(216, 216)
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = currentTrack?.title ?: "Copertina Party",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Group,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .padding(start = 12.dp)
                    .weight(1f)
            ) {
                Text(
                    text = currentTrack?.title ?: "Coda pronta per il Party",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = currentTrack?.artist ?: "Aggiungi un brano dalla coda",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (currentItem != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Aggiunto da ${currentItem.addedByName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            SoundwaveBarIndicator(
                isPlaying = isPlaying,
                color = if (isPlaying) colors.accentPrimary else colors.textTertiary
            )
        }

        if (currentTrack != null) {
            val hasValidDuration = currentTrack.durationSeconds > 0
            val duration = if (hasValidDuration) currentTrack.durationSeconds else 0
            val pos = if (hasValidDuration) state.positionSeconds.coerceIn(0, duration) else state.positionSeconds.coerceAtLeast(0)
            val fraction = if (hasValidDuration) (pos.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f

            var draggingFraction by remember { mutableStateOf<Float?>(null) }
            val displayFraction = if (hasValidDuration) (draggingFraction ?: fraction) else 0f
            val displayPos = if (hasValidDuration) {
                ((displayFraction * duration).toInt()).coerceIn(0, duration)
            } else {
                pos
            }

            Spacer(Modifier.height(8.dp))
            if (canControl) {
                StaveHairlineSlider(
                    value = displayFraction,
                    onValueChange = { if (hasValidDuration) draggingFraction = it },
                    onValueChangeFinished = {
                        if (hasValidDuration) {
                            val targetFraction = draggingFraction ?: fraction
                            onSeek((targetFraction * duration * 1000L).toLong())
                        }
                        draggingFraction = null
                    },
                    enabled = hasValidDuration,
                    contentDescription = "Posizione riproduzione Party",
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape),
                    color = colors.accentPrimary,
                    trackColor = colors.surfaceSmokeElevated,
                    strokeCap = StrokeCap.Round
                )
                Spacer(Modifier.height(8.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = formatDuration(displayPos),
                    style = TabularNumericStyle,
                    color = colors.textSecondary
                )
                Text(
                    text = if (hasValidDuration) formatDuration(duration) else "--:--",
                    style = TabularNumericStyle,
                    color = colors.textSecondary
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val statusText = when {
                state.isReconnecting -> "Riconnessione..."
                state.isHost -> if (state.remoteIsPlaying) "Host in ascolto" else "In pausa"
                state.listenAlongEnabled -> if (state.isClockSynced && state.remoteIsPlaying) {
                    "Sync ±${state.ntpRttMs}ms"
                } else if (state.remoteIsPlaying) {
                    "Audio sincronizzato"
                } else {
                    "In pausa"
                }
                else -> "Solo telecomando"
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.surfaceSmokeElevated)
                    .hairlineBorder(cornerRadiusDp = 8.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (isPlaying) colors.accentPrimary else colors.textTertiary)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.textPrimary
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onPrevious,
                    enabled = canControl && state.queue.isNotEmpty(),
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ChevronLeft,
                        contentDescription = "Precedente",
                        tint = if (canControl && state.queue.isNotEmpty()) colors.textPrimary else colors.textTertiary,
                        modifier = Modifier.size(28.dp)
                    )
                }

                FilledIconButton(
                    onClick = onPlayPause,
                    enabled = !state.isReconnecting && canControl && state.currentItem != null,
                    modifier = Modifier.size(48.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = colors.accentPrimary,
                        contentColor = colors.onAccentPrimary,
                        disabledContainerColor = colors.disabledContainer,
                        disabledContentColor = colors.disabledContent
                    )
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Pausa" else "Riproduci",
                        modifier = Modifier.size(28.dp)
                    )
                }

                IconButton(
                    onClick = onNext,
                    enabled = canControl && state.queue.isNotEmpty(),
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = "Successivo",
                        tint = if (canControl && state.queue.isNotEmpty()) colors.textPrimary else colors.textTertiary,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }
    }
}

/**
 * Sezione partecipanti della stanza Stave Party e controlli sessione su GroupedSettingsCard.
 */
@Composable
fun PartyParticipantsSection(
    state: PartyUiState,
    onOpenShare: () -> Unit,
    onGuestControlsChanged: (Boolean) -> Unit,
    onListenAlongChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Partecipanti (${state.participants.size})",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum"
                ),
                color = colors.textHero
            )

            OutlinedButton(
                onClick = onOpenShare,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = colors.surfaceSmokeElevated,
                    contentColor = colors.textPrimary
                ),
                border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.height(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Invita",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(
                items = state.participants,
                key = { it.id },
                contentType = { "party_participant" }
            ) { person ->
                val isActiveListener = if (person.isHost) {
                    if (state.isHost) state.listenAlongEnabled else true
                } else {
                    if (!state.isHost) state.listenAlongEnabled else true
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.width(64.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceSmokeElevated)
                            .border(
                                width = if (isActiveListener) 1.5.dp else StaveHairline.Width,
                                color = if (isActiveListener) colors.accentPrimary else colors.hairlineStrong,
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = person.name.firstOrNull()?.uppercase() ?: "P",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = colors.textPrimary
                        )

                        if (person.isHost) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(colors.accentPrimary),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = "Host",
                                    tint = colors.onAccentPrimary,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(4.dp))

                    Text(
                        text = if (person.isHost) "${person.name} · Host" else person.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (person.isHost) colors.textPrimary else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        GroupedSettingsCard(sectionTitle = "Controlli sessione") {
            if (state.isHost) {
                GroupedSettingsToggleRow(
                    icon = Icons.Default.Group,
                    title = "Controlli agli invitati",
                    subtitle = "Consenti a tutti di aggiungere brani, mettere in pausa o riordinare la coda",
                    checked = state.allowGuestControls,
                    onCheckedChange = onGuestControlsChanged,
                    showDivider = true
                )
            }

            val listenAlongEnabledControl = (state.isHost || state.currentItem != null) && !state.isReconnecting
            val listenAlongSubtitle = if (state.isHost) {
                if (state.listenAlongEnabled) {
                    "Audio riprodotto su questo dispositivo"
                } else {
                    "Telecomando senza audio locale"
                }
            } else {
                if (state.listenAlongEnabled) {
                    "Audio sincronizzato con l'host"
                } else {
                    "Silenzia questo dispositivo senza uscire"
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .then(
                        if (listenAlongEnabledControl) {
                            Modifier.clickable { onListenAlongChanged(!state.listenAlongEnabled) }
                        } else {
                            Modifier
                        }
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = colors.textPrimary.copy(alpha = 0.75f),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Ascolta su questo dispositivo",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = listenAlongSubtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = state.listenAlongEnabled,
                    onCheckedChange = onListenAlongChanged,
                    enabled = listenAlongEnabledControl,
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = colors.accentPrimary,
                        checkedThumbColor = colors.onAccentPrimary,
                        uncheckedTrackColor = colors.surfaceSmokeElevated,
                        uncheckedThumbColor = colors.textSecondary,
                        uncheckedBorderColor = colors.hairlineStrong
                    )
                )
            }
        }
    }
}

/**
 * Dialog di condivisione codice stanza Stave Party (zero dipendenze ZXing):
 * mostra il codice tabulare a 6 caratteri con Copia codice, Copia link e Condividi.
 */
@Composable
fun PartyShareDialog(
    roomCode: String,
    inviteLink: String,
    onDismiss: () -> Unit
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 480.dp)
                .padding(vertical = 16.dp),
            shape = RoundedCornerShape(20.dp),
            color = colors.surfaceSmoke,
            border = BorderStroke(StaveHairline.Width, colors.hairlineStrong)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Invita al Party",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textPrimary
                    )
                    IconButton(
                        onClick = onDismiss,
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

                Spacer(Modifier.height(12.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.surfaceSmokeElevated)
                        .hairlineBorder(cornerRadiusDp = 16.dp)
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = roomCode,
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 36.sp,
                            letterSpacing = 6.sp,
                            fontFeatureSettings = "tnum"
                        ),
                        color = colors.textHero,
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(Modifier.height(12.dp))

                Text(
                    text = "Condividi questo codice a 6 caratteri o il link d'invito per ascoltare in sincronia anche in 4G/5G.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(Modifier.height(20.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Codice Stave Party", roomCode))
                            Toast.makeText(context, "Codice copiato negli appunti.", Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.surfaceSmokeElevated,
                            contentColor = colors.textPrimary
                        ),
                        border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Copia codice", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Link Stave Party", inviteLink))
                            Toast.makeText(context, "Link d'invito copiato.", Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.surfaceSmokeElevated,
                            contentColor = colors.textPrimary
                        ),
                        border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Copia link", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }

                Spacer(Modifier.height(12.dp))

                Button(
                    onClick = {
                        val shareMessage = "Entra nel mio Stave Party.\nCodice: $roomCode\n$inviteLink"
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, shareMessage)
                        }
                        context.startActivity(Intent.createChooser(intent, "Invita amici su Stave Party"))
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentPrimary,
                        contentColor = colors.onAccentPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Condividi invito",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }
        }
    }
}

/**
 * Sheet per importare una playlist personale nella coda condivisa di Stave Party.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartyPlaylistImportDialog(
    playlists: List<Playlist>,
    isImporting: Boolean,
    onSelectPlaylist: (Playlist) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current

    StaveBottomSheet(
        onDismissRequest = onDismiss,
        header = StaveSheetHeader(
            title = "Importa playlist nel Party",
            subtitle = "Aggiunge fino a 50 brani alla coda condivisa"
        )
    ) {
        if (isImporting) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        color = colors.accentPrimary,
                        strokeWidth = 2.5.dp
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Aggiunta dei brani in corso...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary
                    )
                }
            }
        } else if (playlists.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Nessuna playlist disponibile in libreria.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
            ) {
                itemsIndexed(
                    items = playlists,
                    key = { _, pl -> "party_import_${pl.id}" },
                    contentType = { _, _ -> "party_playlist_row" }
                ) { index, pl ->
                    val coverUrl = pl.displayCoverUrl
                    val count = if (pl.tracks.isNotEmpty()) pl.tracks.size else pl.trackCount

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 60.dp)
                                .clickable { onSelectPlaylist(pl) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.surfaceSmokeElevated)
                                    .hairlineBorder(cornerRadiusDp = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (coverUrl.isNotBlank()) {
                                    val imageRequest = remember(context, coverUrl) {
                                        ImageRequest.Builder(context)
                                            .data(coverUrl)
                                            .size(144, 144)
                                            .crossfade(true)
                                            .build()
                                    }
                                    AsyncImage(
                                        model = imageRequest,
                                        contentDescription = pl.title,
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                        contentDescription = null,
                                        tint = colors.textTertiary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = pl.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (count == 1) "1 brano" else "$count brani",
                                    style = TabularNumericStyle,
                                    color = colors.textSecondary
                                )
                            }
                        }
                        if (index < playlists.lastIndex) {
                            StaveHairlineDivider(startIndent = 76.dp)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Riga traccia hairline monocromatica per risultati e suggerimenti in PartyScreen.
 */
@Composable
fun PartyTrackItemRow(
    track: Track,
    subtitle: String,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val coverUrl = track.displayCoverUrl

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (selected) Modifier.background(colors.surfaceSmokeElevated)
                else Modifier
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.surfaceSmokeElevated)
                    .hairlineBorder(cornerRadiusDp = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                if (coverUrl.isNotBlank()) {
                    val imageRequest = remember(context, coverUrl) {
                        ImageRequest.Builder(context)
                            .data(coverUrl)
                            .size(144, 144)
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = track.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Group,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .padding(start = 12.dp)
                    .weight(1f)
            ) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (selected) colors.accentPrimary else colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            trailing()
        }
        StaveHairlineDivider(startIndent = 76.dp)
    }
}

private fun formatDuration(sec: Int): String {
    val safeSec = sec.coerceAtLeast(0)
    val m = safeSec / 60
    val s = safeSec % 60
    return String.format(Locale.getDefault(), "%d:%02d", m, s)
}
