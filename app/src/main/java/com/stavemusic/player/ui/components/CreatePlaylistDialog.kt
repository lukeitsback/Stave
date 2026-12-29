package com.stavemusic.player.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.hairlineBorder

@Composable
fun CreatePlaylistDialog(
    onDismiss: () -> Unit,
    onCreate: (title: String, description: String, isPublic: Boolean) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var isPublic by remember { mutableStateOf(true) }

    StaveDialog(
        onDismissRequest = onDismiss,
        title = "Crea nuova playlist",
        confirmLabel = "Crea",
        dismissLabel = "Annulla",
        confirmEnabled = title.isNotBlank(),
        onConfirm = {
            if (title.isNotBlank()) {
                onCreate(title.trim(), description.trim(), isPublic)
            }
        }
    ) {
        CreatePlaylistFormFields(
            title = title,
            onTitleChange = { title = it },
            description = description,
            onDescriptionChange = { description = it },
            isPublic = isPublic,
            onPublicChange = { isPublic = it }
        )
    }
}

@Composable
fun CreatePlaylistDialog(
    onDismiss: () -> Unit,
    onCreate: (title: String, description: String) -> Unit
) {
    CreatePlaylistDialog(
        onDismiss = onDismiss,
        onCreate = { title, desc, _ -> onCreate(title, desc) }
    )
}

@Composable
internal fun CreatePlaylistFormFields(
    title: String,
    onTitleChange: (String) -> Unit,
    description: String,
    onDescriptionChange: (String) -> Unit,
    isPublic: Boolean,
    onPublicChange: (Boolean) -> Unit
) {
    val colors = StaveTheme.colors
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

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Nome playlist",
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary
        )
        Spacer(modifier = Modifier.height(4.dp))
        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            placeholder = { Text("Inserisci nome playlist") },
            singleLine = true,
            shape = fieldShape,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "Descrizione (opzionale)",
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary
        )
        Spacer(modifier = Modifier.height(4.dp))
        OutlinedTextField(
            value = description,
            onValueChange = onDescriptionChange,
            placeholder = { Text("Aggiungi una descrizione") },
            singleLine = true,
            shape = fieldShape,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(fieldShape)
                .background(colors.surfaceSmokeLow)
                .hairlineBorder(cornerRadiusDp = 12.dp)
                .clickable { onPublicChange(!isPublic) }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isPublic) Icons.Default.Public else Icons.Default.Lock,
                contentDescription = null,
                tint = if (isPublic) colors.accentPrimary else colors.textSecondary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isPublic) "Playlist Pubblica" else "Playlist Privata",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary
                )
                Text(
                    text = if (isPublic) "Visibile sul tuo profilo agli altri utenti" else "Visibile solo a te",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = isPublic,
                onCheckedChange = onPublicChange,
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
internal fun CreatePlaylistDialogPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(16.dp)
        ) {
            StaveDialogCard(
                title = "Crea nuova playlist",
                confirmLabel = "Crea",
                onConfirm = {},
                dismissLabel = "Annulla",
                onDismiss = {},
                confirmEnabled = true
            ) {
                CreatePlaylistFormFields(
                    title = "Obsidian Sessions",
                    onTitleChange = {},
                    description = "Ambient e minimalismo notturno",
                    onDescriptionChange = {},
                    isPublic = true,
                    onPublicChange = {}
                )
            }
        }
    }
}
