package com.stavemusic.player.viewmodel

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.stavemusic.player.ui.theme.ThemeMode
import com.stavemusic.player.ui.theme.VisualProfile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val prefs: SharedPreferences,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private companion object {
        const val KEY_THEME_MODE = "setting_theme_mode"
        const val KEY_VISUAL_PROFILE = "setting_visual_profile"
        const val KEY_AUDIO_QUALITY = "setting_audio_quality"
        const val KEY_VOLUME_NORM = "setting_volume_norm"
        const val KEY_WIFI_ONLY = "setting_wifi_only"
        const val KEY_DATA_SAVER = "setting_data_saver"
        const val KEY_DOWNLOAD_QUALITY = "setting_download_quality"
        const val KEY_AUTO_DOWNLOAD_FAVORITES = "setting_auto_download_favorites"
    }

    // --- StateFlows ---

    private fun readThemeMode(): ThemeMode = runCatching {
        ThemeMode.valueOf(
            prefs.getString(KEY_THEME_MODE, ThemeMode.DARK.name) ?: ThemeMode.DARK.name
        )
    }.getOrDefault(ThemeMode.DARK)

    private val _themeMode = MutableStateFlow(readThemeMode())
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private fun readVisualProfile(): VisualProfile = runCatching {
        VisualProfile.valueOf(
            prefs.getString(KEY_VISUAL_PROFILE, VisualProfile.IMMERSIVE.name) ?: VisualProfile.IMMERSIVE.name
        )
    }.getOrDefault(VisualProfile.IMMERSIVE)

    private val _visualProfile = MutableStateFlow(readVisualProfile())
    val visualProfile: StateFlow<VisualProfile> = _visualProfile.asStateFlow()

    private val _audioQuality = MutableStateFlow(
        prefs.getString(KEY_AUDIO_QUALITY, "Automatica") ?: "Automatica"
    )
    val audioQuality: StateFlow<String> = _audioQuality.asStateFlow()

    private val _volumeNormalization = MutableStateFlow(
        prefs.getBoolean(KEY_VOLUME_NORM, true)
    )
    val volumeNormalization: StateFlow<Boolean> = _volumeNormalization.asStateFlow()

    private val _wifiOnlyDownload = MutableStateFlow(
        prefs.getBoolean(KEY_WIFI_ONLY, true)
    )
    val wifiOnlyDownload: StateFlow<Boolean> = _wifiOnlyDownload.asStateFlow()

    private val _dataSaver = MutableStateFlow(
        prefs.getBoolean(KEY_DATA_SAVER, false)
    )
    val dataSaver: StateFlow<Boolean> = _dataSaver.asStateFlow()

    private val _downloadQuality = MutableStateFlow(
        prefs.getString(KEY_DOWNLOAD_QUALITY, "Alta (256 kbps)") ?: "Alta (256 kbps)"
    )
    val downloadQuality: StateFlow<String> = _downloadQuality.asStateFlow()

    private val _autoDownloadFavorites = MutableStateFlow(
        prefs.getBoolean(KEY_AUTO_DOWNLOAD_FAVORITES, false)
    )
    val autoDownloadFavorites: StateFlow<Boolean> = _autoDownloadFavorites.asStateFlow()

    // Riallinea lo stato se altre componenti (es. restore backup o MusicViewModel) aggiornano le prefs.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            null -> reloadAllFromPrefs()
            KEY_THEME_MODE -> _themeMode.value = readThemeMode()
            KEY_VISUAL_PROFILE -> _visualProfile.value = readVisualProfile()
            KEY_AUDIO_QUALITY -> _audioQuality.value = prefs.getString(KEY_AUDIO_QUALITY, "Automatica") ?: "Automatica"
            KEY_VOLUME_NORM -> _volumeNormalization.value = prefs.getBoolean(KEY_VOLUME_NORM, true)
            KEY_WIFI_ONLY -> _wifiOnlyDownload.value = prefs.getBoolean(KEY_WIFI_ONLY, true)
            KEY_DATA_SAVER -> _dataSaver.value = prefs.getBoolean(KEY_DATA_SAVER, false)
            KEY_DOWNLOAD_QUALITY -> _downloadQuality.value = prefs.getString(KEY_DOWNLOAD_QUALITY, "Alta (256 kbps)") ?: "Alta (256 kbps)"
            KEY_AUTO_DOWNLOAD_FAVORITES -> _autoDownloadFavorites.value = prefs.getBoolean(KEY_AUTO_DOWNLOAD_FAVORITES, false)
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
    }

    private fun reloadAllFromPrefs() {
        _themeMode.value = readThemeMode()
        _visualProfile.value = readVisualProfile()
        _audioQuality.value = prefs.getString(KEY_AUDIO_QUALITY, "Automatica") ?: "Automatica"
        _volumeNormalization.value = prefs.getBoolean(KEY_VOLUME_NORM, true)
        _wifiOnlyDownload.value = prefs.getBoolean(KEY_WIFI_ONLY, true)
        _dataSaver.value = prefs.getBoolean(KEY_DATA_SAVER, false)
        _downloadQuality.value = prefs.getString(KEY_DOWNLOAD_QUALITY, "Alta (256 kbps)") ?: "Alta (256 kbps)"
        _autoDownloadFavorites.value = prefs.getBoolean(KEY_AUTO_DOWNLOAD_FAVORITES, false)
    }

    private fun persistAsync(block: SharedPreferences.Editor.() -> Unit) {
        viewModelScope.launch(ioDispatcher) {
            prefs.edit { block() }
        }
    }

    // --- Mutations ---

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        persistAsync { putString(KEY_THEME_MODE, mode.name) }
    }

    fun setVisualProfile(profile: VisualProfile) {
        _visualProfile.value = profile
        persistAsync { putString(KEY_VISUAL_PROFILE, profile.name) }
    }

    fun setAudioQuality(quality: String) {
        _audioQuality.value = quality
        persistAsync { putString(KEY_AUDIO_QUALITY, quality) }
    }

    fun setDownloadQuality(quality: String) {
        _downloadQuality.value = quality
        persistAsync { putString(KEY_DOWNLOAD_QUALITY, quality) }
    }

    fun toggleAutoDownloadFavorites(enabled: Boolean) {
        _autoDownloadFavorites.value = enabled
        persistAsync { putBoolean(KEY_AUTO_DOWNLOAD_FAVORITES, enabled) }
    }

    fun toggleVolumeNormalization(enabled: Boolean) {
        _volumeNormalization.value = enabled
        persistAsync { putBoolean(KEY_VOLUME_NORM, enabled) }
    }

    fun toggleWifiOnlyDownload(enabled: Boolean) {
        _wifiOnlyDownload.value = enabled
        persistAsync { putBoolean(KEY_WIFI_ONLY, enabled) }
    }

    fun toggleDataSaver(enabled: Boolean) {
        _dataSaver.value = enabled
        persistAsync { putBoolean(KEY_DATA_SAVER, enabled) }
    }

    fun release() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
    }

    override fun onCleared() {
        super.onCleared()
        release()
    }

    // --- Factory ---

    class Factory(private val prefs: SharedPreferences) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SettingsViewModel(prefs) as T
        }
    }
}
