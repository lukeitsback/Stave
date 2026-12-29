package com.stavemusic.player.ui.screens

import android.app.Activity
import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.account.AuthManager
import com.stavemusic.player.importer.PlaylistImportUiState
import com.stavemusic.player.model.Artist
import com.stavemusic.player.ui.components.StaveHeroLogo
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.TrackItemSkeleton
import com.stavemusic.player.ui.components.saveUriToInternalStorage
import com.stavemusic.player.ui.theme.StaveExtendedColors
import com.stavemusic.player.ui.util.rememberAvatarImageModel
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.util.formatRemainingItalianTracks
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun onboardingInactiveStepDotColor(colors: StaveExtendedColors): Color =
    colors.textPrimary.copy(alpha = 0.50f)

@Composable
fun OnboardingScreen(
    artists: List<Artist>,
    searchResults: List<Artist>,
    isSearching: Boolean,
    importState: PlaylistImportUiState,
    onLoadArtists: () -> Unit,
    onSearchArtists: (String) -> Unit,
    onImportCsv: (Uri) -> Unit,
    onAnalyzeUrl: (String) -> Unit = {},
    onConfirmImportUrl: (String?) -> Unit = {},
    onClearUrlPreview: () -> Unit = {},
    onComplete: (name: String, avatarUrl: String, artists: List<Artist>) -> Unit
) {
    val context = LocalContext.current
    val authUser by AuthManager.currentUser.collectAsStateWithLifecycle()
    var step by remember { mutableIntStateOf(0) }
    var name by remember(authUser) {
        mutableStateOf(authUser?.display_name?.ifBlank { null } ?: authUser?.username.orEmpty())
    }
    var avatarPath by remember { mutableStateOf("") }
    var selectedArtistsMap by remember { mutableStateOf<Map<String, Artist>>(emptyMap()) }

    val activity = (context as? Activity)
    BackHandler {
        if (step > 0) {
            if (step == 2) onClearUrlPreview()
            step--
        } else {
            activity?.moveTaskToBack(true)
        }
    }

    LaunchedEffect(step) {
        if (step == 3) onLoadArtists()
    }

    val coroutineScope = rememberCoroutineScope()
    var avatarSaveJob by remember { mutableStateOf<Job?>(null) }
    var avatarSaveSeq by remember { mutableIntStateOf(0) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { selectedUri ->
            avatarSaveJob?.cancel()
            val seq = ++avatarSaveSeq
            avatarSaveJob = coroutineScope.launch {
                val savedPath = saveUriToInternalStorage(context.applicationContext, selectedUri)
                if (savedPath != null && seq == avatarSaveSeq) {
                    avatarPath = savedPath
                }
            }
        }
    }
    val csvPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onImportCsv)
    }

    val finalUsername = name.trim().ifBlank {
        authUser?.display_name?.ifBlank { null } ?: authUser?.username?.ifBlank { null } ?: "Utente Stave"
    }

    OnboardingScreenContent(
        step = step,
        name = name,
        avatarPath = avatarPath,
        artists = artists,
        searchResults = searchResults,
        isSearching = isSearching,
        importState = importState,
        selectedArtistsMap = selectedArtistsMap,
        onBackStep = {
            if (step == 2) onClearUrlPreview()
            if (step > 0) step--
        },
        onStart = { step = 1 },
        onSkip = { onComplete(finalUsername, "", emptyList()) },
        onNameChange = { name = it },
        onPickPhoto = { photoPicker.launch("image/*") },
        onProfileNext = { step = 2 },
        onPickCsv = {
            onClearUrlPreview()
            csvPicker.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/vnd.ms-excel", "text/*", "*/*"))
        },
        onAnalyzeUrl = onAnalyzeUrl,
        onConfirmImportUrl = onConfirmImportUrl,
        onClearUrlPreview = onClearUrlPreview,
        onImportNext = {
            onClearUrlPreview()
            step = 3
        },
        onSearchArtists = onSearchArtists,
        onToggleArtist = { artist ->
            val key = artist.name.lowercase().trim()
            selectedArtistsMap = if (key in selectedArtistsMap) {
                selectedArtistsMap - key
            } else {
                selectedArtistsMap + (key to artist)
            }
        },
        onComplete = {
            onComplete(finalUsername, avatarPath, selectedArtistsMap.values.toList())
        }
    )
}

@Composable
internal fun OnboardingScreenContent(
    step: Int,
    name: String,
    avatarPath: String,
    artists: List<Artist>,
    searchResults: List<Artist>,
    isSearching: Boolean,
    importState: PlaylistImportUiState,
    selectedArtistsMap: Map<String, Artist>,
    onBackStep: () -> Unit,
    onStart: () -> Unit,
    onSkip: () -> Unit,
    onNameChange: (String) -> Unit,
    onPickPhoto: () -> Unit,
    onProfileNext: () -> Unit,
    onPickCsv: () -> Unit,
    onAnalyzeUrl: (String) -> Unit,
    onConfirmImportUrl: (String?) -> Unit,
    onClearUrlPreview: () -> Unit,
    onImportNext: () -> Unit,
    onSearchArtists: (String) -> Unit,
    onToggleArtist: (Artist) -> Unit,
    onComplete: () -> Unit
) {
    val colors = StaveTheme.colors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (step > 0) {
                StaveTopBarCircleButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Indietro",
                    onClick = onBackStep
                )
            } else {
                Spacer(Modifier.size(48.dp))
            }

            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(4) { index ->
                    val dotColor = when {
                        index == step -> colors.accentPrimary
                        index < step -> colors.textSecondary
                        else -> onboardingInactiveStepDotColor(colors)
                    }
                    Box(
                        Modifier
                            .padding(horizontal = 4.dp)
                            .size(if (index == step) 24.dp else 8.dp, 6.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                }
            }

            Text(
                text = "${step + 1}/4",
                style = TabularNumericStyle.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textSecondary,
                modifier = Modifier.width(48.dp),
                textAlign = TextAlign.End
            )
        }

        when (step) {
            0 -> WelcomeStep(
                onStart = onStart,
                onSkip = onSkip
            )
            1 -> ProfileStep(
                name = name,
                avatarPath = avatarPath,
                onNameChange = onNameChange,
                onPickPhoto = onPickPhoto,
                onNext = onProfileNext
            )
            2 -> ImportPlaylistStep(
                state = importState,
                onPickCsv = onPickCsv,
                onAnalyzeUrl = onAnalyzeUrl,
                onConfirmImportUrl = onConfirmImportUrl,
                onClearUrlPreview = onClearUrlPreview,
                onNext = onImportNext
            )
            else -> ArtistStep(
                curatedArtists = artists,
                searchResults = searchResults,
                isSearching = isSearching,
                selectedMap = selectedArtistsMap,
                onSearch = onSearchArtists,
                onToggle = onToggleArtist,
                onComplete = onComplete
            )
        }
    }
}

@Composable
private fun WelcomeStep(
    onStart: () -> Unit,
    onSkip: () -> Unit
) {
    val colors = StaveTheme.colors
    val secondaryBg = colors.surfaceSmokeElevated

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Spacer(Modifier.height(24.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            StaveHeroLogo(
                iconSize = 68.dp,
                fontSize = 34.sp,
                showSubtitle = false,
                tint = colors.textHero
            )

            Spacer(Modifier.height(24.dp))

            Text(
                text = "Suono puro, su misura.",
                style = MaterialTheme.typography.headlineLarge,
                color = colors.textHero,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(8.dp))

            Text(
                text = "Configura il tuo profilo e i tuoi gusti: la tua libreria sarà pronta fin dal primo ascolto.",
                style = MaterialTheme.typography.bodyLarge,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 8.dp)
            )

            Spacer(Modifier.height(28.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceSmoke)
                    .hairlineBorder(cornerRadiusDp = 14.dp)
            ) {
                WelcomeFeatureRow(
                    icon = Icons.Default.Person,
                    title = "Profilo personale",
                    subtitle = "Salvati solo in locale sul dispositivo"
                )
                StaveHairlineDivider(startIndent = 52.dp)
                WelcomeFeatureRow(
                    icon = Icons.Default.CloudUpload,
                    title = "Importa la tua musica",
                    subtitle = "Link playlist o file CSV e TXT esportati"
                )
                StaveHairlineDivider(startIndent = 52.dp)
                WelcomeFeatureRow(
                    icon = Icons.Default.GraphicEq,
                    title = "Home su misura",
                    subtitle = "Mix e suggerimenti guidati dai tuoi artisti"
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 28.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onStart,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentPrimary,
                    contentColor = colors.onAccentPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Text(
                    text = "Inizia",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }

            Button(
                onClick = onSkip,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = secondaryBg,
                    contentColor = colors.textPrimary
                ),
                border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text(
                    text = "Salta per ora",
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

@Composable
private fun WelcomeFeatureRow(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    val colors = StaveTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textPrimary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary
            )
        }
    }
}

@Composable
private fun ProfileStep(
    name: String,
    avatarPath: String,
    onNameChange: (String) -> Unit,
    onPickPhoto: () -> Unit,
    onNext: () -> Unit
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val secondaryBg = colors.surfaceSmokeElevated

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(24.dp))
            Text(
                text = "Crea il tuo profilo",
                style = MaterialTheme.typography.displayLarge.copy(fontSize = 30.sp, lineHeight = 36.sp),
                color = colors.textHero,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Scegli il nome e, se vuoi, una tua foto.",
                style = MaterialTheme.typography.bodyLarge,
                color = colors.textSecondary,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(28.dp))

            val avatarModel = rememberAvatarImageModel(avatarPath)
            Box(
                modifier = Modifier
                    .size(112.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceSmokeElevated)
                    .border(StaveHairline.Width, colors.hairlineStrong, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                DefaultProfileAvatar()
                if (avatarModel != null) {
                    val imageRequest = remember(context, avatarModel) {
                        ImageRequest.Builder(context)
                            .data(avatarModel)
                            .size(256, 256)
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = "Foto profilo",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            Button(
                onClick = onPickPhoto,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = secondaryBg,
                    contentColor = colors.textPrimary
                ),
                border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
                modifier = Modifier.height(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PhotoCamera,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Scegli una foto",
                    style = MaterialTheme.typography.labelLarge
                )
            }

            Spacer(Modifier.height(24.dp))

            Text(
                text = "Nome utente",
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = name,
                onValueChange = onNameChange,
                placeholder = { Text("Inserisci il tuo nome") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accentPrimary,
                    unfocusedBorderColor = colors.hairlineStrong,
                    focusedContainerColor = colors.surfaceSmokeLow,
                    unfocusedContainerColor = colors.surfaceSmokeLow,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedPlaceholderColor = colors.textSecondary,
                    unfocusedPlaceholderColor = colors.textSecondary,
                    cursorColor = colors.accentPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(16.dp))
        }

        Spacer(Modifier.height(12.dp))

        Button(
            onClick = onNext,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = colors.onAccentPrimary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            Text(
                text = "Continua",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun DefaultProfileAvatar() {
    val colors = StaveTheme.colors
    Icon(
        imageVector = Icons.Default.Person,
        contentDescription = "Avatar profilo",
        modifier = Modifier.size(48.dp),
        tint = colors.textTertiary
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportPlaylistStep(
    state: PlaylistImportUiState,
    onPickCsv: () -> Unit,
    onAnalyzeUrl: (String) -> Unit,
    onConfirmImportUrl: (String?) -> Unit,
    onClearUrlPreview: () -> Unit,
    onNext: () -> Unit
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val focusManager = LocalFocusManager.current
    var urlInput by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()
    val isBusy = state.loading || state.urlLoading
    val secondaryBg = colors.surfaceSmokeElevated

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(scrollState),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(16.dp))

        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(colors.surfaceSmokeElevated)
                .border(StaveHairline.Width, colors.hairlineStrong, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.CloudUpload,
                contentDescription = "Importa playlist",
                modifier = Modifier.size(26.dp),
                tint = colors.textHero
            )
        }

        Spacer(Modifier.height(12.dp))

        Text(
            text = "Porta con te la tua musica",
            style = MaterialTheme.typography.headlineLarge,
            color = colors.textHero,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Incolla il link di una playlist o carica un file esportato per ritrovare subito i tuoi brani.",
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
            color = colors.textSecondary
        )
        Spacer(Modifier.height(20.dp))

        // SEZIONE 1: IMPORT DA LINK
        Surface(
            color = colors.surfaceSmoke,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(StaveHairline.Width, colors.hairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Link,
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Incolla link della playlist",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Supporta Spotify, YouTube Music, Deezer, Apple Music",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("Spotify", "YouTube Music", "Deezer", "Apple Music").forEach { prov ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.surfaceSmokeElevated)
                                .hairlineBorder(cornerRadiusDp = 8.dp)
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = prov,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = { Text("https://open.spotify.com/playlist/...") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accentPrimary,
                        unfocusedBorderColor = colors.hairlineStrong,
                        focusedContainerColor = colors.surfaceSmokeLow,
                        unfocusedContainerColor = colors.surfaceSmokeLow,
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        focusedPlaceholderColor = colors.textTertiary,
                        unfocusedPlaceholderColor = colors.textTertiary,
                        cursorColor = colors.accentPrimary
                    ),
                    trailingIcon = {
                        if (urlInput.isNotEmpty() && !isBusy) {
                            IconButton(
                                onClick = {
                                    urlInput = ""
                                    onClearUrlPreview()
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = "Cancella",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                )

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val rawClip = clipboardManager.getText()?.text.orEmpty().trim()
                            val validUrl = if (rawClip.startsWith("http://", ignoreCase = true) || rawClip.startsWith("https://", ignoreCase = true)) {
                                rawClip
                            } else if (rawClip.contains("http://", ignoreCase = true) || rawClip.contains("https://", ignoreCase = true)) {
                                val startIdx = rawClip.indexOf("http", ignoreCase = true)
                                val endIdx = rawClip.indexOfAny(charArrayOf(' ', '\n', '\t', '\r'), startIndex = startIdx).let { if (it == -1) rawClip.length else it }
                                rawClip.substring(startIdx, endIdx).trim()
                            } else {
                                null
                            }
                            if (!validUrl.isNullOrBlank()) {
                                urlInput = validUrl
                                focusManager.clearFocus()
                            }
                        },
                        enabled = !isBusy,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = secondaryBg,
                            contentColor = colors.textPrimary
                        ),
                        border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Incolla",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        onClick = {
                            focusManager.clearFocus()
                            val trimmed = urlInput.trim()
                            if (trimmed.isNotBlank()) {
                                onAnalyzeUrl(trimmed)
                            }
                        },
                        enabled = urlInput.isNotBlank() && !isBusy,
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
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.onAccentPrimary
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Analisi...",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Analizza link",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (state.urlLoading) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Risoluzione link e recupero tracce in corso...",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                state.urlPreview?.let { preview ->
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        color = colors.surfaceSmokeLow,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val coverUrl = preview.coverUrl?.takeIf(String::isNotBlank)
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.surfaceSmokeElevated)
                                        .hairlineBorder(cornerRadiusDp = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (coverUrl != null) {
                                        val imageRequest = remember(context, coverUrl) {
                                            ImageRequest.Builder(context)
                                                .data(coverUrl)
                                                .size(168, 168)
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
                                            imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                            contentDescription = null,
                                            tint = colors.textTertiary,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    state.detectedProvider?.let { prov ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(colors.surfaceSmokeElevated)
                                                .hairlineBorder(cornerRadiusDp = 6.dp)
                                                .padding(horizontal = 4.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = prov,
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = colors.textPrimary
                                            )
                                        }
                                        Spacer(Modifier.height(4.dp))
                                    }
                                    Text(
                                        text = preview.title,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = colors.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${preview.trackCount} brani pronti all'ascolto",
                                        style = TabularNumericStyle,
                                        color = colors.textSecondary
                                    )
                                }
                            }

                            if (preview.tracks.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                StaveHairlineDivider()
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "Anteprima brani",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.textSecondary
                                )
                                Spacer(Modifier.height(4.dp))
                                preview.tracks.take(3).forEachIndexed { idx, tr ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${idx + 1}.",
                                            style = TabularNumericStyle,
                                            color = colors.textTertiary,
                                            modifier = Modifier.width(20.dp)
                                        )
                                        Text(
                                            text = tr.title,
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = tr.artist,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (preview.trackCount > 3) {
                                    Text(
                                        text = formatRemainingItalianTracks(preview.trackCount - 3),
                                        style = TabularNumericStyle.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.textPrimary,
                                        modifier = Modifier.padding(top = 4.dp)
                                    )
                                }
                            }

                            Spacer(Modifier.height(12.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { onClearUrlPreview() },
                                    enabled = !isBusy,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = secondaryBg,
                                        contentColor = colors.textPrimary,
                                        disabledContainerColor = colors.disabledContainer,
                                        disabledContentColor = colors.disabledContent
                                    ),
                                    border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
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
                                    enabled = !isBusy,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.accentPrimary,
                                        contentColor = colors.onAccentPrimary,
                                        disabledContainerColor = colors.disabledContainer,
                                        disabledContentColor = colors.disabledContent
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1.5f)
                                        .heightIn(min = 48.dp)
                                ) {
                                    if (state.loading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = colors.onAccentPrimary
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "Importazione...",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    } else {
                                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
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
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StaveHairlineDivider(modifier = Modifier.weight(1f))
            Text(
                text = "oppure da file",
                style = MaterialTheme.typography.labelMedium,
                color = colors.textTertiary,
                modifier = Modifier.padding(horizontal = 12.dp)
            )
            StaveHairlineDivider(modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(16.dp))

        // SEZIONE 2: IMPORT DA FILE CSV/TXT
        Button(
            onClick = onPickCsv,
            enabled = !isBusy,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = secondaryBg,
                contentColor = colors.textPrimary,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent
            ),
            border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
            elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            if (state.loading && state.urlPreview == null) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.textPrimary)
            } else {
                Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (state.loading && state.urlPreview == null) "Importazione in corso…" else "Scegli file CSV o TXT",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        state.message?.let {
            Text(
                text = it,
                color = colors.textPrimary,
                modifier = Modifier.padding(top = 12.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
            )
        }
        state.error?.let {
            Text(
                text = it,
                color = colors.destructive,
                modifier = Modifier.padding(top = 12.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium
            )
        }

        Spacer(Modifier.height(24.dp))

        Button(
            onClick = onNext,
            enabled = !isBusy,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = colors.onAccentPrimary,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            Text(
                text = if (state.message == null) "Salta per ora" else "Continua",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ArtistStep(
    curatedArtists: List<Artist>,
    searchResults: List<Artist>,
    isSearching: Boolean,
    selectedMap: Map<String, Artist>,
    onSearch: (String) -> Unit,
    onToggle: (Artist) -> Unit,
    onComplete: () -> Unit
) {
    val colors = StaveTheme.colors
    var query by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Chi vuoi ascoltare?",
            style = MaterialTheme.typography.displayLarge.copy(fontSize = 30.sp, lineHeight = 36.sp),
            color = colors.textHero
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Scegli almeno 3 artisti per creare la tua Home personalizzata.",
            style = MaterialTheme.typography.bodyLarge,
            color = colors.textSecondary
        )
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                onSearch(it)
            },
            placeholder = { Text("Cerca un artista o gruppo...") },
            leadingIcon = {
                Icon(Icons.Default.Search, contentDescription = "Cerca", tint = colors.textSecondary)
            },
            trailingIcon = {
                if (isSearching) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.accentPrimary)
                } else if (query.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            query = ""
                            onSearch("")
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cancella ricerca",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.accentPrimary,
                unfocusedBorderColor = colors.hairlineStrong,
                focusedContainerColor = colors.surfaceSmokeLow,
                unfocusedContainerColor = colors.surfaceSmokeLow,
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary,
                focusedPlaceholderColor = colors.textTertiary,
                unfocusedPlaceholderColor = colors.textTertiary,
                cursorColor = colors.accentPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )

        AnimatedVisibility(
            visible = selectedMap.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    items = selectedMap.values.toList(),
                    key = { "sel_${it.id.ifBlank { it.name }}" },
                    contentType = { "onboarding_selected_artist" }
                ) { artist ->
                    Box(
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Rimuovi ${artist.name}",
                                onClick = { onToggle(artist) }
                            )
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Rimuovi ${artist.name}"
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = colors.accentPrimary,
                            modifier = Modifier.heightIn(min = 36.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                ArtistAvatar(artist = artist, size = 22.dp)
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = artist.name,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                    color = colors.onAccentPrimary,
                                    maxLines = 1
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = colors.onAccentPrimary
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        if (query.isNotBlank()) {
            if (isSearching && searchResults.isEmpty()) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    repeat(5) {
                        TrackItemSkeleton(modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            } else if (searchResults.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Nessun artista trovato per \"$query\"",
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                val uniqueSearchResults = remember(searchResults) {
                    searchResults.distinctBy { it.id.ifBlank { it.name.lowercase() } }
                }
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item(key = "header_search", contentType = "onboarding_section_header") {
                        Text(
                            text = "Risultati di ricerca",
                            style = MaterialTheme.typography.headlineMedium,
                            color = colors.textHero,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                    itemsIndexed(
                        items = uniqueSearchResults,
                        key = { _, artist -> "res_${artist.id.ifBlank { artist.name.lowercase() }}" },
                        contentType = { _, _ -> "onboarding_search_artist" }
                    ) { _, artist ->
                        val isSelected = artist.name.lowercase().trim() in selectedMap
                        ArtistChoice(artist = artist, selected = isSelected, onToggle = onToggle)
                    }
                }
            }
        } else {
            if (curatedArtists.isEmpty()) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    repeat(6) {
                        TrackItemSkeleton(modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            } else {
                val uniqueCurated = remember(curatedArtists) {
                    curatedArtists.distinctBy { it.id.ifBlank { it.name.lowercase() } }
                }
                val italianArtists = remember(uniqueCurated) { uniqueCurated.take(16) }
                val internationalArtists = remember(uniqueCurated) { uniqueCurated.drop(16) }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item(key = "header_it", contentType = "onboarding_section_header") {
                        Text(
                            text = "Popolari in Italia",
                            style = MaterialTheme.typography.headlineMedium,
                            color = colors.textHero,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                    itemsIndexed(
                        items = italianArtists,
                        key = { _, artist -> "it_${artist.id.ifBlank { artist.name.lowercase() }}" },
                        contentType = { _, _ -> "onboarding_curated_artist" }
                    ) { _, artist ->
                        val isSelected = artist.name.lowercase().trim() in selectedMap
                        ArtistChoice(artist = artist, selected = isSelected, onToggle = onToggle)
                    }
                    if (internationalArtists.isNotEmpty()) {
                        item(key = "header_intl", contentType = "onboarding_section_header") {
                            Text(
                                text = "Top Internazionali",
                                style = MaterialTheme.typography.headlineMedium,
                                color = colors.textHero,
                                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                            )
                        }
                        itemsIndexed(
                            items = internationalArtists,
                            key = { _, artist -> "intl_${artist.id.ifBlank { artist.name.lowercase() }}" },
                            contentType = { _, _ -> "onboarding_curated_artist" }
                        ) { _, artist ->
                            val isSelected = artist.name.lowercase().trim() in selectedMap
                            ArtistChoice(artist = artist, selected = isSelected, onToggle = onToggle)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Button(
            onClick = onComplete,
            enabled = selectedMap.size >= 3,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = colors.onAccentPrimary,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            Text(
                text = if (selectedMap.size < 3) {
                    "Scegline ancora ${3 - selectedMap.size} (${selectedMap.size}/3)"
                } else {
                    "Crea la mia Home (${selectedMap.size})"
                },
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum"
                )
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ArtistChoice(
    artist: Artist,
    selected: Boolean,
    onToggle: (Artist) -> Unit
) {
    val colors = StaveTheme.colors
    val borderStroke = if (selected) {
        BorderStroke(StaveHairline.Width, colors.accentPrimary)
    } else {
        BorderStroke(StaveHairline.Width, colors.hairline)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onToggle(artist) },
        color = if (selected) colors.surfaceSmokeElevated else colors.surfaceSmoke,
        border = borderStroke,
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ArtistAvatar(artist = artist, size = 52.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = artist.name,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (artist.monthlyListeners.isNotBlank()) {
                    Text(
                        text = artist.monthlyListeners,
                        style = TabularNumericStyle,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(colors.accentPrimary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Selezionato",
                        tint = colors.onAccentPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtistAvatar(artist: Artist, size: Dp) {
    val context = LocalContext.current
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape),
        contentAlignment = Alignment.Center
    ) {
        ArtistInitialsAvatar(name = artist.name, size = size)
        if (artist.imageUrl.isNotBlank()) {
            val imageRequest = remember(context, artist.imageUrl, size) {
                ImageRequest.Builder(context)
                    .data(artist.imageUrl)
                    .size(160, 160)
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = imageRequest,
                contentDescription = artist.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }
    }
}

@Composable
private fun ArtistInitialsAvatar(name: String, size: Dp) {
    val colors = StaveTheme.colors
    val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "S"
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.surfaceSmokeElevated)
            .border(StaveHairline.Width, colors.hairlineStrong, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initial,
            color = colors.textPrimary,
            fontWeight = FontWeight.Bold,
            style = if (size > 30.dp) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelSmall
        )
    }
}

@Preview(name = "Dark", showBackground = true, widthDp = 390, heightDp = 844, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, widthDp = 390, heightDp = 844, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
internal fun OnboardingScreenPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        OnboardingScreenContent(
            step = 0,
            name = "Luca",
            avatarPath = "",
            artists = emptyList(),
            searchResults = emptyList(),
            isSearching = false,
            importState = PlaylistImportUiState(),
            selectedArtistsMap = emptyMap(),
            onBackStep = {},
            onStart = {},
            onSkip = {},
            onNameChange = {},
            onPickPhoto = {},
            onProfileNext = {},
            onPickCsv = {},
            onAnalyzeUrl = {},
            onConfirmImportUrl = {},
            onClearUrlPreview = {},
            onImportNext = {},
            onSearchArtists = {},
            onToggleArtist = {},
            onComplete = {}
        )
    }
}

@Preview(
    name = "Dark 360dp 1.3x",
    showBackground = true,
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Light 360dp 1.3x",
    showBackground = true,
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun OnboardingProfileStepStressPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        OnboardingScreenContent(
            step = 1,
            name = "Luca",
            avatarPath = "",
            artists = emptyList(),
            searchResults = emptyList(),
            isSearching = false,
            importState = PlaylistImportUiState(),
            selectedArtistsMap = emptyMap(),
            onBackStep = {},
            onStart = {},
            onSkip = {},
            onNameChange = {},
            onPickPhoto = {},
            onProfileNext = {},
            onPickCsv = {},
            onAnalyzeUrl = {},
            onConfirmImportUrl = {},
            onClearUrlPreview = {},
            onImportNext = {},
            onSearchArtists = {},
            onToggleArtist = {},
            onComplete = {}
        )
    }
}
