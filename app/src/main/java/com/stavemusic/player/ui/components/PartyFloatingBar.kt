package com.stavemusic.player.ui.components

import android.content.res.Configuration
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Group
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.stavemusic.player.party.PartyParticipant
import com.stavemusic.player.party.PartyUiState
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.smokeGlass

/**
 * Pillola floating Smoke Glass posizionata sopra il MiniPlayer quando una sessione
 * Stave Party è attiva e l'utente naviga fuori dalla schermata Party.
 * L'animazione di pulse viene letta solo in fase di draw via graphicsLayer (UI-12).
 */
@Composable
fun PartyFloatingBar(
    partyState: PartyUiState,
    onClick: () -> Unit,
    onLeaveClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    val infiniteTransition = rememberInfiniteTransition(label = "party_floating_pulse")
    val pulseAlphaState = infiniteTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "party_pulse_alpha"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .heightIn(min = 48.dp)
            .smokeGlass(cornerRadiusDp = 12.dp, isFloating = true)
            .clickable(onClick = onClick)
            .padding(start = 12.dp, end = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceSmokeElevated),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Group,
                        contentDescription = null,
                        modifier = Modifier
                            .size(18.dp)
                            .graphicsLayer { alpha = pulseAlphaState.value },
                        tint = colors.accentPrimary
                    )
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Stave Party",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            maxLines = 1
                        )
                        Text(
                            text = " · ${partyState.roomCode}",
                            style = TabularNumericStyle.copy(
                                fontSize = MaterialTheme.typography.titleSmall.fontSize,
                                fontWeight = FontWeight.Medium
                            ),
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    val participantCount = partyState.participants.size
                    val participantsLabel = if (participantCount == 1) "1 partecipante" else "$participantCount partecipanti"
                    val subtitle = buildString {
                        append(participantsLabel)
                        if (partyState.isHost) {
                            append(" · Tu sei l'Host")
                        } else if (partyState.listenAlongEnabled) {
                            append(" · In ascolto sync")
                        }
                    }

                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                    contentDescription = "Apri Party",
                    modifier = Modifier.size(12.dp),
                    tint = colors.textTertiary
                )

                IconButton(
                    onClick = onLeaveClick,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Abbandona Party",
                        modifier = Modifier.size(18.dp),
                        tint = colors.textSecondary
                    )
                }
            }
        }
    }
}

@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
internal fun PartyFloatingBarPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        val sampleState = PartyUiState(
            isConnected = true,
            roomCode = "STV482",
            isHost = true,
            participants = listOf(
                PartyParticipant(id = "1", name = "Luca", isHost = true),
                PartyParticipant(id = "2", name = "Marco"),
                PartyParticipant(id = "3", name = "Giulia"),
                PartyParticipant(id = "4", name = "Elena")
            )
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(vertical = 8.dp)
        ) {
            PartyFloatingBar(
                partyState = sampleState,
                onClick = {},
                onLeaveClick = {}
            )
        }
    }
}
