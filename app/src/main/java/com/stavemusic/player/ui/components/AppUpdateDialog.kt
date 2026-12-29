package com.stavemusic.player.ui.components

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.stavemusic.player.BuildConfig
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.update.AppUpdateInfo
import com.stavemusic.player.update.UpdateManager
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun AppUpdateDialog(
    updateInfo: AppUpdateInfo,
    onDismiss: () -> Unit
) {
    if (!BuildConfig.ENABLE_SELF_UPDATE) return

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    var isDownloading by remember { mutableStateOf(false) }
    var isDownloaded by remember { mutableStateOf(false) }
    var downloadedApkFile by remember { mutableStateOf<File?>(null) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var needsInstallPermission by remember { mutableStateOf(!UpdateManager.canInstallPackages(context)) }

    // Re-check permissions automatically when returning to the app from Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val hasPermission = UpdateManager.canInstallPackages(context)
                needsInstallPermission = !hasPermission
                if (hasPermission && isDownloaded && downloadedApkFile != null) {
                    UpdateManager.installApk(context, downloadedApkFile!!)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    StaveModalDialog(
        onDismissRequest = {
            if (!updateInfo.isMandatory && !isDownloading) {
                onDismiss()
            }
        },
        properties = DialogProperties(
            dismissOnBackPress = !updateInfo.isMandatory && !isDownloading,
            dismissOnClickOutside = !updateInfo.isMandatory && !isDownloading,
            usePlatformDefaultWidth = false
        )
    ) {
        AppUpdateDialogContent(
            updateInfo = updateInfo,
            isDownloading = isDownloading,
            isDownloaded = isDownloaded,
            downloadProgress = downloadProgress,
            errorMessage = errorMessage,
            needsInstallPermission = needsInstallPermission,
            onOpenPermissionSettings = { UpdateManager.openInstallPermissionSettings(context) },
            onDismiss = onDismiss,
            onPrimaryAction = {
                if (isDownloaded && downloadedApkFile != null) {
                    if (!UpdateManager.canInstallPackages(context)) {
                        UpdateManager.openInstallPermissionSettings(context)
                        return@AppUpdateDialogContent
                    }
                    UpdateManager.installApk(context, downloadedApkFile!!)
                    return@AppUpdateDialogContent
                }

                if (!UpdateManager.canInstallPackages(context)) {
                    UpdateManager.openInstallPermissionSettings(context)
                    return@AppUpdateDialogContent
                }

                if (isDownloading) return@AppUpdateDialogContent
                isDownloading = true
                isDownloaded = false
                downloadedApkFile = null
                errorMessage = null
                coroutineScope.launch {
                    UpdateManager.downloadAndInstall(
                        context = context,
                        updateInfo = updateInfo,
                        onProgress = { progress -> downloadProgress = progress },
                        onDownloaded = { file ->
                            isDownloading = false
                            isDownloaded = true
                            downloadedApkFile = file
                        },
                        onError = { error ->
                            isDownloading = false
                            errorMessage = error
                        }
                    )
                }
            },
            onOpenBrowser = { UpdateManager.openBrowserDownload(context, updateInfo.apkUrl) }
        )
    }
}

@Composable
internal fun AppUpdateDialogContent(
    updateInfo: AppUpdateInfo,
    isDownloading: Boolean,
    isDownloaded: Boolean,
    downloadProgress: Float,
    errorMessage: String?,
    needsInstallPermission: Boolean,
    onOpenPermissionSettings: () -> Unit,
    onDismiss: () -> Unit,
    onPrimaryAction: () -> Unit,
    onOpenBrowser: () -> Unit
) {
    val colors = StaveTheme.colors
    val secondaryBg = colors.surfaceSmokeElevated
    val maxContentHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxContentHeight)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(colors.surfaceSmokeElevated)
                .border(StaveHairline.Width, colors.hairlineStrong, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.RocketLaunch,
                contentDescription = "Aggiornamento",
                tint = colors.textHero,
                modifier = Modifier.size(26.dp)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = updateInfo.title,
            style = MaterialTheme.typography.titleLarge,
            color = colors.textHero,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceSmokeLow)
                .border(StaveHairline.Width, colors.hairline, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Text(
                text = "v${updateInfo.currentVersionName}",
                style = TabularNumericStyle.copy(fontWeight = FontWeight.Medium),
                color = colors.textSecondary
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = "v${updateInfo.latestVersionName}",
                style = TabularNumericStyle.copy(fontWeight = FontWeight.Bold),
                color = colors.textPrimary
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = "Novità e miglioramenti",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 150.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surfaceSmokeLow)
                .border(StaveHairline.Width, colors.hairline, RoundedCornerShape(12.dp))
                .padding(12.dp)
        ) {
            Text(
                text = updateInfo.releaseNotes,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        }

        AnimatedVisibility(visible = errorMessage != null) {
            Text(
                text = errorMessage.orEmpty(),
                color = colors.destructive,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
            )
        }

        AnimatedVisibility(visible = needsInstallPermission) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceSmokeElevated)
                    .border(StaveHairline.Width, colors.hairlineStrong, RoundedCornerShape(12.dp))
                    .clickable(onClick = onOpenPermissionSettings)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Security,
                    contentDescription = null,
                    tint = colors.textPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Tocca qui per concedere il permesso \"Installa app sconosciute\".",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary
                )
            }
        }

        AnimatedVisibility(visible = isDownloading) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                LinearProgressIndicator(
                    progress = { downloadProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = colors.accentPrimary,
                    trackColor = colors.surfaceSmokeElevated
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Download in corso: ${(downloadProgress * 100).toInt()}%",
                    style = TabularNumericStyle,
                    color = colors.textSecondary
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        StaveHairlineDivider()
        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if ((!updateInfo.isMandatory || errorMessage != null) && !isDownloading) {
                Button(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = secondaryBg,
                        contentColor = colors.textPrimary
                    ),
                    border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier
                        .weight(0.9f)
                        .height(48.dp)
                ) {
                    Text(
                        text = if (errorMessage != null && updateInfo.isMandatory) "Continua offline" else "Più tardi",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Button(
                onClick = onPrimaryAction,
                enabled = !isDownloading,
                modifier = Modifier
                    .weight(1.1f)
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentPrimary,
                    contentColor = colors.onAccentPrimary,
                    disabledContainerColor = colors.disabledContainer,
                    disabledContentColor = colors.disabledContent
                )
            ) {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = when {
                        isDownloaded -> "Installa ora"
                        needsInstallPermission -> "Abilita permesso"
                        isDownloading -> "Download..."
                        errorMessage != null -> "Riprova"
                        else -> "Aggiorna ora"
                    },
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (!isDownloading && updateInfo.apkUrl.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(
                onClick = onOpenBrowser,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.OpenInBrowser,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Scarica direttamente dal browser",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )
            }
        }
    }
}

@Preview(name = "Dark", showBackground = true, widthDp = 390, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, widthDp = 390, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
internal fun AppUpdateDialogPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(16.dp)
        ) {
            StaveModalDialogSurface {
                AppUpdateDialogContent(
                    updateInfo = AppUpdateInfo(
                        latestVersionCode = 115,
                        latestVersionName = "1.2.0",
                        currentVersionCode = 114,
                        currentVersionName = "1.1.4",
                        title = "Nuova versione disponibile",
                        releaseNotes = "• Design system Obsidian Monolith × Apple Music.\n• Migliorata la fluidità della coda e dell'equalizzatore.\n• Risolti bug minori su ricerca e sync.",
                        apkUrl = "https://example.com/releases/stave-latest.apk",
                        sha256 = "0".repeat(64),
                        isMandatory = false
                    ),
                    isDownloading = false,
                    isDownloaded = false,
                    downloadProgress = 0.65f,
                    errorMessage = null,
                    needsInstallPermission = false,
                    onOpenPermissionSettings = {},
                    onDismiss = {},
                    onPrimaryAction = {},
                    onOpenBrowser = {}
                )
            }
        }
    }
}
