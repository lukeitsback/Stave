package com.stavemusic.player.viewmodel

import com.stavemusic.player.audiofx.EqualizerCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizerViewModelTest {

    @Test
    fun `test equalizer viewModel reflects coordinator state and controls`() {
        val testScope = CoroutineScope(Dispatchers.Unconfined)
        var savedEnabled = false
        var savedPreset = ""

        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { enabled, preset, _, _, _ ->
                savedEnabled = enabled
                savedPreset = preset
            },
            canUseEqualizer = { true }
        )

        val viewModel = EqualizerViewModel(coordinator)

        // Toggle disabled then enabled
        viewModel.toggleEqualizer(false)
        assertFalse(viewModel.equalizerState.value.enabled)

        viewModel.toggleEqualizer(true)
        assertTrue(viewModel.equalizerState.value.enabled)

        // Select preset
        viewModel.selectPreset("Rock")
        assertEquals("Rock", viewModel.equalizerState.value.selectedPresetName)

        // Set band gain
        viewModel.setBandGain(0, 6)
        assertEquals("Custom", viewModel.equalizerState.value.selectedPresetName)
        assertEquals(6, viewModel.equalizerState.value.bandGainsDb[0])

        // Set bass boost
        viewModel.setBassBoost(80)
        assertEquals(80, viewModel.equalizerState.value.bassBoostStrength)

        // Set virtualizer
        viewModel.setVirtualizer(50)
        assertEquals(50, viewModel.equalizerState.value.virtualizerStrength)

        // Reset to flat
        viewModel.resetToFlat()
        assertEquals("Flat", viewModel.equalizerState.value.selectedPresetName)
        assertTrue(viewModel.equalizerState.value.bandGainsDb.all { it == 0 })
    }
}
