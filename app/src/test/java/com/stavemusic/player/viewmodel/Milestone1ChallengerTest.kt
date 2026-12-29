package com.stavemusic.player.viewmodel

import com.stavemusic.player.audiofx.EqualizerCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Empirical challenger test suite for Milestone 1 (EqualizerViewModel / AudioFxViewModel & DerivedStateFlow).
 */
class Milestone1ChallengerTest {

    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    // =========================================================================
    // 1. EqualizerViewModel / AudioFxViewModel Backward Compatibility & Edge Cases
    // =========================================================================

    @Test
    fun `test EqualizerViewModel typealias preserves type interchangeability and constructors`() {
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> },
            canUseEqualizer = { true }
        )

        // 1-arg constructor via typealias
        val eqVm: EqualizerViewModel = EqualizerViewModel(coordinator)
        assertNotNull(eqVm)

        // 2-arg constructor via typealias
        val eqVm2: EqualizerViewModel = EqualizerViewModel(coordinator, null)
        assertNotNull(eqVm2)

        // Exact type assignability in both directions
        val audioFxVm: AudioFxViewModel = eqVm
        val eqVmReassigned: EqualizerViewModel = audioFxVm
        assertSame(eqVm, eqVmReassigned)
    }

    @Test
    fun `test EqualizerViewModel preserves all legacy call sites and methods`() {
        var savedPrefCount = 0
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> savedPrefCount++ },
            canUseEqualizer = { true }
        )
        val vm = EqualizerViewModel(coordinator)

        // Legacy toggle methods
        vm.toggleEqualizer(false)
        assertFalse(vm.equalizerState.value.enabled)
        assertFalse(vm.eqEnabled.value)

        vm.setEqualizerEnabled(true)
        assertTrue(vm.equalizerState.value.enabled)
        assertTrue(vm.eqEnabled.value)

        // Legacy preset methods
        vm.selectPreset("Jazz")
        assertEquals("Jazz", vm.equalizerState.value.selectedPresetName)
        assertEquals("Jazz", vm.presetName.value)

        vm.applyPreset("Rock")
        assertEquals("Rock", vm.equalizerState.value.selectedPresetName)
        assertEquals("Rock", vm.presetName.value)

        // Legacy band gain (dB) vs new band level (mB & dB)
        vm.setBandGain(0, 4) // 4 dB
        assertEquals("Custom", vm.presetName.value)
        assertEquals(4, vm.equalizerState.value.bandGainsDb[0])
        assertEquals(400, vm.bandLevels.value[0])

        vm.setBandLevel(1, 800) // 800 mB = 8 dB
        assertEquals(8, vm.equalizerState.value.bandGainsDb[1])
        assertEquals(800, vm.bandLevels.value[1])

        vm.setBandLevel(2, -6) // direct dB passed to setBandLevel
        assertEquals(-6, vm.equalizerState.value.bandGainsDb[2])
        assertEquals(-600, vm.bandLevels.value[2])

        // Legacy Int boost/virtualizer vs Float normalized and direct
        vm.setBassBoost(60)
        assertEquals(60, vm.equalizerState.value.bassBoostStrength)
        assertEquals(60.0f, vm.bassBoost.value, 0.01f)

        vm.setBassBoost(0.75f) // normalized float
        assertEquals(75, vm.equalizerState.value.bassBoostStrength)
        assertEquals(75.0f, vm.bassBoost.value, 0.01f)

        vm.setBassBoost(0.0f) // zero edge case
        assertEquals(0, vm.equalizerState.value.bassBoostStrength)
        assertEquals(0.0f, vm.bassBoost.value, 0.01f)

        vm.setVirtualizer(40)
        assertEquals(40, vm.equalizerState.value.virtualizerStrength)
        assertEquals(40.0f, vm.virtualizer.value, 0.01f)

        vm.setVirtualizer(0.90f) // normalized float
        assertEquals(90, vm.equalizerState.value.virtualizerStrength)
        assertEquals(90.0f, vm.virtualizer.value, 0.01f)

        // Reset to flat
        vm.resetToFlat()
        assertEquals("Flat", vm.presetName.value)
        assertEquals(0.0f, vm.bassBoost.value, 0.01f)
        assertEquals(0.0f, vm.virtualizer.value, 0.01f)
        assertTrue(vm.bandLevels.value.values.all { it == 0 })

        // AudioSessionId & release
        vm.onAudioSessionIdChanged(101)
        vm.release()
    }

    @Test
    fun `test DerivedStateFlow reactive emission under collector`() = runBlocking {
        val coordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> },
            canUseEqualizer = { true }
        )
        val vm = AudioFxViewModel(coordinator)

        assertEquals("Flat", vm.presetName.first())
        assertEquals(false, vm.eqEnabled.first())

        vm.applyPreset("Rock")
        assertEquals("Rock", vm.presetName.first())

        vm.setEqualizerEnabled(true)
        assertEquals(true, vm.eqEnabled.first())

        vm.setEqualizerEnabled(false)
        assertEquals(false, vm.eqEnabled.first())
    }
}
