package com.stavemusic.player.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveTheme

/**
 * Componente unificato di input OTP per Stave (Stave Party).
 * Design Obsidian Monolith con supporto tastiera numerica o alfanumerica,
 * gestione incollamento testo e feedback visivo della casella attiva.
 */
@Composable
fun StaveOtpInput(
    code: String,
    onCodeChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    onCodeFilled: ((String) -> Unit)? = null,
    length: Int = 6,
    autoFocus: Boolean = false,
    isNumericOnly: Boolean = true,
    allowedChars: String? = null,
    cellWidth: Dp = 44.dp,
    cellHeight: Dp = 52.dp
) {
    val focusRequester = remember { FocusRequester() }
    val interactionSource = remember { MutableInteractionSource() }

    val effectiveAllowedChars = allowedChars
        ?: if (isNumericOnly) "0123456789" else "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            focusRequester.requestFocus()
        }
    }

    Box(
        modifier = modifier
            .clickable(
                interactionSource = interactionSource,
                indication = null
            ) {
                focusRequester.requestFocus()
            },
        contentAlignment = Alignment.Center
    ) {
        BasicTextField(
            value = TextFieldValue(
                text = code,
                selection = TextRange(code.length)
            ),
            onValueChange = { newValue ->
                val rawText = if (isNumericOnly) newValue.text else newValue.text.uppercase()
                val filtered = rawText.filter { it in effectiveAllowedChars }.take(length)
                if (filtered != code) {
                    onCodeChange(filtered)
                    if (filtered.length == length) {
                        onCodeFilled?.invoke(filtered)
                    }
                }
            },
            keyboardOptions = KeyboardOptions(
                capitalization = if (isNumericOnly) KeyboardCapitalization.None else KeyboardCapitalization.Characters,
                keyboardType = if (isNumericOnly) KeyboardType.NumberPassword else KeyboardType.Ascii,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (code.length == length) {
                        onCodeFilled?.invoke(code)
                    }
                }
            ),
            cursorBrush = SolidColor(Color.Transparent),
            modifier = Modifier
                .matchParentSize()
                .focusRequester(focusRequester),
            decorationBox = { /* Renderizzato dalle caselle visive sottostanti */ }
        )

        val colors = StaveTheme.colors
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (index in 0 until length) {
                val char = code.getOrNull(index)?.toString().orEmpty()
                val isCurrentTarget = index == code.length && code.length < length
                val isFilled = index < code.length

                val borderColor by animateColorAsState(
                    targetValue = when {
                        isCurrentTarget -> colors.accentPrimary
                        isFilled -> colors.hairlineStrong
                        else -> colors.hairline
                    },
                    label = "stave_otp_border_$index"
                )

                val backgroundColor = when {
                    isCurrentTarget -> colors.surfaceSmokeElevated
                    isFilled -> colors.surfaceSmoke
                    else -> colors.surfaceSmokeLow
                }

                Box(
                    modifier = Modifier
                        .width(cellWidth)
                        .height(cellHeight)
                        .clip(RoundedCornerShape(12.dp))
                        .background(backgroundColor)
                        .border(
                            width = if (isCurrentTarget) 1.5.dp else StaveHairline.Width,
                            color = borderColor,
                            shape = RoundedCornerShape(12.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (char.isNotEmpty()) {
                        Text(
                            text = char,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                fontFeatureSettings = "tnum"
                            ),
                            color = colors.textPrimary
                        )
                    } else if (isCurrentTarget) {
                        Box(
                            modifier = Modifier
                                .width(12.dp)
                                .height(2.dp)
                                .clip(RoundedCornerShape(1.dp))
                                .background(colors.accentPrimary)
                        )
                    }
                }
            }
        }
    }
}
