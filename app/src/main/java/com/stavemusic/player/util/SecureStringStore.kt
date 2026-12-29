package com.stavemusic.player.util

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Small Android Keystore-backed string store. Values remain in SharedPreferences only as
 * authenticated ciphertext; legacy plaintext values are migrated the first time they are read.
 */
class SecureStringStore(
    private val preferences: SharedPreferences,
    namespace: String,
) {
    private val keyAlias = "sonora.secure.${namespace.replace(Regex("[^A-Za-z0-9_.-]"), "_")}"

    fun get(key: String): String? {
        val stored = runCatching { preferences.getString(key, null) }.getOrNull() ?: return null
        if (!stored.startsWith(PREFIX)) {
            return runCatching {
                put(key, stored)
                stored
            }.getOrNull()
        }
        return runCatching { decrypt(stored) }
            .getOrElse {
                // A restored preference cannot be decrypted if Android intentionally removed
                // the device-bound key. Discard it and require a fresh OAuth login.
                preferences.edit().remove(key).apply()
                null
            }
    }

    fun put(key: String, value: String?) {
        runCatching { putOrThrow(key, value) }
    }

    /**
     * Cifra e salva [value] su [preferences], lanciando un'eccezione se il Keystore hardware
     * non è disponibile (fail-closed, usato da componenti crittografici come KeystoreHelper).
     */
    fun putOrThrow(key: String, value: String?) {
        if (value.isNullOrBlank()) {
            remove(key)
            return
        }
        val encrypted = try {
            encrypt(value)
        } catch (error: Throwable) {
            // In caso di chiave hardware invalidata (es. reset PIN lockscreen), pulisci e rigenera
            handleKeyStoreError(error)
            encrypt(value)
        }
        val committed = preferences.edit().putString(key, encrypted).commit()
        if (!committed) {
            throw IllegalStateException("Impossibile persistere il valore cifrato per la chiave '$key'")
        }
    }

    fun remove(vararg keys: String) {
        preferences.edit().apply {
            keys.forEach(::remove)
        }.apply()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return buildString {
            append(PREFIX)
            append(Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            append(':')
            append(Base64.encodeToString(encrypted, Base64.NO_WRAP))
        }
    }

    private fun decrypt(value: String): String {
        val parts = value.removePrefix(PREFIX).split(':', limit = 2)
        require(parts.size == 2) { "Formato cifrato non valido" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            secretKey(),
            GCMParameterSpec(GCM_TAG_BITS, Base64.decode(parts[0], Base64.NO_WRAP)),
        )
        return cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)).toString(Charsets.UTF_8)
    }

    private fun handleKeyStoreError(error: Throwable) {
        synchronized(KEY_CREATION_LOCK) {
            runCatching {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (keyStore.containsAlias(keyAlias)) {
                    keyStore.deleteEntry(keyAlias)
                }
            }
        }
    }

    private fun secretKey(): SecretKey = synchronized(KEY_CREATION_LOCK) {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        var key = runCatching { keyStore.getKey(keyAlias, null) as? SecretKey }.getOrNull()
        if (key == null) {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            key = generator.generateKey()
        }
        key
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PREFIX = "enc:v1:"
        private const val GCM_TAG_BITS = 128
        private val KEY_CREATION_LOCK = Any()
    }
}
