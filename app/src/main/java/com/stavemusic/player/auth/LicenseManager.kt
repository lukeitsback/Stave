package com.stavemusic.player.auth

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.stavemusic.player.network.LicenseRedeemRequest
import com.stavemusic.player.network.NetworkClient
import com.stavemusic.player.util.SecureStringStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.util.UUID

/**
 * Device-bound license activation. Redemption is server-only: the app deliberately holds no
 * secret and no offline verification path, so a code is worth something only if the backend
 * knows it (status AVAILABLE) and burns it on first use.
 *
 * All sensitive activation keys and device tokens are encrypted via Android Keystore (AES-GCM).
 */
object LicenseManager {
    private const val PREFS_NAME = "stave_license_prefs"
    internal const val KEY_ACTIVATED = "is_activated"
    internal const val KEY_CODE = "activated_code"
    internal const val KEY_DEVICE_ID = "stave_device_id"
    internal const val KEY_ACTIVATION_DATE = "activation_date"
    internal const val KEY_MIGRATED_V2 = "license_migrated_v2"
    private const val CHARSET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

    internal interface ValueStore {
        fun get(key: String): String?
        fun put(key: String, value: String?)
        fun remove(vararg keys: String)
    }

    private class SecureStoreAdapter(private val delegate: SecureStringStore) : ValueStore {
        override fun get(key: String): String? = delegate.get(key)
        override fun put(key: String, value: String?) = delegate.put(key, value)
        override fun remove(vararg keys: String) = delegate.remove(*keys)
    }

    private val _isActivatedFlow = MutableStateFlow(false)
    val isActivatedFlow: StateFlow<Boolean> = _isActivatedFlow.asStateFlow()

    @Volatile
    private var secureStore: ValueStore? = null

    @Volatile
    internal var prefsProviderForTesting: ((Context) -> SharedPreferences)? = null

    @Volatile
    internal var storeFactoryForTesting: ((SharedPreferences) -> ValueStore)? = null

    private fun getStore(context: Context): ValueStore {
        return secureStore ?: synchronized(this) {
            secureStore ?: run {
                val prefs = prefsProviderForTesting?.invoke(context)
                    ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val store = storeFactoryForTesting?.invoke(prefs)
                    ?: SecureStoreAdapter(SecureStringStore(prefs, namespace = "license"))
                // Migrazione sicura e idempotente dei valori legacy in chiaro (tipi Boolean/Long/String).
                migrateLegacyPlaintext(prefs, store)
                store.also { secureStore = it }
            }
        }
    }

    /**
     * Migra una sola volta eventuali valori legacy in chiaro (Boolean/Long/String non cifrati)
     * in valori cifrati String (`enc:v1:...`), evitando `ClassCastException` quando le stesse chiavi
     * contengono già stringhe cifrate e senza mai rimuovere chiavi appena riscritte da `store.put()`.
     */
    internal fun migrateLegacyPlaintext(prefs: SharedPreferences, store: ValueStore) {
        if (runCatching { prefs.getBoolean(KEY_MIGRATED_V2, false) }.getOrDefault(false)) {
            return
        }

        val allEntries = runCatching { prefs.all }.getOrDefault(emptyMap())
        val rawActivated = allEntries[KEY_ACTIVATED]
        val rawCode = allEntries[KEY_CODE]
        val rawDeviceId = allEntries[KEY_DEVICE_ID]
        val rawDate = allEntries[KEY_ACTIVATION_DATE]

        val legacyActivated = rawActivated as? Boolean
        val legacyCode = (rawCode as? String)?.takeIf { it.isNotBlank() && !it.startsWith(SecureStringStore.PREFIX) }
        val legacyDeviceId = (rawDeviceId as? String)?.takeIf { it.isNotBlank() && !it.startsWith(SecureStringStore.PREFIX) }
        val legacyDate = (rawDate as? Number)?.toLong()

        val cleanupEditor = prefs.edit()
        var needsCleanup = false

        if (legacyActivated == true && !legacyCode.isNullOrBlank()) {
            // store.put() sovrascrive la chiave con una String cifrata: NON va rimossa dopo!
            store.put(KEY_ACTIVATED, "true")
            store.put(KEY_CODE, legacyCode)
            if (legacyDate != null && legacyDate > 0L) {
                store.put(KEY_ACTIVATION_DATE, legacyDate.toString())
            } else if (rawDate != null && rawDate !is String) {
                cleanupEditor.remove(KEY_ACTIVATION_DATE)
                needsCleanup = true
            }
        } else {
            // Rimuovi solo eventuali tipi legacy non-String (es. Boolean=false o Long=0L) che causerebbero
            // ClassCastException su prefs.getString(), preservando integralmente eventuali String cifrate.
            if (rawActivated != null && rawActivated !is String) {
                cleanupEditor.remove(KEY_ACTIVATED)
                needsCleanup = true
            }
            if (rawDate != null && rawDate !is String) {
                cleanupEditor.remove(KEY_ACTIVATION_DATE)
                needsCleanup = true
            }
            if (legacyCode != null) {
                store.put(KEY_CODE, legacyCode)
            }
        }

        if (legacyDeviceId != null) {
            // Sovrascrive in-place con il valore cifrato senza cancellarlo dopo.
            store.put(KEY_DEVICE_ID, legacyDeviceId)
        } else if (rawDeviceId != null && rawDeviceId !is String) {
            cleanupEditor.remove(KEY_DEVICE_ID)
            needsCleanup = true
        }

        cleanupEditor.putBoolean(KEY_MIGRATED_V2, true)
        if (needsCleanup) {
            cleanupEditor.apply()
        } else {
            cleanupEditor.apply()
        }
    }

    internal fun resetCacheForTesting(clearTestingHooks: Boolean = false) {
        synchronized(this) {
            secureStore = null
            _isActivatedFlow.value = false
            if (clearTestingHooks) {
                prefsProviderForTesting = null
                storeFactoryForTesting = null
            }
        }
    }

    /**
     * Gets or generates the permanent Unique Device ID for this device.
     * Formatted as DEV-XXXX-YYYY (e.g. DEV-8F2K-9X4M).
     */
    fun getDeviceId(context: Context): String {
        val store = getStore(context)
        val existing = store.get(KEY_DEVICE_ID)
        if (!existing.isNullOrBlank()) {
            return existing
        }

        // Generate persistent hardware/app installation fingerprint
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()

        val raw = if (androidId.isNotBlank() && androidId != "9774d56d682e549c") {
            androidId
        } else {
            UUID.randomUUID().toString()
        }

        val generated = buildDeviceId(raw)
        store.put(KEY_DEVICE_ID, generated)
        return generated
    }

    /** Derives the stable DEV-XXXX-YYYY id from a raw fingerprint (pure, JVM-testable). */
    fun buildDeviceId(raw: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(raw.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02X".format(it) }

        val p1 = StringBuilder()
        for (i in 0 until 8 step 2) {
            p1.append(CHARSET[hex.substring(i, i + 2).toInt(16) % CHARSET.length])
        }
        val p2 = StringBuilder()
        for (i in 8 until 16 step 2) {
            p2.append(CHARSET[hex.substring(i, i + 2).toInt(16) % CHARSET.length])
        }

        return "DEV-${p1.take(4)}-${p2.take(4)}"
    }

    /**
     * Whether a license was redeemed on this device. The saved code was granted by the
     * backend at redemption time; re-validating it locally would add nothing because the
     * source of truth is the server.
     */
    fun isActivated(context: Context): Boolean {
        val store = getStore(context)
        val activated = store.get(KEY_ACTIVATED)?.toBooleanStrictOrNull() ?: false
        val code = store.get(KEY_CODE)
        val isAct = activated && !code.isNullOrBlank()
        _isActivatedFlow.value = isAct
        return isAct
    }

    /**
     * Redeems [rawCode] against the backend, bound to this device. Returns Pair(success, message).
     * Requires connectivity: there is intentionally no offline activation.
     */
    suspend fun activate(context: Context, rawCode: String): Pair<Boolean, String> {
        val cleaned = rawCode.trim().uppercase()
        val deviceId = getDeviceId(context)

        return try {
            val response = NetworkClient.tryBackends(requireSecure = true) { api ->
                api.redeemLicense(LicenseRedeemRequest(code = cleaned, device_id = deviceId))
            }
            if (response.success) {
                markActivated(context, cleaned)
                Pair(true, response.message)
            } else {
                Pair(false, response.message)
            }
        } catch (e: retrofit2.HttpException) {
            val errorBody = e.response()?.errorBody()?.string().orEmpty()
            if (errorBody.contains("già utilizzato", ignoreCase = true)) {
                Pair(false, "Questo codice è già stato utilizzato su un altro dispositivo.")
            } else if (errorBody.contains("revocato", ignoreCase = true)) {
                Pair(false, "Questo codice di licenza è stato revocato.")
            } else {
                Pair(false, "Codice non valido o non riconosciuto.")
            }
        } catch (e: Exception) {
            Pair(false, "Connessione al server non riuscita: le licenze si attivano solo online. Riprova con la connessione attiva.")
        }
    }

    internal fun markActivated(context: Context, code: String) {
        val store = getStore(context)
        store.put(KEY_ACTIVATED, "true")
        store.put(KEY_CODE, code)
        store.put(KEY_ACTIVATION_DATE, System.currentTimeMillis().toString())
        _isActivatedFlow.value = true
    }

    fun getSavedCode(context: Context): String? {
        return getStore(context).get(KEY_CODE)
    }

    fun deactivate(context: Context) {
        getStore(context).remove(KEY_ACTIVATED, KEY_CODE, KEY_ACTIVATION_DATE)
        _isActivatedFlow.value = false
    }
}

