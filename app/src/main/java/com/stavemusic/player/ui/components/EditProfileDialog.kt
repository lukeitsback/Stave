package com.stavemusic.player.ui.components

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.R
import com.stavemusic.player.model.UserProfile
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.util.rememberAvatarImageModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

suspend fun saveUriToInternalStorage(context: Context, uri: Uri): String? =
    withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        var outputFile: File? = null
        var bitmap: Bitmap? = null
        try {
            val contentResolver = appContext.contentResolver

            // 1. Legge le dimensioni senza allocare l'intera bitmap in memoria
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, boundsOptions)
            }

            ensureActive()

            // 2. Calcola inSampleSize ottimale per avatar (max 512x512, ~50-80 KB)
            val maxDim = 512
            var sampleSize = 1
            val width = boundsOptions.outWidth
            val height = boundsOptions.outHeight
            if (width > maxDim || height > maxDim) {
                val halfWidth = width / 2
                val halfHeight = height / 2
                while ((halfWidth / sampleSize) >= maxDim && (halfHeight / sampleSize) >= maxDim) {
                    sampleSize *= 2
                }
            }

            // 3. Decodifica l'immagine ridimensionata
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            bitmap = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOptions)
            } ?: return@withContext null

            ensureActive()

            // 4. Salva come JPEG compresso all'85% evitando collisioni tra salvataggi concorrenti
            val nowMs = System.currentTimeMillis()
            val candidate = File(appContext.filesDir, "user_avatar_$nowMs.jpg")
            val targetFile = if (candidate.exists()) {
                File(appContext.filesDir, "user_avatar_${nowMs}_${System.nanoTime()}.jpg")
            } else {
                candidate
            }
            outputFile = targetFile
            FileOutputStream(targetFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            ensureActive()
            targetFile.absolutePath
        } catch (e: CancellationException) {
            outputFile?.let { runCatching { it.delete() } }
            throw e
        } catch (e: Exception) {
            outputFile?.let { runCatching { it.delete() } }
            Log.e("EditProfileDialog", "Error saving URI to internal storage: ${e.message}")
            null
        } finally {
            bitmap?.recycle()
        }
    }

@Composable
fun EditProfileDialog(
    currentProfile: UserProfile,
    onDismiss: () -> Unit,
    onSave: (name: String, avatarUrl: String) -> Unit
) {
    EditProfileDialog(
        currentProfile = currentProfile,
        onDismiss = onDismiss,
        onSave = { name, avatar, _ -> onSave(name, avatar) }
    )
}

@Composable
fun EditProfileDialog(
    currentProfile: UserProfile,
    onDismiss: () -> Unit,
    onSave: (name: String, avatarUrl: String, bio: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var nameText by remember { mutableStateOf(currentProfile.name) }
    var avatarUrlText by remember { mutableStateOf(currentProfile.avatarUrl) }
    var bioText by remember { mutableStateOf(currentProfile.bio) }

    var avatarSaveJob by remember { mutableStateOf<Job?>(null) }
    var avatarSaveSeq by remember { mutableIntStateOf(0) }
    var isSavingAvatar by remember { mutableStateOf(false) }
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            avatarSaveJob?.cancel()
            val seq = ++avatarSaveSeq
            isSavingAvatar = true
            avatarSaveJob = scope.launch {
                try {
                    val savedPath = saveUriToInternalStorage(context.applicationContext, uri)
                    if (savedPath != null && seq == avatarSaveSeq) {
                        avatarUrlText = savedPath
                    }
                } finally {
                    if (seq == avatarSaveSeq) {
                        isSavingAvatar = false
                    }
                }
            }
        }
    }

    val avatarModel = rememberAvatarImageModel(avatarUrlText)

    StaveDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.edit_profile_title),
        confirmLabel = stringResource(R.string.edit_profile_save),
        dismissLabel = stringResource(R.string.edit_profile_cancel),
        confirmEnabled = nameText.isNotBlank() && !isSavingAvatar,
        onConfirm = {
            if (nameText.isNotBlank() && !isSavingAvatar) {
                onSave(nameText.trim(), avatarUrlText.trim(), bioText.trim())
            }
        }
    ) {
        EditProfileFormFields(
            avatarModel = avatarModel,
            nameText = nameText,
            onNameChange = { nameText = it },
            bioText = bioText,
            onBioChange = { if (it.length <= 120) bioText = it },
            onPickImageClick = { photoPickerLauncher.launch("image/*") }
        )
    }
}

@Composable
internal fun EditProfileFormFields(
    avatarModel: Any?,
    nameText: String,
    onNameChange: (String) -> Unit,
    bioText: String,
    onBioChange: (String) -> Unit,
    onPickImageClick: () -> Unit
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val fieldShape = RoundedCornerShape(12.dp)
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = colors.surfaceSmokeLow,
        unfocusedContainerColor = colors.surfaceSmokeLow,
        focusedBorderColor = colors.accentPrimary,
        unfocusedBorderColor = colors.hairlineStrong,
        focusedTextColor = colors.textPrimary,
        unfocusedTextColor = colors.textPrimary,
        focusedPlaceholderColor = colors.textSecondary,
        unfocusedPlaceholderColor = colors.textSecondary,
        cursorColor = colors.accentPrimary
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(CircleShape)
                .background(colors.surfaceSmokeElevated)
                .hairlineBorder(cornerRadiusDp = 999.dp, strong = true),
            contentAlignment = Alignment.Center
        ) {
            if (avatarModel != null) {
                val imageRequest = remember(context, avatarModel) {
                    ImageRequest.Builder(context)
                        .data(avatarModel)
                        .size(220, 220)
                        .crossfade(true)
                        .build()
                }
                AsyncImage(
                    model = imageRequest,
                    contentDescription = stringResource(R.string.edit_profile_photo_desc),
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = stringResource(R.string.settings_profile),
                    tint = colors.textPrimary,
                    modifier = Modifier.size(40.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        OutlinedButton(
            onClick = onPickImageClick,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(StaveHairline.Width, colors.hairlineStrong),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = colors.surfaceSmokeElevated,
                contentColor = colors.textPrimary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Icon(
                imageVector = Icons.Default.PhotoCamera,
                contentDescription = stringResource(R.string.edit_profile_gallery),
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.edit_profile_upload),
                style = MaterialTheme.typography.labelLarge
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = stringResource(R.string.edit_profile_name_label),
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(4.dp))
        OutlinedTextField(
            value = nameText,
            onValueChange = onNameChange,
            placeholder = { Text(stringResource(R.string.edit_profile_name_label)) },
            singleLine = true,
            shape = fieldShape,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "Bio / Motto musicale",
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(4.dp))
        OutlinedTextField(
            value = bioText,
            onValueChange = onBioChange,
            placeholder = { Text("Scrivi una breve bio") },
            supportingText = {
                Text(
                    text = "${bioText.length}/120",
                    style = TabularNumericStyle,
                    color = colors.textTertiary,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.End
                )
            },
            maxLines = 3,
            shape = fieldShape,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth()
        )
    }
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
internal fun EditProfileDialogPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(16.dp)
        ) {
            StaveDialogCard(
                title = "Modifica profilo",
                confirmLabel = "Salva",
                onConfirm = {},
                dismissLabel = "Annulla",
                onDismiss = {},
                confirmEnabled = true
            ) {
                EditProfileFormFields(
                    avatarModel = null,
                    nameText = "Luca",
                    onNameChange = {},
                    bioText = "Hi-Res, analogico e notti elettroniche.",
                    onBioChange = {},
                    onPickImageClick = {}
                )
            }
        }
    }
}
