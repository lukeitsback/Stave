package com.stavemusic.player.party

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Single NTP sample recording round-trip time, clock offset, and local receive time.
 */
data class NtpClockSample(
    val rttMs: Long,
    val offsetMs: Long,
    val localRecvMs: Long
)

/**
 * Mobile-resilient NTP Clock Synchronizer for Stave Party.
 * Features:
 * - Symmetric NTP 4-timestamp formula: offset = ((t1 - t2) + (t4 - t3)) / 2
 * - Bootstrap guard: uses min-RTT sample for N < 5
 * - Interquartile Range (IQR) filter for bufferbloat and outlier elimination for N >= 5
 * - Network handoff detection: resets sample window on 3 consecutive spikes > 2.5x avg RTT (e.g. Wi-Fi <-> 5G)
 * - Automatic burst at start followed by background periodic keep-alive
 */
class PartyNtpSynchronizer(
    private val scope: CoroutineScope,
    private val sendPingFrame: (clientSendMs: Long) -> Unit
) {
    companion object {
        const val WINDOW_SIZE = 16
        const val HANDOFF_RTT_MULTIPLIER = 2.5
        const val MIN_SAMPLES_FOR_IQR = 5
        const val MAX_VALID_RTT_MS = 4000L
        const val DRIFT_STABLE_THRESHOLD_MS = 25L
        const val STABLE_SAMPLES_REQUIRED = 2
        const val CONVERGING_INTERVAL_MS = 3_000L
        const val FOREGROUND_STEADY_INTERVAL_MS = 30_000L
        const val BACKGROUND_STEADY_INTERVAL_MS = 60_000L
    }

    private val samples = mutableListOf<NtpClockSample>()
    private val lock = Any()
    private var consecutiveSpikes = 0
    private var stableSampleCount = 0

    @Volatile var estimatedOffsetMs: Long = 0L
        private set
    @Volatile var isSynchronized: Boolean = false
        private set
    @Volatile var lastRttMs: Long = 0L
        private set

    val isDriftStable: Boolean
        get() = synchronized(lock) {
            isSynchronized && samples.size >= MIN_SAMPLES_FOR_IQR && stableSampleCount >= STABLE_SAMPLES_REQUIRED
        }

    // Intervalli adattivi: in fase iniziale aggancio rapido, poi 30s in foreground e 60s in
    // background Tier 1 quando il drift è sotto soglia (C-DRX / deep sleep friendly).
    @Volatile private var steadyIntervalMs: Long = FOREGROUND_STEADY_INTERVAL_MS
    @Volatile private var burstIntervalMs: Long = 250L

    fun setSteadyIntervalMs(ms: Long) {
        steadyIntervalMs = ms.coerceIn(500L, 120_000L)
    }

    internal fun currentSteadyIntervalMs(): Long = steadyIntervalMs

    fun onPong(t1: Long, t2: Long, t3: Long, t4: Long = System.currentTimeMillis()) {
        val rtt = (t4 - t1) - (t3 - t2)
        if (rtt <= 0L || rtt > MAX_VALID_RTT_MS) return

        // Symmetric NTP formula: offset = clientNow - hostNow
        // (t1 - t2) is clientSend - hostRecv
        // (t4 - t3) is clientRecv - hostSent
        val offset = ((t1 - t2) + (t4 - t3)) / 2L

        synchronized(lock) {
            val currentAvgRtt = if (samples.isNotEmpty()) samples.map { it.rttMs }.average() else rtt.toDouble()
            if (rtt > currentAvgRtt * HANDOFF_RTT_MULTIPLIER) {
                consecutiveSpikes++
                if (consecutiveSpikes >= 3) {
                    // Confirmed network handoff or route change: reset window to prevent stale estimation
                    samples.clear()
                    consecutiveSpikes = 0
                    stableSampleCount = 0
                }
            } else {
                consecutiveSpikes = 0
            }

            if (samples.size >= WINDOW_SIZE) samples.removeAt(0)
            samples.add(NtpClockSample(rttMs = rtt, offsetMs = offset, localRecvMs = t4))
            lastRttMs = rtt
            updateEstimationLocked()
        }
    }

    private fun updateEstimationLocked() {
        if (samples.isEmpty()) return
        val previousOffset = estimatedOffsetMs
        val hadEnoughSamples = isSynchronized && samples.size >= MIN_SAMPLES_FOR_IQR

        // 1. Bootstrap guard: for N < 5, select minimum RTT sample (lowest asymmetric queuing delay)
        if (samples.size < MIN_SAMPLES_FOR_IQR) {
            val minRttSample = samples.minByOrNull { it.rttMs } ?: samples.first()
            estimatedOffsetMs = minRttSample.offsetMs
            isSynchronized = true
            stableSampleCount = 0
            return
        }

        // 2. Interquartile Range (IQR) filter for outlier & bufferbloat elimination
        val sorted = samples.sortedBy { it.rttMs }
        val q1 = sorted[sorted.size / 4].rttMs
        val q3 = sorted[(sorted.size * 3) / 4].rttMs
        val iqr = (q3 - q1).coerceAtLeast(1L)
        val maxAllowedRtt = q3 + (1.5 * iqr).toLong()

        val validSamples = sorted.filter { it.rttMs <= maxAllowedRtt }
        if (validSamples.isEmpty()) return

        // Weighting: take lower half of valid RTT samples (minimum transmission asymmetry)
        val bestCandidates = validSamples.take((validSamples.size + 1) / 2)
        val newOffset = bestCandidates.map { it.offsetMs }.average().toLong()
        estimatedOffsetMs = newOffset
        isSynchronized = true

        if (hadEnoughSamples) {
            val driftDelta = kotlin.math.abs(newOffset - previousOffset)
            if (driftDelta <= DRIFT_STABLE_THRESHOLD_MS) {
                stableSampleCount = (stableSampleCount + 1).coerceAtMost(STABLE_SAMPLES_REQUIRED)
            } else {
                stableSampleCount = 0
            }
        }
    }

    fun toServerTime(clientNowMs: Long = System.currentTimeMillis()): Long {
        return clientNowMs - estimatedOffsetMs
    }

    fun reset() {
        synchronized(lock) {
            samples.clear()
            consecutiveSpikes = 0
            stableSampleCount = 0
            estimatedOffsetMs = 0L
            isSynchronized = false
            lastRttMs = 0L
        }
    }

    internal fun nextPollDelayMs(pingsSent: Int, initialBurstCount: Int = 5): Long {
        return when {
            pingsSent < initialBurstCount || !isSynchronized -> burstIntervalMs
            !isDriftStable -> minOf(steadyIntervalMs, CONVERGING_INTERVAL_MS)
            else -> steadyIntervalMs
        }
    }

    fun startSyncLoop(
        initialBurstCount: Int = 5,
        burstIntervalMs: Long = 250L,
        steadyIntervalMs: Long = FOREGROUND_STEADY_INTERVAL_MS
    ): Job {
        this.burstIntervalMs = burstIntervalMs
        this.steadyIntervalMs = steadyIntervalMs.coerceIn(500L, 120_000L)
        return scope.launch(Dispatchers.IO) {
            var count = 0
            while (isActive) {
                sendPingFrame(System.currentTimeMillis())
                count++
                delay(nextPollDelayMs(count, initialBurstCount))
            }
        }
    }
}

/**
 * Pure synchronization and clock-math logic for Stave Party.
 * Extracted into a pure Kotlin component for rigorous unit testing and deterministic verification.
 */
object PartyClockSync {
    const val PARTY_DRIFT_COMPENSATION_THRESHOLD_MS = 80L
    const val PARTY_HARD_SEEK_THRESHOLD_MS = 1_500L
    const val PARTY_HARD_SEEK_COOLDOWN_MS = 3_000L
    const val PARTY_MAX_CLOCK_ADVANCE_MS = 10_000L

    const val PARTY_HOST_ADAPTIVE_POLL_MS = 250L
    const val PARTY_HOST_PAUSED_POLL_MS = 2_000L
    const val PARTY_HOST_PLAYING_SYNC_INTERVAL_MS = 2_500L
    const val PARTY_HOST_PAUSED_SYNC_INTERVAL_MS = 5_000L
    const val PARTY_SEEK_DRIFT_THRESHOLD_MS = 800L

    const val SYNC_TOLERANCE_MS = 20L
    const val MICRO_STRETCH_BOUND_MS = 250L
    const val HARD_SEEK_BOUND_MS = 1_200L
    const val KP_STRETCH = 0.00008f

    const val SPEED_SLOWDOWN = 0.97f
    const val SPEED_SPEEDUP = 1.03f
    const val SPEED_NORMAL = 1.00f

    /**
     * Continuous time-stretching rate adjustment.
     * Keeps drift correction within imperceptible ±1.5% (micro-stretch) for drifts <= 250ms,
     * and moderate ±4.0% for drifts <= 1200ms without pitch-glitching or discrete stepping.
     */
    fun calculateContinuousSpeed(driftMs: Long): Float {
        val absDrift = kotlin.math.abs(driftMs)
        return when {
            absDrift <= SYNC_TOLERANCE_MS -> SPEED_NORMAL
            absDrift <= MICRO_STRETCH_BOUND_MS -> {
                val rateAdjustment = (driftMs * KP_STRETCH).coerceIn(-0.015f, 0.015f)
                (1.0f - rateAdjustment).coerceIn(0.985f, 1.015f)
            }
            absDrift <= HARD_SEEK_BOUND_MS -> {
                val rateAdjustment = (driftMs * (KP_STRETCH * 2.5f)).coerceIn(-0.04f, 0.04f)
                (1.0f - rateAdjustment).coerceIn(0.96f, 1.04f)
            }
            else -> {
                if (driftMs < 0) SPEED_SPEEDUP else SPEED_SLOWDOWN
            }
        }
    }

    /**
     * Calculates the exact target playback position in ms for a party wire state.
     * Takes into account host clock drift, elapsed playing time and duration bounds.
     */
    fun calculateTargetPositionMs(
        wire: PartyWireState,
        serverClockOffsetMs: Long?,
        clientNowMs: Long = System.currentTimeMillis()
    ): Long {
        val baseMs = wire.positionMs.takeIf { it > 0L }
            ?: (wire.positionSeconds.coerceAtLeast(0) * 1000L)

        val elapsedMs = if (wire.isPlaying && wire.playbackUpdatedAtMs > 0L) {
            val estimatedServerNowMs = serverClockOffsetMs?.let { offset ->
                clientNowMs - offset
            } ?: clientNowMs
            (estimatedServerNowMs - wire.playbackUpdatedAtMs)
                .coerceIn(0L, PARTY_MAX_CLOCK_ADVANCE_MS)
        } else {
            0L
        }

        val durationMs = wire.queue
            .firstOrNull { it.queueItemId == wire.currentQueueItemId }
            ?.track
            ?.durationSeconds
            ?.takeIf { it > 0 }
            ?.times(1000L)

        return (baseMs + elapsedMs).let { target ->
            if (durationMs != null) target.coerceIn(0L, durationMs) else target.coerceAtLeast(0L)
        }
    }

    /**
     * Calculates updated server clock offset sample.
     * Keeps lowest latency offset sample to minimize network jitter.
     */
    fun computeUpdatedServerOffset(
        currentOffset: Long?,
        serverSentAtMs: Long,
        clientNowMs: Long = System.currentTimeMillis()
    ): Long? {
        if (serverSentAtMs <= 0L) return currentOffset
        val sampleOffsetMs = clientNowMs - serverSentAtMs
        return if (currentOffset == null || sampleOffsetMs < currentOffset) {
            sampleOffsetMs
        } else {
            currentOffset
        }
    }

    /**
     * Determines whether the host needs to transmit a new sync message based on:
     * - State changes (playing vs paused, track/queueItemId change)
     * - User seekbar scrub (position deviated from steady playback)
     * - Periodic heartbeat interval expiration (2.5s while playing, 5s while paused)
     */
    fun shouldTransmitHostSync(
        nowElapsedMs: Long,
        lastSyncSentElapsedMs: Long,
        currentPlaying: Boolean,
        lastSyncedPlaying: Boolean?,
        currentQueueItemId: String?,
        lastSyncedQueueItemId: String?,
        currentPositionMs: Long,
        lastSyncedPositionMs: Long,
    ): Boolean {
        if (lastSyncedPlaying == null) return true // First sync always transmits

        // State change: Play <-> Pause or Track changed
        if (currentPlaying != lastSyncedPlaying || currentQueueItemId != lastSyncedQueueItemId) {
            return true
        }

        // Seek detection: has the position deviated significantly from linear progression?
        val timeSinceLastSyncMs = nowElapsedMs - lastSyncSentElapsedMs
        val expectedPos = if (lastSyncedPlaying && lastSyncSentElapsedMs > 0L) {
            lastSyncedPositionMs + timeSinceLastSyncMs
        } else {
            lastSyncedPositionMs
        }

        val seekDetected = kotlin.math.abs(currentPositionMs - expectedPos) > PARTY_SEEK_DRIFT_THRESHOLD_MS
        if (seekDetected) return true

        // Heartbeat interval check
        val maxIntervalMs = if (currentPlaying) PARTY_HOST_PLAYING_SYNC_INTERVAL_MS else PARTY_HOST_PAUSED_SYNC_INTERVAL_MS
        return timeSinceLastSyncMs >= maxIntervalMs
    }

    /**
     * Determines the optimal playback speed or hard seek action for smooth sync.
     * When [useContinuousSpeed] is true, applies proportional micro-stretching and clickless bound.
     */
    fun determineSyncAction(
        currentPositionMs: Long,
        targetPositionMs: Long,
        nowElapsedMs: Long,
        lastHardSeekElapsedMs: Long,
        useContinuousSpeed: Boolean = false
    ): SyncAction {
        val driftMs = currentPositionMs - targetPositionMs // positive = ahead, negative = behind
        val absDrift = kotlin.math.abs(driftMs)

        val hardSeekThreshold = if (useContinuousSpeed) HARD_SEEK_BOUND_MS else PARTY_HARD_SEEK_THRESHOLD_MS
        val cooldownPassed = (nowElapsedMs - lastHardSeekElapsedMs) > PARTY_HARD_SEEK_COOLDOWN_MS

        return when {
            absDrift > hardSeekThreshold && cooldownPassed -> {
                SyncAction.HardSeek(targetPositionMs)
            }
            useContinuousSpeed -> {
                val speed = calculateContinuousSpeed(driftMs)
                SyncAction.AdjustSpeed(speed)
            }
            absDrift > PARTY_DRIFT_COMPENSATION_THRESHOLD_MS -> {
                if (driftMs < 0) {
                    SyncAction.AdjustSpeed(SPEED_SPEEDUP)
                } else {
                    SyncAction.AdjustSpeed(SPEED_SLOWDOWN)
                }
            }
            else -> {
                SyncAction.AdjustSpeed(SPEED_NORMAL)
            }
        }
    }

    sealed interface SyncAction {
        data class HardSeek(val targetPositionMs: Long) : SyncAction
        data class AdjustSpeed(val speed: Float) : SyncAction
    }
}
