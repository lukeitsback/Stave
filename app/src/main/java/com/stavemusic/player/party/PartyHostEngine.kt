package com.stavemusic.player.party

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.stavemusic.player.model.Track
import java.security.SecureRandom
import java.util.Base64

/**
 * Motore autoritativo puro Kotlin eseguito direttamente sul telefono dell'Host.
 * Gestisce partecipanti, coda condivisa, riproduzione, revisioni monotonic e
 * permessi zero-trust (allowGuestControls = false di default).
 *
 * Non effettua I/O e non contiene riferimenti ad Android: testabile deterministicamente su JVM.
 */
class PartyHostEngine(
    val roomCode: String = generateRoomCode(),
    val hostId: String,
    hostDisplayName: String,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val itemIdGenerator: () -> String = { generateItemId() }
) {
    private val participants = LinkedHashMap<String, PartyParticipant>()
    private val queue = mutableListOf<PartyQueueItem>()
    private var currentQueueItemId: String? = null
    private var isPlaying: Boolean = false
    private var positionMs: Long = 0L
    private var playbackUpdatedAtMs: Long = clockMs()
    private var allowGuestControls: Boolean = false
    private var revision: Int = 1

    init {
        val now = playbackUpdatedAtMs
        participants[hostId] = PartyParticipant(
            id = hostId,
            name = sanitizeDisplayName(hostDisplayName),
            isHost = true,
            joinedAt = now / 1000.0
        )
    }

    fun registerGuest(participantId: String, displayName: String): PartyWireState = synchronized(this) {
        val safeId = participantId.trim().take(MAX_PARTICIPANT_ID_LEN)
        if (safeId.isEmpty() || safeId == hostId) {
            return snapshotLocked()
        }
        val existing = participants[safeId]
        val joinedAt = existing?.joinedAt ?: (clockMs() / 1000.0)
        participants[safeId] = PartyParticipant(
            id = safeId,
            name = sanitizeDisplayName(displayName),
            isHost = false,
            joinedAt = joinedAt
        )
        revision++
        snapshotLocked()
    }

    fun removeParticipant(participantId: String): PartyWireState? = synchronized(this) {
        val safeId = participantId.trim()
        if (safeId.isEmpty() || safeId == hostId) return null
        val removed = participants.remove(safeId) ?: return null
        if (removed.isHost) return null
        revision++
        snapshotLocked()
    }

    fun handlePing(fromId: String, clientSendMs: Long): JsonObject {
        val t2 = clockMs()
        val t3 = clockMs()
        return JsonObject().apply {
            addProperty("toId", fromId)
            addProperty("hostId", hostId)
            addProperty("clientSendMs", clientSendMs)
            addProperty("serverRecvAtMs", t2)
            addProperty("serverSentAtMs", t3)
        }
    }

    fun handleCommand(fromId: String, action: String, payload: JsonObject): PartyWireState? = synchronized(this) {
        val participant = participants[fromId] ?: return null
        val isHost = (fromId == hostId && participant.isHost)
        val canControl = isHost || allowGuestControls
        val now = clockMs()
        var stateChanged = false

        when (action) {
            "add_track" -> {
                if (canControl && queue.size < MAX_QUEUE_SIZE) {
                    val track = sanitizeTrack(payload.get("track"))
                    if (track != null) {
                        val shouldStart = currentQueueItemId == null
                        val item = PartyQueueItem(
                            queueItemId = itemIdGenerator(),
                            track = track,
                            addedById = fromId,
                            addedByName = participant.name
                        )
                        queue.add(item)
                        if (shouldStart) {
                            currentQueueItemId = item.queueItemId
                            positionMs = 0L
                            playbackUpdatedAtMs = now
                            isPlaying = true
                        }
                        stateChanged = true
                    }
                }
            }

            "host_set_current" -> {
                if (isHost) {
                    val track = sanitizeTrack(payload.get("track"))
                    if (track != null) {
                        val item = findOrAppendTrackLocked(track, fromId, participant.name)
                        if (item != null) {
                            currentQueueItemId = item.queueItemId
                            positionMs = payload.getLongOrNull("positionMs")?.coerceAtLeast(0L) ?: 0L
                            isPlaying = payload.getStrictBooleanOrFalse("isPlaying")
                            playbackUpdatedAtMs = now
                            stateChanged = true
                        }
                    }
                }
            }

            "host_play_track", "play_track_now" -> {
                if (canControl) {
                    val track = sanitizeTrack(payload.get("track"))
                    if (track != null) {
                        val item = findOrAppendTrackLocked(track, fromId, participant.name)
                        if (item != null) {
                            currentQueueItemId = item.queueItemId
                            positionMs = 0L
                            isPlaying = true
                            playbackUpdatedAtMs = now
                            stateChanged = true
                        }
                    }
                }
            }

            "remove_track" -> {
                if (canControl) {
                    val itemId = payload.getStringOrEmpty("queueItemId")
                    val oldIndex = queue.indexOfFirst { it.queueItemId == itemId }
                    if (oldIndex >= 0) {
                        val wasCurrent = currentQueueItemId == itemId
                        queue.removeAt(oldIndex)
                        if (wasCurrent) {
                            val replacementIndex = minOf(oldIndex, queue.lastIndex)
                            currentQueueItemId = if (replacementIndex >= 0) queue[replacementIndex].queueItemId else null
                            positionMs = 0L
                            playbackUpdatedAtMs = now
                            isPlaying = currentQueueItemId != null
                        }
                        stateChanged = true
                    }
                }
            }

            "move_track" -> {
                if (canControl) {
                    val itemId = payload.getStringOrEmpty("queueItemId")
                    val targetId = payload.getStringOrEmpty("targetQueueItemId")
                    val placeAfter = payload.getStrictBooleanOrFalse("placeAfter")
                    val oldIndex = queue.indexOfFirst { it.queueItemId == itemId }
                    if (oldIndex >= 0) {
                        if (targetId.isNotEmpty()) {
                            val targetIndex = queue.indexOfFirst { it.queueItemId == targetId }
                            if (targetIndex >= 0 && targetIndex != oldIndex) {
                                val moved = queue.removeAt(oldIndex)
                                val destIndex = queue.indexOfFirst { it.queueItemId == targetId }
                                if (destIndex >= 0) {
                                    val insertAt = if (placeAfter) destIndex + 1 else destIndex
                                    queue.add(insertAt, moved)
                                    stateChanged = true
                                } else {
                                    queue.add(oldIndex, moved)
                                }
                            }
                        } else {
                            val requested = payload.getIntOrNull("toIndex") ?: oldIndex
                            val newIndex = requested.coerceIn(0, queue.lastIndex)
                            if (newIndex != oldIndex) {
                                val moved = queue.removeAt(oldIndex)
                                queue.add(newIndex, moved)
                                stateChanged = true
                            }
                        }
                    }
                }
            }

            "import_playlist", "add_tracks_batch" -> {
                if (canControl) {
                    val rawArray = payload.get("tracks")?.takeIf { it.isJsonArray }?.asJsonArray
                    var addedCount = 0
                    if (rawArray != null) {
                        val maxBatch = minOf(rawArray.size(), MAX_IMPORT_BATCH)
                        for (i in 0 until maxBatch) {
                            if (queue.size >= MAX_QUEUE_SIZE) break
                            val track = sanitizeTrack(rawArray.get(i))
                            if (track != null) {
                                queue.add(
                                    PartyQueueItem(
                                        queueItemId = itemIdGenerator(),
                                        track = track,
                                        addedById = fromId,
                                        addedByName = participant.name
                                    )
                                )
                                addedCount++
                            }
                        }
                    }
                    if (addedCount > 0) {
                        if (currentQueueItemId == null && queue.isNotEmpty()) {
                            currentQueueItemId = queue.first().queueItemId
                            positionMs = 0L
                            playbackUpdatedAtMs = now
                        }
                        stateChanged = true
                    }
                }
            }

            "play_track" -> {
                if (canControl) {
                    val itemId = payload.getStringOrEmpty("queueItemId")
                    if (queue.any { it.queueItemId == itemId }) {
                        currentQueueItemId = itemId
                        positionMs = 0L
                        playbackUpdatedAtMs = now
                        isPlaying = true
                        stateChanged = true
                    }
                }
            }

            "play_pause" -> {
                if (canControl) {
                    val explicitPosMs = resolveExplicitPositionMs(payload)
                    if (explicitPosMs != null) {
                        positionMs = explicitPosMs.coerceAtLeast(0L)
                    } else if (isPlaying) {
                        val elapsed = (now - playbackUpdatedAtMs).coerceAtLeast(0L)
                        positionMs += elapsed
                    }
                    val targetPlaying = payload.getStrictBooleanOrNull("isPlaying") ?: !isPlaying
                    isPlaying = if (currentQueueItemId == null || queue.isEmpty()) false else targetPlaying
                    playbackUpdatedAtMs = now
                    stateChanged = true
                }
            }

            "stop" -> {
                if (canControl) {
                    isPlaying = false
                    positionMs = 0L
                    playbackUpdatedAtMs = now
                    stateChanged = true
                }
            }

            "next", "previous" -> {
                if (canControl && queue.isNotEmpty()) {
                    val currentIndex = queue.indexOfFirst { it.queueItemId == currentQueueItemId }
                        .takeIf { it >= 0 } ?: 0
                    val delta = if (action == "next") 1 else -1
                    val newIndex = Math.floorMod(currentIndex + delta, queue.size)
                    currentQueueItemId = queue[newIndex].queueItemId
                    positionMs = 0L
                    playbackUpdatedAtMs = now
                    isPlaying = true
                    stateChanged = true
                }
            }

            "set_permissions", "host_control" -> {
                if (isHost) {
                    allowGuestControls = payload.getStrictBooleanOrFalse("allowGuestControls")
                    stateChanged = true
                }
            }

            "sync_playback" -> {
                if (canControl) {
                    val queueIdElement = payload.get("queueItemId")
                    if (queueIdElement != null && !queueIdElement.isJsonNull) {
                        val itemId = queueIdElement.asStringOrNull()?.trim().orEmpty()
                        if (itemId.isEmpty() || queue.any { it.queueItemId == itemId }) {
                            currentQueueItemId = itemId.ifEmpty { null }
                        }
                    }
                    isPlaying = payload.getStrictBooleanOrFalse("isPlaying")
                    val explicitPosMs = resolveExplicitPositionMs(payload)
                    if (explicitPosMs != null) {
                        positionMs = explicitPosMs.coerceAtLeast(0L)
                    }
                    val durationSec = payload.getIntOrNull("durationSeconds")
                    if (durationSec != null && durationSec > 0 && currentQueueItemId != null) {
                        val clampedDuration = durationSec.coerceIn(0, MAX_DURATION_SECONDS)
                        val idx = queue.indexOfFirst { it.queueItemId == currentQueueItemId }
                        if (idx >= 0 && queue[idx].track.durationSeconds != clampedDuration) {
                            val existing = queue[idx]
                            queue[idx] = existing.copy(track = existing.track.copy(durationSeconds = clampedDuration))
                        }
                    }
                    if (currentQueueItemId == null) {
                        isPlaying = false
                        positionMs = 0L
                    }
                    playbackUpdatedAtMs = now
                    stateChanged = true
                }
            }
        }

        if (stateChanged) {
            revision++
            snapshotLocked()
        } else {
            null
        }
    }

    fun syncHostPlayback(
        queueItemId: String?,
        isPlaying: Boolean,
        positionMs: Long,
        durationSeconds: Int? = null
    ): PartyWireState = synchronized(this) {
        val payload = JsonObject().apply {
            if (queueItemId != null) addProperty("queueItemId", queueItemId)
            addProperty("isPlaying", isPlaying)
            addProperty("positionMs", positionMs.coerceAtLeast(0L))
            if (durationSeconds != null && durationSeconds > 0) {
                addProperty("durationSeconds", durationSeconds)
            }
        }
        handleCommand(hostId, "sync_playback", payload) ?: snapshotLocked()
    }

    fun snapshot(): PartyWireState = synchronized(this) { snapshotLocked() }

    fun buildTerminatedPayload(reason: String = "L'host ha terminato la sessione Party."): JsonObject {
        return JsonObject().apply {
            addProperty("hostId", hostId)
            addProperty("reason", reason)
        }
    }

    private fun snapshotLocked(): PartyWireState {
        val sortedParticipants = participants.values.sortedWith(
            compareBy<PartyParticipant>({ !it.isHost }, { it.joinedAt })
        )
        return PartyWireState(
            type = "state",
            hostId = hostId,
            serverSentAtMs = clockMs(),
            roomCode = roomCode,
            participants = sortedParticipants,
            queue = queue.toList(),
            currentQueueItemId = currentQueueItemId,
            isPlaying = isPlaying,
            positionSeconds = (positionMs / 1000L).toInt(),
            positionMs = positionMs,
            playbackUpdatedAtMs = playbackUpdatedAtMs,
            allowGuestControls = allowGuestControls,
            revision = revision
        )
    }

    private fun findOrAppendTrackLocked(track: Track, addedById: String, addedByName: String): PartyQueueItem? {
        val existing = queue.firstOrNull { it.track.id == track.id }
        if (existing != null) return existing
        if (queue.size >= MAX_QUEUE_SIZE) return null
        val created = PartyQueueItem(
            queueItemId = itemIdGenerator(),
            track = track,
            addedById = addedById,
            addedByName = addedByName
        )
        queue.add(created)
        return created
    }

    private fun resolveExplicitPositionMs(payload: JsonObject): Long? {
        payload.getLongOrNull("positionMs")?.let { return it }
        payload.getLongOrNull("positionSeconds")?.let { return it * 1000L }
        payload.getDoubleOrNull("position")?.let { return (it * 1000.0).toLong() }
        return null
    }

    companion object {
        const val ROOM_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        const val ROOM_CODE_LENGTH = 6
        const val MAX_QUEUE_SIZE = 500
        const val MAX_IMPORT_BATCH = 50
        private const val MAX_PARTICIPANT_ID_LEN = 80
        private const val MAX_DISPLAY_NAME_LEN = 32
        private const val MAX_TRACK_ID_LEN = 160
        private const val MAX_TEXT_LEN = 240
        private const val MAX_COVER_URL_LEN = 1000
        private const val MAX_DURATION_SECONDS = 24 * 60 * 60
        private val secureRandom = SecureRandom()

        fun generateRoomCode(): String = buildString(ROOM_CODE_LENGTH) {
            repeat(ROOM_CODE_LENGTH) {
                append(ROOM_CODE_ALPHABET[secureRandom.nextInt(ROOM_CODE_ALPHABET.length)])
            }
        }

        fun sanitizeRoomCode(raw: String?): String = raw.orEmpty()
            .uppercase()
            .filter { it in ROOM_CODE_ALPHABET }
            .take(ROOM_CODE_LENGTH)

        fun sanitizeDisplayName(raw: String?): String = raw.orEmpty()
            .trim()
            .take(MAX_DISPLAY_NAME_LEN)
            .ifBlank { "Ospite" }

        fun generateItemId(): String {
            val bytes = ByteArray(9)
            secureRandom.nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        fun sanitizeTrack(raw: JsonElement?): Track? {
            if (raw == null || !raw.isJsonObject) return null
            val obj = raw.asJsonObject
            val id = obj.getStringOrEmpty("id").trim().take(MAX_TRACK_ID_LEN)
            val title = obj.getStringOrEmpty("title").trim().take(MAX_TEXT_LEN)
            if (id.isEmpty() || title.isEmpty()) return null
            val artist = obj.getStringOrEmpty("artist").trim().take(MAX_TEXT_LEN).ifBlank { "Artista sconosciuto" }
            val album = obj.getStringOrEmpty("album").trim().take(MAX_TEXT_LEN)
            val coverUrl = obj.getStringOrEmpty("coverUrl").trim().take(MAX_COVER_URL_LEN)
            val duration = parseDurationSeconds(obj.get("durationSeconds") ?: obj.get("duration"))
            return Track(
                id = id,
                title = title,
                artist = artist,
                album = album,
                coverUrl = coverUrl,
                durationSeconds = duration
            )
        }

        fun parseDurationSeconds(element: JsonElement?): Int {
            if (element == null || element.isJsonNull || !element.isJsonPrimitive) return 0
            val prim = element.asJsonPrimitive
            if (prim.isNumber) {
                val value = prim.asDouble
                if (!value.isFinite()) return 0
                return value.toInt().coerceIn(0, MAX_DURATION_SECONDS)
            }
            val raw = prim.asString.trim()
            if (raw.isEmpty()) return 0
            if (raw.contains(':')) {
                val parts = raw.split(':')
                return runCatching {
                    when (parts.size) {
                        2 -> (parts[0].toInt() * 60 + parts[1].toInt()).coerceIn(0, MAX_DURATION_SECONDS)
                        3 -> (parts[0].toInt() * 3600 + parts[1].toInt() * 60 + parts[2].toInt()).coerceIn(0, MAX_DURATION_SECONDS)
                        else -> 0
                    }
                }.getOrDefault(0)
            }
            return raw.toDoubleOrNull()
                ?.takeIf { it.isFinite() }
                ?.toInt()
                ?.coerceIn(0, MAX_DURATION_SECONDS)
                ?: 0
        }

        fun trackToJson(track: Track): JsonObject = JsonObject().apply {
            addProperty("id", track.id.trim().take(MAX_TRACK_ID_LEN))
            addProperty("title", track.title.trim().take(MAX_TEXT_LEN))
            addProperty("artist", track.artist.trim().take(MAX_TEXT_LEN).ifBlank { "Artista sconosciuto" })
            addProperty("album", track.album.trim().take(MAX_TEXT_LEN))
            addProperty("coverUrl", track.coverUrl.trim().take(MAX_COVER_URL_LEN))
            addProperty("durationSeconds", track.durationSeconds.coerceIn(0, MAX_DURATION_SECONDS))
        }
    }
}

private fun JsonElement.asStringOrNull(): String? =
    if (isJsonPrimitive && asJsonPrimitive.isString) asJsonPrimitive.asString else null

private fun JsonObject.getStringOrEmpty(key: String): String {
    val el = get(key) ?: return ""
    return if (el.isJsonPrimitive && !el.isJsonNull) el.asString else ""
}

private fun JsonObject.getLongOrNull(key: String): Long? {
    val el = get(key) ?: return null
    if (!el.isJsonPrimitive) return null
    val prim = el.asJsonPrimitive
    return when {
        prim.isNumber -> prim.asDouble.takeIf { it.isFinite() }?.toLong()
        prim.isString -> prim.asString.trim().toLongOrNull()
        else -> null
    }
}

private fun JsonObject.getDoubleOrNull(key: String): Double? {
    val el = get(key) ?: return null
    if (!el.isJsonPrimitive) return null
    val prim = el.asJsonPrimitive
    return when {
        prim.isNumber -> prim.asDouble.takeIf { it.isFinite() }
        prim.isString -> prim.asString.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }
}

private fun JsonObject.getIntOrNull(key: String): Int? = getLongOrNull(key)?.toInt()

private fun JsonObject.getStrictBooleanOrNull(key: String): Boolean? {
    val el = get(key) ?: return null
    return if (el.isJsonPrimitive && el.asJsonPrimitive.isBoolean) el.asJsonPrimitive.asBoolean else null
}

private fun JsonObject.getStrictBooleanOrFalse(key: String): Boolean =
    getStrictBooleanOrNull(key) == true
