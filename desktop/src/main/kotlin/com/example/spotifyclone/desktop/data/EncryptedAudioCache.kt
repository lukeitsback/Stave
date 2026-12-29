package com.example.spotifyclone.desktop.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object EncryptedAudioCache {

    private val cacheDir = File(System.getProperty("user.home"), ".sonora_desktop/cache").apply { mkdirs() }
    
    // Derive a deterministic 256-bit key based on the current user environment
    private val secretKey: SecretKeySpec by lazy {
        val seed = System.getProperty("user.name") + "SonoraSecureCache"
        val digest = MessageDigest.getInstance("SHA-256")
        val keyBytes = digest.digest(seed.toByteArray(Charsets.UTF_8))
        SecretKeySpec(keyBytes, "AES")
    }

    private fun getFileForTrack(trackId: String): File {
        // Sanitize trackId to prevent path traversal
        val sanitizedId = trackId.replace(Regex("[^a-zA-Z0-9_-]"), "")
        return File(cacheDir, "$sanitizedId.enc")
    }

    fun isCached(trackId: String): Boolean {
        return getFileForTrack(trackId).exists() && getFileForTrack(trackId).length() > 0
    }

    /**
     * Downloads and encrypts the stream on the fly.
     * Uses Dispatchers.IO to ensure non-blocking UI behavior (@performance).
     */
    suspend fun cacheAndEncryptTrack(trackId: String, streamUrl: String) {
        withContext(Dispatchers.IO) {
            val file = getFileForTrack(trackId)
            if (file.exists()) return@withContext // Already cached
            
            val tempFile = File(cacheDir, "${file.name}.tmp")
            
            try {
                // Generate a unique 16-byte IV
                val iv = ByteArray(16)
                SecureRandom().nextBytes(iv)
                val ivSpec = IvParameterSpec(iv)
                
                val cipher = Cipher.getInstance("AES/CTR/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, secretKey, ivSpec)
                
                val connection = URL(streamUrl).openConnection()
                connection.setRequestProperty("User-Agent", "Mozilla/5.0")
                connection.connectTimeout = 10000
                connection.readTimeout = 30000
                
                // try-with-resources equivalent in Kotlin (@security)
                connection.getInputStream().use { input ->
                    FileOutputStream(tempFile).use { fos ->
                        // Prepend IV to the file for decryption later
                        fos.write(iv)
                        CipherOutputStream(fos, cipher).use { cos ->
                            input.copyTo(cos)
                        }
                    }
                }
                
                // Rename temp file to final file only if successful
                if (tempFile.exists()) {
                    tempFile.renameTo(file)
                }
            } catch (e: Exception) {
                System.err.println("Error caching track $trackId: ${e.message}")
                if (tempFile.exists()) tempFile.delete()
            }
        }
    }

    /**
     * Returns a decrypted InputStream reading directly from the encrypted file.
     * Reads the 16-byte IV from the header.
     */
    fun getDecryptedStream(trackId: String): InputStream? {
        val file = getFileForTrack(trackId)
        if (!file.exists()) return null
        
        try {
            val fis = FileInputStream(file)
            val iv = ByteArray(16)
            val bytesRead = fis.read(iv)
            if (bytesRead < 16) {
                fis.close()
                return null
            }
            
            val ivSpec = IvParameterSpec(iv)
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, ivSpec)
            
            return CipherInputStream(fis, cipher)
        } catch (e: Exception) {
            System.err.println("Error decrypting track $trackId: ${e.message}")
            return null
        }
    }

    fun clearCache() {
        try {
            cacheDir.listFiles()?.forEach { it.delete() }
        } catch (e: Exception) {
            System.err.println("Error clearing cache: ${e.message}")
        }
    }
}
