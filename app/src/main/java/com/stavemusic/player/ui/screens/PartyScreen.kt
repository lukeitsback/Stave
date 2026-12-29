package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.stavemusic.player.model.Playlist
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.displayCoverUrl
import com.stavemusic.player.party.PartyParticipant
import com.stavemusic.player.party.PartyQueueItem
import com.stavemusic.player.party.PartyUiState
import com.stavemusic.player.ui.components.PartyOtpInput
import com.stavemusic.player.ui.components.StaveBottomSheet
import com.stavemusic.player.ui.components.StaveDialog
import com.stavemusic.player.ui.components.StaveEmptyState
import com.stavemusic.player.ui.components.StaveIcon
import com.stavemusic.player.ui.components.StaveMonochromeChip
import com.stavemusic.player.ui.components.StaveSearchBarField
import com.stavemusic.player.ui.components.StaveSheetActionRow
import com.stavemusic.player.ui.components.StaveSheetHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.screens.party.PartyHeroCard
import com.stavemusic.player.ui.screens.party.PartyParticipantsSection
import com.stavemusic.player.ui.screens.party.PartyPlaylistImportDialog
import com.stavemusic.player.ui.screens.party.PartyShareDialog
import com.stavemusic.player.ui.screens.party.PartyTrackItemRow
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * Stave Party Screen — Obsidian Monolith.
 * Disaccoppiata in Lobby (crea / entra via codice a 6 caratteri) e Party Hub attivo
 * con hosting sul telefono dell'Host e sincronizzazione remota via relay stateless.
 */
@Composable
fun PartyScreen(
    state: PartyUiState,
    profileName: String,
    searchQuery: String,
    searchResults: List<Track>,
    onBack: () -> Unit,
    onCreate: (String) -> Unit,
    onJoin: (String, String) -> Unit,
    onLeave: () -> Unit,
    onSearch: (String) -> Unit,
    onAddTrack: (Track) -> Unit,
    onPlayTrack: (String) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onMoveTrack: (String, Int) -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onListenAlongChanged: (Boolean) -> Unit,
    onGuestControlsChanged: (Boolean) -> Unit,
    suggestedTracks: List<Track> = emptyList(),
    userPlaylists: List<Playlist> = emptyList(),
    isImportingPlaylist: Boolean = false,
    onImportPlaylist: (Playlist) -> Unit = {},
    onMoveTrackById: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onRefreshSuggestions: () -> Unit = {},
    onSeek: (Long) -> Unit = {}
) {
    var showShareModal by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showLeaveConfirmDialog by remember { mutableStateOf(false) }

    if (!state.isConnected) {
        PartyLobby(
            state = state,
            profileName = profileName,
            onBack = onBack,
            onCreate = onCreate,
            onJoin = onJoin
        )
        return
    }

    val inviteLink = "stave://party?code=${state.roomCode}"
    if (showShareModal) {
        PartyShareDialog(
            roomCode = state.roomCode,
            inviteLink = inviteLink,
            onDismiss = { showShareModal = false }
        )
    }

    if (showImportDialog) {
        PartyPlaylistImportDialog(
            playlists = userPlaylists,
            isImporting = isImportingPlaylist,
            onSelectPlaylist = { playlist ->
                onImportPlaylist(playlist)
                showImportDialog = false
            },
            onDismiss = { showImportDialog = false }
        )
    }

    if (showLeaveConfirmDialog) {
        StaveDialog(
            onDismissRequest = { showLeaveConfirmDialog = false },
            title = if (state.isHost) "Chiudere Stave Party?" else "Abbandonare il Party?",
            message = if (state.isHost) {
                "Sei l'Host della stanza. Uscendo terminerai la sessione per tutti i partecipanti."
            } else {
                "Vuoi uscire dalla stanza Stave Party e interrompere l'ascolto sincronizzato?"
            },
            confirmLabel = if (state.isHost) "Chiudi Party" else "Esci",
            dismissLabel = "Annulla",
            isDestructive = true,
            onConfirm = {
                showLeaveConfirmDialog = false
                onLeave()
            }
        )
    }

    PartyHubContent(
        state = state,
        searchQuery = searchQuery,
        searchResults = searchResults,
        suggestedTracks = suggestedTracks,
        canImport = state.canControl && userPlaylists.isNotEmpty(),
        onBack = onBack,
        onOpenShare = { showShareModal = true },
        onOpenImport = { showImportDialog = true },
        onLeaveRequest = { showLeaveConfirmDialog = true },
        onSearch = onSearch,
        onAddTrack = onAddTrack,
        onPlayTrack = onPlayTrack,
        onRemoveTrack = onRemoveTrack,
        onMoveTrack = onMoveTrack,
        onMoveTrackById = onMoveTrackById,
        onPlayPause = onPlayPause,
        onPrevious = onPrevious,
        onNext = onNext,
        onListenAlongChanged = onListenAlongChanged,
        onGuestControlsChanged = onGuestControlsChanged,
        onRefreshSuggestions = onRefreshSuggestions,
        onSeek = onSeek
    )
}

@Composable
private fun PartyLobby(
    state: PartyUiState,
    profileName: String,
    onBack: () -> Unit,
    onCreate: (String) -> Unit,
    onJoin: (String, String) -> Unit
) {
    val colors = StaveTheme.colors
    var name by remember(profileName) { mutableStateOf(profileName.ifBlank { "Ospite" }) }
    var code by remember(state.roomCode) { mutableStateOf(state.roomCode) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StaveTopBarCircleButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Indietro",
                onClick = onBack
            )
            Spacer(Modifier.weight(1f))
        }

        Spacer(Modifier.height(16.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            StaveIcon(size = 28.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                text = "Stave Party",
                style = MaterialTheme.typography.displayLarge,
                color = colors.textHero
            )
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = "Ospita una stanza dal tuo telefono o entra con un codice a 6 caratteri. Ascolto sincronizzato anche in 4G/5G.",
            style = MaterialTheme.typography.bodyLarge,
            color = colors.textSecondary
        )

        Spacer(Modifier.height(24.dp))

        Text(
            text = "Il tuo nome",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(24) },
            placeholder = {
                Text(
                    text = "Es. Luca",
                    color = colors.textTertiary
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = colors.surfaceSmoke,
                unfocusedContainerColor = colors.surfaceSmoke,
                focusedBorderColor = colors.accentPrimary,
                unfocusedBorderColor = colors.hairlineStrong,
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary,
                cursorColor = colors.accentPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(16.dp))

        Button(
            onClick = { onCreate(name.ifBlank { "Host" }) },
            enabled = !state.isConnecting,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = colors.onAccentPrimary,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            if (state.isConnecting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = colors.disabledContent
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "Connessione in corso...",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            } else {
                Text(
                    text = "Crea una stanza",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
        }

        Spacer(Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StaveHairlineDivider(modifier = Modifier.weight(1f))
            Text(
                text = "OPPURE ENTRA CON CODICE",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textTertiary,
                modifier = Modifier.padding(horizontal = 12.dp)
            )
            StaveHairlineDivider(modifier = Modifier.weight(1f))
        }

        Spacer(Modifier.height(20.dp))

        PartyOtpInput(
            code = code,
            onCodeChange = { code = it },
            onCodeFilled = { pin ->
                if (!state.isConnecting) {
                    onJoin(pin, name.ifBlank { "Ospite" })
                }
            },
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(20.dp))

        Button(
            onClick = { onJoin(code, name.ifBlank { "Ospite" }) },
            enabled = !state.isConnecting && code.length == 6,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = colors.onAccentPrimary,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text(
                text = "Entra nel Party",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
            )
        }

        state.error?.let { errorMsg ->
            Spacer(Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.destructive.copy(alpha = 0.14f))
                    .hairlineBorder(cornerRadiusDp = 12.dp)
                    .padding(16.dp)
            ) {
                Text(
                    text = errorMsg,
                    color = colors.destructive,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PartyHubContent(
    state: PartyUiState,
    searchQuery: String,
    searchResults: List<Track>,
    suggestedTracks: List<Track>,
    canImport: Boolean,
    onBack: () -> Unit,
    onOpenShare: () -> Unit,
    onOpenImport: () -> Unit,
    onLeaveRequest: () -> Unit,
    onSearch: (String) -> Unit,
    onAddTrack: (Track) -> Unit,
    onPlayTrack: (String) -> Unit,
    onRemoveTrack: (String) -> Unit,
    @Suppress("UNUSED_PARAMETER") onMoveTrack: (String, Int) -> Unit,
    onMoveTrackById: (String, String, Boolean) -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onListenAlongChanged: (Boolean) -> Unit,
    onGuestControlsChanged: (Boolean) -> Unit,
    onRefreshSuggestions: () -> Unit,
    onSeek: (Long) -> Unit = {}
) {
    val colors = StaveTheme.colors
    val canControl = state.canControl
    val isPartyPlaying = if (state.isHost || state.allowGuestControls) {
        state.remoteIsPlaying
    } else {
        state.listenAlongEnabled && state.remoteIsPlaying
    }

    var selectedTab by remember { mutableIntStateOf(0) }
    var selectedQueueItem by remember { mutableStateOf<PartyQueueItem?>(null) }
    val lazyListState = rememberLazyListState()

    val reorderableLazyListState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val fromId = from.key as? String
        val toId = to.key as? String
        if (fromId != null && toId != null && fromId != toId) {
            val placeAfter = to.index > from.index
            onMoveTrackById(fromId, toId, placeAfter)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StaveTopBarCircleButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Indietro",
                onClick = onBack
            )

            Spacer(Modifier.width(4.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Stave Party",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textHero
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.surfaceSmokeElevated)
                            .hairlineBorder(cornerRadiusDp = 8.dp)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = state.roomCode,
                            style = TabularNumericStyle.copy(fontWeight = FontWeight.Bold),
                            color = colors.textPrimary
                        )
                    }
                }
                Text(
                    text = if (state.isReconnecting) "Riconnessione..." else if (state.isHost) "Host della stanza" else "Ospite sincronizzato",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }

            StaveTopBarCircleButton(
                icon = Icons.Default.Share,
                contentDescription = "Condividi codice Party",
                onClick = onOpenShare
            )

            TextButton(
                onClick = onLeaveRequest,
                modifier = Modifier
                    .padding(end = 4.dp)
                    .height(48.dp)
            ) {
                Text(
                    text = "Esci",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = colors.destructive
                )
            }
        }

        if (state.isReconnecting) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceSmoke)
                    .hairlineBorder(cornerRadiusDp = 12.dp)
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = colors.accentPrimary
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "Connessione persa: recupero della stanza in corso...",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary
                )
            }
        }

        LazyColumn(
            state = lazyListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item(key = "party_hero_card", contentType = "party_hero") {
                Spacer(Modifier.height(4.dp))
                PartyHeroCard(
                    state = state,
                    canControl = canControl,
                    onPlayPause = onPlayPause,
                    onPrevious = onPrevious,
                    onNext = onNext,
                    onSeek = onSeek
                )
            }

            item(key = "party_participants", contentType = "party_participants") {
                Spacer(Modifier.height(20.dp))
                PartyParticipantsSection(
                    state = state,
                    onOpenShare = onOpenShare,
                    onGuestControlsChanged = onGuestControlsChanged,
                    onListenAlongChanged = onListenAlongChanged
                )
            }

            item(key = "party_tabs", contentType = "party_tabs") {
                Spacer(Modifier.height(20.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StaveMonochromeChip(
                        label = "Coda (${state.queue.size})",
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 }
                    )
                    StaveMonochromeChip(
                        label = "Aggiungi brani",
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 }
                    )
                }
                Spacer(Modifier.height(12.dp))
            }

            if (selectedTab == 0) {
                if (canImport) {
                    item(key = "party_import_playlist_action", contentType = "party_import_action") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.End
                        ) {
                            OutlinedButton(
                                onClick = onOpenImport,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = colors.surfaceSmokeElevated,
                                    contentColor = colors.textPrimary
                                ),
                                border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                                modifier = Modifier.height(48.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Importa playlist", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }

                if (state.queue.isEmpty()) {
                    item(key = "party_empty_queue", contentType = "party_empty_queue") {
                        StaveEmptyState(
                            title = "Nessun brano in coda",
                            message = "Passa ad Aggiungi brani per cercare o importare musica nel Party.",
                            icon = Icons.AutoMirrored.Filled.QueueMusic
                        )
                    }
                } else {
                    itemsIndexed(
                        items = state.queue,
                        key = { _, item -> item.queueItemId },
                        contentType = { _, _ -> "party_queue_item" }
                    ) { index, item ->
                        ReorderableItem(reorderableLazyListState, key = item.queueItemId) { isDragging ->
                            val isCurrent = item.queueItemId == state.currentQueueItemId
                            StaveTrackRow(
                                title = item.track.title,
                                subtitle = "${item.track.artist} · da ${item.addedByName}",
                                leading = TrackRowLeading.Artwork(item.track.displayCoverUrl),
                                isCurrent = isCurrent,
                                isPlaying = isCurrent && isPartyPlaying,
                                onClick = { if (canControl) onPlayTrack(item.queueItemId) },
                                onMoreClick = if (canControl) ({ selectedQueueItem = item }) else null,
                                dragHandleModifier = if (canControl) Modifier.draggableHandle() else null,
                                showDivider = index < state.queue.lastIndex,
                                modifier = if (isDragging) {
                                    Modifier.background(colors.surfaceSmokeElevated)
                                } else {
                                    Modifier
                                }
                            )
                        }
                    }
                }
            }

            if (selectedTab == 1) {
                item(key = "party_search_bar", contentType = "party_search_bar") {
                    StaveSearchBarField(
                        query = searchQuery,
                        onQueryChange = onSearch,
                        placeholder = "Cerca brano o artista",
                        onClear = { onSearch("") },
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                }

                if (!canControl) {
                    item(key = "party_guest_locked_hint", contentType = "party_guest_locked") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.surfaceSmoke)
                                .hairlineBorder(cornerRadiusDp = 12.dp)
                                .padding(12.dp)
                        ) {
                            Text(
                                text = "L'Host non ha ancora abilitato i controlli agli invitati.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    }
                }

                if (searchQuery.isNotBlank()) {
                    itemsIndexed(
                        items = searchResults.take(10),
                        key = { index, track -> "search_${track.id}_$index" },
                        contentType = { _, _ -> "party_search_track" }
                    ) { _, track ->
                        PartyTrackItemRow(
                            track = track,
                            subtitle = track.artist,
                            trailing = {
                                IconButton(
                                    onClick = { onAddTrack(track) },
                                    enabled = canControl,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Aggiungi alla coda",
                                        tint = if (canControl) colors.accentPrimary else colors.disabledContent,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        )
                    }
                }

                if (suggestedTracks.isNotEmpty()) {
                    item(key = "party_suggested_header", contentType = "party_suggested_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Suggeriti per il Party",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = colors.textHero
                            )
                            IconButton(
                                onClick = onRefreshSuggestions,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Aggiorna suggeriti",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    itemsIndexed(
                        items = suggestedTracks.take(8),
                        key = { index, track -> "suggested_${track.id}_$index" },
                        contentType = { _, _ -> "party_suggested_track" }
                    ) { _, track ->
                        PartyTrackItemRow(
                            track = track,
                            subtitle = track.artist,
                            trailing = {
                                IconButton(
                                    onClick = { onAddTrack(track) },
                                    enabled = canControl,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Aggiungi alla coda",
                                        tint = if (canControl) colors.accentPrimary else colors.disabledContent,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    selectedQueueItem?.let { item ->
        val isCurrent = item.queueItemId == state.currentQueueItemId
        val currentId = state.currentQueueItemId
        StaveBottomSheet(
            onDismissRequest = { selectedQueueItem = null },
            header = StaveSheetHeader(
                title = item.track.title,
                subtitle = "${item.track.artist} · da ${item.addedByName}",
                coverUrl = item.track.displayCoverUrl
            )
        ) {
            if (!isCurrent) {
                StaveSheetActionRow(
                    icon = Icons.Default.PlayArrow,
                    label = "Riproduci ora",
                    onClick = {
                        selectedQueueItem = null
                        onPlayTrack(item.queueItemId)
                    }
                )
                if (currentId != null && currentId != item.queueItemId) {
                    StaveSheetActionRow(
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        label = "Riproduci come successivo",
                        onClick = {
                            selectedQueueItem = null
                            onMoveTrackById(item.queueItemId, currentId, true)
                        }
                    )
                }
            }
            StaveSheetActionRow(
                icon = Icons.Default.Close,
                label = "Rimuovi dalla coda",
                isDestructive = true,
                showDivider = false,
                onClick = {
                    selectedQueueItem = null
                    onRemoveTrack(item.queueItemId)
                }
            )
        }
    }
}

@Preview(
    name = "Lobby Dark",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Lobby Light",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun PartyLobbyPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        PartyScreen(
            state = PartyUiState(isConnected = false),
            profileName = "Luca",
            searchQuery = "",
            searchResults = emptyList(),
            onBack = {},
            onCreate = {},
            onJoin = { _, _ -> },
            onLeave = {},
            onSearch = {},
            onAddTrack = {},
            onPlayTrack = {},
            onRemoveTrack = {},
            onMoveTrack = { _, _ -> },
            onPlayPause = {},
            onPrevious = {},
            onNext = {},
            onListenAlongChanged = {},
            onGuestControlsChanged = {}
        )
    }
}

@Preview(
    name = "Hub Dark",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Hub Light",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun PartyScreenPreview() {
    val track1 = Track(id = "p1", title = "Midnight Telemetry", artist = "Monolith Ensemble", durationSeconds = 224)
    val track2 = Track(id = "p2", title = "Silver Horizon", artist = "Klangwerk", durationSeconds = 198)
    val queue = listOf(
        PartyQueueItem(queueItemId = "q1", track = track1, addedById = "u1", addedByName = "Luca"),
        PartyQueueItem(queueItemId = "q2", track = track2, addedById = "u2", addedByName = "Marco")
    )
    val state = PartyUiState(
        isConnected = true,
        roomCode = "STV482",
        isHost = true,
        participants = listOf(
            PartyParticipant(id = "u1", name = "Luca", isHost = true),
            PartyParticipant(id = "u2", name = "Marco", isHost = false),
            PartyParticipant(id = "u3", name = "Giulia", isHost = false)
        ),
        queue = queue,
        currentQueueItemId = "q1",
        remoteIsPlaying = true,
        positionSeconds = 74,
        listenAlongEnabled = true,
        allowGuestControls = true
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        PartyScreen(
            state = state,
            profileName = "Luca",
            searchQuery = "",
            searchResults = emptyList(),
            onBack = {},
            onCreate = {},
            onJoin = { _, _ -> },
            onLeave = {},
            onSearch = {},
            onAddTrack = {},
            onPlayTrack = {},
            onRemoveTrack = {},
            onMoveTrack = { _, _ -> },
            onPlayPause = {},
            onPrevious = {},
            onNext = {},
            onListenAlongChanged = {},
            onGuestControlsChanged = {}
        )
    }
}
