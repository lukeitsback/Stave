package com.stavemusic.player.download

import com.stavemusic.player.playback.EncryptedFileDataSource
import com.stavemusic.player.security.KeystoreHelper
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.spec.SecretKeySpec

class DownloadStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUpTestKeystore() {
        KeystoreHelper.resetCacheForTesting()
        KeystoreHelper.testMasterKeyProvider = {
            SecretKeySpec(ByteArray(32) { (it * 7 + 1).toByte() }, "AES")
        }
        KeystoreHelper.testNamespaceSecretProvider = {
            ByteArray(32) { (it * 13 + 3).toByte() }
        }
    }

    @After
    fun tearDownTestKeystore() {
        KeystoreHelper.resetCacheForTesting()
    }

    @Test
    fun fileStemIsStableFullSha256AndFilesystemSafe() {
        val first = DownloadStorage.fileStem("youtube:track/with unsafe chars")
        val second = DownloadStorage.fileStem("youtube:track/with unsafe chars")

        assertEquals(first, second)
        assertEquals(64, first.length)
        assertTrue(first.matches(Regex("[0-9a-f]{64}")))
        assertNotEquals(first, DownloadStorage.fileStem("another-track"))
    }

    @Test
    fun computeIvForOffsetIncrementsCounterCorrectly() {
        val baseIv = ByteArray(16) { 0 }
        baseIv[15] = 10

        // Offset 0 -> IV invariato
        val ivAt0 = KeystoreHelper.computeIvForOffset(baseIv, 0)
        assertArrayEquals(baseIv, ivAt0)

        // Offset 16 (1 blocco) -> byte 15 incrementato di 1 (da 10 a 11)
        val ivAt16 = KeystoreHelper.computeIvForOffset(baseIv, 16)
        assertEquals(11.toByte(), ivAt16[15])

        // Offset 16 * 256 -> riporto al byte 14
        val ivWithCarry = KeystoreHelper.computeIvForOffset(baseIv, 16L * 256L)
        assertEquals(10.toByte(), ivWithCarry[15])
        assertEquals(1.toByte(), ivWithCarry[14])
    }

    @Test
    fun encryptedFileDataSourceCanSeekAndDecryptAnyOffset() {
        val originalData = ByteArray(1024) { (it % 251).toByte() }
        val testFile = tempFolder.newFile("test_track.enc.sonora")

        // 1. Cifra i dati simulando l'output di TrackDownloadWorker
        val iv = KeystoreHelper.generateRandomIv()
        val cipher = KeystoreHelper.createCipher(Cipher.ENCRYPT_MODE, iv)

        FileOutputStream(testFile).use { fos ->
            fos.write(iv)
            CipherOutputStream(fos, cipher).use { cos ->
                cos.write(originalData)
            }
        }

        // 2. Leggi dall'inizio con EncryptedFileDataSource
        val dataSource = EncryptedFileDataSource()
        val openedLength = dataSource.open(testFile, 0L)
        assertEquals(1024L, openedLength)

        val readBuffer = ByteArray(1024)
        val totalRead = dataSource.read(readBuffer, 0, 1024)
        assertEquals(1024, totalRead)
        assertArrayEquals(originalData, readBuffer)
        dataSource.close()

        // 3. Esegui un Seek arbitrario a offset 123 (non allineato a 16 byte)
        val seekOffset = 123L
        val seekOpenedLength = dataSource.open(testFile, seekOffset)
        assertEquals(1024L - seekOffset, seekOpenedLength)

        val seekBuffer = ByteArray((1024L - seekOffset).toInt())
        val seekRead = dataSource.read(seekBuffer, 0, seekBuffer.size)
        assertEquals(seekBuffer.size, seekRead)

        val expectedSubArray = originalData.copyOfRange(seekOffset.toInt(), originalData.size)
        assertArrayEquals(expectedSubArray, seekBuffer)
        dataSource.close()
    }

    @Test
    fun chunkedStreamPatchesSon2HeaderTotalBytesAndSupportsSeekAndEof() {
        // 150.000 byte = 2 chunk completi da 64 KB (131.072) + chunk finale parziale (18.928)
        val originalData = ByteArray(150_000) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
        val targetFile = File(tempFolder.root, "chunked_track.enc.sonora")
        val tempFile = File(tempFolder.root, "chunked_track.enc.sonora.part")
        val activeNs = KeystoreHelper.accountNamespace(null)
        val accountKey = KeystoreHelper.deriveAccountMediaKey(null)

        // Simula stream HTTP chunked con Content-Length sconosciuto (-1L)
        DownloadStorage.writeEncryptedStreamToFile(
            targetFile = targetFile,
            tempFile = tempFile,
            trackId = "trk_chunked_1",
            activeNs = activeNs,
            key = accountKey,
            inputStream = originalData.inputStream(),
            totalBytes = -1L,
        )

        // Verifica che l'header SON2 @ offset 54 sia stato aggiornato con i byte reali prima del rename
        val recordedTotal = java.io.RandomAccessFile(targetFile, "r").use { raf ->
            raf.seek(DownloadStorage.SON2_TOTAL_BYTES_OFFSET)
            raf.readLong()
        }
        assertEquals(originalData.size.toLong(), recordedTotal)

        // Lettura integrale da offset 0
        val ds = EncryptedFileDataSource()
        assertEquals(originalData.size.toLong(), ds.open(targetFile, 0L))
        val fullRead = ByteArray(originalData.size)
        var offset = 0
        while (offset < fullRead.size) {
            val n = ds.read(fullRead, offset, fullRead.size - offset)
            assertTrue(n > 0)
            offset += n
        }
        assertEquals(androidx.media3.common.C.RESULT_END_OF_INPUT, ds.read(ByteArray(16), 0, 16))
        assertArrayEquals(originalData, fullRead)
        ds.close()

        // Seek nel mezzo del secondo chunk e attraversamento fino al chunk finale parziale
        val seekPos = 70_123L
        assertEquals(originalData.size - seekPos, ds.open(targetFile, seekPos))
        val tailRead = ByteArray((originalData.size - seekPos).toInt())
        var tailOffset = 0
        while (tailOffset < tailRead.size) {
            val n = ds.read(tailRead, tailOffset, tailRead.size - tailOffset)
            assertTrue(n > 0)
            tailOffset += n
        }
        assertArrayEquals(originalData.copyOfRange(seekPos.toInt(), originalData.size), tailRead)
        ds.close()

        // Seek esattamente a EOF -> 0 byte rimanenti e RESULT_END_OF_INPUT
        assertEquals(0L, ds.open(targetFile, originalData.size.toLong()))
        assertEquals(androidx.media3.common.C.RESULT_END_OF_INPUT, ds.read(ByteArray(8), 0, 8))
        ds.close()

        // Seek oltre EOF -> EOFException
        var threwEof = false
        try {
            ds.open(targetFile, originalData.size.toLong() + 1L)
        } catch (_: java.io.EOFException) {
            threwEof = true
        } finally {
            ds.close()
        }
        assertTrue("Seek oltre EOF deve lanciare EOFException", threwEof)
    }

    @Test
    fun legacyZeroTotalBytesSon2HeaderComputesExactPlaintextLengthWithoutGcmOverhead() {
        val originalData = ByteArray(150_000) { idx -> ((idx * 13 + 5) and 0xFF).toByte() }
        val targetFile = File(tempFolder.root, "legacy_zero_total.enc.sonora")
        val tempFile = File(tempFolder.root, "legacy_zero_total.enc.sonora.part")
        val activeNs = KeystoreHelper.accountNamespace(null)
        val accountKey = KeystoreHelper.deriveAccountMediaKey(null)

        DownloadStorage.writeEncryptedStreamToFile(
            targetFile = targetFile,
            tempFile = tempFile,
            trackId = "trk_legacy_zero",
            activeNs = activeNs,
            key = accountKey,
            inputStream = originalData.inputStream(),
            totalBytes = originalData.size.toLong(),
        )

        // Simula file pre-fix in cui totalAudioBytes era rimasto 0L nell'header SON2
        java.io.RandomAccessFile(targetFile, "rw").use { raf ->
            raf.seek(DownloadStorage.SON2_TOTAL_BYTES_OFFSET)
            raf.writeLong(0L)
        }

        val ds = EncryptedFileDataSource()
        val openedLen = ds.open(targetFile, 0L)
        assertEquals(
            "La lunghezza in chiaro calcolata deve escludere overhead chunk+GCM",
            originalData.size.toLong(),
            openedLen
        )

        // Seek nell'ultimo chunk parziale e lettura fino a EOF esatto
        val seekPos = 140_000L
        assertEquals(10_000L, ds.open(targetFile, seekPos))
        val buf = ByteArray(10_000)
        var read = 0
        while (read < buf.size) {
            val n = ds.read(buf, read, buf.size - read)
            assertTrue(n > 0)
            read += n
        }
        assertArrayEquals(originalData.copyOfRange(140_000, 150_000), buf)
        assertEquals(androidx.media3.common.C.RESULT_END_OF_INPUT, ds.read(ByteArray(8), 0, 8))
        ds.close()
    }

    @Test
    fun resolvePlayableLocalFileFallsBackFromLegacyAudioPathToEncryptedSonora() {
        val encrypted = File(tempFolder.root, "abcdef1234.enc.sonora").apply {
            writeBytes(ByteArray(128) { 1 })
        }
        val missingLegacyAudioPath = File(tempFolder.root, "abcdef1234.audio").absolutePath

        val resolved = DownloadStorage.resolvePlayableLocalFile(missingLegacyAudioPath)
        assertEquals(encrypted.absolutePath, resolved?.absolutePath)

        // Se esiste davvero un file .audio legacy, viene restituito direttamente
        val realLegacy = File(tempFolder.root, "legacyonly.audio").apply {
            writeBytes(ByteArray(128) { 2 })
        }
        assertEquals(realLegacy.absolutePath, DownloadStorage.resolvePlayableLocalFile(realLegacy.absolutePath)?.absolutePath)
    }
}
