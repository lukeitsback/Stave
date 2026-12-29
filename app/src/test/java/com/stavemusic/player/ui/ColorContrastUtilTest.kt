package com.stavemusic.player.ui

import androidx.compose.ui.graphics.Color
import com.stavemusic.player.ui.screens.onboardingInactiveStepDotColor
import com.stavemusic.player.ui.screens.profileBadgeColors
import com.stavemusic.player.ui.theme.AuroraPalette
import com.stavemusic.player.ui.theme.DarkStaveExtendedColors
import com.stavemusic.player.ui.theme.LightStaveExtendedColors
import com.stavemusic.player.ui.theme.VisualProfile
import com.stavemusic.player.ui.theme.VisualThemeState
import com.stavemusic.player.ui.util.ColorContrastUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorContrastUtilTest {

    @Test
    fun testLuminanceExtremes() {
        val blackLuminance = ColorContrastUtil.calculateLuminance(Color(0xFF000000))
        assertEquals(0.0f, blackLuminance, 0.001f)

        val whiteLuminance = ColorContrastUtil.calculateLuminance(Color(0xFFFFFFFF))
        assertEquals(1.0f, whiteLuminance, 0.001f)
    }

    @Test
    fun testContrastRatioMaxAndMin() {
        val maxRatio = ColorContrastUtil.calculateContrastRatio(Color.White, Color.Black)
        assertEquals(21.0f, maxRatio, 0.05f)

        val minRatio = ColorContrastUtil.calculateContrastRatio(Color.White, Color.White)
        assertEquals(1.0f, minRatio, 0.01f)
    }

    @Test
    fun testWhiteArtworkRequiresDarkScrimForWcagAAA() {
        // Very bright/white cover art
        val whiteArtworkColor = Color(0xFFFAFAFA)
        val textWhite = Color(0xFFFFFFFF)

        // Contrast before scrim is ~1.0:1 (completely unreadable)
        val ratioBefore = ColorContrastUtil.calculateContrastRatio(textWhite, whiteArtworkColor)
        assertTrue("Ratio before scrim must be < 4.5", ratioBefore < 4.5f)

        val requiredAlpha = ColorContrastUtil.calculateRequiredScrimAlpha(
            surfaceColor = whiteArtworkColor,
            textColor = textWhite,
            targetRatio = 7.0f
        )

        val composite = ColorContrastUtil.compositeOver(
            foreground = Color(0xFF121414).copy(alpha = requiredAlpha),
            background = whiteArtworkColor
        )
        val ratioAfter = ColorContrastUtil.calculateContrastRatio(textWhite, composite)

        assertTrue(
            "Ratio after dynamic scrim ($ratioAfter) must satisfy WCAG AAA (>= 7.0:1)",
            ratioAfter >= 7.0f
        )
    }

    @Test
    fun testVisualThemeStateAnimationDecisions() {
        val fullActive = VisualThemeState(
            palette = AuroraPalette.Default,
            profile = VisualProfile.IMMERSIVE,
            isPowerSaveMode = false,
            reduceMotion = false
        )
        assertTrue(fullActive.canAnimateAurora)
        assertTrue(fullActive.shouldAnimateAurora(isPlaying = true, isPlayerVisible = true))
        assertTrue(fullActive.effectsEnabled)

        // Paused -> no animation
        assertFalse(fullActive.shouldAnimateAurora(isPlaying = false, isPlayerVisible = true))

        // Power save mode -> no animation
        assertFalse(fullActive.copy(isPowerSaveMode = true).canAnimateAurora)
        assertFalse(fullActive.copy(isPowerSaveMode = true).shouldAnimateAurora(isPlaying = true, isPlayerVisible = true))

        // System reduced motion -> no animation
        assertFalse(fullActive.copy(reduceMotion = true).canAnimateAurora)
        assertFalse(fullActive.copy(reduceMotion = true).shouldAnimateAurora(isPlaying = true, isPlayerVisible = true))

        // Player hidden -> no animation
        assertFalse(fullActive.shouldAnimateAurora(isPlaying = true, isPlayerVisible = false))

        // Balanced profile -> static aurora, no continuous motion
        val balanced = fullActive.copy(profile = VisualProfile.BALANCED)
        assertFalse(balanced.canAnimateAurora)
        assertFalse(balanced.shouldAnimateAurora(isPlaying = true, isPlayerVisible = true))
        assertTrue(balanced.effectsEnabled)

        // Classic profile -> original monochrome, effects disabled
        val classic = fullActive.copy(profile = VisualProfile.CLASSIC)
        assertFalse(classic.canAnimateAurora)
        assertFalse(classic.shouldAnimateAurora(isPlaying = true, isPlayerVisible = true))
        assertFalse(classic.effectsEnabled)
    }

    @Test
    fun testStaveMonolithTokensMeetWcagContrast() {
        listOf(DarkStaveExtendedColors, LightStaveExtendedColors).forEach { palette ->
            val heroOverBg = ColorContrastUtil.calculateContrastRatio(palette.textHero, palette.background)
            val primaryOverBg = ColorContrastUtil.calculateContrastRatio(palette.textPrimary, palette.background)
            val primaryOverSurface = ColorContrastUtil.calculateContrastRatio(palette.textPrimary, palette.surfaceSmoke)
            val onAccentOverAccent = ColorContrastUtil.calculateContrastRatio(palette.onAccentPrimary, palette.accentPrimary)

            assertTrue("textHero over background ($heroOverBg) must satisfy WCAG AAA (>= 7.0)", heroOverBg >= 7.0f)
            assertTrue("textPrimary over background ($primaryOverBg) must satisfy WCAG AAA (>= 7.0)", primaryOverBg >= 7.0f)
            assertTrue("textPrimary over surfaceSmoke ($primaryOverSurface) must satisfy WCAG AAA (>= 7.0)", primaryOverSurface >= 7.0f)
            assertTrue("onAccentPrimary over accentPrimary ($onAccentOverAccent) must satisfy WCAG AAA (>= 7.0)", onAccentOverAccent >= 7.0f)
        }
    }

    @Test
    fun testDisabledCtaTokensMeetMinimumContrastAndAreOpaque() {
        listOf(DarkStaveExtendedColors, LightStaveExtendedColors).forEach { palette ->
            assertEquals("disabledContainer must be fully opaque", 1.0f, palette.disabledContainer.alpha, 0.0001f)
            assertEquals("disabledContent must be fully opaque", 1.0f, palette.disabledContent.alpha, 0.0001f)

            val ratio = ColorContrastUtil.calculateContrastRatio(
                foreground = palette.disabledContent,
                background = palette.disabledContainer
            )
            assertTrue(
                "disabledContent over disabledContainer (isDark=${palette.isDark}, ratio=$ratio) must be >= 4.8:1",
                ratio >= 4.8f
            )
        }
    }

    @Test
    fun testOnboardingInactiveStepDotMeetsWcagNonTextContrast() {
        listOf(DarkStaveExtendedColors, LightStaveExtendedColors).forEach { palette ->
            val inactiveDot = ColorContrastUtil.compositeOver(
                foreground = onboardingInactiveStepDotColor(palette),
                background = palette.background
            )
            val completedDot = ColorContrastUtil.compositeOver(
                foreground = palette.textSecondary,
                background = palette.background
            )
            val inactiveRatio = ColorContrastUtil.calculateContrastRatio(inactiveDot, palette.background)
            val completedRatio = ColorContrastUtil.calculateContrastRatio(completedDot, palette.background)

            assertTrue(
                "Inactive onboarding dot (isDark=${palette.isDark}, ratio=$inactiveRatio) must meet WCAG 1.4.11 (>= 3.0:1)",
                inactiveRatio >= 3.0f
            )
            assertTrue(
                "Inactive dot ($inactiveRatio) should remain subtler than completed dot ($completedRatio)",
                inactiveRatio < completedRatio
            )
        }
    }

    @Test
    fun testSecondaryButtonTokensMeetContrastAndAvoidWhiteOnWhite() {
        listOf(DarkStaveExtendedColors, LightStaveExtendedColors).forEach { palette ->
            assertTrue(
                "Secondary button surfaceSmokeElevated must differ from dialog surfaceSmoke (isDark=${palette.isDark})",
                palette.surfaceSmokeElevated != palette.surfaceSmoke
            )
            val textOverSecondary = ColorContrastUtil.calculateContrastRatio(
                foreground = palette.textPrimary,
                background = palette.surfaceSmokeElevated
            )
            assertTrue(
                "textPrimary over surfaceSmokeElevated (isDark=${palette.isDark}, ratio=$textOverSecondary) must satisfy WCAG AAA (>= 7.0:1)",
                textOverSecondary >= 7.0f
            )
        }
    }

    @Test
    fun testSecondaryTextOverSurfacesMeetsWcagAA() {
        listOf(DarkStaveExtendedColors, LightStaveExtendedColors).forEach { palette ->
            val secOverSurface = ColorContrastUtil.calculateContrastRatio(
                foreground = ColorContrastUtil.compositeOver(palette.textSecondary, palette.surfaceSmoke),
                background = palette.surfaceSmoke
            )
            val secOverLow = ColorContrastUtil.calculateContrastRatio(
                foreground = ColorContrastUtil.compositeOver(palette.textSecondary, palette.surfaceSmokeLow),
                background = palette.surfaceSmokeLow
            )
            assertTrue(
                "textSecondary over surfaceSmoke (isDark=${palette.isDark}, ratio=$secOverSurface) must satisfy WCAG AA (>= 4.5:1)",
                secOverSurface >= 4.5f
            )
            assertTrue(
                "textSecondary over surfaceSmokeLow (isDark=${palette.isDark}, ratio=$secOverLow) must satisfy WCAG AA (>= 4.5:1)",
                secOverLow >= 4.5f
            )
        }
    }

    @Test
    fun testProfileLocalBadgeMeetsWcagContrastInBothStatesAndThemes() {
        listOf(DarkStaveExtendedColors, LightStaveExtendedColors).forEach { palette ->
            listOf(true, false).forEach { isPro ->
                val (bg, fg) = profileBadgeColors(colors = palette, isPro = isPro)
                val compositedFg = ColorContrastUtil.compositeOver(fg, bg)
                val ratio = ColorContrastUtil.calculateContrastRatio(compositedFg, bg)
                assertTrue(
                    "Profile badge (isDark=${palette.isDark}, isPro=$isPro, ratio=$ratio) must satisfy WCAG AAA (>= 7.0:1)",
                    ratio >= 7.0f
                )
            }
        }
    }
}
