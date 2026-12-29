package com.stavemusic.player.security

import android.content.Context
import android.util.Base64
import com.stavemusic.player.StaveApp
import com.stavemusic.player.util.SecureStringStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Gestore crittografico ad alte prestazioni per i file audio scaricati offline.
 *
 * Architettura a busta sicura (Envelope Encryption):
 * 1. La chiave master a 256-bit viene generata con entropia crittografica sicura (SecureRandom).
 * 2. Viene salvata cifrata a riposo tramite AndroidKeyStore hardware (AES-256-GCM) usando SecureStringStore.
 * 3. In memoria viene caricata come standard SecretKeySpec, garantendo compatibilità totale
 *    con l'accelerazione hardware nativa BoringSSL/Conscrypt (AES/CTR/NoPadding) a oltre 1.5 GB/s
 *    senza limitazioni del driver TrustZone o eccezioni di IV personalizzato.
 */
class KeystoreUnavailableException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

object KeystoreHelper {
    private const val PREFS_NAME = "stave_offline_secure_prefs"
    private const val STORE_KEY = "offline_media_master_key_v1"
    private const val NAMESPACE_SECRET_KEY = "storage_namespace_hmac_secret_v1"
    private const val KEYSTORE_MAX_ATTEMPTS = 2
    const val TRANSFORMATION_CTR = "AES/CTR/NoPadding"
    const val TRANSFORMATION_GCM = "AES/GCM/NoPadding"
    const val CTR_IV_LENGTH = 16
    const val GCM_NONCE_LENGTH = 12
    const val GCM_TAG_LENGTH_BYTES = 16
    const val GCM_TAG_LENGTH_BITS = 128
    const val AEAD_CHUNK_SIZE = 64 * 1024 // 64 KB
    val MAGIC_AEAD_HEADER = "SON2".toByteArray(Charsets.US_ASCII)

    @Volatile
    private var cachedSecretKey: SecretKey? = null

    @Volatile
    private var cachedNamespaceSecret: ByteArray? = null

    private val cachedAccountKeys = java.util.concurrent.ConcurrentHashMap<String, SecretKey>()

    /**
     * Hook esclusivo per unit test JVM senza AndroidKeyStore (null in produzione).
     * Nessuna chiave statica hardcoded risiede mai nel source set `main`.
     */
    @Volatile
    internal var testMasterKeyProvider: (() -> SecretKey)? = null

    @Volatile
    internal var testNamespaceSecretProvider: (() -> ByteArray)? = null

    @Synchronized
    fun getOrCreateMasterKey(context: Context? = null): SecretKey {
        cachedSecretKey?.let { return it }

        testMasterKeyProvider?.let { provider ->
            return provider().also { cachedSecretKey = it }
        }

        val ctx = context ?: runCatching { StaveApp.instance }.getOrNull()
            ?: throw KeystoreUnavailableException("Context non disponibile per accedere ad AndroidKeyStore (master key)")

        var lastError: Throwable? = null
        repeat(KEYSTORE_MAX_ATTEMPTS) {
            try {
                val prefs = ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val store = SecureStringStore(prefs, namespace = "offline_storage")
                val storedBase64 = store.get(STORE_KEY)

                val rawBytes = if (!storedBase64.isNullOrBlank()) {
                    Base64.decode(storedBase64, Base64.NO_WRAP)
                } else {
                    val newBytes = ByteArray(32)
                    SecureRandom().nextBytes(newBytes)
                    store.putOrThrow(STORE_KEY, Base64.encodeToString(newBytes, Base64.NO_WRAP))
                    newBytes
                }

                if (rawBytes.size != 32) {
                    throw KeystoreUnavailableException("Lunghezza master key non valida: ${rawBytes.size} byte")
                }

                val key = SecretKeySpec(rawBytes, "AES")
                cachedSecretKey = key
                return key
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw KeystoreUnavailableException("AndroidKeyStore non disponibile per la master key offline (fail-closed)", lastError)
    }

    @Synchronized
    fun getOrCreateNamespaceSecret(context: Context? = null): ByteArray {
        cachedNamespaceSecret?.let { return it }

        testNamespaceSecretProvider?.let { provider ->
            return provider().also { cachedNamespaceSecret = it }
        }

        val ctx = context ?: runCatching { StaveApp.instance }.getOrNull()
            ?: throw KeystoreUnavailableException("Context non disponibile per accedere ad AndroidKeyStore (namespace secret)")

        var lastError: Throwable? = null
        repeat(KEYSTORE_MAX_ATTEMPTS) {
            try {
                val prefs = ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val store = SecureStringStore(prefs, namespace = "storage_secrets")
                val storedBase64 = store.get(NAMESPACE_SECRET_KEY)

                val rawBytes = if (!storedBase64.isNullOrBlank()) {
                    Base64.decode(storedBase64, Base64.NO_WRAP)
                } else {
                    val newBytes = ByteArray(32)
                    SecureRandom().nextBytes(newBytes)
                    store.putOrThrow(NAMESPACE_SECRET_KEY, Base64.encodeToString(newBytes, Base64.NO_WRAP))
                    newBytes
                }

                if (rawBytes.size != 32) {
                    throw KeystoreUnavailableException("Lunghezza namespace secret non valida: ${rawBytes.size} byte")
                }

                cachedNamespaceSecret = rawBytes
                return rawBytes
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw KeystoreUnavailableException("AndroidKeyStore non disponibile per il namespace secret (fail-closed)", lastError)
    }

    /**
     * Deriva un namespace di storage crittografico stabile e non invertibile per l'account
     * tramite HMAC-SHA256 con chiave custodita in Android Keystore.
     */
    fun accountNamespace(userId: String?, context: Context? = null): String {
        if (userId.isNullOrBlank()) return "anonymous"
        val secret = getOrCreateNamespaceSecret(context)
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        val hmac = mac.doFinal("sonora_storage_ns_$userId".toByteArray(Charsets.UTF_8))
        return "user_" + hmac.joinToString("") { "%02x".format(it) }.take(16)
    }

    /**
     * Deriva una chiave AES-256 specifica per l'account tramite HKDF-SHA256
     * legando master key dal Keystore, salt e namespace utente.
     */
    fun deriveAccountMediaKey(userId: String?, context: Context? = null): SecretKey {
        val ns = accountNamespace(userId, context)
        return cachedAccountKeys.computeIfAbsent(ns) {
            val masterKey = getOrCreateMasterKey(context)
            val salt = getOrCreateNamespaceSecret(context)
            val info = "sonora_account_media_key_$ns".toByteArray(Charsets.UTF_8)
            val derivedBytes = hkdfSha256(ikm = masterKey.encoded, salt = salt, info = info, length = 32)
            SecretKeySpec(derivedBytes, "AES")
        }
    }

    /**
     * Implementazione pura RFC 5869 HKDF-SHA256 (Extract and Expand).
     */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        val effectiveSalt = if (salt.isNotEmpty()) salt else ByteArray(32)
        mac.init(SecretKeySpec(effectiveSalt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)

        val result = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var round = 1
        while (offset < length) {
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(round.toByte())
            t = mac.doFinal()
            val toCopy = minOf(t.size, length - offset)
            System.arraycopy(t, 0, result, offset, toCopy)
            offset += toCopy
            round++
        }
        return result
    }

    /**
     * Genera un nuovo IV casuale da 16 byte per la cifratura legacy AES-CTR.
     */
    fun generateRandomIv(): ByteArray {
        val iv = ByteArray(CTR_IV_LENGTH)
        SecureRandom().nextBytes(iv)
        return iv
    }

    /**
     * Genera un nonce casuale da 12 byte per AES-GCM.
     */
    fun generateRandomGcmNonce(): ByteArray {
        val nonce = ByteArray(GCM_NONCE_LENGTH)
        SecureRandom().nextBytes(nonce)
        return nonce
    }

    /**
     * Deriva un nonce univoco a 12 byte per un chunk GCM combinando il baseNonce con l'indice di chunk.
     */
    fun computeChunkGcmNonce(baseNonce: ByteArray, chunkIndex: Long): ByteArray {
        val nonce = baseNonce.copyOf(GCM_NONCE_LENGTH)
        for (i in 0 until 8) {
            val shift = (7 - i) * 8
            val byteVal = ((chunkIndex ushr shift) and 0xFF).toByte()
            nonce[4 + i] = (nonce[4 + i].toInt() xor byteVal.toInt()).toByte()
        }
        return nonce
    }

    /**
     * Crea un Cipher AES/CTR per retrocompatibilità.
     */
    fun createCipher(mode: Int, iv: ByteArray, context: Context? = null, userId: String? = null): Cipher {
        val cipher = Cipher.getInstance(TRANSFORMATION_CTR)
        val secretKey = if (userId != null) deriveAccountMediaKey(userId, context) else getOrCreateMasterKey(context)
        cipher.init(mode, secretKey, IvParameterSpec(iv))
        return cipher
    }

    /**
     * Calcola l'IV incrementato per posizionare il Cipher AES-CTR all'offset desiderato (Seek O(1)).
     */
    fun computeIvForOffset(baseIv: ByteArray, byteOffset: Long): ByteArray {
        val blockOffset = byteOffset / 16
        val adjustedIv = baseIv.copyOf()
        var carry = blockOffset
        for (i in (CTR_IV_LENGTH - 1) downTo 0) {
            val sum = (adjustedIv[i].toInt() and 0xFF) + (carry and 0xFF)
            adjustedIv[i] = sum.toByte()
            carry = (carry ushr 8) + (sum ushr 8)
        }
        return adjustedIv
    }

    /**
     * Cifra un chunk di dati audio con AES-256-GCM.
     * Restituisce: [Ciphertext + 16 byte Tag].
     */
    fun encryptGcmChunk(
        chunkData: ByteArray,
        offset: Int,
        length: Int,
        nonce: ByteArray,
        key: SecretKey,
        aad: ByteArray? = null
    ): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION_GCM)
        val gcmSpec = javax.crypto.spec.GCMParameterSpec(GCM_TAG_LENGTH_BITS, nonce)
        cipher.init(Cipher.ENCRYPT_MODE, key, gcmSpec)
        if (aad != null && aad.isNotEmpty()) {
            cipher.updateAAD(aad)
        }
        return cipher.doFinal(chunkData, offset, length)
    }

    /**
     * Decifra un chunk di dati audio con AES-256-GCM, verificando l'autenticazione.
     * Genera AEADBadTagException se il ciphertext o l'AAD sono stati manomessi.
     */
    fun decryptGcmChunk(
        encryptedData: ByteArray,
        offset: Int,
        length: Int,
        nonce: ByteArray,
        key: SecretKey,
        aad: ByteArray? = null
    ): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION_GCM)
        val gcmSpec = javax.crypto.spec.GCMParameterSpec(GCM_TAG_LENGTH_BITS, nonce)
        cipher.init(Cipher.DECRYPT_MODE, key, gcmSpec)
        if (aad != null && aad.isNotEmpty()) {
            cipher.updateAAD(aad)
        }
        return cipher.doFinal(encryptedData, offset, length)
    }

    /**
     * Resetta la cache e gli eventuali hook di test (usato esclusivamente nei test).
     */
    internal fun resetCacheForTesting() {
        cachedSecretKey = null
        cachedNamespaceSecret = null
        cachedAccountKeys.clear()
        testMasterKeyProvider = null
        testNamespaceSecretProvider = null
    }
}
