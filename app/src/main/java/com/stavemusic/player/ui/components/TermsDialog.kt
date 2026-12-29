package com.stavemusic.player.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.theme.StaveTheme

/**
 * Dialog ufficiale Stave per Termini di Servizio e Informativa sulla Privacy (GDPR).
 * Segue il design system Stave Obsidian Monolith.
 */
@Composable
fun TermsDialog(
    initialTab: Int = 0,
    onDismissRequest: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    val maxDialogHeight = minOf(680.dp, (LocalConfiguration.current.screenHeightDp * 0.88f).dp)

    StaveModalDialog(
        onDismissRequest = onDismissRequest,
        modifier = Modifier.heightIn(max = maxDialogHeight)
    ) {
        TermsDialogContent(
            selectedTab = selectedTab,
            onSelectTab = { selectedTab = it },
            onDismissRequest = onDismissRequest
        )
    }
}

@Composable
internal fun TermsDialogContent(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    onDismissRequest: () -> Unit
) {
    val colors = StaveTheme.colors
    val maxContentHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxContentHeight)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceSmokeElevated)
                    .border(StaveHairline.Width, colors.hairlineStrong, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (selectedTab == 0) Icons.Default.Gavel else Icons.Default.Security,
                    contentDescription = null,
                    tint = colors.textHero,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Trasparenza & Tutela",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = colors.textHero
                )
                Text(
                    text = "Standard di sicurezza e trasparenza Stave",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        StaveSegmentedTabs(
            options = listOf("Termini di Servizio", "Privacy (GDPR)"),
            selectedIndex = selectedTab,
            onSelect = onSelectTab
        )

        Spacer(modifier = Modifier.height(12.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (selectedTab == 0) {
                TermsOfServiceContent()
            } else {
                PrivacyPolicyContent()
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        StaveHairlineDivider()
        Spacer(modifier = Modifier.height(12.dp))

        Button(
            onClick = onDismissRequest,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = colors.onAccentPrimary
            ),
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Text(
                text = "Ho compreso e accetto",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TermsOfServiceContent() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LegalSection(
            icon = Icons.Default.Description,
            title = "1. Oggetto e Natura del Progetto",
            content = "Stave è un lettore musicale indipendente progettato per funzionare interamente sul dispositivo, con gestione della libreria personale e riproduzione audio avanzata. Stave non ospita file musicali protetti da copyright su server propri."
        )

        LegalSection(
            icon = Icons.Default.Gavel,
            title = "2. Uso Personale e Condotta",
            content = "L'utilizzo dell'applicazione, inclusi riproduzione locale, download offline, equalizzazione DSP e caching, è concesso esclusivamente a scopo personale, ricreativo e non commerciale. È severamente proibita qualsiasi forma di rivendita o estrazione bulk."
        )

        LegalSection(
            icon = Icons.Default.Security,
            title = "3. Dati Locali e Privacy",
            content = "Stave funziona interamente sul dispositivo senza account obbligatorio né server cloud proprietari. Libreria, preferiti, playlist, statistiche di ascolto e preferenze restano memorizzati nella memoria privata del telefono e possono essere esportati o importati tramite backup locale."
        )

        LegalSection(
            icon = Icons.Default.PrivacyTip,
            title = "4. Funzionalità Incluse",
            content = "Tutte le funzionalità di Stave (download offline cifrati, equalizzatore hardware a 5 bande, Bass Boost, Virtualizer, testi sincronizzati, importazione playlist e backup ZIP locale) sono incluse gratuitamente sul dispositivo, senza abbonamenti né codici licenza."
        )

        LegalSection(
            icon = Icons.Default.Description,
            title = "5. Limitazione di Responsabilità",
            content = "Il servizio è fornito 'così com'è'. Stave non è responsabile per interruzioni temporanee dovute a fornitori di connettività terzi o aggiornamenti di piattaforme esterne."
        )
    }
}

@Composable
private fun PrivacyPolicyContent() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LegalSection(
            icon = Icons.Default.Security,
            title = "1. Architettura Local-First & Principi GDPR",
            content = "Nel rispetto del Regolamento Generale sulla Protezione dei Dati (GDPR - Regolamento UE 2016/679), Stave minimizza al massimo i dati: tutto ciò che salvi resta esclusivamente nella memoria locale del tuo dispositivo."
        )

        LegalSection(
            icon = Icons.Default.Description,
            title = "2. Dati Locali e Finalità",
            content = "Stave non raccoglie email, username, password o dati di account:\n" +
                "• Libreria, playlist, preferiti, cronologia e statistiche restano archiviati unicamente sul telefono.\n" +
                "• Le richieste di rete avvengono direttamente verso API pubbliche di metadati, testi e audio solo quando navighi, cerchi o riproduci brani online."
        )

        LegalSection(
            icon = Icons.Default.PrivacyTip,
            title = "3. Zero Tracciamento e Zero Server Proprietari",
            content = "Stave NON integra annunci pubblicitari, NON invia telemetria a server proprietari e NON vende o condivide dati personali con terze parti."
        )

        LegalSection(
            icon = Icons.Default.Security,
            title = "4. Sicurezza e Crittografia",
            content = "Le connessioni di rete esterne avvengono tramite HTTPS / TLS. I brani scaricati offline sono cifrati localmente con chiavi hardware protette dall'Android Keystore (AES-256-CTR)."
        )

        LegalSection(
            icon = Icons.Default.Gavel,
            title = "5. Controllo Completo dei Tuoi Dati",
            content = "Puoi esportare o ripristinare la tua libreria in qualsiasi momento tramite backup ZIP locale dalle Impostazioni. Per eliminare definitivamente tutti i dati locali è sufficiente svuotare lo spazio di archiviazione dell'app o disinstallarla."
        )
    }
}

@Composable
private fun LegalSection(
    icon: ImageVector,
    title: String,
    content: String
) {
    val colors = StaveTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceSmokeLow)
            .border(StaveHairline.Width, colors.hairline, RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.textPrimary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = colors.textPrimary
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = content,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary
        )
    }
}

@Preview(name = "Dark", showBackground = true, widthDp = 390, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Light", showBackground = true, widthDp = 390, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
internal fun TermsDialogPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(StaveTheme.colors.background)
                .padding(16.dp)
        ) {
            StaveModalDialogSurface {
                TermsDialogContent(
                    selectedTab = 0,
                    onSelectTab = {},
                    onDismissRequest = {}
                )
            }
        }
    }
}

@Preview(
    name = "Compact13xDark",
    showBackground = true,
    widthDp = 360,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Compact13xLight",
    showBackground = true,
    widthDp = 360,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun TermsDialogCompact13xPreview() {
    TermsDialogPreview()
}
