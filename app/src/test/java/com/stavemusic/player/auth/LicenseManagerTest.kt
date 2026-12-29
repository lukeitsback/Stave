package com.stavemusic.player.auth

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.stavemusic.player.util.SecureStringStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit test su LicenseManager:
 * - derivazione deterministica device id (DEV-XXXX-YYYY)
 * - regressione F-01: cold-start post-attivazione Pro senza ClassCastException e senza wipe di sonora_device_id
 * - migrazione pulita da SharedPreferences legacy (Boolean/Long/String in chiaro)
 */
class LicenseManagerTest {

    private val deviceIdRegex = Regex(
        "^DEV-[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{4}-[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{4}$"
    )

    @Before
    fun setUp() {
        LicenseManager.resetCacheForTesting(clearTestingHooks = true)
    }

    @After
    fun tearDown() {
        LicenseManager.resetCacheForTesting(clearTestingHooks = true)
    }

    @Test
    fun deviceIdHasStableDevFormat() {
        assertTrue(deviceIdRegex.matches(LicenseManager.buildDeviceId("fingerprint-abc")))
    }

    @Test
    fun deviceIdIsDeterministicPerFingerprint() {
        assertEquals(
            LicenseManager.buildDeviceId("android-id-123"),
            LicenseManager.buildDeviceId("android-id-123")
        )
    }

    @Test
    fun differentFingerprintsYieldDifferentIds() {
        assertNotEquals(
            LicenseManager.buildDeviceId("android-id-123"),
            LicenseManager.buildDeviceId("android-id-456")
        )
    }

    @Test
    fun coldStartAfterProActivationDoesNotThrowClassCastAndPreservesDeviceId() {
        val prefs = InMemorySharedPreferences()
        val fakeContext = fakeContext()
        val installHook = {
            LicenseManager.prefsProviderForTesting = { prefs }
            LicenseManager.storeFactoryForTesting = { FakeEncryptedStore(it) }
        }

        // Sessione 1: genera device ID e attiva una licenza Pro (scrive String cifrate enc:v1:...)
        installHook()
        val firstDeviceId = LicenseManager.getDeviceId(fakeContext)
        assertTrue(deviceIdRegex.matches(firstDeviceId))
        LicenseManager.markActivated(fakeContext, "SONORA-PRO-TEST")
        assertTrue(LicenseManager.isActivated(fakeContext))
        assertEquals("SONORA-PRO-TEST", LicenseManager.getSavedCode(fakeContext))

        // Verifica che le chiavi in SharedPreferences siano effettivamente String cifrate
        assertTrue((prefs.all[LicenseManager.KEY_ACTIVATED] as String).startsWith(SecureStringStore.PREFIX))
        assertTrue((prefs.all[LicenseManager.KEY_ACTIVATION_DATE] as String).startsWith(SecureStringStore.PREFIX))
        assertTrue((prefs.all[LicenseManager.KEY_DEVICE_ID] as String).startsWith(SecureStringStore.PREFIX))

        // Simula anche uno stato pre-fix dove il flag migrated_v2 non era ancora stato scritto
        prefs.edit().remove(LicenseManager.KEY_MIGRATED_V2).apply()

        // Sessione 2 (Cold Start): azzera la cache in RAM mantenendo le prefs persistenti
        LicenseManager.resetCacheForTesting(clearTestingHooks = false)

        // Prima del fix F-01 qui scoppiava ClassCastException: String cannot be cast to Boolean
        // e KEY_DEVICE_ID veniva rimosso da prefs!
        assertTrue(LicenseManager.isActivated(fakeContext))
        assertEquals("SONORA-PRO-TEST", LicenseManager.getSavedCode(fakeContext))
        assertEquals(firstDeviceId, LicenseManager.getDeviceId(fakeContext))

        // Sessione 3 (Ulteriore Cold Start): idempotenza confermata
        LicenseManager.resetCacheForTesting(clearTestingHooks = false)
        assertTrue(LicenseManager.isActivated(fakeContext))
        assertEquals(firstDeviceId, LicenseManager.getDeviceId(fakeContext))
    }

    @Test
    fun legacyPlaintextBooleanAndLongPreferencesMigrateCleanlyWithoutDataLoss() {
        val prefs = InMemorySharedPreferences().apply {
            edit()
                .putBoolean(LicenseManager.KEY_ACTIVATED, true)
                .putString(LicenseManager.KEY_CODE, "SONORA-VIP-2026")
                .putLong(LicenseManager.KEY_ACTIVATION_DATE, 1733090000000L)
                .putString(LicenseManager.KEY_DEVICE_ID, "DEV-ABCD-EFGH")
                .apply()
        }
        val fakeContext = fakeContext()
        LicenseManager.prefsProviderForTesting = { prefs }
        LicenseManager.storeFactoryForTesting = { FakeEncryptedStore(it) }

        assertTrue(LicenseManager.isActivated(fakeContext))
        assertEquals("SONORA-VIP-2026", LicenseManager.getSavedCode(fakeContext))
        assertEquals("DEV-ABCD-EFGH", LicenseManager.getDeviceId(fakeContext))
        assertTrue((prefs.all[LicenseManager.KEY_ACTIVATED] as String).startsWith(SecureStringStore.PREFIX))
        assertTrue((prefs.all[LicenseManager.KEY_DEVICE_ID] as String).startsWith(SecureStringStore.PREFIX))

        // Cold start successivo dopo migrazione
        LicenseManager.resetCacheForTesting(clearTestingHooks = false)
        assertTrue(LicenseManager.isActivated(fakeContext))
        assertEquals("SONORA-VIP-2026", LicenseManager.getSavedCode(fakeContext))
        assertEquals("DEV-ABCD-EFGH", LicenseManager.getDeviceId(fakeContext))
    }

    @Test
    fun legacyInactiveBooleanIsCleanedWithoutClassCast() {
        val prefs = InMemorySharedPreferences().apply {
            edit()
                .putBoolean(LicenseManager.KEY_ACTIVATED, false)
                .putLong(LicenseManager.KEY_ACTIVATION_DATE, 0L)
                .apply()
        }
        val fakeContext = fakeContext()
        LicenseManager.prefsProviderForTesting = { prefs }
        LicenseManager.storeFactoryForTesting = { FakeEncryptedStore(it) }

        assertFalse(LicenseManager.isActivated(fakeContext))
        assertFalse(prefs.contains(LicenseManager.KEY_ACTIVATED))
    }

    private fun fakeContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    private class FakeEncryptedStore(private val prefs: SharedPreferences) : LicenseManager.ValueStore {
        override fun get(key: String): String? {
            val raw = prefs.getString(key, null) ?: return null
            return if (raw.startsWith(SecureStringStore.PREFIX)) {
                raw.removePrefix(SecureStringStore.PREFIX)
            } else {
                raw
            }
        }

        override fun put(key: String, value: String?) {
            if (value.isNullOrBlank()) {
                remove(key)
            } else {
                prefs.edit().putString(key, "${SecureStringStore.PREFIX}$value").apply()
            }
        }

        override fun remove(vararg keys: String) {
            val editor = prefs.edit()
            keys.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)

        override fun getString(key: String?, defValue: String?): String? {
            val v = map[key] ?: return defValue
            return v as String
        }

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            val v = map[key] ?: return defValues
            return v as MutableSet<String>
        }

        override fun getInt(key: String?, defValue: Int): Int {
            val v = map[key] ?: return defValue
            return v as Int
        }

        override fun getLong(key: String?, defValue: Long): Long {
            val v = map[key] ?: return defValue
            return v as Long
        }

        override fun getFloat(key: String?, defValue: Float): Float {
            val v = map[key] ?: return defValue
            return v as Float
        }

        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            val v = map[key] ?: return defValue
            return v as Boolean
        }

        override fun contains(key: String?): Boolean = map.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) { removals.add(key); pending.remove(key) } }
            override fun clear() = apply { clearAll = true; pending.clear(); removals.clear() }
            override fun commit(): Boolean {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                return true
            }
            override fun apply() { commit() }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
