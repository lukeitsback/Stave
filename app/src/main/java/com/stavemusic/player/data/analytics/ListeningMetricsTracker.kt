package com.stavemusic.player.data.analytics

import android.content.Context
import androidx.room.withTransaction
import com.stavemusic.player.data.StaveDatabase
import com.stavemusic.player.data.dao.ListeningDao
import com.stavemusic.player.data.entities.ArtistAffinityEntity
import com.stavemusic.player.data.entities.ListeningEventEntity
import com.stavemusic.player.data.entities.TrackAffinityEntity
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Motore di tracciamento e calcolo analitico del comportamento d'ascolto dell'utente.
 * Calcola l'affinity score per singoli brani e artisti per alimentare il Recommendation Engine.
 */
class ListeningMetricsTracker(
    private val listeningDao: ListeningDao,
    private val scope: CoroutineScope = CoroutineScope(
        kotlinx.coroutines.SupervisorJob() +
            com.stavemusic.player.core.dispatchers.StaveDispatchers.Database +
            kotlinx.coroutines.CoroutineExceptionHandler { _, error ->
                AppDiagnostics.log("analytics", "Errore asincrono non gestito in ListeningMetricsTracker: ${error.message}", error)
            }
    ),
    private val database: StaveDatabase? = null
) {

    private val affinityMutex = Mutex()

    companion object {
        const val WEIGHT_SKIP = -0.5f
        const val WEIGHT_PARTIAL = 0.3f
        const val WEIGHT_COMPLETE = 1.0f
        const val WEIGHT_REPLAY = 1.5f

        const val SKIP_THRESHOLD_MS = 30_000L
        const val COMPLETE_THRESHOLD_RATIO = 0.8f
        const val REPLAY_WINDOW_MS = 24 * 60 * 60 * 1000L // 24 ore
        const val EVENT_RETENTION_MS = 90L * 24 * 60 * 60 * 1000L
        const val EVENT_PURGE_INTERVAL_MS = 6L * 60 * 60 * 1000L

        @Volatile
        private var instance: ListeningMetricsTracker? = null

        fun getInstance(context: Context): ListeningMetricsTracker = instance ?: synchronized(this) {
            instance ?: run {
                val db = StaveDatabase.getActiveDatabase(context.applicationContext)
                ListeningMetricsTracker(
                    listeningDao = db.listeningDao(),
                    database = db
                ).also { instance = it }
            }
        }

        @Synchronized
        fun reset() {
            val previous = instance
            instance = null
            previous?.shutdown()
        }

        internal fun setInstanceForTesting(tracker: ListeningMetricsTracker?) {
            synchronized(this) {
                instance = tracker
            }
        }
    }

    fun shutdown() {
        scope.cancel()
    }

    /**
     * Invocato all'avvio della riproduzione di un brano.
     */
    fun onPlaybackStart(track: Track, context: String = "unknown") {
        if (track.id.isBlank()) return
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val existing = listeningDao.getTrackAffinity(track.id)
                val isReplay = existing != null && (now - existing.lastPlayedAt) < REPLAY_WINDOW_MS && existing.lastPlayedAt > 0

                val eventType = if (isReplay) "REPLAY" else "PLAY"
                listeningDao.insertEvent(
                    ListeningEventEntity(
                        trackId = track.id,
                        artistId = track.artist.lowercase().trim(),
                        albumId = track.album.lowercase().trim(),
                        eventType = eventType,
                        timestamp = now,
                        playbackPositionMs = 0L,
                        trackDurationMs = (track.durationSeconds * 1000L),
                        context = context
                    )
                )

                val scoreDelta = if (isReplay) WEIGHT_REPLAY else 0.1f
                updateAffinity(track, scoreDelta, isPlay = true, isSkip = false, isComplete = false, timestamp = now)
                AppDiagnostics.log("analytics", "Playback start [$eventType]: ${track.title} by ${track.artist} (delta: +$scoreDelta)")
            } catch (e: Exception) {
                AppDiagnostics.log("analytics", "Errore onPlaybackStart", e)
            }
        }
    }

    /**
     * Invocato al termine, cambio traccia o skip del brano.
     */
    fun onPlaybackEnd(track: Track, positionMs: Long, durationMs: Long, context: String = "unknown") {
        if (track.id.isBlank() || durationMs <= 0L) return
        maybePurgeEvents()
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val ratio = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)

                val (eventType, scoreDelta, isSkip, isComplete) = when {
                    positionMs < SKIP_THRESHOLD_MS || ratio < 0.2f -> {
                        Quadruple("SKIP", WEIGHT_SKIP, true, false)
                    }
                    ratio >= COMPLETE_THRESHOLD_RATIO -> {
                        Quadruple("COMPLETE", WEIGHT_COMPLETE, false, true)
                    }
                    else -> {
                        Quadruple("PARTIAL", WEIGHT_PARTIAL, false, false)
                    }
                }

                listeningDao.insertEvent(
                    ListeningEventEntity(
                        trackId = track.id,
                        artistId = track.artist.lowercase().trim(),
                        albumId = track.album.lowercase().trim(),
                        eventType = eventType,
                        timestamp = now,
                        playbackPositionMs = positionMs,
                        trackDurationMs = durationMs,
                        context = context
                    )
                )

                updateAffinity(track, scoreDelta, isPlay = false, isSkip = isSkip, isComplete = isComplete, timestamp = now)
                AppDiagnostics.log("analytics", "Playback end [$eventType]: ${track.title} (${(ratio * 100).toInt()}%, delta: $scoreDelta)")
            } catch (e: Exception) {
                AppDiagnostics.log("analytics", "Errore onPlaybackEnd", e)
            }
        }
    }

    /**
     * Registra l'utilizzo di feature premium e UX avanzate (Spatial Audio, Crossfade, Haptic, Gestures, Two-Pane).
     */
    fun onFeatureUsed(feature: String, context: Map<String, String> = emptyMap()) {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val contextStr = if (context.isNotEmpty()) context.entries.joinToString(",") { "${it.key}=${it.value}" } else "none"
                listeningDao.insertEvent(
                    ListeningEventEntity(
                        trackId = "feature_$feature",
                        artistId = "system",
                        albumId = "telemetry",
                        eventType = "FEATURE_USED",
                        timestamp = now,
                        playbackPositionMs = 0L,
                        trackDurationMs = 0L,
                        context = "$feature:$contextStr"
                    )
                )
                AppDiagnostics.log("analytics", "Feature used: $feature ($contextStr)")
            } catch (e: Exception) {
                AppDiagnostics.log("analytics", "Errore onFeatureUsed ($feature)", e)
            }
        }
    }

    private suspend fun updateAffinity(
        track: Track,
        scoreDelta: Float,
        isPlay: Boolean,
        isSkip: Boolean,
        isComplete: Boolean,
        timestamp: Long
    ) {
        affinityMutex.withLock {
            val applyUpdate: suspend () -> Unit = {
                val artistKey = track.artist.lowercase().trim()
                val albumKey = track.album.lowercase().trim()

                // 1. Aggiorna TrackAffinity
                val currentTrack = listeningDao.getTrackAffinity(track.id)
                val trackScore = ((currentTrack?.score ?: 0f) + scoreDelta).coerceIn(-10f, 10f)
                listeningDao.upsertTrackAffinity(
                    TrackAffinityEntity(
                        trackId = track.id,
                        artistId = artistKey,
                        albumId = albumKey,
                        score = trackScore,
                        playCount = (currentTrack?.playCount ?: 0) + (if (isPlay) 1 else 0),
                        skipCount = (currentTrack?.skipCount ?: 0) + (if (isSkip) 1 else 0),
                        completionCount = (currentTrack?.completionCount ?: 0) + (if (isComplete) 1 else 0),
                        lastPlayedAt = timestamp,
                        updatedAt = timestamp
                    )
                )

                // 2. Aggiorna ArtistAffinity
                if (artistKey.isNotBlank()) {
                    val currentArtist = listeningDao.getArtistAffinity(artistKey)
                    val artistScore = ((currentArtist?.score ?: 0f) + scoreDelta).coerceIn(-10f, 10f)
                    listeningDao.upsertArtistAffinity(
                        ArtistAffinityEntity(
                            artistId = artistKey,
                            artistName = track.artist.trim(),
                            score = artistScore,
                            playCount = (currentArtist?.playCount ?: 0) + (if (isPlay) 1 else 0),
                            skipCount = (currentArtist?.skipCount ?: 0) + (if (isSkip) 1 else 0),
                            lastPlayedAt = timestamp,
                            updatedAt = timestamp
                        )
                    )
                }
            }

            val db = database
            if (db != null) {
                db.withTransaction { applyUpdate() }
            } else {
                applyUpdate()
            }
        }
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    @Volatile
    private var lastEventPurgeAtMs = 0L

    /**
     * Retention eventi: esegue al massimo una volta ogni 6 ore una purge a blocchi degli eventi
     * più vecchi di 90 giorni, per impedire la crescita illimitata di `listening_events`.
     */
    private fun maybePurgeEvents() {
        val now = System.currentTimeMillis()
        if (now - lastEventPurgeAtMs < EVENT_PURGE_INTERVAL_MS) return
        lastEventPurgeAtMs = now
        scope.launch {
            try {
                val cutoff = now - EVENT_RETENTION_MS
                var removed: Int
                do {
                    removed = listeningDao.purgeEventsBeforeChunk(cutoff)
                } while (removed >= 250)
            } catch (e: Exception) {
                AppDiagnostics.log("analytics", "Errore purge listening_events", e)
            }
        }
    }
}
