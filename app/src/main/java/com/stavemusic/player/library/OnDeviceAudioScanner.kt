package com.stavemusic.player.library

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.stavemusic.player.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.net.URI
import java.security.MessageDigest
import java.util.IdentityHashMap
import java.util.Locale

enum class OnDeviceAudioSource {
    MEDIA_STORE,
    SAF_IMPORT,
}

data class OnDeviceAudioItem(
    val track: Track,
    val source: OnDeviceAudioSource,
    val mediaStoreId: Long? = null,
    val canonicalPath: String? = null,
    val fileSizeBytes: Long = 0L,
)

private const val ALBUM_ART_CONTENT_URI_STRING = "content://media/external/audio/albumart"
private const val UNKNOWN_MEDIASTORE_PLACEHOLDER = "<unknown>"

fun requiredAudioReadPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

fun hasAudioReadPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, requiredAudioReadPermission()) == PackageManager.PERMISSION_GRANTED

suspend fun scanMediaStore(context: Context): List<OnDeviceAudioItem> = withContext(Dispatchers.IO) {
    if (!hasAudioReadPermission(context)) return@withContext emptyList()

    val projection = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM,
        MediaStore.Audio.Media.ALBUM_ID,
        MediaStore.Audio.Media.DURATION,
        MediaStore.Audio.Media.SIZE,
        MediaStore.Audio.Media.MIME_TYPE,
        MediaStore.Audio.Media.DISPLAY_NAME,
        @Suppress("DEPRECATION")
        MediaStore.Audio.Media.DATA,
    )
    val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 5000"
    val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"

    val items = mutableListOf<OnDeviceAudioItem>()
    runCatching {
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            null,
            sortOrder,
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
            val titleIdx = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
            val artistIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
            val albumIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
            val albumIdIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
            val durationIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
            val sizeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val mimeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
            val displayNameIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
            @Suppress("DEPRECATION")
            val dataIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)

            if (idIdx < 0) return@use

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                val displayName = if (displayNameIdx >= 0 && !cursor.isNull(displayNameIdx)) {
                    cursor.getString(displayNameIdx).orEmpty()
                } else {
                    ""
                }
                val rawDataPath = if (dataIdx >= 0 && !cursor.isNull(dataIdx)) {
                    cursor.getString(dataIdx).orEmpty()
                } else {
                    ""
                }
                val mimeType = if (mimeIdx >= 0 && !cursor.isNull(mimeIdx)) {
                    cursor.getString(mimeIdx).orEmpty().lowercase(Locale.ROOT)
                } else {
                    ""
                }

                if (!isSupportedMediaStoreAudio(displayName, rawDataPath, mimeType)) {
                    continue
                }

                val rawTitle = if (titleIdx >= 0 && !cursor.isNull(titleIdx)) cursor.getString(titleIdx) else null
                val rawArtist = if (artistIdx >= 0 && !cursor.isNull(artistIdx)) cursor.getString(artistIdx) else null
                val rawAlbum = if (albumIdx >= 0 && !cursor.isNull(albumIdx)) cursor.getString(albumIdx) else null
                val albumId = if (albumIdIdx >= 0 && !cursor.isNull(albumIdIdx)) cursor.getLong(albumIdIdx) else 0L
                val durationMs = if (durationIdx >= 0 && !cursor.isNull(durationIdx)) cursor.getLong(durationIdx) else 0L
                val fileSize = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx).coerceAtLeast(0L) else 0L

                val fallbackTitle = displayName.substringBeforeLast('.').ifBlank {
                    File(rawDataPath).nameWithoutExtension.ifBlank { "Brano sconosciuto" }
                }
                val title = cleanMediaStoreField(rawTitle, fallbackTitle)
                val artist = cleanMediaStoreField(rawArtist, "Artista sconosciuto")
                val album = cleanMediaStoreField(rawAlbum, "Sul dispositivo")

                val contentUri = ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    id,
                ).toString()
                val albumArtUri = if (albumId > 0L) {
                    ContentUris.withAppendedId(Uri.parse(ALBUM_ART_CONTENT_URI_STRING), albumId).toString()
                } else {
                    ""
                }

                val canonicalPath = rawDataPath
                    .takeIf { it.isNotBlank() }
                    ?.let { path ->
                        runCatching { File(path).canonicalPath }.getOrNull()?.takeIf { it.isNotBlank() } ?: path
                    }
                    ?.let(::normalizeCanonicalPath)

                val track = Track(
                    id = "${UserLibraryCoordinator.LOCAL_AUDIO_TRACK_PREFIX}ms_$id",
                    title = title,
                    artist = artist,
                    album = album,
                    coverUrl = albumArtUri,
                    durationSeconds = (durationMs / 1000L).toInt().coerceAtLeast(0),
                    streamUrl = contentUri,
                )
                items += OnDeviceAudioItem(
                    track = track,
                    source = OnDeviceAudioSource.MEDIA_STORE,
                    mediaStoreId = id,
                    canonicalPath = canonicalPath,
                    fileSizeBytes = fileSize,
                )
            }
        }
    }
    items
}

private fun isSupportedMediaStoreAudio(
    displayName: String,
    dataPath: String,
    mimeType: String,
): Boolean {
    if (mimeType.isNotBlank() && !mimeType.startsWith("audio/") && mimeType != "application/ogg") {
        return false
    }
    val extCandidate = displayName.substringAfterLast('.', "")
        .ifBlank { dataPath.substringAfterLast('.', "") }
        .lowercase(Locale.ROOT)
        .filter(Char::isLetterOrDigit)

    if (extCandidate.isBlank()) {
        return mimeType.startsWith("audio/") || mimeType == "application/ogg"
    }
    if (extCandidate in UserLibraryCoordinator.REJECTED_NON_AUDIO_EXTENSIONS) {
        return false
    }
    return extCandidate in UserLibraryCoordinator.SUPPORTED_LOCAL_AUDIO_EXTENSIONS
}

private fun cleanMediaStoreField(raw: String?, fallback: String): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed.equals(UNKNOWN_MEDIASTORE_PLACEHOLDER, ignoreCase = true)) {
        return fallback
    }
    return trimmed
}

fun buildSafItems(safTracks: List<Track>): List<OnDeviceAudioItem> {
    val result = ArrayList<OnDeviceAudioItem>(safTracks.size)
    for (track in safTracks) {
        val streamUrl = track.streamUrl?.trim().orEmpty()
        if (streamUrl.isEmpty()) continue

        if (streamUrl.startsWith("content:", ignoreCase = true)) {
            result += OnDeviceAudioItem(
                track = track,
                source = OnDeviceAudioSource.SAF_IMPORT,
                mediaStoreId = extractMediaStoreId(streamUrl),
                canonicalPath = null,
                fileSizeBytes = 0L,
            )
            continue
        }

        val path = resolveLocalFilePathForScanner(streamUrl) ?: continue
        val file = File(path)
        val existsAndValid = runCatching { file.exists() && file.isFile && file.length() > 0L }.getOrDefault(false)
        if (!existsAndValid) continue

        val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        result += OnDeviceAudioItem(
            track = track,
            source = OnDeviceAudioSource.SAF_IMPORT,
            mediaStoreId = null,
            canonicalPath = normalizeCanonicalPath(canonical),
            fileSizeBytes = runCatching { file.length() }.getOrDefault(0L),
        )
    }
    return result
}

fun computeSha256(context: Context, item: OnDeviceAudioItem): String? {
    val streamUrl = item.track.streamUrl?.trim().orEmpty()
    if (streamUrl.isEmpty()) return null

    return runCatching {
        val inputStream = when {
            streamUrl.startsWith("content:", ignoreCase = true) -> {
                context.contentResolver.openInputStream(Uri.parse(streamUrl))
            }
            streamUrl.startsWith("file:", ignoreCase = true) || !streamUrl.contains("://") -> {
                val path = resolveLocalFilePathForScanner(streamUrl) ?: return@runCatching null
                val file = File(path)
                if (!file.isFile) return@runCatching null
                FileInputStream(file)
            }
            else -> null
        } ?: return@runCatching null

        inputStream.use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
            digest.digest().joinToString("") { byte -> "%02x".format(byte) }
        }
    }.getOrNull()
}

/**
 * Deterministic merge between SAF-imported tracks and MediaStore tracks.
 *
 * Guarantees:
 * - All SAF tracks are preserved first so existing Room likes/playlists keep their IDs.
 * - Duplicates are detected ONLY by exact:
 *   1. `track.id`
 *   2. `mediaStoreId` (when non-null)
 *   3. normalized `streamUrl` URI (lowercase scheme/host, exact path/query)
 *   4. normalized `canonicalPath` (when non-blank)
 *   5. exact `fileSizeBytes > 0` AND exact SHA-256 via lazy `hashProvider`
 * - `hashProvider` is NEVER called unless `fileSizeBytes > 0` matches at least one SAF item
 *   and none of checks (1)–(4) already matched.
 * - NEVER deduplicates on `(title, duration)` or any fuzzy heuristic.
 */
fun mergeOnDeviceTracks(
    mediaStoreItems: List<OnDeviceAudioItem>,
    safItems: List<OnDeviceAudioItem>,
    hashProvider: (OnDeviceAudioItem) -> String? = { null },
): List<OnDeviceAudioItem> {
    val result = ArrayList<OnDeviceAudioItem>(safItems.size + mediaStoreItems.size)
    val safIds = HashSet<String>(safItems.size)
    val safMediaStoreIds = HashSet<Long>()
    val safNormalizedUris = HashSet<String>(safItems.size)
    val safCanonicalPaths = HashSet<String>(safItems.size)
    val safBySize = HashMap<Long, MutableList<OnDeviceAudioItem>>()

    for (saf in safItems) {
        result += saf
        safIds += saf.track.id
        saf.mediaStoreId?.let { safMediaStoreIds += it }
        normalizeStreamUri(saf.track.streamUrl)?.let { safNormalizedUris += it }
        normalizeCanonicalPath(saf.canonicalPath)?.let { safCanonicalPaths += it }
        if (saf.fileSizeBytes > 0L) {
            safBySize.getOrPut(saf.fileSizeBytes) { mutableListOf() }.add(saf)
        }
    }

    val hashCache = IdentityHashMap<OnDeviceAudioItem, String?>()
    fun cachedHash(item: OnDeviceAudioItem): String? {
        if (hashCache.containsKey(item)) return hashCache[item]
        val computed = hashProvider(item)
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() }
        hashCache[item] = computed
        return computed
    }

    for (ms in mediaStoreItems) {
        if (ms.track.id in safIds) continue
        if (ms.mediaStoreId != null && ms.mediaStoreId in safMediaStoreIds) continue

        val msUri = normalizeStreamUri(ms.track.streamUrl)
        if (msUri != null && msUri in safNormalizedUris) continue

        val msPath = normalizeCanonicalPath(ms.canonicalPath)
        if (msPath != null && msPath in safCanonicalPaths) continue

        if (ms.fileSizeBytes > 0L) {
            val sameSizeSaf = safBySize[ms.fileSizeBytes]
            if (!sameSizeSaf.isNullOrEmpty()) {
                val msHash = cachedHash(ms)
                if (msHash != null && sameSizeSaf.any { candidate -> cachedHash(candidate) == msHash }) {
                    continue
                }
            }
        }

        result += ms
    }

    return result
}

internal fun normalizeStreamUri(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null

    return try {
        val parsed = URI(trimmed)
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return trimmed
        val host = parsed.host?.lowercase(Locale.ROOT)
        val portPart = if (parsed.port != -1) ":${parsed.port}" else ""
        val path = parsed.rawPath.orEmpty()
        val queryPart = parsed.rawQuery?.let { "?$it" }.orEmpty()

        if (scheme == "file" && host.isNullOrEmpty()) {
            val normalizedFilePath = path.replace('\\', '/').replace(Regex("/+"), "/")
            "file://$normalizedFilePath$queryPart"
        } else if (!host.isNullOrEmpty()) {
            val userInfoPart = parsed.rawUserInfo?.let { "$it@" }.orEmpty()
            "$scheme://$userInfoPart$host$portPart$path$queryPart"
        } else {
            val ssp = parsed.rawSchemeSpecificPart.orEmpty()
            "$scheme:$ssp"
        }
    } catch (_: Exception) {
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd > 0) {
            val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.ROOT)
            val rest = trimmed.substring(schemeEnd + 3)
            val pathStart = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
            val authority = rest.substring(0, pathStart).lowercase(Locale.ROOT)
            val tail = rest.substring(pathStart)
            if (scheme == "file" && authority.isEmpty()) {
                "file://${tail.replace('\\', '/').replace(Regex("/+"), "/")}"
            } else {
                "$scheme://$authority$tail"
            }
        } else {
            val colon = trimmed.indexOf(':')
            if (colon > 0) {
                val scheme = trimmed.substring(0, colon).lowercase(Locale.ROOT)
                val rest = trimmed.substring(colon + 1)
                if (scheme == "file") {
                    "file://${rest.replace('\\', '/').replace(Regex("/+"), "/")}"
                } else {
                    "$scheme:$rest"
                }
            } else {
                trimmed
            }
        }
    }
}

internal fun normalizeCanonicalPath(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val normalized = trimmed.replace('\\', '/').replace(Regex("/+"), "/")
    return if (normalized.length > 1) normalized.trimEnd('/') else normalized
}

private fun resolveLocalFilePathForScanner(streamUrl: String): String? {
    if (!streamUrl.contains("://")) return streamUrl
    val scheme = streamUrl.substringBefore("://", "").lowercase(Locale.ROOT)
    if (scheme != "file") return null
    val parsedPath = runCatching { URI(streamUrl).path }.getOrNull()
    if (!parsedPath.isNullOrBlank()) return parsedPath
    return streamUrl.substringAfter("://").substringBefore('?').takeIf { it.isNotBlank() }
}

private fun extractMediaStoreId(contentUri: String): Long? {
    val prefix = "content://media/external/audio/media/"
    val normalized = normalizeStreamUri(contentUri) ?: return null
    if (!normalized.startsWith(prefix)) return null
    val idSegment = normalized.removePrefix(prefix).substringBefore('/').substringBefore('?')
    return idSegment.toLongOrNull()
}
