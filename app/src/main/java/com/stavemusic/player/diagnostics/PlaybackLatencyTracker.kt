package com.stavemusic.player.diagnostics

import android.os.SystemClock
import android.util.Log

/**
 * High-precision 6-stage latency tracker for Sonora zero-delay audio playback (Rev. 5).
 * Measures the critical path from user interaction to first audible frame:
 * - T0: User tap / ACTION_DOWN
 * - T1: ViewModel playTrack() invoked
 * - T2: CacheDataSource open / URL resolved
 * - T3: Decoder MediaCodec configured / Player prepared
 * - T4: First decoded PCM buffer / STATE_READY
 * - T5: First audible audio rendered by AudioTrack (isPlaying == true)
 */
object PlaybackLatencyTracker {
    private const val TAG = "PlaybackLatency"

    @Volatile private var t0Tap: Long = 0L
    @Volatile private var t1VmMethod: Long = 0L
    @Volatile private var t2CacheOpen: Long = 0L
    @Volatile private var t3Decoder: Long = 0L
    @Volatile private var t4BufferReady: Long = 0L
    @Volatile private var currentTrackTitle: String = ""
    @Volatile private var isTracking: Boolean = false
    @Volatile private var wasUrlCached: Boolean = false
    @Volatile private var wasFirstChunkCached: Boolean = false

    @Volatile private var prefetchHitsCount = 0
    @Volatile private var prefetchMissCount = 0

    fun onUserTapPlay(trackTitle: String) {
        val now = SystemClock.elapsedRealtime()
        t0Tap = now
        t1VmMethod = 0L
        t2CacheOpen = 0L
        t3Decoder = 0L
        t4BufferReady = 0L
        currentTrackTitle = trackTitle
        isTracking = true
        wasUrlCached = false
        wasFirstChunkCached = false
        Log.i(TAG, "⏱️ [T0] Tap utente (ACTION_DOWN) su: \"$trackTitle\" (t0=$now)")
    }

    fun onViewModelPlayTrackInvoked() {
        if (!isTracking || t0Tap == 0L) return
        val now = SystemClock.elapsedRealtime()
        t1VmMethod = now
        val delta = now - t0Tap
        Log.i(TAG, "⏱️ [T1] MusicViewModel.playTrack() invocato in ${delta}ms")
    }

    fun onUrlResolved(fromCache: Boolean, isFirstChunkCached: Boolean = fromCache, sourceName: String = "network") {
        if (fromCache) prefetchHitsCount++ else prefetchMissCount++
        val total = prefetchHitsCount + prefetchMissCount
        val hitPct = if (total > 0) (prefetchHitsCount * 100 / total) else 0

        if (!isTracking || t0Tap == 0L) return
        val now = SystemClock.elapsedRealtime()
        t2CacheOpen = now
        wasUrlCached = fromCache
        wasFirstChunkCached = isFirstChunkCached
        val delta = now - (if (t1VmMethod > 0L) t1VmMethod else t0Tap)
        Log.i(TAG, "⏱️ [T2] Sorgente/URL aperto in ${delta}ms (urlCached=$fromCache, firstChunkCached=$isFirstChunkCached, source=$sourceName, hitRate=${hitPct}% [$prefetchHitsCount/$total])")
    }

    fun onPlayerPrepared() {
        if (!isTracking || t0Tap == 0L) return
        val now = SystemClock.elapsedRealtime()
        t3Decoder = now
        val delta = now - (if (t2CacheOpen > 0L) t2CacheOpen else t0Tap)
        Log.i(TAG, "⏱️ [T3] MediaCodec/Player.prepare() in ${delta}ms")
    }

    fun onPlaybackStateReady() {
        if (!isTracking || t0Tap == 0L) return
        val now = SystemClock.elapsedRealtime()
        t4BufferReady = now
        val delta = now - (if (t3Decoder > 0L) t3Decoder else t0Tap)
        Log.i(TAG, "⏱️ [T4] ExoPlayer STATE_READY (primo buffer PCM decodificato) in ${delta}ms")
    }

    fun onFirstAudioPlaying() {
        if (!isTracking || t0Tap == 0L) return
        val t5Playing = SystemClock.elapsedRealtime()
        val totalMs = t5Playing - t0Tap
        val deltaT1 = if (t1VmMethod > 0L) t1VmMethod - t0Tap else 0L
        val deltaT2 = if (t2CacheOpen > 0L) t2CacheOpen - (if (t1VmMethod > 0L) t1VmMethod else t0Tap) else 0L
        val deltaT3 = if (t3Decoder > 0L && t2CacheOpen > 0L) t3Decoder - t2CacheOpen else 0L
        val deltaT4 = if (t4BufferReady > 0L && t3Decoder > 0L) t4BufferReady - t3Decoder else 0L
        val deltaT5 = if (t4BufferReady > 0L) t5Playing - t4BufferReady else (t5Playing - (if (t3Decoder > 0L) t3Decoder else t0Tap)).coerceAtLeast(0L)

        val breakdown = buildString {
            appendLine("📊 [STAVE ZERO-DELAY LATENZA T0->T5] ${totalMs}ms per \"$currentTrackTitle\" (UrlCached=$wasUrlCached, FirstChunkCached=$wasFirstChunkCached)")
            appendLine("  ├─ T0->T1 (UI->VM Dispatch):        ${deltaT1}ms")
            appendLine("  ├─ T1->T2 (Cache/URL Open):         ${deltaT2}ms")
            appendLine("  ├─ T2->T3 (Decoder MediaCodec Init):${deltaT3}ms")
            appendLine("  ├─ T3->T4 (First PCM Buffer Ready): ${deltaT4}ms")
            appendLine("  └─ T4->T5 (DAC Audio Rendering):    ${deltaT5}ms")
            if (totalMs <= 70) {
                appendLine("  ✨ TARGET ZERO-DELAY RAGGIUNTO (<= 70ms)")
            }
        }

        Log.i(TAG, breakdown)
        AppDiagnostics.log("performance", breakdown)
        isTracking = false
        t0Tap = 0L
    }

    fun cancelTracking() {
        isTracking = false
        t0Tap = 0L
    }
}
