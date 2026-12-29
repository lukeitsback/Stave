package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SettingsBrightness
import androidx.compose.material.icons.filled.SpeakerGroup
import androidx.compose.material.icons.filled.Stars
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.BuildConfig
import com.stavemusic.player.R
import com.stavemusic.player.account.AuthManager
import com.stavemusic.player.account.Entitlements
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.UserProfile
import com.stavemusic.player.playback.AudioQuality
import com.stavemusic.player.playback.AudioRouteManager
import com.stavemusic.player.playback.ClientStreamResolver
import com.stavemusic.player.playback.LoudnessLimiterManager
import com.stavemusic.player.playback.SpatialAudioManager
import com.stavemusic.player.ui.components.AppUpdateDialog
import com.stavemusic.player.ui.components.EditProfileDialog
import com.stavemusic.player.ui.components.EqualizerDialog
import com.stavemusic.player.ui.components.GroupedSettingsCard
import com.stavemusic.player.ui.components.GroupedSettingsNavigationRow
import com.stavemusic.player.ui.components.GroupedSettingsToggleRow
import com.stavemusic.player.ui.components.StaveBottomSheet
import com.stavemusic.player.ui.components.StaveDialog
import com.stavemusic.player.ui.components.StaveSheetActionRow
import com.stavemusic.player.ui.components.StaveSheetHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.TermsDialog
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.ThemeMode
import com.stavemusic.player.ui.theme.VisualProfile
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.util.rememberAvatarImageModel
import com.stavemusic.player.update.AppUpdateInfo
import com.stavemusic.player.update.UpdateManager
import com.stavemusic.player.viewmodel.EqualizerUiState
import com.stavemusic.player.viewmodel.MusicViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    userProfile: UserProfile,
    volumeNormalization: Boolean,
    wifiOnlyDownload: Boolean,
    dataSaver: Boolean,
    themeMode: ThemeMode = ThemeMode.DARK,
    visualProfile: VisualProfile = VisualProfile.IMMERSIVE,
    downloadQuality: String = "Alta (256 kbps)",
    autoDownloadFavorites: Boolean = false,
    viewModel: MusicViewModel? = null,
    onThemeModeChange: (ThemeMode) -> Unit = {},
    onVisualProfileChange: (VisualProfile) -> Unit = {},
    onDownloadQualityChange: (String) -> Unit = {},
    onAutoDownloadFavoritesToggle: (Boolean) -> Unit = {},

    onBackClick: () -> Unit,
    onUpdateUserProfile: (name: String, avatarUrl: String) -> Unit,
    onVolumeNormalizationToggle: (Boolean) -> Unit,
    onWifiOnlyDownloadToggle: (Boolean) -> Unit,
    onDataSaverToggle: (Boolean) -> Unit,
    onClearCacheClick: () -> Unit,
    onRestoreBackupClick: ((Boolean) -> Unit) -> Unit,
    onImportPlaylistsClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()

    var showEditProfileDialog by remember { mutableStateOf(false) }
    var showEqualizerDialog by remember { mutableStateOf(false) }
    var isRestoringBackup by remember { mutableStateOf(false) }
    var isExportingBackup by remember { mutableStateOf(false) }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null && viewModel != null) {
            isExportingBackup = true
            viewModel.exportBackupToUri(context, uri) { _, message ->
                isExportingBackup = false
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null && viewModel != null) {
            isRestoringBackup = true
            viewModel.importBackupFromUri(context, uri) { _, message ->
                isRestoringBackup = false
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val equalizerViewModel = viewModel?.equalizerViewModel
    val equalizerState = equalizerViewModel?.equalizerState?.collectAsStateWithLifecycle()?.value ?: EqualizerUiState()
    val smartCacheSize by viewModel?.smartCacheSizeFormatted?.collectAsStateWithLifecycle() ?: remember { mutableStateOf("0 MB") }
    val smartCacheUsageRatio by viewModel?.smartCacheUsageRatio?.collectAsStateWithLifecycle() ?: remember { mutableFloatStateOf(0f) }
    val smartCacheEnabled by viewModel?.smartCacheEnabled?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(true) }
    val authUser by viewModel?.authUser?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(null) }
    val isOffline by viewModel?.isOffline?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(false) }

    val currentAudioQualityState = viewModel?.audioQuality?.collectAsStateWithLifecycle()
    val currentAudioQuality = currentAudioQualityState?.value
    val isAutoplayState = viewModel?.isAutoplayEnabled?.collectAsStateWithLifecycle()
    val isAutoplayEnabled = isAutoplayState?.value

    val audioRouteInfo by AudioRouteManager.currentRoute.collectAsStateWithLifecycle()
    val spatialState by SpatialAudioManager.state.collectAsStateWithLifecycle()
    val loudnessState by LoudnessLimiterManager.state.collectAsStateWithLifecycle()

    var showDownloadQualitySheet by remember { mutableStateOf(false) }
    var showStreamingQualitySheet by remember { mutableStateOf(false) }
    var showThemeModeSheet by remember { mutableStateOf(false) }
    var showVisualProfileSheet by remember { mutableStateOf(false) }
    var showLoudnessSheet by remember { mutableStateOf(false) }
    var showClearSmartCacheDialog by remember { mutableStateOf(false) }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var showTermsDialog by remember { mutableStateOf(false) }

    var manualUpdateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var isClientStreamEnabled by remember(context) {
        mutableStateOf(BuildConfig.DEBUG && BuildConfig.ENABLE_CLIENT_STREAM_RESOLVER)
    }

    LaunchedEffect(context) {
        if (BuildConfig.DEBUG) {
            isClientStreamEnabled = withContext(Dispatchers.IO) {
                ClientStreamResolver.isEnabled(context.applicationContext)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel?.initSmartCache(context)
        viewModel?.initAuth(context)
    }

    val avatarModel = rememberAvatarImageModel(userProfile.avatarUrl)

    val displayName = authUser?.display_name?.ifBlank { authUser?.username } ?: userProfile.name.ifBlank { "Utente Stave" }

    SettingsScreenContent(
        displayName = displayName,
        username = authUser?.username,
        avatarModel = avatarModel,
        themeMode = themeMode,
        visualProfile = visualProfile,
        equalizerState = equalizerState,
        audioQuality = currentAudioQuality,
        isAutoplayEnabled = isAutoplayEnabled,
        audioRouteLabel = "${audioRouteInfo.deviceName} · ${audioRouteInfo.codecLabel}",
        spatialAudioLabel = "${spatialState.spatialMode.label} · ${if (spatialState.isHeadTrackingAvailable) "Head-Tracking Attivo" else "Binaural DSP"}",
        loudnessEnabled = loudnessState.enabled,
        loudnessTargetLabel = loudnessState.target.label,
        smartCacheSize = smartCacheSize,
        smartCacheUsageRatio = smartCacheUsageRatio,
        smartCacheEnabled = smartCacheEnabled,
        downloadQuality = downloadQuality,
        autoDownloadFavorites = autoDownloadFavorites,
        wifiOnlyDownload = wifiOnlyDownload,
        dataSaver = dataSaver,
        isRestoringBackup = isRestoringBackup,
        isCheckingUpdate = isCheckingUpdate,
        enableSelfUpdate = BuildConfig.ENABLE_SELF_UPDATE,
        appVersionName = BuildConfig.VERSION_NAME,
        appVersionCode = BuildConfig.VERSION_CODE,
        showDeveloperOptions = BuildConfig.DEBUG,
        isClientStreamEnabled = isClientStreamEnabled,
        onBackClick = onBackClick,
        onEditProfileClick = { showEditProfileDialog = true },
        onThemeModeClick = { showThemeModeSheet = true },
        onVisualProfileClick = { showVisualProfileSheet = true },
        onEqualizerClick = {
            showEqualizerDialog = true
        },
        onStreamingQualityClick = { showStreamingQualitySheet = true },
        onAutoplayToggle = { viewModel?.toggleAutoplay() },
        onAudioRouteRefreshClick = { AudioRouteManager.updateRoute() },
        onSpatialAudioRefreshClick = { SpatialAudioManager.updateSpatialState() },
        onLoudnessClick = { showLoudnessSheet = true },
        onClearSmartCacheClick = { showClearSmartCacheDialog = true },
        onSmartCacheToggle = { enabled -> viewModel?.toggleSmartCache(context, enabled) },
        onDownloadQualityClick = { showDownloadQualitySheet = true },
        onAutoDownloadFavoritesToggle = onAutoDownloadFavoritesToggle,
        onWifiOnlyDownloadToggle = onWifiOnlyDownloadToggle,
        onDataSaverToggle = onDataSaverToggle,
        onClearCacheClick = { showClearCacheDialog = true },
        onRestoreBackupClick = {
            importBackupLauncher.launch(arrayOf("application/zip", "application/json", "*/*"))
        },
        onExportBackupClick = {
            val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
            exportBackupLauncher.launch("stave_backup_$stamp.zip")
        },
        isExportingBackup = isExportingBackup,
        onImportPlaylistsClick = onImportPlaylistsClick,
        onShareDiagnosticsClick = {
            val shared = AppDiagnostics.share(context)
            if (!shared) {
                Toast.makeText(context, context.getString(R.string.settings_diag_unavailable), Toast.LENGTH_SHORT).show()
            }
        },
        onCheckUpdatesClick = {
            if (BuildConfig.ENABLE_SELF_UPDATE && !isCheckingUpdate) {
                if (BuildConfig.STAVE_UPDATE_MANIFEST_URL.isBlank()) {
                    Toast.makeText(context, "Aggiornamento automatico non configurato su questa build.", Toast.LENGTH_SHORT).show()
                } else {
                    isCheckingUpdate = true
                    coroutineScope.launch {
                        val update = UpdateManager.checkForUpdates()
                        isCheckingUpdate = false
                        if (update != null) {
                            manualUpdateInfo = update
                        } else {
                            Toast.makeText(context, "Stave è già aggiornata all'ultima versione.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        },
        onTermsClick = { showTermsDialog = true },
        onClientStreamToggle = { enabled ->
            isClientStreamEnabled = enabled
            coroutineScope.launch(Dispatchers.IO) {
                ClientStreamResolver.setEnabled(context.applicationContext, enabled)
            }
        }
    )

    // Sheet: Theme Mode
    if (showThemeModeSheet) {
        StaveBottomSheet(
            onDismissRequest = { showThemeModeSheet = false },
            header = StaveSheetHeader(
                title = "Tema Applicazione",
                subtitle = "Scegli tra tema di sistema, scuro o chiaro"
            )
        ) {
            ThemeMode.entries.forEachIndexed { index, mode ->
                val (icon, title, subtitle) = when (mode) {
                    ThemeMode.SYSTEM -> Triple(
                        Icons.Default.SettingsBrightness,
                        "Sistema (Automatico)",
                        "Adatta automaticamente Stave al tema di sistema"
                    )
                    ThemeMode.DARK -> Triple(
                        Icons.Default.DarkMode,
                        stringResource(R.string.settings_dark_mode_title),
                        stringResource(R.string.settings_dark_mode_subtitle)
                    )
                    ThemeMode.LIGHT -> Triple(
                        Icons.Default.LightMode,
                        stringResource(R.string.settings_light_mode_title),
                        stringResource(R.string.settings_light_mode_subtitle)
                    )
                }
                StaveSheetActionRow(
                    icon = icon,
                    label = title,
                    subtitle = subtitle,
                    isSelected = mode == themeMode,
                    showDivider = index < ThemeMode.entries.lastIndex,
                    onClick = {
                        onThemeModeChange(mode)
                        showThemeModeSheet = false
                    }
                )
            }
        }
    }

    // Sheet: Visual Profile
    if (showVisualProfileSheet) {
        StaveBottomSheet(
            onDismissRequest = { showVisualProfileSheet = false },
            header = StaveSheetHeader(
                title = "Profilo Visivo",
                subtitle = "Regola intensità delle superfici e animazioni"
            )
        ) {
            VisualProfile.entries.forEachIndexed { index, profile ->
                val (title, subtitle) = when (profile) {
                    VisualProfile.IMMERSIVE ->
                        "Immersivo" to "Aurora animata e superfici Smoke Glass dinamiche."
                    VisualProfile.BALANCED ->
                        "Bilanciato" to "Aurora statica morbida e basso consumo batteria."
                    VisualProfile.CLASSIC ->
                        "Classico" to "Obsidian Monolith essenziale ad alto contrasto."
                }
                StaveSheetActionRow(
                    icon = Icons.Default.Palette,
                    label = title,
                    subtitle = subtitle,
                    isSelected = profile == visualProfile,
                    showDivider = index < VisualProfile.entries.lastIndex,
                    onClick = {
                        onVisualProfileChange(profile)
                        showVisualProfileSheet = false
                    }
                )
            }
        }
    }

    // Sheet: Streaming Quality
    if (showStreamingQualitySheet && viewModel != null && currentAudioQuality != null) {
        StaveBottomSheet(
            onDismissRequest = { showStreamingQualitySheet = false },
            header = StaveSheetHeader(
                title = "Qualità Streaming",
                subtitle = "Seleziona il profilo audio preferito"
            )
        ) {
            AudioQuality.entries.forEachIndexed { index, q ->
                StaveSheetActionRow(
                    icon = Icons.Default.HighQuality,
                    label = q.label,
                    subtitle = q.description,
                    isSelected = currentAudioQuality == q,
                    showDivider = index < AudioQuality.entries.lastIndex,
                    onClick = {
                        viewModel.setAudioQuality(q)
                        showStreamingQualitySheet = false
                    }
                )
            }
        }
    }

    // Sheet: Download Quality
    if (showDownloadQualitySheet) {
        val qualities = listOf(
            "Standard (128 kbps)" to "Leggero e veloce per archiviazione compatta",
            "Alta (256 kbps)" to "Ottimo bilanciamento tra fedeltà e spazio",
            "Massima (320 kbps)" to "Massima definizione per ascolto offline"
        )
        StaveBottomSheet(
            onDismissRequest = { showDownloadQualitySheet = false },
            header = StaveSheetHeader(
                title = "Qualità Download Audio",
                subtitle = "Bitrate preferito per i brani scaricati offline"
            )
        ) {
            qualities.forEachIndexed { index, (quality, subtitle) ->
                StaveSheetActionRow(
                    icon = Icons.Default.DownloadDone,
                    label = quality,
                    subtitle = subtitle,
                    isSelected = quality == downloadQuality,
                    showDivider = index < qualities.lastIndex,
                    onClick = {
                        onDownloadQualityChange(quality)
                        showDownloadQualitySheet = false
                    }
                )
            }
        }
    }

    // Sheet: Loudness Normalization (AES TD1008)
    if (showLoudnessSheet) {
        val sheetColors = StaveTheme.colors
        StaveBottomSheet(
            onDismissRequest = { showLoudnessSheet = false },
            header = StaveSheetHeader(
                title = "Normalizzazione Loudness",
                subtitle = "Standard AES TD1008 · True-Peak -1.0 dBTP"
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable {
                        val next = !loudnessState.enabled
                        LoudnessLimiterManager.setEnabled(context, next)
                    }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = sheetColors.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Attiva normalizzazione",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                        color = sheetColors.textPrimary
                    )
                    Text(
                        text = if (loudnessState.enabled) "Guadagno lineare attivo" else "Disattivata",
                        style = MaterialTheme.typography.bodyMedium,
                        color = sheetColors.textSecondary
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = loudnessState.enabled,
                    onCheckedChange = { enabled ->
                        LoudnessLimiterManager.setEnabled(context, enabled)
                    },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = sheetColors.accentPrimary,
                        checkedThumbColor = sheetColors.onAccentPrimary,
                        uncheckedTrackColor = sheetColors.surfaceSmokeElevated,
                        uncheckedThumbColor = sheetColors.textSecondary,
                        uncheckedBorderColor = sheetColors.hairlineStrong
                    )
                )
            }
            if (loudnessState.enabled) {
                StaveHairlineDivider(startIndent = 52.dp)
                LoudnessLimiterManager.LoudnessTarget.entries.forEachIndexed { index, target ->
                    StaveSheetActionRow(
                        icon = Icons.Default.Tune,
                        label = target.label,
                        subtitle = target.description,
                        isSelected = loudnessState.target == target,
                        showDivider = index < LoudnessLimiterManager.LoudnessTarget.entries.lastIndex,
                        onClick = {
                            LoudnessLimiterManager.setTarget(context, target)
                            showLoudnessSheet = false
                        }
                    )
                }
            }
        }
    }

    // Dialog: Clear Smart Cache Confirmation
    if (showClearSmartCacheDialog) {
        StaveDialog(
            onDismissRequest = { showClearSmartCacheDialog = false },
            title = "Pulisci Smart Cache",
            message = "Vuoi liberare lo spazio occupato dalla Smart Cache audio ($smartCacheSize)? I brani scaricati manualmente resteranno disponibili.",
            confirmLabel = "Pulisci",
            isDestructive = true,
            onConfirm = {
                showClearSmartCacheDialog = false
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                viewModel?.clearSmartCache(context) { success ->
                    if (success) {
                        Toast.makeText(context, "Smart Cache audio liberata.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    // Dialog: Clear Local Image/Data Cache Confirmation
    if (showClearCacheDialog) {
        StaveDialog(
            onDismissRequest = { showClearCacheDialog = false },
            title = stringResource(R.string.settings_clear_cache_title),
            message = stringResource(R.string.settings_clear_cache_subtitle),
            confirmLabel = "Svuota",
            isDestructive = true,
            onConfirm = {
                showClearCacheDialog = false
                onClearCacheClick()
                Toast.makeText(context, context.getString(R.string.settings_cache_cleared), Toast.LENGTH_SHORT).show()
            }
        )
    }

    if (showTermsDialog) {
        TermsDialog(onDismissRequest = { showTermsDialog = false })
    }

    if (showEqualizerDialog && equalizerViewModel != null) {
        EqualizerDialog(
            state = equalizerState,
            onToggleEnable = equalizerViewModel::toggleEqualizer,
            onSelectPreset = equalizerViewModel::selectPreset,
            onBandGainChange = equalizerViewModel::setBandGain,
            onBassBoostChange = equalizerViewModel::setBassBoost,
            onVirtualizerChange = equalizerViewModel::setVirtualizer,
            onResetToFlat = equalizerViewModel::resetToFlat,
            onDismissRequest = { showEqualizerDialog = false }
        )
    }

    if (BuildConfig.ENABLE_SELF_UPDATE) {
        manualUpdateInfo?.let { updateInfo ->
            AppUpdateDialog(
                updateInfo = updateInfo,
                onDismiss = { manualUpdateInfo = null }
            )
        }
    }

    if (showEditProfileDialog) {
        EditProfileDialog(
            currentProfile = userProfile,
            onDismiss = { showEditProfileDialog = false },
            onSave = { name, avatarUrl, bio ->
                if (viewModel != null) {
                    viewModel.updateUserProfile(name, avatarUrl, bio)
                } else {
                    onUpdateUserProfile(name, avatarUrl)
                }
                showEditProfileDialog = false
            }
        )
    }
}

@Composable
internal fun SettingsScreenContent(
    displayName: String,
    username: String?,
    avatarModel: Any?,
    themeMode: ThemeMode,
    visualProfile: VisualProfile,
    equalizerState: EqualizerUiState?,
    audioQuality: AudioQuality?,
    isAutoplayEnabled: Boolean?,
    audioRouteLabel: String,
    spatialAudioLabel: String,
    loudnessEnabled: Boolean,
    loudnessTargetLabel: String,
    smartCacheSize: String,
    smartCacheUsageRatio: Float,
    smartCacheEnabled: Boolean,
    downloadQuality: String,
    autoDownloadFavorites: Boolean,
    wifiOnlyDownload: Boolean,
    dataSaver: Boolean,
    isRestoringBackup: Boolean,
    isCheckingUpdate: Boolean,
    enableSelfUpdate: Boolean,
    appVersionName: String,
    appVersionCode: Int,
    showDeveloperOptions: Boolean,
    isClientStreamEnabled: Boolean,
    onBackClick: () -> Unit,
    onEditProfileClick: () -> Unit,
    onThemeModeClick: () -> Unit,
    onVisualProfileClick: () -> Unit,
    onEqualizerClick: () -> Unit,
    onStreamingQualityClick: () -> Unit,
    onAutoplayToggle: () -> Unit,
    onAudioRouteRefreshClick: () -> Unit,
    onSpatialAudioRefreshClick: () -> Unit,
    onLoudnessClick: () -> Unit,
    onClearSmartCacheClick: () -> Unit,
    onSmartCacheToggle: (Boolean) -> Unit,
    onDownloadQualityClick: () -> Unit,
    onAutoDownloadFavoritesToggle: (Boolean) -> Unit,
    onWifiOnlyDownloadToggle: (Boolean) -> Unit,
    onDataSaverToggle: (Boolean) -> Unit,
    onClearCacheClick: () -> Unit,
    onRestoreBackupClick: () -> Unit,
    onExportBackupClick: () -> Unit = {},
    isExportingBackup: Boolean = false,
    onImportPlaylistsClick: () -> Unit,
    onShareDiagnosticsClick: () -> Unit,
    onCheckUpdatesClick: () -> Unit,
    onTermsClick: () -> Unit,
    onClientStreamToggle: (Boolean) -> Unit
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(bottom = 32.dp)
    ) {
        // 1. Top Bar Back + Large Title ("Impostazioni")
        item(key = "settings_header", contentType = "settings_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 4.dp)
            ) {
                Box(modifier = Modifier.padding(horizontal = 4.dp)) {
                    StaveTopBarCircleButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.settings_back),
                        onClick = onBackClick
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.settings_title),
                    style = MaterialTheme.typography.displayLarge,
                    color = colors.textHero,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }

        // 2. Profilo Locale
        item(key = "section_account", contentType = "settings_section") {
            GroupedSettingsCard(sectionTitle = "Profilo") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 68.dp)
                        .clickable(onClick = onEditProfileClick)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceSmokeElevated)
                            .hairlineBorder(cornerRadiusDp = 999.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (avatarModel != null) {
                            val imageRequest = remember(context, avatarModel) {
                                ImageRequest.Builder(context)
                                    .data(avatarModel)
                                    .size(144, 144)
                                    .crossfade(true)
                                    .build()
                            }
                            AsyncImage(
                                model = imageRequest,
                                contentDescription = displayName,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = stringResource(R.string.settings_profile),
                                tint = colors.textPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = displayName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Profilo locale · Tutte le funzioni attive",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = stringResource(R.string.settings_edit_profile),
                        tint = colors.textTertiary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // 3. Aspetto
        item(key = "section_appearance", contentType = "settings_section") {
            val visualLabel = when (visualProfile) {
                VisualProfile.IMMERSIVE -> "Immersivo"
                VisualProfile.BALANCED -> "Bilanciato"
                VisualProfile.CLASSIC -> "Classico"
            }
            val visualSubtitle = when (visualProfile) {
                VisualProfile.IMMERSIVE -> "Aurora animata e superfici Smoke Glass"
                VisualProfile.BALANCED -> "Aurora statica, basso consumo"
                VisualProfile.CLASSIC -> "Obsidian Monolith essenziale"
            }

            val themeLabel = when (themeMode) {
                ThemeMode.SYSTEM -> "Sistema"
                ThemeMode.DARK -> "Scuro"
                ThemeMode.LIGHT -> "Chiaro"
            }
            val themeSubtitle = when (themeMode) {
                ThemeMode.SYSTEM -> "Segue automaticamente il tema di sistema"
                ThemeMode.DARK -> stringResource(R.string.settings_dark_mode_subtitle)
                ThemeMode.LIGHT -> stringResource(R.string.settings_light_mode_subtitle)
            }
            val themeIcon = when (themeMode) {
                ThemeMode.SYSTEM -> Icons.Default.SettingsBrightness
                ThemeMode.DARK -> Icons.Default.DarkMode
                ThemeMode.LIGHT -> Icons.Default.LightMode
            }

            GroupedSettingsCard(sectionTitle = stringResource(R.string.settings_theme_header)) {
                GroupedSettingsNavigationRow(
                    icon = themeIcon,
                    title = "Tema Applicazione",
                    subtitle = themeSubtitle,
                    trailingValue = themeLabel,
                    onClick = onThemeModeClick,
                    showDivider = true
                )
                GroupedSettingsNavigationRow(
                    icon = Icons.Default.Palette,
                    title = "Profilo Visivo",
                    subtitle = visualSubtitle,
                    trailingValue = visualLabel,
                    onClick = onVisualProfileClick,
                    showDivider = false
                )
            }
        }

        // 4. Audio & Riproduzione
        item(key = "section_audio", contentType = "settings_section") {
            val eqSubtitle = equalizerState
                ?.takeIf { it.enabled }
                ?.let { state -> stringResource(R.string.settings_equalizer_active, state.selectedPresetName) }
                ?: stringResource(R.string.settings_equalizer_inactive)
            val eqTrailing = if (equalizerState?.enabled == true) equalizerState.selectedPresetName else "Off"

            GroupedSettingsCard(sectionTitle = stringResource(R.string.settings_audio_header)) {
                GroupedSettingsNavigationRow(
                    icon = Icons.Default.Tune,
                    title = stringResource(R.string.settings_equalizer_title),
                    subtitle = eqSubtitle,
                    trailingValue = eqTrailing,
                    onClick = onEqualizerClick,
                    showDivider = true
                )

                if (audioQuality != null) {
                    GroupedSettingsNavigationRow(
                        icon = Icons.Default.HighQuality,
                        title = stringResource(R.string.settings_streaming_quality),
                        subtitle = "${audioQuality.label} · ${audioQuality.bitrateKbps} kbps",
                        trailingValue = audioQuality.badge,
                        useTabularTrailing = true,
                        onClick = onStreamingQualityClick,
                        showDivider = true
                    )
                }

                if (isAutoplayEnabled != null) {
                    GroupedSettingsToggleRow(
                        icon = Icons.Default.Radio,
                        title = "Riproduzione Continua (Autoplay)",
                        subtitle = "Continua con brani affini al termine della coda",
                        checked = isAutoplayEnabled,
                        onCheckedChange = { onAutoplayToggle() },
                        showDivider = true
                    )
                }

                GroupedSettingsNavigationRow(
                    icon = Icons.Default.GraphicEq,
                    title = "Normalizzazione Loudness",
                    subtitle = if (loudnessEnabled) "$loudnessTargetLabel · True-Peak -1.0 dBTP" else "Disattivata",
                    trailingValue = if (loudnessEnabled) "Attiva" else "Off",
                    onClick = onLoudnessClick,
                    showDivider = true
                )

                GroupedSettingsNavigationRow(
                    icon = Icons.Default.SpeakerGroup,
                    title = "Uscita Audio & Codec",
                    subtitle = audioRouteLabel,
                    onClick = onAudioRouteRefreshClick,
                    showChevron = false,
                    showDivider = true
                )

                GroupedSettingsNavigationRow(
                    icon = Icons.Default.SurroundSound,
                    title = "Spatial Audio",
                    subtitle = spatialAudioLabel,
                    onClick = onSpatialAudioRefreshClick,
                    showChevron = false,
                    showDivider = false
                )
            }
        }

        // 5. Memoria, Cache & Download
        item(key = "section_storage", contentType = "settings_section") {
            val clampedRatio = smartCacheUsageRatio.coerceIn(0f, 1f)
            val usagePercent = "${(clampedRatio * 100f).toInt()}%"

            GroupedSettingsCard(sectionTitle = "Memoria & Download") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Storage,
                            contentDescription = null,
                            tint = colors.textPrimary.copy(alpha = 0.75f),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Spazio Smart Cache",
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.textPrimary
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = smartCacheSize,
                                    style = TabularNumericStyle.copy(fontWeight = FontWeight.Bold),
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = "· $usagePercent",
                                    style = TabularNumericStyle,
                                    color = colors.textSecondary
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onClearSmartCacheClick),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.surfaceSmokeElevated)
                                    .hairlineBorder(cornerRadiusDp = 10.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = "Pulisci",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textPrimary
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { clampedRatio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                        color = colors.accentPrimary,
                        trackColor = colors.surfaceSmokeElevated,
                        strokeCap = StrokeCap.Round
                    )
                }
                StaveHairlineDivider()

                GroupedSettingsToggleRow(
                    icon = Icons.Default.CloudDownload,
                    title = "Smart Cache Automatica",
                    subtitle = "Memorizza automaticamente i brani ascoltati",
                    checked = smartCacheEnabled,
                    onCheckedChange = onSmartCacheToggle,
                    showDivider = true
                )

                GroupedSettingsNavigationRow(
                    icon = Icons.Default.DownloadDone,
                    title = "Qualità Download Audio",
                    subtitle = downloadQuality,
                    trailingValue = downloadQuality.substringBefore(" "),
                    onClick = onDownloadQualityClick,
                    showDivider = true
                )

                GroupedSettingsToggleRow(
                    icon = Icons.Default.FavoriteBorder,
                    title = "Auto-Download dei Preferiti",
                    subtitle = "Scarica automaticamente i brani aggiunti ai preferiti",
                    checked = autoDownloadFavorites,
                    onCheckedChange = onAutoDownloadFavoritesToggle,
                    showDivider = true
                )

                GroupedSettingsToggleRow(
                    icon = Icons.Default.Wifi,
                    title = stringResource(R.string.settings_wifi_title),
                    subtitle = stringResource(R.string.settings_wifi_subtitle),
                    checked = wifiOnlyDownload,
                    onCheckedChange = onWifiOnlyDownloadToggle,
                    showDivider = true
                )

                GroupedSettingsToggleRow(
                    icon = Icons.Default.DataUsage,
                    title = stringResource(R.string.settings_datasaver_title),
                    subtitle = stringResource(R.string.settings_datasaver_subtitle),
                    checked = dataSaver,
                    onCheckedChange = onDataSaverToggle,
                    showDivider = true
                )

                GroupedSettingsNavigationRow(
                    icon = Icons.Default.CleaningServices,
                    title = stringResource(R.string.settings_clear_cache_title),
                    subtitle = stringResource(R.string.settings_clear_cache_subtitle),
                    onClick = onClearCacheClick,
                    showChevron = false,
                    showDivider = false
                )
            }
        }

        // 6. Backup & Dati
        item(key = "section_backup", contentType = "settings_section") {
            GroupedSettingsCard(sectionTitle = stringResource(R.string.settings_backup_header)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_backup_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.settings_backup_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = onExportBackupClick,
                        enabled = !isExportingBackup && !isRestoringBackup,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = colors.onAccentPrimary,
                            disabledContainerColor = colors.disabledContainer,
                            disabledContentColor = colors.disabledContent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        if (isExportingBackup) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = colors.onAccentPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.CloudUpload,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Esporta Backup (.zip)",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onRestoreBackupClick,
                        enabled = !isRestoringBackup && !isExportingBackup,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.surfaceSmokeElevated,
                            contentColor = colors.textPrimary,
                            disabledContainerColor = colors.disabledContainer,
                            disabledContentColor = colors.disabledContent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        if (isRestoringBackup) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = colors.accentPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Restore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Importa Backup (.zip / .json)",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                }
                StaveHairlineDivider()

                GroupedSettingsNavigationRow(
                    icon = Icons.Default.CloudDownload,
                    title = "Importa Playlist",
                    subtitle = "Importa da link esterno o file CSV/TXT/M3U",
                    onClick = onImportPlaylistsClick,
                    showDivider = false
                )
            }
        }

        // 7. Informazioni App
        item(key = "section_info", contentType = "settings_section") {
            val versionSubtitle = when {
                !enableSelfUpdate -> "Build $appVersionCode · Aggiornamenti tramite Google Play"
                BuildConfig.STAVE_UPDATE_MANIFEST_URL.isBlank() -> "Build $appVersionCode · Versione standalone locale"
                isCheckingUpdate -> "Controllo aggiornamenti in corso..."
                else -> "Build $appVersionCode · Tocca per verificare"
            }

            GroupedSettingsCard(sectionTitle = stringResource(R.string.settings_info_header)) {
                GroupedSettingsNavigationRow(
                    icon = Icons.Default.BugReport,
                    title = stringResource(R.string.settings_diag_title),
                    subtitle = stringResource(R.string.settings_diag_subtitle),
                    onClick = onShareDiagnosticsClick,
                    showDivider = true
                )

                GroupedSettingsNavigationRow(
                    icon = Icons.Default.SystemUpdate,
                    title = stringResource(R.string.settings_version_title),
                    subtitle = versionSubtitle,
                    trailingValue = "v$appVersionName",
                    useTabularTrailing = true,
                    isLoading = isCheckingUpdate,
                    showChevron = enableSelfUpdate,
                    onClick = onCheckUpdatesClick,
                    showDivider = true
                )

                GroupedSettingsNavigationRow(
                    icon = Icons.Default.Description,
                    title = "Termini di Servizio & Privacy",
                    subtitle = "Condizioni d'uso, tutela dati e trasparenza legale",
                    onClick = onTermsClick,
                    showDivider = false
                )
            }
        }

        // 8. Developer Options (Debug Builds Only)
        if (showDeveloperOptions) {
            item(key = "section_developer", contentType = "settings_section") {
                GroupedSettingsCard(sectionTitle = "Sviluppatore") {
                    GroupedSettingsToggleRow(
                        icon = Icons.Default.Tune,
                        title = "Risoluzione Streaming Diretta",
                        subtitle = if (isClientStreamEnabled) {
                            "Estrazione audio on-device attiva"
                        } else {
                            "Usa comunque estrazione on-device (modalità standalone)"
                        },
                        checked = isClientStreamEnabled,
                        onCheckedChange = onClientStreamToggle,
                        showDivider = false
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsReadOnlyRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    trailingValue: String,
    showDivider: Boolean
) {
    val colors = StaveTheme.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.textPrimary.copy(alpha = 0.75f),
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (trailingValue.isNotBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = trailingValue,
                    style = TabularNumericStyle,
                    color = colors.textSecondary,
                    maxLines = 1
                )
            }
        }
        if (showDivider) {
            StaveHairlineDivider(startIndent = 52.dp)
        }
    }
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
internal fun SettingsScreenPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        SettingsScreenContent(
            displayName = "Luca",
            username = "luca.stave",
            avatarModel = null,
            themeMode = if (isSystemInDarkTheme()) ThemeMode.DARK else ThemeMode.LIGHT,
            visualProfile = VisualProfile.IMMERSIVE,
            equalizerState = EqualizerUiState(enabled = true, selectedPresetName = "Studio"),
            audioQuality = AudioQuality.LOSSLESS,
            isAutoplayEnabled = true,
            audioRouteLabel = "USB Audio Direct · PCM 24-bit",
            spatialAudioLabel = "Binaural DSP · Attivo",
            loudnessEnabled = true,
            loudnessTargetLabel = "AES TD1008 (Studio)",
            smartCacheSize = "428 MB",
            smartCacheUsageRatio = 0.42f,
            smartCacheEnabled = true,
            downloadQuality = "Massima (320 kbps)",
            autoDownloadFavorites = true,
            wifiOnlyDownload = true,
            dataSaver = false,
            isRestoringBackup = false,
            isCheckingUpdate = false,
            enableSelfUpdate = true,
            appVersionName = "2.4.0",
            appVersionCode = 240,
            showDeveloperOptions = false,
            isClientStreamEnabled = true,
            onBackClick = {},
            onEditProfileClick = {},
            onThemeModeClick = {},
            onVisualProfileClick = {},
            onEqualizerClick = {},
            onStreamingQualityClick = {},
            onAutoplayToggle = {},
            onAudioRouteRefreshClick = {},
            onSpatialAudioRefreshClick = {},
            onLoudnessClick = {},
            onClearSmartCacheClick = {},
            onSmartCacheToggle = {},
            onDownloadQualityClick = {},
            onAutoDownloadFavoritesToggle = {},
            onWifiOnlyDownloadToggle = {},
            onDataSaverToggle = {},
            onClearCacheClick = {},
            onRestoreBackupClick = {},
            onImportPlaylistsClick = {},
            onShareDiagnosticsClick = {},
            onCheckUpdatesClick = {},
            onTermsClick = {},
            onClientStreamToggle = {}
        )
    }
}
