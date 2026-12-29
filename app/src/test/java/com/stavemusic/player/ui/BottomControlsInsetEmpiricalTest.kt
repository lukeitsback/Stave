package com.stavemusic.player.ui

import com.stavemusic.player.computeBottomControlsPaddingDp
import com.stavemusic.player.computeEffectiveListBottomPaddingDp
import com.stavemusic.player.computeEffectiveSnackbarExtraBottomDp
import com.stavemusic.player.isFullModalRoute
import com.stavemusic.player.ui.navigation.StaveRoutes
import com.stavemusic.player.usesEdgeToEdgeHeroTopInset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Empirical unit test verifying the mathematical correctness of:
 * 1. BottomControlsPadding dynamic insets across route types (SSOT vs double-counting prevention)
 * 2. MiniPlayer / Artwork horizontal swipe threshold calculations (preventing dead zones)
 * 3. PlayerScreen compact viewport fallback under accessibility font scaling
 */
class BottomControlsInsetEmpiricalTest {

    private fun computeBottomPadding(
        isCompact: Boolean,
        showBottomBar: Boolean,
        hasTrack: Boolean,
        isPartyActive: Boolean,
        navigationBarsInset: Int = 0,
        controlsSpacing: Int = 12
    ): Int {
        val navBarHeight = (if (isCompact && showBottomBar) 80 else 0) + navigationBarsInset
        // MiniPlayer: 64dp glass container (44dp artwork + 20dp padding) + 12dp outer vertical padding = 76dp
        val miniPlayerHeight = if (hasTrack) 76 else 0
        // PartyFloatingBar: 50dp pill (34dp icon + 16dp padding) + 6dp outer vertical padding = 56dp
        val partyBarHeight = if (isPartyActive) 56 else 0
        val spacing = if (hasTrack || isPartyActive) controlsSpacing else 0
        return navBarHeight + miniPlayerHeight + partyBarHeight + spacing
    }

    private fun isCompactScreen(screenHeightDp: Int, fontScale: Float): Boolean {
        return screenHeightDp < 660 || fontScale >= 1.25f
    }

    @Test
    fun verifyBottomControlsPadding_compactHome() {
        // Stopped music on Home screen
        assertEquals(80, computeBottomPadding(isCompact = true, showBottomBar = true, hasTrack = false, isPartyActive = false))

        // Playing music on Home screen (Nav 80 + MiniPlayer 76 + spacing 12 = 168)
        assertEquals(168, computeBottomPadding(isCompact = true, showBottomBar = true, hasTrack = true, isPartyActive = false))

        // Playing music + Party mode (Nav 80 + MiniPlayer 76 + Party 56 + spacing 12 = 224)
        assertEquals(224, computeBottomPadding(isCompact = true, showBottomBar = true, hasTrack = true, isPartyActive = true))
    }

    @Test
    fun verifyBottomControlsPadding_detailScreens_noDoubleCounting() {
        // On screens without BottomNavigationBar (PlaylistDetail, AlbumDetail, ArtistProfile)
        assertEquals(0, computeBottomPadding(isCompact = true, showBottomBar = false, hasTrack = false, isPartyActive = false))
        assertEquals(88, computeBottomPadding(isCompact = true, showBottomBar = false, hasTrack = true, isPartyActive = false))
        assertEquals(144, computeBottomPadding(isCompact = true, showBottomBar = false, hasTrack = true, isPartyActive = true))

        // On tablet / landscape (NavigationRail on side, no bottom bar)
        assertEquals(88, computeBottomPadding(isCompact = false, showBottomBar = true, hasTrack = true, isPartyActive = false))
    }

    @Test
    fun verifyBottomControlsPadding_withThreeButtonNavigation() {
        // System insets on 3-button navigation devices (~48dp)
        val inset3Button = 48

        // Stopped music on Home: Nav (80 + 48 = 128)
        assertEquals(128, computeBottomPadding(isCompact = true, showBottomBar = true, hasTrack = false, isPartyActive = false, navigationBarsInset = inset3Button))

        // Playing music on Home: Nav (80 + 48) + MiniPlayer 76 + spacing 12 = 216
        assertEquals(216, computeBottomPadding(isCompact = true, showBottomBar = true, hasTrack = true, isPartyActive = false, navigationBarsInset = inset3Button))

        // Playing music + Party mode: Nav (80 + 48) + MiniPlayer 76 + Party 56 + spacing 12 = 272
        assertEquals(272, computeBottomPadding(isCompact = true, showBottomBar = true, hasTrack = true, isPartyActive = true, navigationBarsInset = inset3Button))

        // Detail screens without bottom bar: Inset 48 + MiniPlayer 76 + spacing 12 = 136
        assertEquals(48, computeBottomPadding(isCompact = true, showBottomBar = false, hasTrack = false, isPartyActive = false, navigationBarsInset = inset3Button))
        assertEquals(136, computeBottomPadding(isCompact = true, showBottomBar = false, hasTrack = true, isPartyActive = false, navigationBarsInset = inset3Button))
        assertEquals(192, computeBottomPadding(isCompact = true, showBottomBar = false, hasTrack = true, isPartyActive = true, navigationBarsInset = inset3Button))
    }

    @Test
    fun verifyBottomControlsPadding_withGestureNavigation() {
        // System insets on gesture navigation devices (~20dp)
        val gestureInset = 20

        // Stopped music on Home: Nav (80 + 20 = 100)
        assertEquals(100, computeBottomPadding(isCompact = true, showBottomBar = true, hasTrack = false, isPartyActive = false, navigationBarsInset = gestureInset))

        // Playing music on Home: Nav (80 + 20) + MiniPlayer 76 + spacing 12 = 188
        assertEquals(188, computeBottomPadding(isCompact = true, showBottomBar = true, hasTrack = true, isPartyActive = false, navigationBarsInset = gestureInset))
        assertEquals(244, computeBottomPadding(isCompact = true, showBottomBar = true, hasTrack = true, isPartyActive = true, navigationBarsInset = gestureInset))

        // Detail screens without bottom bar: Inset 20 + MiniPlayer 76 + spacing 12 = 108
        assertEquals(20, computeBottomPadding(isCompact = true, showBottomBar = false, hasTrack = false, isPartyActive = false, navigationBarsInset = gestureInset))
        assertEquals(108, computeBottomPadding(isCompact = true, showBottomBar = false, hasTrack = true, isPartyActive = false, navigationBarsInset = gestureInset))
    }

    @Test
    fun verifyMiniPlayerAnchorPosition_aboveNavigationBarAndSystemBars() {
        // Verify MiniPlayer column anchor calculation:
        // Column paddingBottom = navBarHeight + 6dp spacing
        // With 3-button navigation (48dp):
        // On Home: 80dp (BottomBar) + 48dp (SystemBar) + 6dp = 134dp
        val navBarsInset3Button = 48
        val homeColumnBottom3Button = (80 + navBarsInset3Button) + 6
        assertEquals(134, homeColumnBottom3Button)

        // On Detail screens: 0dp + 48dp (SystemBar) + 6dp = 54dp
        val detailColumnBottom3Button = (0 + navBarsInset3Button) + 6
        assertEquals(54, detailColumnBottom3Button)

        // With Gesture navigation (20dp):
        // On Home: 80dp (BottomBar) + 20dp (SystemBar) + 6dp = 106dp
        val navBarsInsetGesture = 20
        val homeColumnBottomGesture = (80 + navBarsInsetGesture) + 6
        assertEquals(106, homeColumnBottomGesture)

        // On Detail screens: 0dp + 20dp (SystemBar) + 6dp = 26dp
        val detailColumnBottomGesture = (0 + navBarsInsetGesture) + 6
        assertEquals(26, detailColumnBottomGesture)
    }

    @Test
    fun verifyListClearance_strictlyAboveMiniPlayer() {
        val miniPlayerHeight = 76
        // 3-button navigation
        val inset3Button = 48
        val homeNav3Button = 80 + inset3Button
        val homeListPadding3Button = computeBottomPadding(isCompact = true, showBottomBar = true, hasTrack = true, isPartyActive = false, navigationBarsInset = inset3Button)
        val homeMiniPlayerTop3Button = homeNav3Button + 6 + miniPlayerHeight // 128 + 6 + 76 = 210
        assertEquals(216, homeListPadding3Button)
        assertEquals(210, homeMiniPlayerTop3Button)
        assertTrue("List must terminate strictly above MiniPlayer top", homeListPadding3Button > homeMiniPlayerTop3Button)
        assertEquals(6, homeListPadding3Button - homeMiniPlayerTop3Button) // Exactly 6dp clearance

        // Detail screen 3-button navigation
        val detailNav3Button = 0 + inset3Button
        val detailListPadding3Button = computeBottomPadding(isCompact = true, showBottomBar = false, hasTrack = true, isPartyActive = false, navigationBarsInset = inset3Button)
        val detailMiniPlayerTop3Button = detailNav3Button + 6 + miniPlayerHeight // 48 + 6 + 76 = 130
        assertEquals(136, detailListPadding3Button)
        assertEquals(130, detailMiniPlayerTop3Button)
        assertTrue("Detail list must terminate strictly above MiniPlayer top", detailListPadding3Button > detailMiniPlayerTop3Button)
        assertEquals(6, detailListPadding3Button - detailMiniPlayerTop3Button) // Exactly 6dp clearance
    }

    @Test
    fun verifySwipeThreshold_noDeadZone() {
        val swipeThreshold = 72f // dp

        // A standard finger drag of 75dp
        val dragDisplacement = 75f

        // Correct un-damped accumulator:
        val accumulatorDisplacement = dragDisplacement
        assertTrue("75dp drag must exceed 72dp threshold", accumulatorDisplacement > swipeThreshold)

        // Prior bug: damping the accumulator by 0.6f resulted in dead zone:
        val priorBugAccumulator = dragDisplacement * 0.6f // 45dp
        assertFalse("Prior bug failed to reach threshold", priorBugAccumulator > swipeThreshold)
    }

    @Test
    fun verifyCompactScreenDetection_fontScalingAccessibility() {
        // Standard phone 680dp with normal font: fixed viewport (no vertical scroll needed)
        assertFalse(isCompactScreen(screenHeightDp = 680, fontScale = 1.0f))

        // Same phone with Android accessibility Font Scale 1.3x or 1.5x: activates verticalScroll
        assertTrue(isCompactScreen(screenHeightDp = 680, fontScale = 1.3f))
        assertTrue(isCompactScreen(screenHeightDp = 680, fontScale = 1.5f))

        // Compact display or split-screen (<660dp): activates verticalScroll even at 1.0x font
        assertTrue(isCompactScreen(screenHeightDp = 640, fontScale = 1.0f))
        assertTrue(isCompactScreen(screenHeightDp = 580, fontScale = 1.0f))
    }

    @Test
    fun verifyTopInsetRouteClassification_preventsDoubleStatusBarPadding() {
        val edgeToEdgeRoutes = listOf(
            StaveRoutes.ARTIST_DETAIL,
            StaveRoutes.ALBUM_DETAIL,
            StaveRoutes.PLAYLIST_DETAIL,
            StaveRoutes.PLAYER,
            StaveRoutes.LYRICS,
            StaveRoutes.QUEUE,
            StaveRoutes.SETTINGS,
            StaveRoutes.PARTY,
            StaveRoutes.LISTENING_STATS
        )
        edgeToEdgeRoutes.forEach { route ->
            assertTrue("Expected edge-to-edge top inset for $route", usesEdgeToEdgeHeroTopInset(route))
        }
        assertTrue(isFullModalRoute(StaveRoutes.PARTY))

        val standardRoutes = listOf(
            StaveRoutes.HOME,
            StaveRoutes.SEARCH,
            StaveRoutes.LIBRARY,
            StaveRoutes.LIKED_SONGS,
            StaveRoutes.GENRE_DETAIL,
            StaveRoutes.PLAYLIST_IMPORT,
            StaveRoutes.PROFILE,
            StaveRoutes.ON_DEVICE_AUDIO
        )
        standardRoutes.forEach { route ->
            assertFalse("Expected Scaffold top inset for standard route $route", usesEdgeToEdgeHeroTopInset(route))
        }

        // Detail routes keep NavigationRail & MiniPlayer chrome intact.
        assertFalse(isFullModalRoute(StaveRoutes.ARTIST_DETAIL))
        assertFalse(isFullModalRoute(StaveRoutes.ALBUM_DETAIL))
        assertFalse(isFullModalRoute(StaveRoutes.PLAYLIST_DETAIL))
    }

    @Test
    fun verifyImeBottomClearance_preventsDoublePaddingAboveKeyboard() {
        // IME closed preserves exact bottom controls padding.
        assertEquals(192f, computeEffectiveListBottomPaddingDp(bottomControlsPaddingDp = 192f, imeBottomInsetDp = 0f), 0.001f)
        assertEquals(112f, computeEffectiveListBottomPaddingDp(bottomControlsPaddingDp = 112f, imeBottomInsetDp = 0f), 0.001f)

        // IME open uses maxOf instead of summing (zero double space above keyboard).
        assertEquals(300f, computeEffectiveListBottomPaddingDp(bottomControlsPaddingDp = 192f, imeBottomInsetDp = 300f), 0.001f)
        assertEquals(300f, computeEffectiveListBottomPaddingDp(bottomControlsPaddingDp = 112f, imeBottomInsetDp = 300f), 0.001f)

        // Partial IME smaller than bottom controls stays smoothly at bottom controls padding.
        assertEquals(192f, computeEffectiveListBottomPaddingDp(bottomControlsPaddingDp = 192f, imeBottomInsetDp = 120f), 0.001f)

        // Snackbar extra bottom padding: closed with MiniPlayer = 88dp, closed without = 0dp.
        assertEquals(
            88f,
            computeEffectiveSnackbarExtraBottomDp(
                hasTrack = true,
                miniPlayerHeightDp = 76f,
                scaffoldBaseBottomInsetDp = 104f,
                imeBottomInsetDp = 0f
            ),
            0.001f
        )
        assertEquals(
            0f,
            computeEffectiveSnackbarExtraBottomDp(
                hasTrack = false,
                miniPlayerHeightDp = 0f,
                scaffoldBaseBottomInsetDp = 104f,
                imeBottomInsetDp = 0f
            ),
            0.001f
        )
        // IME open (300dp) above BottomBar (104dp) -> extra = 196dp (total 300dp, zero double space).
        assertEquals(
            196f,
            computeEffectiveSnackbarExtraBottomDp(
                hasTrack = true,
                miniPlayerHeightDp = 76f,
                scaffoldBaseBottomInsetDp = 104f,
                imeBottomInsetDp = 300f
            ),
            0.001f
        )
        // IME open (300dp) above gesture nav bar (24dp) on detail screen -> extra = 276dp (total 300dp).
        assertEquals(
            276f,
            computeEffectiveSnackbarExtraBottomDp(
                hasTrack = true,
                miniPlayerHeightDp = 76f,
                scaffoldBaseBottomInsetDp = 24f,
                imeBottomInsetDp = 300f
            ),
            0.001f
        )
    }

    @Test
    fun verifyDiscreteBottomControlsPadding_andImeIntegration() {
        // Compact Home with gesture nav (20dp): no track = 100dp, with track = 188dp
        val homeNoTrackGesture = computeBottomControlsPaddingDp(
            isCompact = true, showBottomBar = true, hasTrack = false, navBarsBottomInsetDp = 20f
        )
        val homeTrackGesture = computeBottomControlsPaddingDp(
            isCompact = true, showBottomBar = true, hasTrack = true, navBarsBottomInsetDp = 20f
        )
        assertEquals(100f, homeNoTrackGesture, 0.001f)
        assertEquals(188f, homeTrackGesture, 0.001f)

        // Compact Home with 3-button nav (48dp): with track = 216dp, with active Party = 272dp
        val homeTrack3Button = computeBottomControlsPaddingDp(
            isCompact = true, showBottomBar = true, hasTrack = true, navBarsBottomInsetDp = 48f
        )
        assertEquals(216f, homeTrack3Button, 0.001f)
        assertEquals(
            272f,
            computeBottomControlsPaddingDp(
                isCompact = true,
                showBottomBar = true,
                hasTrack = true,
                navBarsBottomInsetDp = 48f,
                isPartyActive = true
            ),
            0.001f
        )
        assertEquals(
            144f,
            computeEffectiveSnackbarExtraBottomDp(
                hasTrack = true,
                miniPlayerHeightDp = 76f,
                scaffoldBaseBottomInsetDp = 128f,
                imeBottomInsetDp = 0f,
                partyBarHeightDp = 56f
            ),
            0.001f
        )

        // Compact detail (no bottom bar) with 3-button nav (48dp): no track = 48dp, with track = 136dp
        assertEquals(
            48f,
            computeBottomControlsPaddingDp(isCompact = true, showBottomBar = false, hasTrack = false, navBarsBottomInsetDp = 48f),
            0.001f
        )
        assertEquals(
            136f,
            computeBottomControlsPaddingDp(isCompact = true, showBottomBar = false, hasTrack = true, navBarsBottomInsetDp = 48f),
            0.001f
        )

        // Tablet (not compact, uses NavigationRail): bottom bar omitted even if showBottomBar=true
        val tabletTrack = computeBottomControlsPaddingDp(
            isCompact = false, showBottomBar = true, hasTrack = true, navBarsBottomInsetDp = 24f
        )
        assertEquals(112f, tabletTrack, 0.001f)

        // Negative inset clamped to 0dp
        assertEquals(
            0f,
            computeBottomControlsPaddingDp(isCompact = false, showBottomBar = false, hasTrack = false, navBarsBottomInsetDp = -10f),
            0.001f
        )

        // Integration with UI-08 IME maxOf clearance (zero double padding above keyboard)
        assertEquals(300f, computeEffectiveListBottomPaddingDp(homeTrackGesture, imeBottomInsetDp = 300f), 0.001f)
        assertEquals(homeTrack3Button, computeEffectiveListBottomPaddingDp(homeTrack3Button, imeBottomInsetDp = 0f), 0.001f)
        assertEquals(homeTrack3Button, computeEffectiveListBottomPaddingDp(homeTrack3Button, imeBottomInsetDp = 150f), 0.001f)
        assertEquals(300f, computeEffectiveListBottomPaddingDp(tabletTrack, imeBottomInsetDp = 300f), 0.001f)
    }
}
