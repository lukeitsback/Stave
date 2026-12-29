package com.stavemusic.player.onboarding

import com.stavemusic.player.model.Artist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingCoordinatorTest {

    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun testInitialState() {
        val coordinator = OnboardingCoordinator(
            scope = testScope,
            onOnboardingComplete = { _, _, _ -> }
        )

        assertNull(coordinator.onboardingCompleted.value)
        coordinator.setInitialCompleted(true)
        assertEquals(true, coordinator.onboardingCompleted.value)

        coordinator.setInitialCompleted(false)
        assertEquals(false, coordinator.onboardingCompleted.value)
    }

    @Test
    fun testCompleteOnboarding() {
        var completedName = ""
        var completedAvatar = ""
        var completedArtists = emptyList<Artist>()

        val coordinator = OnboardingCoordinator(
            scope = testScope,
            onOnboardingComplete = { name, avatar, artists ->
                completedName = name
                completedAvatar = avatar
                completedArtists = artists
            }
        )

        val selected = listOf(
            Artist(id = "1", name = "Sfera Ebbasta"),
            Artist(id = "2", name = "Lazza"),
        )

        coordinator.completeOnboarding(
            name = "Luca",
            avatarUrl = "https://example.com/me.png",
            selectedArtists = selected
        )

        assertEquals(true, coordinator.onboardingCompleted.value)
        assertEquals("Luca", completedName)
        assertEquals("https://example.com/me.png", completedAvatar)
        assertEquals(selected, completedArtists)
    }
}
