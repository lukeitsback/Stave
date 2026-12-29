package com.stavemusic.player.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.stavemusic.player.party.PartyHostEngine

/**
 * Componente di input codice stanza a 6 caratteri stile OTP per Stave Party.
 * Delega a [StaveOtpInput] con l'alfabeto autorizzato (esclusi 0, 1, I, O).
 */
@Composable
fun PartyOtpInput(
    code: String,
    onCodeChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    onCodeFilled: ((String) -> Unit)? = null,
    length: Int = PartyHostEngine.ROOM_CODE_LENGTH,
    autoFocus: Boolean = false
) {
    StaveOtpInput(
        code = code,
        onCodeChange = onCodeChange,
        modifier = modifier,
        onCodeFilled = onCodeFilled,
        length = length,
        autoFocus = autoFocus,
        isNumericOnly = false,
        allowedChars = PartyHostEngine.ROOM_CODE_ALPHABET,
        cellWidth = 44.dp,
        cellHeight = 52.dp
    )
}
