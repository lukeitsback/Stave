package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TableView
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.rememberEffectiveBottomContentPadding
import com.stavemusic.player.importer.MusicService
import com.stavemusic.player.importer.PlaylistImportUiState
import com.stavemusic.player.ui.components.GroupedSettingsCard
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.util.formatItalianCount
import com.stavemusic.player.ui.util.formatRemainingItalianTracks
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaylistImportScreen(
    state: PlaylistImportUiState,
    onBackClick: () -> Unit,
    onServiceSelected: (MusicService) -> Unit = {},
    onConnect: () -> Unit = {},
    onImportFile: (Uri) -> Unit,
    onRefresh: () -> Unit = {},
    onPlaylistSelected: (String, Boolean) -> Unit = { _, _ -> },
    onImport: () -> Unit = {},
    onDisconnect: () -> Unit = {},
    onAnalyzeUrl: (String) -> Unit = {},
    onConfirmImportUrl: (String?) -> Unit = {},
    onClearUrlPreview: () -> Unit = {}
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onImportFile)
    }
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    var urlInput by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
        contentPadding = PaddingValues(bottom = rememberEffectiveBottomContentPadding())
    ) {
        // 1. Top Bar + Large Title
        item(key = "import_header", contentType = "import_header") {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                    StaveTopBarCircleButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Indietro",
                        onClick = onBackClick
                    )
                }
                Text(
                    text = "Importa playlist",
                    style = MaterialTheme.typography.displayLarge,
                    color = colors.textHero,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Trasferisci le tue playlist da link esterni o file esportati",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }

        // 2. Editorial Intro Card
        item(key = "import_intro_card", contentType = "import_intro") {
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .smokeGlass(cornerRadiusDp = 14.dp, isFloating = false, elevation = 0.dp)
                    .padding(16.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceSmokeElevated)
                        .hairlineBorder(cornerRadiusDp = 999.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Public,
                        contentDescription = null,
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Una playlist, qualsiasi piattaforma",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Incolla il link di Spotify, Apple Music, Deezer o YouTube, oppure seleziona un file CSV/TXT/M3U.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary
                    )
                }
            }
        }

        // 3. Link Import Grouped Card
        item(key = "import_link_section", contentType = "import_link") {
            GroupedSettingsCard(sectionTitle = "Da link esterno") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf("Spotify", "YouTube", "Deezer", "Apple Music").forEach { provider ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(colors.surfaceSmokeElevated)
                                    .hairlineBorder(cornerRadiusDp = 6.dp)
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = provider,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        placeholder = {
                            Text(
                                text = "Incolla URL della playlist...",
                                color = colors.textTertiary
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.surfaceSmokeLow,
                            unfocusedContainerColor = colors.surfaceSmokeLow,
                            focusedBorderColor = colors.accentPrimary,
                            unfocusedBorderColor = colors.hairlineStrong,
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary,
                            cursorColor = colors.accentPrimary
                        ),
                        trailingIcon = {
                            if (urlInput.isNotEmpty()) {
                                IconButton(
                                    onClick = { urlInput = "" },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Cancella",
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val clip = clipboardManager.getText()?.text.orEmpty().trim()
                                if (clip.isNotBlank()) {
                                    urlInput = clip
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = colors.surfaceSmokeElevated,
                                contentColor = colors.textPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentPaste,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Incolla",
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Button(
                            onClick = { onAnalyzeUrl(urlInput) },
                            enabled = urlInput.isNotBlank() && !state.urlLoading,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accentPrimary,
                                contentColor = colors.onAccentPrimary,
                                disabledContainerColor = colors.disabledContainer,
                                disabledContentColor = colors.disabledContent
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1.4f)
                                .heightIn(min = 48.dp)
                        ) {
                            if (state.urlLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.onAccentPrimary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Analisi...",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Analizza link",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    state.urlPreview?.let { preview ->
                        Spacer(modifier = Modifier.height(16.dp))
                        StaveHairlineDivider()
                        Spacer(modifier = Modifier.height(16.dp))

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.surfaceSmokeElevated)
                                    .hairlineBorder(cornerRadiusDp = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                val cover = preview.coverUrl.orEmpty()
                                if (cover.isNotBlank()) {
                                    val imageRequest = remember(context, cover) {
                                        ImageRequest.Builder(context)
                                            .data(cover)
                                            .size(192, 192)
                                            .crossfade(true)
                                            .build()
                                    }
                                    AsyncImage(
                                        model = imageRequest,
                                        contentDescription = preview.title,
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.MusicNote,
                                        contentDescription = null,
                                        tint = colors.textTertiary,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                state.detectedProvider?.let { provider ->
                                    Text(
                                        text = provider.uppercase(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textTertiary
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                }
                                Text(
                                    text = preview.title,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = colors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = formatItalianCount(preview.trackCount, "brano pronto", "brani pronti"),
                                    style = TabularNumericStyle,
                                    color = colors.textSecondary
                                )
                            }
                        }

                        if (preview.tracks.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(12.dp))
                            preview.tracks.take(4).forEachIndexed { idx, tr ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${idx + 1}.",
                                        style = TabularNumericStyle,
                                        color = colors.textTertiary,
                                        modifier = Modifier.width(24.dp)
                                    )
                                    Text(
                                        text = tr.title,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = tr.artist,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (preview.trackCount > 4) {
                                Text(
                                    text = formatRemainingItalianTracks(preview.trackCount - 4),
                                    style = TabularNumericStyle,
                                    color = colors.textSecondary,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedButton(
                                onClick = onClearUrlPreview,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = colors.surfaceSmokeElevated,
                                    contentColor = colors.textPrimary
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                            ) {
                                Text(
                                    text = "Annulla",
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Button(
                                onClick = {
                                    onConfirmImportUrl(null)
                                    urlInput = ""
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accentPrimary,
                                    contentColor = colors.onAccentPrimary
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1.6f)
                                    .heightIn(min = 48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Importa",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Status / Error Feedback
        state.message?.let { message ->
            item(key = "import_message", contentType = "import_feedback") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .smokeGlass(cornerRadiusDp = 12.dp, isFloating = false, elevation = 0.dp)
                        .padding(12.dp)
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.textPrimary
                    )
                }
            }
        }
        state.error?.let { error ->
            item(key = "import_error", contentType = "import_feedback") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.destructive.copy(alpha = 0.14f))
                        .hairlineBorder(cornerRadiusDp = 12.dp)
                        .padding(12.dp)
                ) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.destructive
                    )
                }
            }
        }

        // 5. File Import Steps inside GroupedSettingsCard
        item(key = "import_file_steps", contentType = "import_file_steps") {
            GroupedSettingsCard(sectionTitle = "Da file CSV, TXT o M3U") {
                ImportStepRow(
                    number = "1",
                    icon = Icons.Default.FileDownload,
                    title = "Esporta la playlist",
                    text = "Apri il servizio originale o un convertitore ed esporta la tua playlist.",
                    showDivider = true
                )
                ImportStepRow(
                    number = "2",
                    icon = Icons.Default.TableView,
                    title = "Scegli il formato",
                    text = "Salva il file come CSV, TXT o M3U nella memoria del dispositivo.",
                    showDivider = true
                )
                ImportStepRow(
                    number = "3",
                    icon = Icons.Default.UploadFile,
                    title = "Carica su Stave",
                    text = "Stave riconosce colonne come title, track name, artist, album e isrc.",
                    showDivider = false
                )
            }
        }

        // 6. Primary File Picker CTA
        item(key = "import_file_cta", contentType = "import_file_cta") {
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = { fileLauncher.launch(arrayOf("*/*")) },
                enabled = !state.loading,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentPrimary,
                    contentColor = colors.onAccentPrimary,
                    disabledContainerColor = colors.disabledContainer,
                    disabledContentColor = colors.disabledContent
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .heightIn(min = 48.dp)
            ) {
                if (state.loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.onAccentPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Importazione in corso...",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.UploadFile,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Scegli file CSV, TXT o M3U",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ImportStepRow(
    number: String,
    icon: ImageVector,
    title: String,
    text: String,
    showDivider: Boolean
) {
    val colors = StaveTheme.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceSmokeElevated)
                    .hairlineBorder(cornerRadiusDp = 999.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = number,
                    style = TabularNumericStyle.copy(fontWeight = FontWeight.Bold),
                    color = colors.textPrimary
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )
            }
        }
        if (showDivider) {
            StaveHairlineDivider(startIndent = 56.dp)
        }
    }
}

@Preview(
    name = "Compact13xDark",
    showBackground = true,
    widthDp = 360,
    heightDp = 800,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Compact13xLight",
    showBackground = true,
    widthDp = 360,
    heightDp = 800,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun PlaylistImportScreenCompact13xPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        PlaylistImportScreen(
            state = PlaylistImportUiState(),
            onBackClick = {},
            onImportFile = {},
            onAnalyzeUrl = {},
            onConfirmImportUrl = {},
            onClearUrlPreview = {}
        )
    }
}
