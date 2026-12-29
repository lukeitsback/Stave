package com.stavemusic.player.viewmodel

import com.stavemusic.player.audiofx.EqualizerCoordinator
import com.stavemusic.player.playback.MediaControllerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Empirical stress harness and verification tests for Milestone 1:
 * 1. Verifies strict instance identity of MediaControllerManager across sub-viewmodels.
 * 2. Verifies thread-safety and race-freedom under concurrent multi-threaded load.
 * 3. Verifies DerivedStateFlow reactive propagation and consistency across ViewModels.
 */
class MediaControllerSharingEmpiricalTest {

    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    /**
     * Subclass/mock stub for MediaControllerManager to test reference identity
     * without triggering Android OS binder IPC in JVM test runner.
     */
    private class DummyMediaControllerManager : MediaControllerManager()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `test strict identical instance of MediaControllerManager shared between PlayerViewModel and AudioFxViewModel`() {
        // PlayerViewModel.init usa viewModelScope.launch(Dispatchers.Main.immediate):
        // in ambiente JVM di test il Main dispatcher deve essere installato prima della costruzione.
        val testDispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher()
        kotlinx.coroutines.Dispatchers.setMain(testDispatcher)
        try {
            val dummyManager = DummyMediaControllerManager()

            val eqCoordinator = EqualizerCoordinator(
                scope = testScope,
                onSavePreferences = { _, _, _, _, _ -> },
                canUseEqualizer = { true }
            )

            val playerViewModel = PlayerViewModel(mediaControllerManager = dummyManager)
            val audioFxViewModel = AudioFxViewModel(equalizerCoordinator = eqCoordinator, mediaControllerManager = dummyManager)

            // Verify referential identity
            assertSame(
                "MediaControllerManager in PlayerViewModel MUST be referentially identical to shared manager",
                dummyManager,
                playerViewModel.mediaControllerManager
            )
            assertSame(
                "MediaControllerManager in AudioFxViewModel MUST be referentially identical to shared manager",
                dummyManager,
                audioFxViewModel.mediaControllerManager
            )
            assertSame(
                "PlayerViewModel and AudioFxViewModel MUST hold the exact same MediaControllerManager instance",
                playerViewModel.mediaControllerManager,
                audioFxViewModel.mediaControllerManager
            )
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun `test AudioFxViewModel concurrent multi-threaded stress and race freedom`() {
        val eqCoordinator = EqualizerCoordinator(
            scope = testScope,
            onSavePreferences = { _, _, _, _, _ -> },
            canUseEqualizer = { true }
        )
        val audioFxViewModel = AudioFxViewModel(equalizerCoordinator = eqCoordinator)

        val threadCount = 32
        val iterationsPerThread = 100
        val executor = Executors.newFixedThreadPool(threadCount)
        val latch = CountDownLatch(threadCount)
        val errorCounter = AtomicInteger(0)

        for (t in 0 until threadCount) {
            executor.submit {
                try {
                    for (i in 0 until iterationsPerThread) {
                        when (i % 6) {
                            0 -> audioFxViewModel.setEqualizerEnabled(i % 2 == 0)
                            1 -> audioFxViewModel.setBandLevel(i % 5, (i % 25) * 50 - 600)
                            2 -> audioFxViewModel.setBassBoost((i % 100).toFloat())
                            3 -> audioFxViewModel.setVirtualizer((i % 100).toFloat())
                            4 -> audioFxViewModel.applyPreset(if (i % 2 == 0) "Rock" else "Flat")
                            5 -> {
                                val enabled = audioFxViewModel.eqEnabled.value
                                val preset = audioFxViewModel.presetName.value
                                val bands = audioFxViewModel.bandLevels.value
                                val bb = audioFxViewModel.bassBoost.value
                                val virt = audioFxViewModel.virtualizer.value
                                assertNotNull(preset)
                                assertEquals(5, bands.size)
                                assertTrue(bb in 0.0f..100.0f)
                                assertTrue(virt in 0.0f..100.0f)
                            }
                        }
                    }
                } catch (e: Throwable) {
                    e.printStackTrace()
                    errorCounter.incrementAndGet()
                } finally {
                    latch.countDown()
                }
            }
        }

        assertTrue("Stress test should complete within timeout", latch.await(10, TimeUnit.SECONDS))
        executor.shutdown()
        assertEquals("No race condition errors or exceptions should occur during concurrent mutations", 0, errorCounter.get())
    }

    @Test
    fun `test DerivedStateFlow reactive emission across collectors`() = runBlocking {
        val underlyingFlow = MutableStateFlow(10)
        val derived = DerivedStateFlow(underlyingFlow) { underlyingFlow.value * 2 }

        assertEquals(20, derived.value)
        assertEquals(listOf(20), derived.replayCache)

        underlyingFlow.value = 50
        assertEquals(100, derived.value)

        val collectedValues = mutableListOf<Int>()
        val collectJob = launch(Dispatchers.Unconfined) {
            derived.collect { collectedValues.add(it) }
        }

        underlyingFlow.value = 75
        assertEquals(listOf(100, 150), collectedValues)
        collectJob.cancel()
    }
}
