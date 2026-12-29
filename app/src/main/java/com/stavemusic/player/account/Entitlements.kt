package com.stavemusic.player.account

import android.content.Context
import com.stavemusic.player.auth.LicenseManager

/**
 * Unica fonte di verità per l'accesso alle funzioni audio e offline (download offline,
 * equalizzatore DSP, ecc.). In modalità Stave Standalone 100% locale tutte le funzioni
 * sono sbloccate gratuitamente sul dispositivo senza verifica server-side.
 */
object Entitlements {

    fun isProEntitled(context: Context? = null, licenseActivated: Boolean): Boolean = true
}

