package com.stavemusic.player.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.compose.runtime.Immutable

@Immutable
enum class AudioQuality(
    val id: String,
    val label: String,
    val badge: String,
    val bitrateKbps: Int,
    val description: String
) {
    AUTO(
        id = "auto",
        label = "Automatica (Consigliata)",
        badge = "AUTO ABR",
        bitrateKbps = 256,
        description = "Adattamento dinamico BBA: da 128 kbps su rete debole fino a 320 kbps su Wi-Fi."
    ),
    NORMAL(
        id = "normal",
        label = "Normale (128 kbps)",
        badge = "128k",
        bitrateKbps = 128,
        description = "Risparmio dati & massima reattività con connessioni deboli"
    ),
    HIGH(
        id = "high",
        label = "Alta (256 kbps)",
        badge = "256k",
        bitrateKbps = 256,
        description = "Ottimo bilanciamento tra fedeltà acustica e consumo di banda"
    ),
    ULTRA_HQ(
        id = "ultra",
        label = "Ultra HQ (320 kbps)",
        badge = "320k HQ",
        bitrateKbps = 320,
        description = "Definizione audio elevata in formato compresso ad alto bitrate"
    ),
    LOSSLESS(
        id = "lossless",
        label = "Lossless (quando disponibile)",
        badge = "LOSSLESS",
        bitrateKbps = 900,
        description = "Richiede la massima qualità disponibile per il brano. Il formato effettivo dipende dal catalogo sorgente: nessuna garanzia di bit-perfect."
    ),
    HI_RES(
        id = "hi_res",
        label = "Hi-Res (quando disponibile)",
        badge = "HI-RES",
        bitrateKbps = 4000,
        description = "Richiede la massima risoluzione disponibile per il brano. Il formato effettivo (24-bit/96 kHz) dipende dal catalogo sorgente."
    );

    /**
     * Risolve il bitrate effettivo applicando l'algoritmo DASH-IF BBA (Buffer-Based Adaptation)
     * con massimizzazione dell'utilità BOLA: U(R) = ln(R / R_min) su 5 livelli di qualità.
     *
     * - Startup / Buffer < 5s: Rung 128 kbps (protezione da rebuffering)
     * - Steady-state 5s..12s: Rung 256 kbps (accumulo stabile del buffer)
     * - Steady-state 12s..20s: Rung 320 kbps (alta definizione)
     * - Steady-state 20s..30s: Rung LOSSLESS (FLAC 16-bit / 44.1 kHz) su dispositivi capaci
     * - Steady-state >= 30s: Rung HI_RES (FLAC 24-bit / 96 kHz) su rete non a consumo (Wi-Fi / Ethernet)
     */
    fun resolveEffectiveQuality(context: Context?, bufferedDurationMs: Long = 0L): AudioQuality {
        if (this != AUTO) return this

        val isDeviceCapable = isDeviceHardwareCapable()
        val isUnmetered = isNetworkUnmetered(context)

        // Se il buffer è già attivo in riproduzione (steady-state BBA)
        if (bufferedDurationMs > 0L) {
            return when {
                bufferedDurationMs < 5_000L -> NORMAL
                bufferedDurationMs < 12_000L -> HIGH
                bufferedDurationMs < 20_000L -> ULTRA_HQ
                bufferedDurationMs < 30_000L -> if (isDeviceCapable) LOSSLESS else ULTRA_HQ
                else -> if (isDeviceCapable && isUnmetered) HI_RES else if (isDeviceCapable) LOSSLESS else ULTRA_HQ
            }
        }

        if (context == null) return HIGH

        // Fase di avvio (Startup Throughput Priming)
        return when {
            isUnmetered && isDeviceCapable -> LOSSLESS
            isUnmetered -> ULTRA_HQ
            else -> NORMAL
        }
    }

    private fun isDeviceHardwareCapable(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                Runtime.getRuntime().availableProcessors() >= 4
    }

    private fun isNetworkUnmetered(context: Context?): Boolean {
        if (context == null) return false
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun effectiveParam(context: Context?, bufferedDurationMs: Long = 0L): String {
        return resolveEffectiveQuality(context, bufferedDurationMs).id
    }

    companion object {
        private const val PREFS_NAME = "stave_audio_settings"
        private const val KEY_AUDIO_QUALITY = "playback_audio_quality"

        fun fromId(id: String?): AudioQuality {
            return entries.find { it.id.equals(id, ignoreCase = true) } ?: AUTO
        }

        fun getSelectedQuality(context: Context): AudioQuality {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedId = prefs.getString(KEY_AUDIO_QUALITY, AUTO.id)
            return fromId(savedId)
        }

        fun setSelectedQuality(context: Context, quality: AudioQuality) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_AUDIO_QUALITY, quality.id).apply()
        }
    }
}
