package com.stavemusic.player.library

import com.stavemusic.player.model.FullUserDataBackup
import com.stavemusic.player.util.appGson
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Portable backup & restore manager supporting:
 * - ZIP archive (`backup.json` + local avatar/custom playlist cover images under `media/`)
 * - Legacy plain JSON (`FullUserDataBackup`)
 *
 * Operates on plain streams so it works with Android Storage Access Framework (SAF)
 * URIs and can be unit-tested cleanly on the JVM.
 */
object LocalBackupArchiveManager {

    const val BACKUP_JSON_ENTRY = "backup.json"
    const val AVATAR_DIR_PREFIX = "media/avatar/"
    const val COVERS_DIR_PREFIX = "media/playlist_covers/"
    private const val ZIP_MARKER_PREFIX = "zip://"

    private const val MAX_ENTRIES = 200
    private const val MAX_ENTRY_BYTES = 25L * 1024L * 1024L // 25 MB per file
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    fun exportToZip(
        backup: FullUserDataBackup,
        outputStream: OutputStream,
        filesDir: File,
    ) {
        val mediaEntries = linkedMapOf<String, File>()

        // Rewrite local avatar file path into a portable ZIP marker
        val portableAvatarUrl = resolveLocalFile(backup.profile.avatarUrl)?.let { avatarFile ->
            val safeName = sanitizeFileName(avatarFile.name, "avatar.jpg")
            val entryPath = "$AVATAR_DIR_PREFIX$safeName"
            mediaEntries[entryPath] = avatarFile
            "$ZIP_MARKER_PREFIX$entryPath"
        } ?: backup.profile.avatarUrl

        // Rewrite local playlist custom covers into portable ZIP markers
        val portablePlaylists = backup.playlists.mapIndexed { index, playlist ->
            val localCover = resolveLocalFile(playlist.customCoverUrl)
            if (localCover != null) {
                val safeId = sanitizeFileName(playlist.id.ifBlank { "pl_$index" }, "pl_$index")
                val ext = localCover.extension.lowercase().filter(Char::isLetterOrDigit).ifBlank { "jpg" }.take(5)
                val entryPath = "${COVERS_DIR_PREFIX}cover_${safeId}.$ext"
                mediaEntries[entryPath] = localCover
                playlist.copy(customCoverUrl = "$ZIP_MARKER_PREFIX$entryPath")
            } else {
                playlist
            }
        }

        val portableBackup = backup.copy(
            profile = backup.profile.copy(avatarUrl = portableAvatarUrl),
            playlists = portablePlaylists
        )

        ZipOutputStream(outputStream.buffered()).use { zipOut ->
            // 1. Write backup.json
            val jsonBytes = appGson.toJson(portableBackup).toByteArray(Charsets.UTF_8)
            zipOut.putNextEntry(ZipEntry(BACKUP_JSON_ENTRY))
            zipOut.write(jsonBytes)
            zipOut.closeEntry()

            // 2. Write bundled local media files
            mediaEntries.forEach { (entryName, file) ->
                if (file.isFile && file.length() in 1..MAX_ENTRY_BYTES) {
                    zipOut.putNextEntry(ZipEntry(entryName))
                    file.inputStream().use { input -> input.copyTo(zipOut) }
                    zipOut.closeEntry()
                }
            }
            zipOut.finish()
        }
    }

    fun importFromStream(
        inputStream: InputStream,
        filesDir: File,
    ): FullUserDataBackup {
        val buffered = BufferedInputStream(inputStream)
        buffered.mark(4)
        val header = ByteArray(4)
        val read = buffered.read(header)
        buffered.reset()

        val isZip = read >= 4 && header.contentEquals(ZIP_MAGIC)
        return if (isZip) {
            importZip(buffered, filesDir)
        } else {
            val rawJson = buffered.readBytesCapped(MAX_ENTRY_BYTES).toString(Charsets.UTF_8)
            appGson.fromJson(rawJson, FullUserDataBackup::class.java)
                ?: throw IllegalArgumentException("File backup JSON non valido o vuoto.")
        }
    }

    private fun importZip(inputStream: InputStream, filesDir: File): FullUserDataBackup {
        var jsonText: String? = null
        val restoredPaths = mutableMapOf<String, String>()
        var entryCount = 0

        val avatarsDir = File(filesDir, "avatars")
        val coversDir = File(filesDir, "playlist_covers")

        ZipInputStream(inputStream).use { zipIn ->
            while (true) {
                val entry = zipIn.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ENTRIES) {
                    throw SecurityException("Archivio backup rifiutato: troppi file interni (max $MAX_ENTRIES).")
                }

                val name = entry.name.replace('\\', '/')
                validateSafeEntryName(name)

                if (!entry.isDirectory) {
                    when {
                        name == BACKUP_JSON_ENTRY -> {
                            jsonText = zipIn.readBytesCapped(MAX_ENTRY_BYTES).toString(Charsets.UTF_8)
                        }
                        name.startsWith(AVATAR_DIR_PREFIX) -> {
                            val fileName = sanitizeFileName(name.removePrefix(AVATAR_DIR_PREFIX), "avatar.jpg")
                            avatarsDir.mkdirs()
                            val target = File(avatarsDir, fileName)
                            ensureInsideDirectory(avatarsDir, target)
                            target.writeBytes(zipIn.readBytesCapped(MAX_ENTRY_BYTES))
                            restoredPaths[name] = target.absolutePath
                        }
                        name.startsWith(COVERS_DIR_PREFIX) -> {
                            val fileName = sanitizeFileName(name.removePrefix(COVERS_DIR_PREFIX), "cover.jpg")
                            coversDir.mkdirs()
                            val target = File(coversDir, fileName)
                            ensureInsideDirectory(coversDir, target)
                            target.writeBytes(zipIn.readBytesCapped(MAX_ENTRY_BYTES))
                            restoredPaths[name] = target.absolutePath
                        }
                    }
                }
                zipIn.closeEntry()
            }
        }

        val parsedJson = jsonText
            ?: throw IllegalArgumentException("Archivio ZIP non valido: manca $BACKUP_JSON_ENTRY.")
        val backup = appGson.fromJson(parsedJson, FullUserDataBackup::class.java)
            ?: throw IllegalArgumentException("Contenuto di $BACKUP_JSON_ENTRY non valido.")

        val restoredAvatar = backup.profile.avatarUrl.let { raw ->
            if (raw.startsWith(ZIP_MARKER_PREFIX)) {
                val entryKey = raw.removePrefix(ZIP_MARKER_PREFIX)
                restoredPaths[entryKey] ?: ""
            } else {
                raw
            }
        }

        val restoredPlaylists = backup.playlists.map { playlist ->
            val rawCover = playlist.customCoverUrl
            if (!rawCover.isNullOrBlank() && rawCover.startsWith(ZIP_MARKER_PREFIX)) {
                val entryKey = rawCover.removePrefix(ZIP_MARKER_PREFIX)
                val restoredPath = restoredPaths[entryKey]
                playlist.copy(customCoverUrl = restoredPath?.let { File(it).toURI().toString() })
            } else {
                playlist
            }
        }

        return backup.copy(
            profile = backup.profile.copy(avatarUrl = restoredAvatar),
            playlists = restoredPlaylists
        )
    }

    private fun resolveLocalFile(rawUrl: String?): File? {
        if (rawUrl.isNullOrBlank()) return null
        if (rawUrl.startsWith("http://", ignoreCase = true) ||
            rawUrl.startsWith("https://", ignoreCase = true) ||
            rawUrl.startsWith("content://", ignoreCase = true) ||
            rawUrl.startsWith(ZIP_MARKER_PREFIX, ignoreCase = true)
        ) {
            return null
        }
        val path = if (rawUrl.startsWith("file:", ignoreCase = true)) {
            runCatching { File(java.net.URI(rawUrl)).absolutePath }
                .getOrElse { rawUrl.removePrefix("file://").removePrefix("file:") }
        } else {
            rawUrl
        }
        return File(path).takeIf { it.isFile && it.canRead() }
    }

    internal fun validateSafeEntryName(name: String) {
        if (name.isBlank() || name.startsWith("/") || name.contains("..") || name.contains('\u0000')) {
            throw SecurityException("Archivio backup rifiutato: percorso entry non sicuro ($name).")
        }
    }

    private fun ensureInsideDirectory(dir: File, target: File) {
        val canonicalDir = dir.canonicalFile
        val canonicalTarget = target.canonicalFile
        if (!canonicalTarget.path.startsWith(canonicalDir.path + File.separator) && canonicalTarget != canonicalDir) {
            throw SecurityException("Archivio backup rifiutato: tentativo di path traversal.")
        }
    }

    private fun sanitizeFileName(raw: String, fallback: String): String {
        val clean = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('_')
        return if (clean.isBlank() || clean == "." || clean == "..") fallback else clean
    }

    private fun InputStream.readBytesCapped(maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = read(buf)
            if (n == -1) break
            total += n
            if (total > maxBytes) {
                throw SecurityException("Archivio backup rifiutato: file troppo grande (> ${maxBytes / (1024 * 1024)} MB).")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
