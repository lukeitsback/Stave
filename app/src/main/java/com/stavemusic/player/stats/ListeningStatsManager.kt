package com.stavemusic.player.stats

import android.content.Context
import android.content.SharedPreferences
import com.stavemusic.player.account.AuthManager
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.DailyListeningStat
import com.stavemusic.player.model.ListeningStatsSnapshot
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.TrackListeningStat
import com.stavemusic.player.network.NetworkClient
import com.stavemusic.player.network.PlayerEventItem
import com.stavemusic.player.util.appGson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Accumulates listening time and play counts per track/day. The 500ms playback tick feeds
 * [onPlaybackTick]; player listeners drive [onPlaybackStarted]/[onPlaybackPaused] and track
 * transitions reset the active track so time is never credited across songs.
 */
class ListeningStatsManager(
    private val scope: CoroutineScope,
    private val context: Context? = null,
    private val prefsProvider: () -> SharedPreferences? = { null },
    private val currentTrack: () -> Track?,
    private val isPlaying: () -> Boolean,
    private val onTrackStarted: (Track) -> Unit,
    private val onStatsUpdated: (() -> Unit)? = null,
) {
    private val _state = MutableStateFlow(ListeningStatsSnapshot())
    val state: StateFlow<ListeningStatsSnapshot> = _state.asStateFlow()

    private val isolatedPrefs: SharedPreferences? by lazy {
        val ctx = context?.applicationContext
            ?: runCatching { com.stavemusic.player.StaveApp.instance }.getOrNull()
        ctx?.getSharedPreferences(ISOLATED_PREFS_NAME, Context.MODE_PRIVATE) ?: prefsProvider()
    }

    private var activeTrackId: String? = null
    private var pendingSeconds = 0L
    private var trackRealListeningSeconds = 0L
    private var hasCountedPlayForTrack = false
    private var lastTickAt = 0L
    private var lastPersistAt = 0L
    private val pendingBatchEvents = mutableListOf<PlayerEventItem>()
    private val eventsLock = Any()

    /**
     * Scope account corrente. Le statistiche sono persistite sotto una chiave namespaced
     * (`<userId>_listening_stats_v1`): impedisce che il Wrapped di un profilo si fonda
     * con quello di un altro al cambio account (nessun leakage cross-account).
     */
    @Volatile
    private var userScope: String? = null

    private fun prefsKey(): String =
        userScope?.takeIf { it.isNotBlank() }?.let { "${it}_$PREFS_KEY" } ?: PREFS_KEY

    /**
     * Imposta lo scope account: salva lo snapshot corrente nel vecchio namespace, azzera
     * lo stato in memoria e carica lo snapshot del nuovo account (vuoto se mai ascoltato).
     */
    fun setUserScope(userId: String?) {
        val normalized = userId?.takeIf { it.isNotBlank() }
        if (normalized == userScope) return
        persist() // cattura chiave + json del vecchio scope prima del cambio
        userScope = normalized
        resetInMemory()
        loadFromStorage()
    }

    /** Azzera le statistiche in memoria e cancella la persistenza dello scope corrente. */
    fun reset() {
        val key = prefsKey()
        resetInMemory()
        scope.launch(Dispatchers.IO) {
            isolatedPrefs?.edit()?.remove(key)?.apply()
            lastPersistAt = 0L
        }
    }

    private fun resetInMemory() {
        _state.value = ListeningStatsSnapshot()
        activeTrackId = null
        pendingSeconds = 0L
        trackRealListeningSeconds = 0L
        hasCountedPlayForTrack = false
        lastTickAt = 0L
        synchronized(eventsLock) { pendingBatchEvents.clear() }
    }

    fun loadFromStorage() {
        val scopedKey = prefsKey()
        var json = isolatedPrefs?.getString(scopedKey, null)
        // Migrazione una-tantum delle statistiche globali legacy verso il namespace del
        // primo account autenticato, per non perdere lo storico pre-esistente.
        if (json.isNullOrBlank() && scopedKey != PREFS_KEY) {
            val legacyGlobal = isolatedPrefs?.getString(PREFS_KEY, null)
            if (!legacyGlobal.isNullOrBlank()) {
                json = legacyGlobal
                isolatedPrefs?.edit()?.putString(scopedKey, legacyGlobal)?.apply()
                isolatedPrefs?.edit()?.remove(PREFS_KEY)?.apply()
            }
        }
        // Se non ancora presente nel file isolato, migra dai vecchi prefs per liberare QueuedWork ed evitare ANR
        if (json.isNullOrBlank()) {
            val legacyPrefs = prefsProvider()
            val legacyJson = legacyPrefs?.getString(PREFS_KEY, null)
            if (!legacyJson.isNullOrBlank()) {
                json = legacyJson
                isolatedPrefs?.edit()?.putString(scopedKey, legacyJson)?.apply()
                legacyPrefs.edit().remove(PREFS_KEY).apply()
                AppDiagnostics.log("stats", "Migrazione statistiche su $ISOLATED_PREFS_NAME completata con successo")
            }
        }
        if (json.isNullOrBlank()) return
        runCatching {
            appGson.fromJson(json, ListeningStatsSnapshot::class.java)
        }.onSuccess { snapshot ->
            if (snapshot != null) _state.value = snapshot
        }.onFailure { AppDiagnostics.log("stats", "Ripristino statistiche fallito", it) }
    }

    /** Applies a backup-restored snapshot and persists it immediately. */
    fun restore(snapshot: ListeningStatsSnapshot) {
        _state.value = snapshot
        persist()
        onStatsUpdated?.invoke()
    }

    /**
     * Fonde lo snapshot locale con le statistiche provenienti dal cloud.
     *
     * Trade-off dell'algoritmo max():
     * L'approccio max(cloud, local) garantisce idempotenza totale ed evita moltiplicazioni esponenziali
     * o corruzione dei contatori ad ogni ciclo di sync. Se l'utente ascolta tracce su più
     * dispositivi contemporaneamente offline, il massimo funge da lower-bound conservativo
     * evitando la complessità architetturale e il footprint di memoria dei vettori di clock (CRDT).
     *
     * Garantisce rigorosa consistenza matematica tra i totali globali e la somma delle singole tracce e giorni.
     */
    fun mergeWith(incoming: ListeningStatsSnapshot) {
        _state.update { current ->
            // 1. Merge tracce
            val allTrackIds = current.tracks.keys + incoming.tracks.keys
            val mergedTracks = HashMap<String, TrackListeningStat>(allTrackIds.size)
            for (id in allTrackIds) {
                val c = current.tracks[id]
                val i = incoming.tracks[id]
                val baseTrack = c?.track ?: i?.track ?: Track(id = id)
                mergedTracks[id] = TrackListeningStat(
                    track = baseTrack,
                    playCount = maxOf(c?.playCount ?: 0, i?.playCount ?: 0),
                    listenedSeconds = maxOf(c?.listenedSeconds ?: 0L, i?.listenedSeconds ?: 0L),
                    lastPlayedAt = maxOf(c?.lastPlayedAt ?: 0L, i?.lastPlayedAt ?: 0L)
                )
            }

            // 2. Merge giorni
            val allDays = current.days.keys + incoming.days.keys
            val mergedDays = HashMap<String, DailyListeningStat>(allDays.size)
            for (d in allDays) {
                val c = current.days[d]
                val i = incoming.days[d]
                mergedDays[d] = DailyListeningStat(
                    day = d,
                    listenedSeconds = maxOf(c?.listenedSeconds ?: 0L, i?.listenedSeconds ?: 0L),
                    playCount = maxOf(c?.playCount ?: 0, i?.playCount ?: 0)
                )
            }

            // 3. Consistenza totali e somme
            val sumTrackPlays = mergedTracks.values.sumOf { it.playCount }
            val sumDayPlays = mergedDays.values.sumOf { it.playCount }
            val mergedTotalPlays = maxOf(
                current.totalPlays,
                incoming.totalPlays,
                sumTrackPlays,
                sumDayPlays
            )

            val sumTrackSeconds = mergedTracks.values.sumOf { it.listenedSeconds }
            val sumDaySeconds = mergedDays.values.sumOf { it.listenedSeconds }
            val mergedTotalSeconds = maxOf(
                current.totalListeningSeconds,
                incoming.totalListeningSeconds,
                sumTrackSeconds,
                sumDaySeconds
            )

            ListeningStatsSnapshot(
                totalListeningSeconds = mergedTotalSeconds,
                totalPlays = mergedTotalPlays,
                tracks = mergedTracks,
                days = mergedDays
            )
        }
        persist()
    }

    fun onPlaybackStarted() {
        lastTickAt = android.os.SystemClock.elapsedRealtime()
        recordCurrentTrackStarted()
    }

    fun onPlaybackPaused() {
        currentTrack()?.let { track ->
            synchronized(eventsLock) {
                pendingBatchEvents.add(
                    PlayerEventItem(
                        event_type = "pause",
                        track_id = track.id,
                        position_ms = pendingSeconds * 1000L,
                        ms_played = pendingSeconds * 1000L,
                        reason = "user_pause"
                    )
                )
            }
        }
        flush(forcePersist = true)
        lastTickAt = 0L
        onStatsUpdated?.invoke()
    }

    /** Stops crediting further time to the track that just ended. */
    fun onTrackChanged() {
        currentTrack()?.let { track ->
            if (!hasCountedPlayForTrack && trackRealListeningSeconds >= 10L) {
                hasCountedPlayForTrack = true
                markQualifiedPlay(track)
            }
            synchronized(eventsLock) {
                pendingBatchEvents.add(
                    PlayerEventItem(
                        event_type = "complete",
                        track_id = track.id,
                        position_ms = pendingSeconds * 1000L,
                        ms_played = pendingSeconds * 1000L,
                        reason = "track_transition"
                    )
                )
            }
        }
        activeTrackId = null
        trackRealListeningSeconds = 0L
        hasCountedPlayForTrack = false
        onStatsUpdated?.invoke()
    }

    fun onPlaybackTick() {
        if (!isPlaying()) {
            lastTickAt = 0L
            return
        }
        if (activeTrackId == null) recordCurrentTrackStarted()
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastTickAt == 0L) {
            lastTickAt = now
            return
        }
        val elapsedSeconds = (now - lastTickAt) / 1_000L
        if (elapsedSeconds <= 0L) return
        pendingSeconds += elapsedSeconds
        trackRealListeningSeconds += elapsedSeconds
        lastTickAt += elapsedSeconds * 1_000L

        // Standard 30s cumulativi effettivi di riproduzione (immune a seek)
        if (!hasCountedPlayForTrack) {
            val track = currentTrack()
            val durationSec = track?.durationSeconds ?: 0
            val threshold = if (durationSec in 1..29) (durationSec / 2L).coerceAtLeast(5L) else 30L
            if (trackRealListeningSeconds >= threshold && track != null) {
                hasCountedPlayForTrack = true
                markQualifiedPlay(track)
            }
        }

        if (pendingSeconds >= 5L) flush(forcePersist = false)
    }

    fun recordCurrentTrackStarted() {
        val track = currentTrack() ?: return
        if (track.id.isBlank() || activeTrackId == track.id) return
        activeTrackId = track.id
        onTrackStarted(track)
        pendingSeconds = 0L
        trackRealListeningSeconds = 0L
        hasCountedPlayForTrack = false
        lastTickAt = android.os.SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()

        // Registra il brano come ultimo ascoltato SENZA incrementare prematuramente playCount o totalPlays
        _state.update { stats ->
            val previousTrack = stats.tracks[track.id] ?: TrackListeningStat(track = track)
            stats.copy(
                tracks = stats.tracks + (track.id to previousTrack.copy(
                    track = track,
                    lastPlayedAt = now,
                ))
            )
        }
        synchronized(eventsLock) {
            pendingBatchEvents.add(
                PlayerEventItem(
                    event_type = "play",
                    track_id = track.id,
                    tier = null,
                    position_ms = 0L,
                    ms_played = 0L,
                    reason = "track_start"
                )
            )
        }
        persist()
    }

    private fun markQualifiedPlay(track: Track) {
        val now = System.currentTimeMillis()
        val day = currentDay()
        _state.update { stats ->
            val previousTrack = stats.tracks[track.id] ?: TrackListeningStat(track = track)
            val previousDay = stats.days[day] ?: DailyListeningStat(day = day)
            stats.copy(
                totalPlays = stats.totalPlays + 1,
                tracks = stats.tracks + (track.id to previousTrack.copy(
                    track = track,
                    playCount = previousTrack.playCount + 1,
                    lastPlayedAt = now,
                )),
                days = stats.days + (day to previousDay.copy(playCount = previousDay.playCount + 1)),
            )
        }
        AppDiagnostics.log("stats", "Riproduzione qualificata registrata per ${track.title} (${trackRealListeningSeconds}s)")
        persist()
        onStatsUpdated?.invoke()
    }

    fun flush(forcePersist: Boolean) {
        val seconds = pendingSeconds
        val trackId = activeTrackId
        if (seconds > 0L && !trackId.isNullOrBlank()) {
            val day = currentDay()
            val track = currentTrack()
            _state.update { stats ->
                val previousTrack = stats.tracks[trackId]
                    ?: TrackListeningStat(track = track ?: Track(id = trackId))
                val previousDay = stats.days[day] ?: DailyListeningStat(day = day)
                stats.copy(
                    totalListeningSeconds = stats.totalListeningSeconds + seconds,
                    tracks = stats.tracks + (trackId to previousTrack.copy(
                        listenedSeconds = previousTrack.listenedSeconds + seconds,
                    )),
                    days = stats.days + (day to previousDay.copy(
                        listenedSeconds = previousDay.listenedSeconds + seconds,
                    )),
                )
            }
            pendingSeconds = 0L
        }

        // Invia batch di eventi al server in background
        val eventsToSend = synchronized(eventsLock) {
            if (pendingBatchEvents.isNotEmpty()) {
                val list = ArrayList(pendingBatchEvents)
                pendingBatchEvents.clear()
                list
            } else null
        }
        if (eventsToSend != null) {
            scope.launch(Dispatchers.IO) {
                val token = AuthManager.authToken.value
                NetworkClient.sendBatchPlayerEvents(eventsToSend, bearerToken = token)
            }
        }

        val shouldPersist = forcePersist ||
            android.os.SystemClock.elapsedRealtime() - lastPersistAt >= PERSIST_INTERVAL_MS
        if (shouldPersist) persist()
    }

    private fun persist() {
        // Cattura chiave e json in modo sincrono: se lo scope cambia subito dopo, la scrittura
        // resta comunque destinata al namespace del vecchio account.
        val key = prefsKey()
        val json = appGson.toJson(_state.value)
        scope.launch(Dispatchers.IO) {
            isolatedPrefs?.edit()
                ?.putString(key, json)
                ?.apply()
            lastPersistAt = android.os.SystemClock.elapsedRealtime()
        }
    }

    private fun currentDay(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(System.currentTimeMillis())

    private companion object {
        const val ISOLATED_PREFS_NAME = "sonora_stats_cache"
        const val PREFS_KEY = "listening_stats_v1"
        const val PERSIST_INTERVAL_MS = 30_000L
    }
}
