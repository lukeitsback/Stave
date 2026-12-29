package com.stavemusic.player.download

import android.content.Context
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.Track
import com.stavemusic.player.security.KeystoreHelper
import com.stavemusic.player.util.appGson
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream

/**
 * Gestore dell'archiviazione locale per i download offline.
 * Supporta la cifratura hardware trasparente AES-256 (AES-CTR)
 * con standard a busta (IV a 16 byte prefisso nell'header del file),
 * retrocompatibilita per file legacy ed evizione automatica LRU / 90 giorni.
 */
object DownloadStorage {
    const val MIN_DOWNLOAD_BYTES = 50 * 1024L
    private const val MAX_PARTIAL_AGE_MS = 24 * 60 * 60 * 1000L // 24 ore
    const val MAX_OFFLINE_STORAGE_BYTES = 2L * 1024 * 1024 * 1024 // 2 GB Default Budget
    const val MAX_INACTIVE_AGE_DAYS = 90L
    const val SON2_HEADER_SIZE_BYTES = 64L
    // Layout header SON2 (64 byte): magic(4) + version(2) + chunkSize(4) + baseNonce(12) +
    // nsHash(16) + trackIdHash(16) = 54 byte -> totalAudioBytes (8 byte) @ offset 54..61
    const val SON2_TOTAL_BYTES_OFFSET = 54L

    fun accountNamespace(context: Context, userId: String? = null): String =
        KeystoreHelper.accountNamespace(
            userId ?: com.stavemusic.player.account.AuthManager.currentUserId,
            context
        )

    fun directory(context: Context, userId: String? = null): File {
        val ns = accountNamespace(context, userId)
        return File(File(context.applicationContext.filesDir, "downloads"), ns).apply { mkdirs() }
    }

    fun fileStem(trackId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(trackId.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    fun encryptedAudioFile(context: Context, trackId: String, userId: String? = null): File =
        File(directory(context, userId), "${fileStem(trackId)}.enc.stave")

    fun legacyEncryptedAudioFile(context: Context, trackId: String, userId: String? = null): File =
        File(directory(context, userId), "${fileStem(trackId)}.enc.sonora")

    fun audioFile(context: Context, trackId: String, userId: String? = null): File =
        File(directory(context, userId), "${fileStem(trackId)}.audio")

    fun partialEncryptedFile(context: Context, trackId: String, userId: String? = null): File =
        File(directory(context, userId), "${fileStem(trackId)}.enc.stave.part")

    fun partialFile(context: Context, trackId: String, userId: String? = null): File =
        File(directory(context, userId), "${fileStem(trackId)}.audio.part")

    private fun partialSourceFile(context: Context, trackId: String, userId: String? = null): File =
        File(directory(context, userId), "${fileStem(trackId)}.audio.part.source")

    fun preparePartialFile(context: Context, trackId: String, sourceUrl: String, userId: String? = null): File {
        val partial = partialFile(context, trackId, userId)
        val marker = partialSourceFile(context, trackId, userId)
        val sourceFingerprint = fileStem(sourceUrl)
        val previousFingerprint = marker.takeIf(File::isFile)?.runCatching { readText() }?.getOrNull()
        if (partial.exists() && previousFingerprint != sourceFingerprint) {
            check(partial.delete()) { "Impossibile azzerare il download parziale precedente" }
        }
        if (!marker.isFile || previousFingerprint != sourceFingerprint) {
            marker.writeText(sourceFingerprint)
        }
        return partial
    }

    fun discardPartial(context: Context, trackId: String, userId: String? = null) {
        partialEncryptedFile(context, trackId, userId).delete()
        partialFile(context, trackId, userId).delete()
        partialSourceFile(context, trackId, userId).delete()
    }

    fun clearPartialSourceMarker(context: Context, trackId: String, userId: String? = null) {
        partialSourceFile(context, trackId, userId).delete()
    }

    fun metadataFile(context: Context, trackId: String, userId: String? = null): File =
        File(directory(context, userId), "${fileStem(trackId)}.track.json")

    fun metadataFileByStem(context: Context, stem: String, userId: String? = null): File =
        File(directory(context, userId), "$stem.track.json")

    /**
     * Risolve il file audio completato sul disco per l'utente specificato (o utente attivo).
     */
    fun findCompletedAudio(context: Context, trackId: String, userId: String? = null): File? {
        val encrypted = encryptedAudioFile(context, trackId, userId)
        if (encrypted.isFile && encrypted.length() > MIN_DOWNLOAD_BYTES) return encrypted

        val legacyEncrypted = legacyEncryptedAudioFile(context, trackId, userId)
        if (legacyEncrypted.isFile && legacyEncrypted.length() > MIN_DOWNLOAD_BYTES) return legacyEncrypted

        val modern = audioFile(context, trackId, userId)
        if (modern.isFile && modern.length() > MIN_DOWNLOAD_BYTES) return modern

        val legacy = legacyAudioFile(context, trackId, userId) ?: return null
        return legacy.takeIf { it.isFile && it.length() > MIN_DOWNLOAD_BYTES }
    }

    /**
     * Risolve un path salvato in Room (`localFilePath`) gestendo trasparentemente sia i nuovi
     * record `.enc.stave` sia eventuali record legacy `.enc.sonora` o `.audio` (F-16).
     */
    fun resolvePlayableLocalFile(storedPath: String?): File? {
        if (storedPath.isNullOrBlank()) return null
        val direct = File(storedPath)
        if (direct.isFile && direct.length() > 0L) return direct

        if (storedPath.endsWith(".audio", ignoreCase = true)) {
            val stem = storedPath.dropLast(".audio".length)
            val encryptedSibling = File("$stem.enc.stave")
            if (encryptedSibling.isFile && encryptedSibling.length() > 0L) return encryptedSibling
            val legacyEncryptedSibling = File("$stem.enc.sonora")
            if (legacyEncryptedSibling.isFile && legacyEncryptedSibling.length() > 0L) return legacyEncryptedSibling
        } else if (storedPath.endsWith(".enc.stave", ignoreCase = true) || storedPath.endsWith(".enc.sonora", ignoreCase = true)) {
            val extLen = if (storedPath.endsWith(".enc.stave", ignoreCase = true)) ".enc.stave".length else ".enc.sonora".length
            val legacySibling = File(storedPath.dropLast(extLen) + ".audio")
            if (legacySibling.isFile && legacySibling.length() > 0L) return legacySibling
        }
        return null
    }

    /**
     * Scrive lo stream audio cifrandolo a blocchi AEAD (AES-256-GCM) con chiave specifica dell'account.
     * Header a 64 byte:
     * - [4 byte: "SON2"]
     * - [2 byte: Version 1]
     * - [4 byte: ChunkSize 65536]
     * - [12 byte: BaseNonce]
     * - [16 byte: NamespaceHash]
     * - [16 byte: TrackIdHash]
     * - [8 byte: TotalAudioBytes]
     * - [2 byte: Reserved]
     * Seguito da sequenza di blocchi: [4 byte ChunkLength][Ciphertext + 16 byte Tag].
     */
    fun writeEncryptedStream(
        context: Context,
        trackId: String,
        inputStream: InputStream,
        totalBytes: Long,
        userId: String? = null,
        onProgress: (Float) -> Unit = {}
    ): File {
        val targetFile = encryptedAudioFile(context, trackId, userId)
        val tempFile = partialEncryptedFile(context, trackId, userId)
        val activeNs = accountNamespace(context, userId)
        val key = KeystoreHelper.deriveAccountMediaKey(userId, context)
        return writeEncryptedStreamToFile(
            targetFile = targetFile,
            tempFile = tempFile,
            trackId = trackId,
            activeNs = activeNs,
            key = key,
            inputStream = inputStream,
            totalBytes = totalBytes,
            onProgress = onProgress,
        )
    }

    internal fun writeEncryptedStreamToFile(
        targetFile: File,
        tempFile: File,
        trackId: String,
        activeNs: String,
        key: javax.crypto.SecretKey,
        inputStream: InputStream,
        totalBytes: Long,
        onProgress: (Float) -> Unit = {},
    ): File {
        targetFile.parentFile?.mkdirs()
        tempFile.parentFile?.mkdirs()
        val baseNonce = KeystoreHelper.generateRandomGcmNonce()

        val md = MessageDigest.getInstance("SHA-256")
        val nsHash = md.digest(activeNs.toByteArray(Charsets.UTF_8)).copyOf(16)
        md.reset()
        val trackIdHash = md.digest(trackId.toByteArray(Charsets.UTF_8)).copyOf(16)

        var totalRead = 0L
        FileOutputStream(tempFile).use { rawFos ->
            java.io.BufferedOutputStream(rawFos, 65536).use { bos ->
                val dos = java.io.DataOutputStream(bos)

                // 1. Scrivi l'Header di 64 byte
                dos.write(KeystoreHelper.MAGIC_AEAD_HEADER) // 4 byte (offset 0..3)
                dos.writeShort(1) // 2 byte version (offset 4..5)
                dos.writeInt(KeystoreHelper.AEAD_CHUNK_SIZE) // 4 byte chunk size (offset 6..9)
                dos.write(baseNonce) // 12 byte (offset 10..21)
                dos.write(nsHash) // 16 byte (offset 22..37)
                dos.write(trackIdHash) // 16 byte (offset 38..53)
                dos.writeLong(totalBytes.coerceAtLeast(0L)) // 8 byte (offset 54..61)
                dos.writeShort(0) // 2 byte reserved (offset 62..63, totale 64 byte)

                // 2. Cifra a blocchi AEAD di 64 KB
                val chunkBuffer = ByteArray(KeystoreHelper.AEAD_CHUNK_SIZE)
                var chunkIndex = 0L

                while (true) {
                    var bytesInChunk = 0
                    while (bytesInChunk < KeystoreHelper.AEAD_CHUNK_SIZE) {
                        val read = inputStream.read(chunkBuffer, bytesInChunk, KeystoreHelper.AEAD_CHUNK_SIZE - bytesInChunk)
                        if (read == -1) break
                        bytesInChunk += read
                    }
                    if (bytesInChunk == 0) break

                    val chunkNonce = KeystoreHelper.computeChunkGcmNonce(baseNonce, chunkIndex)
                    val aad = java.nio.ByteBuffer.allocate(24).putLong(chunkIndex).put(trackIdHash).array()
                    val encryptedChunk = KeystoreHelper.encryptGcmChunk(
                        chunkData = chunkBuffer,
                        offset = 0,
                        length = bytesInChunk,
                        nonce = chunkNonce,
                        key = key,
                        aad = aad
                    )

                    dos.writeInt(encryptedChunk.size)
                    dos.write(encryptedChunk)

                    totalRead += bytesInChunk
                    chunkIndex++
                    if (totalBytes > 0L) {
                        onProgress((totalRead.toFloat() / totalBytes).coerceIn(0f, 1f))
                    }
                }
                dos.flush()
            }
        }

        // Su stream chunked (Content-Length == -1) o lunghezza reale diversa da Content-Length,
        // aggiorna il campo totalAudioBytes (8 byte @ offset 54) nell'header SON2 prima del rename atomico (F-16).
        if (totalBytes <= 0L || totalRead != totalBytes) {
            java.io.RandomAccessFile(tempFile, "rw").use { raf ->
                raf.seek(SON2_TOTAL_BYTES_OFFSET)
                raf.writeLong(totalRead)
            }
        }

        if (targetFile.exists()) targetFile.delete()
        check(tempFile.renameTo(targetFile)) { "Impossibile finalizzare il file cifrato" }
        return targetFile
    }

    fun writeMetadata(context: Context, track: Track, userId: String? = null) {
        val target = metadataFile(context, track.id, userId)
        val temporary = File(target.parentFile, "${target.name}.part")
        val portableTrack = track.copy(streamUrl = null, lyrics = emptyList())
        temporary.writeText(appGson.toJson(portableTrack))
        if (target.exists() && !target.delete()) {
            temporary.delete()
            error("Impossibile sostituire i metadati del download")
        }
        if (!temporary.renameTo(target)) {
            temporary.delete()
            error("Impossibile finalizzare i metadati del download")
        }
    }

    fun readMetadata(context: Context, trackId: String, userId: String? = null): Track? = runCatching {
        val file = metadataFile(context, trackId, userId)
        if (!file.isFile || file.length() == 0L) return@runCatching null
        appGson.fromJson(file.readText(), Track::class.java)
            ?.takeIf { it.id.isNotBlank() }
    }.getOrNull()

    fun readAllMetadata(context: Context, userId: String? = null): List<Track> =
        directory(context, userId)
            .listFiles { file -> file.name.endsWith(".track.json") }
            .orEmpty()
            .mapNotNull { file ->
                runCatching { appGson.fromJson(file.readText(), Track::class.java) }
                    .getOrNull()
                    ?.takeIf { track ->
                        track.id.isNotBlank() && findCompletedAudio(context, track.id, userId) != null
                    }
            }

    fun remove(context: Context, trackId: String, userId: String? = null) {
        encryptedAudioFile(context, trackId, userId).delete()
        audioFile(context, trackId, userId).delete()
        discardPartial(context, trackId, userId)
        metadataFile(context, trackId, userId).delete()
        legacyAudioFile(context, trackId, userId)?.delete()
    }

    /**
     * Esegue la policy di evizione automatica conforme al Blueprint (§6.5):
     * 1. Elimina i file inattivi (non riprodotti) da oltre 90 giorni.
     * 2. Se lo spazio totale occupato supera il budget (default 2 GB), rimuove i file con LRU.
     */
    fun enforceEvictionPolicy(context: Context, maxBudgetBytes: Long = MAX_OFFLINE_STORAGE_BYTES, userId: String? = null): Long {
        val dir = directory(context, userId)
        val now = System.currentTimeMillis()
        val ninetyDaysMs = MAX_INACTIVE_AGE_DAYS * 24 * 60 * 60 * 1000L
        var bytesFreed = 0L

        val audioFiles = dir.listFiles { f ->
            f.name.endsWith(".enc.stave") || f.name.endsWith(".enc.sonora") || f.name.endsWith(".audio")
        }.orEmpty().toMutableList()

        // 1. Evizione brani inattivi da oltre 90 giorni
        val iterator = audioFiles.iterator()
        while (iterator.hasNext()) {
            val file = iterator.next()
            if (now - file.lastModified() > ninetyDaysMs) {
                val stem = file.name.substringBefore(".")
                bytesFreed += file.length()
                file.delete()
                metadataFileByStem(context, stem, userId).delete()
                iterator.remove()
            }
        }

        // 2. Evizione LRU se lo storage supera il budget
        var totalSize = audioFiles.sumOf { it.length() }
        if (totalSize > maxBudgetBytes) {
            audioFiles.sortBy { it.lastModified() } // Meno recenti per primi
            for (file in audioFiles) {
                if (totalSize <= maxBudgetBytes) break
                val fileSize = file.length()
                val stem = file.name.substringBefore(".")
                if (file.delete()) {
                    metadataFileByStem(context, stem, userId).delete()
                    totalSize -= fileSize
                    bytesFreed += fileSize
                }
            }
        }

        if (bytesFreed > 0) {
            AppDiagnostics.log("storage", "Evizione offline completata: liberati ${bytesFreed / (1024 * 1024)} MB")
        }
        return bytesFreed
    }

    /**
     * Rimuove file .part abbandonati da oltre 24h, file corrotti sotto MIN_DOWNLOAD_BYTES
     * e file di metadati orfani.
     */
    fun cleanOrphanAndCorruptedFiles(context: Context, validTrackIds: Set<String> = emptySet(), userId: String? = null): Long {
        var bytesFreed = 0L
        val dir = directory(context, userId)
        val now = System.currentTimeMillis()

        dir.listFiles()?.forEach { file ->
            val name = file.name
            when {
                // 1. File parziali vecchi
                name.endsWith(".part") || name.endsWith(".part.source") -> {
                    if (now - file.lastModified() > MAX_PARTIAL_AGE_MS) {
                        bytesFreed += file.length()
                        file.delete()
                    }
                }
                // 2. File audio corrotti (troppo piccoli)
                name.endsWith(".enc.stave") || name.endsWith(".enc.sonora") || name.endsWith(".audio") -> {
                    val stem = name.substringBefore(".")
                    if (file.length() <= MIN_DOWNLOAD_BYTES) {
                        bytesFreed += file.length()
                        file.delete()
                        metadataFileByStem(context, stem, userId).delete()
                    }
                }
                // 3. File metadati orfani (nessun file audio corrispondente)
                name.endsWith(".track.json") -> {
                    val stem = name.removeSuffix(".track.json")
                    if (!File(dir, "$stem.enc.stave").exists() &&
                        !File(dir, "$stem.enc.sonora").exists() &&
                        !File(dir, "$stem.audio").exists()
                    ) {
                        bytesFreed += file.length()
                        file.delete()
                    }
                }
            }
        }

        if (bytesFreed > 0) {
            AppDiagnostics.log("storage", "Pulizia automatica storage completata: liberati ${bytesFreed / 1024} KB")
        }
        return bytesFreed
    }

    private fun legacyAudioFile(context: Context, trackId: String, userId: String? = null): File? =
        trackId
            .takeIf { it.matches(LEGACY_TRACK_ID_PATTERN) }
            ?.let { safeId -> File(directory(context, userId), "$safeId.mp3") }

    fun clearAllDownloads(context: Context, userId: String? = null): Long {
        var bytesFreed = 0L
        runCatching {
            directory(context, userId).listFiles()?.forEach { file ->
                if (file.isFile) {
                    bytesFreed += file.length()
                    file.delete()
                }
            }
            AppDiagnostics.log("storage", "Cancellazione download completata per namespace: liberati ${bytesFreed / 1024} KB")
        }
        return bytesFreed
    }

    private val LEGACY_TRACK_ID_PATTERN = Regex("[A-Za-z0-9_-]+")
}
