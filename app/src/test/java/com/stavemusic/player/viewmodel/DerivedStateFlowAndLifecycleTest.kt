package com.stavemusic.player.viewmodel

import com.stavemusic.player.audiofx.EqualizerCoordinator
import com.stavemusic.player.playback.MediaControllerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DerivedStateFlowAndLifecycleTest {

    private class DummyMediaControllerManager : MediaControllerManager()

    private data class ConnectionTickState(val isConnected: Boolean, val tickMs: Long = 0L)

    @Test
    fun derivedStateFlow_deduplicatesConsecutiveEqualValues() = runTest {
        val stateFlow = MutableStateFlow(ConnectionTickState(isConnected = false, tickMs = 0L))
        val isConnectedFlow = DerivedStateFlow(stateFlow) { stateFlow.value.isConnected }

        val emissions = mutableListOf<Boolean>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            isConnectedFlow.collect { emissions.add(it) }
        }

        assertEquals(listOf(false), emissions)

        // Transizione reale: false -> true
        stateFlow.value = ConnectionTickState(isConnected = true, tickMs = 500L)
        // 10 tick posizione 2Hz mentre isConnected resta true: ZERO emissioni ridondanti!
        for (i in 1..10) {
            stateFlow.value = stateFlow.value.copy(tickMs = i * 500L)
        }
        assertEquals(listOf(false, true), emissions)

        // Disconnessione reale: true -> false
        stateFlow.value = stateFlow.value.copy(isConnected = false)
        assertEquals(listOf(false, true, false), emissions)
        collectJob.cancel()
    }

    @Test
    fun playerViewModel_releaseCancelsOwnedScopeWithoutLeak() {
        val testDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        try {
            val playerViewModel = PlayerViewModel(mediaControllerManager = DummyMediaControllerManager())
            assertTrue("Lo scope proprietario di PlayerViewModel deve essere attivo dopo init", playerViewModel.activeScope.isActive)

            playerViewModel.release()
            assertFalse("release() deve cancellare lo scope proprietario quando non usa ViewModelStore", playerViewModel.activeScope.isActive)

            val eqCoordinator = EqualizerCoordinator(
                scope = CoroutineScope(Dispatchers.Unconfined),
                onSavePreferences = { _, _, _, _, _ -> },
                canUseEqualizer = { true }
            )
            val fxVm = AudioFxViewModel(eqCoordinator)
            assertEquals(false, fxVm.eqEnabled.value)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
