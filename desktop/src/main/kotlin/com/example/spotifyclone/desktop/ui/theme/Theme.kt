package com.example.spotifyclone.desktop.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ==========================================
// Sonora Obsidian Monolith — Design System Tokens (Desktop Monochrome)
// ==========================================

// --- Primary: Pure White & Charcoal ---
val SpotifyGreen = Color(0xFFFFFFFF)
val BrandNeonGreen = Color(0xFFFFFFFF)
val BrandGreenContainer = Color(0xFF353534)
val OnBrandPrimary = Color(0xFF121414)
val OnBrandPrimaryContainer = Color(0xFFE4E2E0)

// --- Secondary: Silver / Platinum ---
val SonicProPurple = Color(0xFFE4E2E0)
val SonicProPurpleContainer = Color(0xFF2A2A29)
val SonicPurple = Color(0xFFC6C6C6)
val SonicPurpleLight = Color(0xFFE4E2E0)

// --- Dark Surfaces (Obsidian Base: #121414) ---
val BackgroundDark = Color(0xFF121414)
val SurfaceDark = Color(0xFF121414)
val SurfaceContainerLowestDark = Color(0xFF0E0E0E)
val SurfaceContainerLowDark = Color(0xFF1B1C1B)
val SurfaceContainerDark = Color(0xFF1F201F)
val SurfaceContainerHighDark = Color(0xFF2A2A29)
val SurfaceContainerHighestDark = Color(0xFF353534)

// --- Recessed and Neomorphic tokens ---
val NeoSurfaceDark = SurfaceContainerDark
val NeoRecessedDark = SurfaceContainerLowestDark
val NeoShadowDark = Color(0xFF000000)
val NeoHighlightDark = Color(0xFF353534)
val IndigoGlow = Color(0x33FFFFFF)

// --- Glassmorphic Tokens ---
val GlassPanelBackground = Color(0xD91B1C1B) // ~85% opacity obsidian
val GlassEdge = Color(0x1AFFFFFF)            // Soft white border ~10%
val GlassEdgeBright = Color(0x33FFFFFF)      // Bright border ~20%

// --- Typography & Text Colors ---
val TextPrimaryDark = Color(0xFFE4E2E0)
val TextSecondaryDark = Color(0xFFC4C7C7)
val TextMutedDark = Color(0xFF8E9192)
val OutlineDark = Color(0xFF8E9192)
val OutlineVariantDark = Color(0xFF444748)
val CardHoverDark = SurfaceContainerHighDark
val NavBackgroundDark = Color(0xF2121414)

val SonoraDarkColorScheme = darkColorScheme(
    primary = SpotifyGreen,
    onPrimary = Color.White,
    primaryContainer = BrandGreenContainer,
    onPrimaryContainer = Color.White,
    secondary = SonicProPurple,
    onSecondary = Color.Black,
    background = BackgroundDark,
    onBackground = TextPrimaryDark,
    surface = SurfaceDark,
    onSurface = TextPrimaryDark,
    surfaceVariant = SurfaceContainerDark,
    onSurfaceVariant = TextSecondaryDark,
    outline = OutlineDark,
    outlineVariant = OutlineVariantDark
)

val SonoraTypography = Typography(
    displayLarge = TextStyle(
        fontWeight = FontWeight.ExtraBold,
        fontSize = 32.sp,
        lineHeight = 40.sp,
        color = TextPrimaryDark
    ),
    headlineLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        color = TextPrimaryDark
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 28.sp,
        color = TextPrimaryDark
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        color = TextPrimaryDark
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        color = TextPrimaryDark
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        color = TextPrimaryDark
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = TextSecondaryDark
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = TextMutedDark
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.ExtraBold,
        fontSize = 10.sp,
        letterSpacing = 1.sp,
        color = TextMutedDark
    )
)

@Composable
fun SonoraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SonoraDarkColorScheme,
        typography = SonoraTypography,
        content = content
    )
}

// Extension modifier for Glassmorphic Cards on Desktop
fun Modifier.sonicGlassPanel(
    cornerRadius: Dp = 16.dp,
    borderAlpha: Float = 0.12f
): Modifier = this
    .clip(RoundedCornerShape(cornerRadius))
    .background(GlassPanelBackground)
    .border(
        width = 1.dp,
        color = Color.White.copy(alpha = borderAlpha),
        shape = RoundedCornerShape(cornerRadius)
    )

fun Modifier.sonicNeoCard(
    cornerRadius: Dp = 14.dp,
    elevation: Dp = 4.dp
): Modifier = this
    .shadow(elevation = elevation, shape = RoundedCornerShape(cornerRadius))
    .clip(RoundedCornerShape(cornerRadius))
    .background(SurfaceContainerDark)
    .border(
        width = 1.dp,
        color = Color.White.copy(alpha = 0.08f),
        shape = RoundedCornerShape(cornerRadius)
    )
