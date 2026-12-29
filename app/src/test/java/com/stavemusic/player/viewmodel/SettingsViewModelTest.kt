package com.stavemusic.player.viewmodel

import android.content.SharedPreferences
import com.stavemusic.player.ui.theme.ThemeMode
import com.stavemusic.player.ui.theme.VisualProfile
import com.stavemusic.player.ui.theme.resolveDarkTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()
        val listeners = CopyOnWriteArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()

        override fun getAll(): MutableMap<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listeners.addIfAbsent(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listeners.remove(listener)
        }

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) removals.add(key)
            }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                val changedKeys = mutableSetOf<String>()
                if (clearAll) {
                    changedKeys.addAll(data.keys)
                    data.clear()
                }
                removals.forEach { k ->
                    if (data.remove(k) != null) changedKeys.add(k)
                }
                pending.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                    changedKeys.add(k)
                }
                changedKeys.forEach { k ->
                    listeners.forEach { it.onSharedPreferenceChanged(this@InMemorySharedPreferences, k) }
                }
            }
        }
    }

    @Test
    fun settingsMutations_persistOffMainViaIoDispatcherAndSyncExternalUpdates() = runTest {
        val prefs = InMemorySharedPreferences()
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val vm = SettingsViewModel(prefs = prefs, ioDispatcher = ioDispatcher)

        assertEquals(1, prefs.listeners.size)
        assertEquals(VisualProfile.IMMERSIVE, vm.visualProfile.value)

        // Mutazione locale: StateFlow si aggiorna subito, scrittura prefs differita al ioDispatcher
        vm.setVisualProfile(VisualProfile.BALANCED)
        vm.toggleDataSaver(true)
        assertEquals(VisualProfile.BALANCED, vm.visualProfile.value)
        assertTrue(vm.dataSaver.value)
        assertFalse("Prima di avanzare ioDispatcher la scrittura sincrona su prefs non deve essere avvenuta", prefs.contains("setting_data_saver"))

        advanceUntilIdle()
        assertEquals(VisualProfile.BALANCED.name, prefs.getString("setting_visual_profile", null))
        assertTrue(prefs.getBoolean("setting_data_saver", false))

        // Mutazione esterna (es. backup restore / MusicViewModel) si propaga senza split-brain
        prefs.edit().putBoolean("setting_volume_norm", false).putString("setting_download_quality", "Massima (320 kbps)").apply()
        assertFalse(vm.volumeNormalization.value)
        assertEquals("Massima (320 kbps)", vm.downloadQuality.value)

        // release() rimuove il listener senza leak
        vm.release()
        assertTrue(prefs.listeners.isEmpty())
    }

    @Test
    fun themeMode_defaultsToDark_persistsOffMain_andSyncsExternalUpdates() = runTest {
        val prefs = InMemorySharedPreferences()
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val vm = SettingsViewModel(prefs = prefs, ioDispatcher = ioDispatcher)

        assertEquals(ThemeMode.DARK, vm.themeMode.value)

        vm.setThemeMode(ThemeMode.LIGHT)
        assertEquals(ThemeMode.LIGHT, vm.themeMode.value)
        assertFalse("Scrittura themeMode deve essere differita su ioDispatcher", prefs.contains("setting_theme_mode"))

        advanceUntilIdle()
        assertEquals(ThemeMode.LIGHT.name, prefs.getString("setting_theme_mode", null))

        prefs.edit().putString("setting_theme_mode", ThemeMode.SYSTEM.name).apply()
        assertEquals(ThemeMode.SYSTEM, vm.themeMode.value)

        vm.release()
    }

    @Test
    fun resolveDarkTheme_mapsSystemDarkAndLightModesAccurately() {
        assertTrue(resolveDarkTheme(ThemeMode.DARK, systemInDarkTheme = false))
        assertTrue(resolveDarkTheme(ThemeMode.DARK, systemInDarkTheme = true))
        assertFalse(resolveDarkTheme(ThemeMode.LIGHT, systemInDarkTheme = false))
        assertFalse(resolveDarkTheme(ThemeMode.LIGHT, systemInDarkTheme = true))
        assertTrue(resolveDarkTheme(ThemeMode.SYSTEM, systemInDarkTheme = true))
        assertFalse(resolveDarkTheme(ThemeMode.SYSTEM, systemInDarkTheme = false))
    }
}
