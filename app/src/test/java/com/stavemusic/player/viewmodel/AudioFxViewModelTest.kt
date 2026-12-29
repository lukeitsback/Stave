package com.stavemusic.player.viewmodel

import com.stavemusic.player.audiofx.EqualizerCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFxViewModelTest {

    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun `test AudioFxViewModel exposes correct initial state and limits`() {
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> },
            canUseEqualizer = { true }
        )

        val viewModel = AudioFxViewModel(coordinator)

        assertFalse(viewModel.eqEnabled.value)
        assertEquals("Flat", viewModel.presetName.value)
        assertEquals(0.0f, viewModel.bassBoost.value, 0.01f)
        assertEquals(0.0f, viewModel.virtualizer.value, 0.01f)

        // Verify available bands
        assertEquals(5, viewModel.availableBands.size)
        assertEquals(60, viewModel.availableBands[0].centerFreqHz)
        assertEquals(230, viewModel.availableBands[1].centerFreqHz)
        assertEquals(910, viewModel.availableBands[2].centerFreqHz)
        assertEquals(3600, viewModel.availableBands[3].centerFreqHz)
        assertEquals(14000, viewModel.availableBands[4].centerFreqHz)
        assertEquals(-1200, viewModel.availableBands[0].minLevelMb)
        assertEquals(1200, viewModel.availableBands[0].maxLevelMb)

        // Verify presets
        assertFalse(viewModel.presets.isEmpty())
        assertTrue(viewModel.presets.any { it.name == "Rock" })
        assertTrue(viewModel.presets.any { it.name == "Bass Boost" })

        // Verify band levels initially flat (all 0 mB)
        val levels = viewModel.bandLevels.value
        assertEquals(5, levels.size)
        for (i in 0 until 5) {
            assertEquals(0, levels[i])
        }
    }

    @Test
    fun `test controls mutate state reactively and correctly`() {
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

        val viewModel = AudioFxViewModel(coordinator)

        // Toggle enabled
        viewModel.setEqualizerEnabled(false)
        assertFalse(viewModel.eqEnabled.value)

        viewModel.setEqualizerEnabled(true)
        assertTrue(viewModel.eqEnabled.value)

        // Apply preset
        viewModel.applyPreset("Rock")
        assertEquals("Rock", viewModel.presetName.value)
        assertEquals(50.0f, viewModel.bassBoost.value, 0.01f)
        assertEquals(30.0f, viewModel.virtualizer.value, 0.01f)

        // Adjust band level in millibels
        viewModel.setBandLevel(band = 0, levelMb = 600) // 6 dB
        assertEquals("Custom", viewModel.presetName.value)
        assertEquals(600, viewModel.bandLevels.value[0])

        // Adjust bass boost with float (0.0 - 1.0 range)
        viewModel.setBassBoost(0.85f)
        assertEquals(85.0f, viewModel.bassBoost.value, 0.01f)

        // Adjust virtualizer with float (direct 0 - 100 range)
        viewModel.setVirtualizer(65.0f)
        assertEquals(65.0f, viewModel.virtualizer.value, 0.01f)

        // Reset to flat
        viewModel.resetToFlat()
        assertEquals("Flat", viewModel.presetName.value)
        assertEquals(0.0f, viewModel.bassBoost.value, 0.01f)
        assertEquals(0.0f, viewModel.virtualizer.value, 0.01f)
        for (i in 0 until 5) {
            assertEquals(0, viewModel.bandLevels.value[i])
        }
    }

    @Test
    fun `test AudioSessionId handling and lifecycle release`() {
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> },
            canUseEqualizer = { true }
        )

        val viewModel = AudioFxViewModel(coordinator)

        // Should not crash when valid audioSessionId is received
        viewModel.onAudioSessionIdChanged(42)

        // Release should be clean
        viewModel.release()
    }

    @Test
    fun `test EqualizerViewModel typealias works seamlessly`() {
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> },
            canUseEqualizer = { true }
        )

        val eqVm: EqualizerViewModel = EqualizerViewModel(coordinator)
        assertNotNull(eqVm)
        assertFalse(eqVm.eqEnabled.value)
    }
}
