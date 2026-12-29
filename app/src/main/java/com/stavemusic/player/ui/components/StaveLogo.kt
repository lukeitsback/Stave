package com.stavemusic.player.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stavemusic.player.R
import com.stavemusic.player.ui.theme.Satoshi
import com.stavemusic.player.ui.theme.StaveTheme

/**
 * Stave Harmonic C3 Emblem Icon (5 stave bars + 2 opposing geometric note dots).
 * Automatically tints to [MaterialTheme.colorScheme.onBackground] so it adapts cleanly
 * between Obsidian Dark (#FFFFFF) and Light Mode.
 */
@Composable
fun StaveIcon(
    modifier: Modifier = Modifier,
    size: Dp = 26.dp,
    tint: Color? = MaterialTheme.colorScheme.onBackground
) {
    Image(
        painter = painterResource(id = R.drawable.ic_stave_logo),
        contentDescription = "Stave Logo",
        modifier = modifier.size(size),
        colorFilter = tint?.let { ColorFilter.tint(it) }
    )
}

/**
 * Minimalist lowercase wordmark "stave" in Satoshi Bold.
 * Automatically adapts: Pure White in Dark Mode, high-contrast dark in Light Mode.
 */
@Composable
fun StaveWordmark(
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 20.sp,
    letterSpacing: TextUnit = (-0.5).sp,
    fontWeight: FontWeight = FontWeight.Bold,
    tint: Color = MaterialTheme.colorScheme.onBackground
) {
    Text(
        text = "stave",
        modifier = modifier,
        style = TextStyle(
            fontFamily = Satoshi,
            fontSize = fontSize,
            fontWeight = fontWeight,
            letterSpacing = letterSpacing,
            color = tint
        )
    )
}

/**
 * Horizontal brand lockup (Harmonic Stave C3 Emblem + lowercase Satoshi Bold wordmark)
 * used in headers and top app bars.
 */
@Composable
fun StaveHeaderLogo(
    modifier: Modifier = Modifier,
    iconSize: Dp = 24.dp,
    fontSize: TextUnit = 20.sp,
    letterSpacing: TextUnit = (-0.5).sp,
    tint: Color = MaterialTheme.colorScheme.onBackground,
    onClick: (() -> Unit)? = null
) {
    val clickableModifier = if (onClick != null) {
        modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onClick
        )
    } else {
        modifier
    }

    Row(
        modifier = clickableModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        StaveIcon(size = iconSize, tint = tint)
        StaveWordmark(fontSize = fontSize, letterSpacing = letterSpacing, tint = tint)
    }
}

/**
 * Large hero brand mark for Welcome, Onboarding, or Splash screens.
 */
@Composable
fun StaveHeroLogo(
    modifier: Modifier = Modifier,
    iconSize: Dp = 80.dp,
    fontSize: TextUnit = 34.sp,
    showSubtitle: Boolean = true,
    tint: Color = StaveTheme.colors.textHero
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        StaveIcon(size = iconSize, tint = tint)
        Spacer(modifier = Modifier.height(12.dp))
        StaveWordmark(fontSize = fontSize, letterSpacing = (-0.5).sp, tint = tint)
        if (showSubtitle) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "PURE SOUND",
                style = TextStyle(
                    fontFamily = Satoshi,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 4.sp,
                    color = tint.copy(alpha = 0.6f)
                )
            )
        }
    }
}

/**
 * Full Stave Branding Card with Obsidian rounded square & C3 emblem.
 */
@Composable
fun StaveFullLogo(
    modifier: Modifier = Modifier,
    size: Dp = 200.dp
) {
    Image(
        painter = painterResource(id = R.drawable.stave_logo),
        contentDescription = "Stave Music Logo",
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(24.dp))
    )
}
