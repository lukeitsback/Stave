package com.stavemusic.player.audiofx

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizerCoordinatorTest {

    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun testDefaultEqualizerState() {
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> }
        )

        val state = coordinator.equalizerState.value
        assertFalse("L'equalizzatore deve essere disattivato di default (F-13)", state.enabled)
        assertEquals("Flat", state.selectedPresetName)
        assertEquals(listOf(0, 0, 0, 0, 0), state.bandGainsDb)
        assertEquals(0, state.bassBoostStrength)
        assertEquals(0, state.virtualizerStrength)
    }

    @Test
    fun testSetupEqualizerEffectsEnforcesProEntitlementGate() {
        var entitled = false
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> },
            canUseEqualizer = { entitled },
        )

        // Anche se si tenta di caricare/attivare EQ senza entitlement Pro, resta spento e non aggancia hardware
        coordinator.loadInitialSettings(
            enabled = true,
            preset = "Rock",
            gains = listOf(5, 3, -1, 3, 5),
            bass = 50,
            virtualizer = 30,
        )
        assertFalse(coordinator.equalizerState.value.enabled)

        coordinator.toggleEqualizer(true)
        assertFalse(coordinator.equalizerState.value.enabled)

        coordinator.setupEqualizerEffects(audioSessionId = 42)
        assertFalse(coordinator.equalizerState.value.enabled)
        assertEquals(androidx.media3.common.C.AUDIO_SESSION_ID_UNSET, coordinator.getAttachedHardwareSessionId())

        // Acquisendo l'entitlement Pro, il toggle si abilita correttamente
        entitled = true
        coordinator.toggleEqualizer(true)
        assertTrue(coordinator.equalizerState.value.enabled)
    }

    @Test
    fun testSelectPreset() {
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> }
        )

        coordinator.selectEqualizerPreset("Bass Boost")
        val state = coordinator.equalizerState.value
        assertEquals("Bass Boost", state.selectedPresetName)
        assertEquals(listOf(7, 5, 1, 2, 4), state.bandGainsDb)
        assertEquals(85, state.bassBoostStrength)
        assertEquals(30, state.virtualizerStrength)

        coordinator.selectEqualizerPreset("Rock")
        assertEquals("Rock", coordinator.equalizerState.value.selectedPresetName)
        assertEquals(listOf(5, 3, -1, 3, 5), coordinator.equalizerState.value.bandGainsDb)
        assertEquals(50, coordinator.equalizerState.value.bassBoostStrength)
        assertEquals(30, coordinator.equalizerState.value.virtualizerStrength)

        coordinator.resetToFlat()
        assertEquals("Flat", coordinator.equalizerState.value.selectedPresetName)
        assertEquals(listOf(0, 0, 0, 0, 0), coordinator.equalizerState.value.bandGainsDb)
        assertEquals(0, coordinator.equalizerState.value.bassBoostStrength)
        assertEquals(0, coordinator.equalizerState.value.virtualizerStrength)
    }

    @Test
    fun testCustomBandLevelChangesPresetToCustom() {
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> }
        )

        coordinator.selectEqualizerPreset("Pop")
        assertEquals("Pop", coordinator.equalizerState.value.selectedPresetName)

        // Changing a single band makes preset "Custom"
        coordinator.setEqualizerBandGain(bandIndex = 2, gainDb = 8)
        val state = coordinator.equalizerState.value
        assertEquals("Custom", state.selectedPresetName)
        assertEquals(8, state.bandGainsDb[2])
    }

    @Test
    fun testToggleEqualizer() {
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> }
        )

        coordinator.toggleEqualizer(false)
        assertFalse(coordinator.equalizerState.value.enabled)

        coordinator.toggleEqualizer(true)
        assertTrue(coordinator.equalizerState.value.enabled)
    }

    @Test
    fun testBassBoostAndVirtualizerClamping() {
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> }
        )

        coordinator.setEqualizerBassBoost(150) // clamp to 100
        assertEquals(100, coordinator.equalizerState.value.bassBoostStrength)
        assertEquals("Custom", coordinator.equalizerState.value.selectedPresetName)

        coordinator.setEqualizerBassBoost(-20) // clamp to 0
        assertEquals(0, coordinator.equalizerState.value.bassBoostStrength)

        coordinator.setEqualizerVirtualizer(75)
        assertEquals(75, coordinator.equalizerState.value.virtualizerStrength)
    }
}
