package com.stavemusic.player.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.stavemusic.player.download.DownloadStorage
import com.stavemusic.player.security.KeystoreHelper
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import javax.crypto.Cipher

/**
 * Media3 DataSource che legge e decifra al volo file audio cifrati (.enc.sonora).
 * Supporta il formato AEAD a blocchi (SON2, AES-256-GCM con seek O(1) per blocco) e il
 * formato legacy AES-256-CTR.
 */
@OptIn(UnstableApi::class)
class EncryptedFileDataSource(
    private val defaultFile: File? = null
) : DataSource {

    class Factory(private val targetFile: File? = null) : DataSource.Factory {
        override fun createDataSource(): DataSource = EncryptedFileDataSource(targetFile)
    }

    private var targetFile: File? = defaultFile
    private var randomAccessFile: RandomAccessFile? = null
    private var uri: Uri? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var opened = false

    // AEAD Chunk State
    private var isAeadFormat = false
    private var baseNonce = ByteArray(KeystoreHelper.GCM_NONCE_LENGTH)
    private var trackIdHash = ByteArray(16)
    private var chunkSize = KeystoreHelper.AEAD_CHUNK_SIZE
    private var accountMediaKey: javax.crypto.SecretKey? = null
    private var currentChunkIndex = -1L
    private var cachedPlainChunk: ByteArray? = null
    private var chunkReadOffset = 0
    private var chunkPlainRemaining = 0
    private var logicalAudioPosition = 0L
    private var totalAudioLength = 0L

    // Legacy AES-CTR State
    private var legacyCipher: Cipher? = null
    private var legacyBaseIv = ByteArray(KeystoreHelper.CTR_IV_LENGTH)

    override fun addTransferListener(transferListener: TransferListener) = Unit

    fun open(file: File, position: Long = 0L, length: Long = C.LENGTH_UNSET.toLong()): Long {
        targetFile = file
        if (!file.exists() || file.length() < 16L) {
            throw EOFException("File cifrato non trovato o corrotto: ${file.name}")
        }

        val raf = RandomAccessFile(file, "r")
        randomAccessFile = raf

        // Ispezione dell'header (primi 4 byte per magic "SON2")
        val magic = ByteArray(4)
        raf.seek(0)
        raf.readFully(magic)

        val currentUserId = com.stavemusic.player.account.AuthManager.currentUserId
        val currentNs = KeystoreHelper.accountNamespace(currentUserId)
        val expectedNsHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(currentNs.toByteArray(Charsets.UTF_8)).copyOf(16)

        if (magic.contentEquals(KeystoreHelper.MAGIC_AEAD_HEADER)) {
            // === FORMATO AEAD CHUNKED (SON2) ===
            isAeadFormat = true
            val version = raf.readShort().toInt()
            chunkSize = raf.readInt()
            raf.readFully(baseNonce)
            val headerNsHash = ByteArray(16)
            raf.readFully(headerNsHash)
            raf.readFully(trackIdHash)
            val recordedTotalBytes = raf.readLong()
            raf.readShort() // 2 byte riservati

            // Controllo vincolo crittografico di ownership
            if (!expectedNsHash.contentEquals(headerNsHash)) {
                raf.close()
                throw SecurityException("Accesso negato: il file audio cifrato appartiene a un altro account.")
            }

            accountMediaKey = KeystoreHelper.deriveAccountMediaKey(currentUserId)
            totalAudioLength = if (recordedTotalBytes > 0L) {
                recordedTotalBytes
            } else {
                computeExactAeadPlaintextLength(raf.length(), chunkSize)
            }

            val requestedPosition = position.coerceAtLeast(0L)
            if (requestedPosition > totalAudioLength) {
                bytesRemaining = 0
                raf.close()
                randomAccessFile = null
                throw EOFException("Posizione seek oltre la lunghezza del file audio")
            }

            logicalAudioPosition = requestedPosition
            if (requestedPosition == totalAudioLength) {
                currentChunkIndex = totalAudioLength / chunkSize
                cachedPlainChunk = ByteArray(0)
                chunkReadOffset = 0
                chunkPlainRemaining = 0
                bytesRemaining = 0L
            } else {
                currentChunkIndex = requestedPosition / chunkSize
                val offsetInChunk = (requestedPosition % chunkSize).toInt()

                // Carica e autentica il chunk target iniziale
                loadAndDecryptChunk(currentChunkIndex, raf)
                chunkReadOffset = offsetInChunk
                chunkPlainRemaining = (cachedPlainChunk?.size ?: 0) - offsetInChunk

                bytesRemaining = if (length != C.LENGTH_UNSET.toLong()) {
                    length.coerceAtMost(totalAudioLength - requestedPosition)
                } else {
                    totalAudioLength - requestedPosition
                }
            }
        } else {
            // === FORMATO RETROCOMPATIBILE LEGACY (AES-CTR) ===
            isAeadFormat = false
            // Verifica proprietà della cartella
            val parentName = file.parentFile?.name.orEmpty()
            if (parentName.startsWith("user_") && parentName != currentNs) {
                raf.close()
                throw SecurityException("Accesso negato: file legacy in cartella di altro account.")
            }

            raf.seek(0)
            raf.readFully(legacyBaseIv)
            val legacyTotalAudio = file.length() - KeystoreHelper.CTR_IV_LENGTH
            val requestedPosition = position.coerceAtLeast(0L)

            if (requestedPosition > legacyTotalAudio) {
                bytesRemaining = 0
                throw EOFException("Posizione seek oltre la lunghezza del file")
            }

            val adjustedIv = KeystoreHelper.computeIvForOffset(legacyBaseIv, requestedPosition)
            val c = KeystoreHelper.createCipher(Cipher.DECRYPT_MODE, adjustedIv, userId = currentUserId)
            val offsetInBlock = (requestedPosition % 16).toInt()
            if (offsetInBlock > 0) {
                c.update(ByteArray(offsetInBlock))
            }
            legacyCipher = c
            raf.seek(KeystoreHelper.CTR_IV_LENGTH + requestedPosition)

            bytesRemaining = if (length != C.LENGTH_UNSET.toLong()) {
                length.coerceAtMost(legacyTotalAudio - requestedPosition)
            } else {
                legacyTotalAudio - requestedPosition
            }
        }

        opened = true
        return bytesRemaining
    }

    private fun loadAndDecryptChunk(chunkIndex: Long, raf: RandomAccessFile) {
        val key = accountMediaKey ?: throw SecurityException("Chiave account non disponibile per la decifratura")
        // Header 64 byte + ogni chunk completo precedente ha: 4 byte (len) + chunkSize + 16 byte (tag)
        val chunkHeaderOverhead = 4 + chunkSize + KeystoreHelper.GCM_TAG_LENGTH_BYTES
        val fileOffset = 64L + chunkIndex * chunkHeaderOverhead
        if (fileOffset >= raf.length()) {
            cachedPlainChunk = ByteArray(0)
            return
        }

        raf.seek(fileOffset)
        val encryptedLength = raf.readInt()
        if (encryptedLength <= 0 || encryptedLength > chunkSize + 128) {
            throw java.io.IOException("Dimensione chunk AEAD corrotta o anomala: $encryptedLength")
        }

        val encryptedBytes = ByteArray(encryptedLength)
        raf.readFully(encryptedBytes)

        val chunkNonce = KeystoreHelper.computeChunkGcmNonce(baseNonce, chunkIndex)
        val aad = java.nio.ByteBuffer.allocate(24).putLong(chunkIndex).put(trackIdHash).array()

        // Decifra e autentica (lancia AEADBadTagException se manomesso o non corrispondente)
        val plainBytes = KeystoreHelper.decryptGcmChunk(
            encryptedData = encryptedBytes,
            offset = 0,
            length = encryptedLength,
            nonce = chunkNonce,
            key = key,
            aad = aad
        )
        cachedPlainChunk = plainBytes
    }

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        val path = dataSpec.uri.path.orEmpty()
        val fileToOpen = defaultFile ?: File(path)
        return open(fileToOpen, dataSpec.position, dataSpec.length)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val raf = randomAccessFile ?: return C.RESULT_END_OF_INPUT

        if (isAeadFormat) {
            val maxCanRead = if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                minOf(length.toLong(), bytesRemaining).toInt()
            } else {
                length
            }

            var bytesCopied = 0
            while (bytesCopied < maxCanRead) {
                if (chunkPlainRemaining <= 0) {
                    currentChunkIndex++
                    loadAndDecryptChunk(currentChunkIndex, raf)
                    chunkReadOffset = 0
                    chunkPlainRemaining = cachedPlainChunk?.size ?: 0
                    if (chunkPlainRemaining <= 0) break // Fine del file
                }

                val chunkData = cachedPlainChunk ?: break
                val toReadFromChunk = minOf(maxCanRead - bytesCopied, chunkPlainRemaining)
                System.arraycopy(chunkData, chunkReadOffset, buffer, offset + bytesCopied, toReadFromChunk)
                chunkReadOffset += toReadFromChunk
                chunkPlainRemaining -= toReadFromChunk
                bytesCopied += toReadFromChunk
            }

            if (bytesCopied == 0) {
                bytesRemaining = 0
                return C.RESULT_END_OF_INPUT
            }

            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                bytesRemaining -= bytesCopied
            }
            logicalAudioPosition += bytesCopied
            return bytesCopied
        } else {
            // Modalità legacy AES-CTR
            val c = legacyCipher ?: return C.RESULT_END_OF_INPUT
            val bytesToRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
                length
            } else {
                length.coerceAtMost(bytesRemaining.toInt())
            }

            val rawBuffer = ByteArray(bytesToRead)
            val bytesRead = raf.read(rawBuffer, 0, bytesToRead)
            if (bytesRead == -1) {
                bytesRemaining = 0
                return C.RESULT_END_OF_INPUT
            }

            c.update(rawBuffer, 0, bytesRead, buffer, offset)

            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                bytesRemaining -= bytesRead
            }
            return bytesRead
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        legacyCipher = null
        cachedPlainChunk = null
        accountMediaKey = null
        opened = false
        try {
            randomAccessFile?.close()
        } finally {
            randomAccessFile = null
        }
    }

    companion object {
        /**
         * Calcola in O(1) la lunghezza esatta in chiaro di un file AEAD SON2 quando l'header
         * riporta `recordedTotalBytes == 0L` (file chunked pre-fix F-16), sottraendo
         * esattamente i 4 byte di lunghezza e i 16 byte di tag GCM per ogni chunk.
         */
        internal fun computeExactAeadPlaintextLength(fileLengthBytes: Long, chunkSizeBytes: Int): Long {
            val payloadBytes = (fileLengthBytes - DownloadStorage.SON2_HEADER_SIZE_BYTES).coerceAtLeast(0L)
            if (payloadBytes == 0L || chunkSizeBytes <= 0) return 0L
            val perChunkOverhead = 4L + KeystoreHelper.GCM_TAG_LENGTH_BYTES
            val fullEncryptedChunkSize = chunkSizeBytes.toLong() + perChunkOverhead
            val fullChunks = payloadBytes / fullEncryptedChunkSize
            val remainderBytes = payloadBytes % fullEncryptedChunkSize
            val tailPlainBytes = if (remainderBytes > perChunkOverhead) {
                remainderBytes - perChunkOverhead
            } else {
                0L
            }
            return fullChunks * chunkSizeBytes.toLong() + tailPlainBytes
        }
    }
}

/**
 * Factory DataSource unificata per Sonora:
 * Se l'URI e un file cifrato offline (.enc.sonora) o un path legacy .audio mappato su .enc.sonora,
 * lo decifra tramite EncryptedFileDataSource; altrimenti delega alla upstream factory standard.
 */
@OptIn(UnstableApi::class)
class StaveDataSourceFactory(
    private val baseFactory: DataSource.Factory
) : DataSource.Factory {
    override fun createDataSource(): DataSource {
        val baseDataSource = baseFactory.createDataSource()
        val encryptedDataSource = EncryptedFileDataSource()
        return object : DataSource {
            private var activeDataSource: DataSource? = null

            override fun addTransferListener(transferListener: TransferListener) {
                baseDataSource.addTransferListener(transferListener)
                encryptedDataSource.addTransferListener(transferListener)
            }

            override fun open(dataSpec: DataSpec): Long {
                val path = dataSpec.uri.path.orEmpty()
                val resolvedFallback = if (path.endsWith(".audio", ignoreCase = true) && !File(path).exists()) {
                    DownloadStorage.resolvePlayableLocalFile(path)
                } else {
                    null
                }
                val effectiveSpec = if (resolvedFallback != null) {
                    dataSpec.buildUpon().setUri(Uri.fromFile(resolvedFallback)).build()
                } else {
                    dataSpec
                }
                val effectivePath = effectiveSpec.uri.path.orEmpty()
                val ds = if (effectivePath.endsWith(".enc.stave", ignoreCase = true) ||
                    effectivePath.endsWith(".enc.sonora", ignoreCase = true)
                ) {
                    encryptedDataSource
                } else {
                    baseDataSource
                }
                activeDataSource = ds
                return ds.open(effectiveSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                return activeDataSource?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
            }

            override fun getUri(): Uri? = activeDataSource?.uri

            override fun close() {
                try {
                    activeDataSource?.close()
                } finally {
                    activeDataSource = null
                }
            }
        }
    }
}
