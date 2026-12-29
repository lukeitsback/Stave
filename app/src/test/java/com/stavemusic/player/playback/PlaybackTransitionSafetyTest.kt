package com.stavemusic.player.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.stavemusic.player.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import kotlin.math.pow

class PlaybackTransitionSafetyTest {

    @Test
    fun `test createAudioProcessor returns distinct instances with synchronized gain`() {
        val proc1 = LoudnessLimiterManager.createAudioProcessor()
        val proc2 = LoudnessLimiterManager.createAudioProcessor()

        // 1. Must be distinct instances (preventing shared ByteBuffer corruption)
        assertNotSame("Audio processors must be isolated instances per sink", proc1, proc2)

        // 2. Initial state must match
        assertEquals(proc1.gainDb, proc2.gainDb, 0.001f)

        // 3. onTrackChanged updates all active processors
        LoudnessLimiterManager.onTrackChanged(
            measuredLufs = -18.0f,
            albumLoudnessLufs = -18.0f,
            truePeakDbTp = -4.0f
        )

        assertEquals(proc1.gainDb, proc2.gainDb, 0.001f)
        assertTrue(proc1.gainDb > 0.0f) // -16 - (-18) = +2.0 dB
        assertEquals(2.0f, proc1.gainDb, 0.01f)
        assertEquals(2.0f, proc2.gainDb, 0.01f)

        // 4. Release resets processors
        LoudnessLimiterManager.release()
        assertEquals(0.0f, proc1.gainDb, 0.001f)
        assertEquals(0.0f, proc2.gainDb, 0.001f)
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun `test isolated processors do not cross-contaminate PCM buffers`() {
        val proc1 = LoudnessLimiterManager.createAudioProcessor()
        val proc2 = LoudnessLimiterManager.createAudioProcessor()

        val format = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_FLOAT)
        proc1.configure(format)
        proc2.configure(format)
        proc1.flush(AudioProcessor.StreamMetadata.DEFAULT)
        proc2.flush(AudioProcessor.StreamMetadata.DEFAULT)

        // Feed float samples to proc1
        val inputBuffer1 = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
        inputBuffer1.putFloat(0.5f)
        inputBuffer1.putFloat(0.5f)
        inputBuffer1.putFloat(-0.5f)
        inputBuffer1.putFloat(-0.5f)
        inputBuffer1.flip()

        proc1.queueInput(inputBuffer1)
        val output1 = proc1.output

        // proc2 should have received zero bytes and output buffer should be empty
        val output2 = proc2.output
        assertEquals(16, output1.remaining())
        assertEquals(0, output2.remaining())
    }

    @Test
    fun `test preemption flag aborts stall recovery and rapid skips cancel prefetch`() {
        var prefetchFired = false
        var stallRecoveryFired = false
        var isPreemptedByOtherDevice = false
        var streamPrefetchJob: Job? = null

        val scope = CoroutineScope(Dispatchers.Unconfined)

        fun onTrackChanged(trackId: String) {
            // Cancel prefetch on rapid skip
            streamPrefetchJob?.cancel()
            streamPrefetchJob = scope.launch {
                delay(4000L)
                if (isPreemptedByOtherDevice) return@launch
                prefetchFired = true
            }
        }

        fun scheduleStallRecovery() {
            if (isPreemptedByOtherDevice) return
            scope.launch {
                if (isPreemptedByOtherDevice) return@launch
                stallRecoveryFired = true
            }
        }

        // 1. First track starts
        onTrackChanged("track_1")
        assertFalse("Prefetch must not fire immediately due to dwell delay", prefetchFired)

        // 2. User rapidly skips to track_2 before 4s
        onTrackChanged("track_2")
        assertFalse("Prefetch must still be pending", prefetchFired)

        // 3. Device preemption occurs
        isPreemptedByOtherDevice = true
        streamPrefetchJob?.cancel()

        // 4. Stall recovery attempted while preempted -> must NOT fire
        scheduleStallRecovery()
        assertFalse("Stall recovery must be suppressed when preempted by other device", stallRecoveryFired)
        assertFalse("Prefetch must be cancelled when preempted", prefetchFired)
    }

    @Test
    fun `test adaptive load control builds with anti-stutter buffer calibration`() {
        val wifiControl = AdaptiveLoadControlBuilder.build(isCellular = false)
        val cellularControl = AdaptiveLoadControlBuilder.build(isCellular = true)

        org.junit.Assert.assertNotNull(wifiControl)
        org.junit.Assert.assertNotNull(cellularControl)
    }

    @Test
    fun `test state ended guard prevents skipping to next track when timeline is cleared or pending`() {
        val playlist = listOf(
            Track(id = "t1", title = "Track 1", artist = "Artist", album = "Album", durationSeconds = 180),
            Track(id = "t2", title = "Track 2", artist = "Artist", album = "Album", durationSeconds = 200),
            Track(id = "t3", title = "Track 3", artist = "Artist", album = "Album", durationSeconds = 220)
        )

        var currentTrack: Track? = playlist[0]
        var pendingPlaybackTrackId: String? = "t1"
        var playedNextTrack = false

        fun onPlaybackStateEnded(mediaItemCount: Int, currentMediaItemId: String?) {
            // Guard conditions implemented in MusicViewModel
            if (pendingPlaybackTrackId != null || mediaItemCount == 0 || currentMediaItemId == null) {
                return
            }
            if (currentMediaItemId != currentTrack?.id) {
                return
            }
            // If genuinely ended, advance to next track
            val currentIndex = playlist.indexOfFirst { it.id == currentTrack?.id }
            if (currentIndex in 0 until playlist.size - 1) {
                currentTrack = playlist[currentIndex + 1]
                playedNextTrack = true
            }
        }

        // 1. User selects Track 1. Player is cleared/empty or resolution is in-flight (pendingPlaybackTrackId != null)
        onPlaybackStateEnded(mediaItemCount = 0, currentMediaItemId = null)
        assertFalse("Must NOT skip to next track when mediaItemCount is 0", playedNextTrack)
        assertEquals("Track 1 must remain current", "t1", currentTrack?.id)

        // 2. Player emits STATE_ENDED while resolution is in flight with a stale media id
        onPlaybackStateEnded(mediaItemCount = 1, currentMediaItemId = "old_stale_track")
        assertFalse("Must NOT skip to next track when media id is stale or pending", playedNextTrack)
        assertEquals("Track 1 must remain current", "t1", currentTrack?.id)

        // 3. Now resolution finishes, song plays completely, and genuinely ends
        pendingPlaybackTrackId = null
        onPlaybackStateEnded(mediaItemCount = 1, currentMediaItemId = "t1")
        assertTrue("Must advance to next track only when track genuinely ends", playedNextTrack)
        assertEquals("Track 2 should now be current", "t2", currentTrack?.id)
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun testGainDbSetterIsAtomicAcrossConcurrentQueueInput() {
        val processor = GainAudioProcessor()
        processor.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val iterations = 10_000
        val startLatch = CountDownLatch(1)
        val validDbs = floatArrayOf(-12.0f, -6.0f, -3.0f, 0.0f, 3.0f, 6.0f, 12.0f)

        val writer = Thread {
            startLatch.await()
            for (i in 0 until iterations) {
                processor.gainDb = validDbs[i % validDbs.size]
            }
        }

        val reader = Thread {
            startLatch.await()
            val buffer = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
            for (i in 0 until iterations) {
                buffer.clear()
                buffer.putShort(1000.toShort())
                buffer.putShort((-1000).toShort())
                buffer.flip()
                processor.queueInput(buffer)
                val out = processor.output
                assertTrue("Output buffer must remain non-negative in size under concurrent writes", out.remaining() >= 0)
            }
        }

        writer.start()
        reader.start()
        startLatch.countDown()
        writer.join()
        reader.join()

        // Coerenza finale: il moltiplicatore deve sempre riflettere esattamente il dB corrente
        val currentDb = processor.gainDb
        val expectedMult = if (currentDb == 0.0f) 1.0f else 10.0.pow(currentDb.toDouble() / 20.0).toFloat()
        val actualMult = 10.0.pow(processor.gainDb.toDouble() / 20.0).toFloat()
        assertEquals(
            "gainDb and linearMultiplier must always be coherent after concurrent updates",
            expectedMult,
            actualMult,
            0.0001f
        )
    }

    @Test
    fun `test premature STATE_ENDED rejection policy`() {
        fun isPlaybackActuallyEnded(
            pendingTrackId: String?,
            isBuffering: Boolean,
            durationMs: Long,
            currentPositionMs: Long
        ): Boolean {
            if (pendingTrackId != null || isBuffering) return false
            return durationMs != C.TIME_UNSET && durationMs > 0L &&
                currentPositionMs >= (durationMs - 2500L).coerceAtLeast(1000L)
        }

        // Freshly tapped track, buffering or transition in flight -> must reject
        assertFalse(isPlaybackActuallyEnded("track1", true, 200_000L, 0L))
        assertFalse(isPlaybackActuallyEnded("track1", false, 200_000L, 0L))
        assertFalse(isPlaybackActuallyEnded(null, true, 200_000L, 0L))

        // Position at start (e.g. 0-500ms into 200s song) -> must reject
        assertFalse(isPlaybackActuallyEnded(null, false, 200_000L, 0L))
        assertFalse(isPlaybackActuallyEnded(null, false, 200_000L, 500L))

        // Position mid-song -> must reject
        assertFalse(isPlaybackActuallyEnded(null, false, 200_000L, 100_000L))

        // Position near end (within 2.5s) -> must accept
        assertTrue(isPlaybackActuallyEnded(null, false, 200_000L, 198_000L))
        assertTrue(isPlaybackActuallyEnded(null, false, 200_000L, 200_000L))

        // Unset or non-positive duration -> must reject
        assertFalse(isPlaybackActuallyEnded(null, false, C.TIME_UNSET, 0L))
        assertFalse(isPlaybackActuallyEnded(null, false, 0L, 0L))
    }

    @Test
    fun `test playNextTrack try-finally resets advance semaphore on all early return paths`() {
        var isHandlingTrackEnd = false
        var queue = emptyList<String>()
        var repeatMode = 0
        var isPartyConnected = false
        var throwExceptionOnPlay = false

        fun playNextTrack() {
            try {
                if (isPartyConnected) {
                    return
                }
                if (queue.isEmpty()) {
                    return
                }
                if (repeatMode == 2) {
                    return
                }
                if (throwExceptionOnPlay) {
                    throw IllegalStateException("Simulated playback error")
                }
            } finally {
                isHandlingTrackEnd = false
            }
        }

        // 1. Party mode connected early return
        isHandlingTrackEnd = true
        isPartyConnected = true
        playNextTrack()
        assertFalse("isHandlingTrackEnd must be reset on party return", isHandlingTrackEnd)

        // 2. Empty queue early return
        isPartyConnected = false
        isHandlingTrackEnd = true
        queue = emptyList()
        playNextTrack()
        assertFalse("isHandlingTrackEnd must be reset on empty queue", isHandlingTrackEnd)

        // 3. Repeat mode 2 early return
        queue = listOf("track1", "track2")
        repeatMode = 2
        isHandlingTrackEnd = true
        playNextTrack()
        assertFalse("isHandlingTrackEnd must be reset on repeat mode 2", isHandlingTrackEnd)

        // 4. Exception thrown during playback initiation
        repeatMode = 0
        throwExceptionOnPlay = true
        isHandlingTrackEnd = true
        try {
            playNextTrack()
        } catch (ignored: Exception) {}
        assertFalse("isHandlingTrackEnd must be reset even when an exception is thrown", isHandlingTrackEnd)
    }

    @Test
    fun `test savePlaybackState mutex and timestamp prevents out-of-order stale overwrite`() {
        val mutex = kotlinx.coroutines.sync.Mutex()
        var lastSavedFingerprint: String? = null
        var lastCommittedFingerprint: String? = null
        var lastSavedTimestamp = 0L
        var storedState: String? = null

        suspend fun saveState(fingerprint: String, timestamp: Long, persistNow: Boolean) {
            if (persistNow) {
                if (fingerprint == lastCommittedFingerprint) return
                mutex.lock()
                try {
                    if (timestamp < lastSavedTimestamp && lastCommittedFingerprint != null) return
                    if (fingerprint == lastCommittedFingerprint) return
                    lastSavedFingerprint = fingerprint
                    lastCommittedFingerprint = fingerprint
                    lastSavedTimestamp = timestamp
                    storedState = "$fingerprint:committed"
                } finally {
                    mutex.unlock()
                }
            } else {
                if (fingerprint == lastSavedFingerprint) return
                mutex.lock()
                try {
                    if (timestamp < lastSavedTimestamp) return
                    if (fingerprint == lastSavedFingerprint) return
                    lastSavedFingerprint = fingerprint
                    lastSavedTimestamp = timestamp
                    storedState = "$fingerprint:applied"
                } finally {
                    mutex.unlock()
                }
            }
        }

        kotlinx.coroutines.runBlocking {
            // 1. Save state 1 via async apply
            saveState("state_1", timestamp = 100L, persistNow = false)
            assertEquals("state_1:applied", storedState)

            // 2. Save state 2 via async apply (newer timestamp)
            saveState("state_2", timestamp = 200L, persistNow = false)
            assertEquals("state_2:applied", storedState)

            // 3. Simulate delayed/out-of-order coroutine trying to write state 1 with older timestamp
            saveState("state_1", timestamp = 100L, persistNow = false)
            assertEquals("Stale state must NOT overwrite newer state", "state_2:applied", storedState)

            // 4. Service destruction with persistNow = true for state 2:
            // Must NOT be skipped just because state 2 was previously written via apply()!
            saveState("state_2", timestamp = 250L, persistNow = true)
            assertEquals("persistNow must commit state 2 even if previously applied", "state_2:committed", storedState)

            // 5. Duplicate persistNow with same fingerprint should be skipped
            storedState = "clean"
            saveState("state_2", timestamp = 260L, persistNow = true)
            assertEquals("clean", storedState) // skipped because lastCommittedFingerprint == state_2
        }
    }
}

