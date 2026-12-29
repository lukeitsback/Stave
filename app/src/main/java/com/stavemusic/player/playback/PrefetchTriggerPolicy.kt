package com.stavemusic.player.playback

/**
 * Policy single-fire che decide quando attivare il prefetch della traccia successiva
 * raggiunta la soglia di avanzamento playback (default 90% su brani > 10s).
 */
class PrefetchTriggerPolicy(
    val thresholdRatio: Float = 0.90f,
    val minDurationMs: Long = 10_000L,
) {
    @Volatile
    private var prefetchedTrackId: String? = null

    val lastPrefetchedTrackId: String?
        get() = prefetchedTrackId

    fun onTrackChanged() {
        prefetchedTrackId = null
    }

    fun shouldTriggerPrefetch(
        trackId: String?,
        currentPositionMs: Long,
        durationMs: Long,
    ): Boolean {
        if (trackId.isNullOrBlank()) return false
        if (durationMs <= minDurationMs || currentPositionMs <= 0L) return false
        val progressRatio = currentPositionMs.toFloat() / durationMs.toFloat()
        if (progressRatio >= thresholdRatio && prefetchedTrackId != trackId) {
            prefetchedTrackId = trackId
            return true
        }
        return false
    }
}
