package com.stavemusic.player.util

import android.content.Context
import android.content.ContextWrapper
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression test per F-22: sicurezza HapticFeedbackManager e presenza dei permessi/dichiarazioni
 * hardware e Media3 in AndroidManifest.xml.
 */
class HapticFeedbackManagerTest {

    private fun fakeContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    @Test
    fun hapticCallsDegradeSilentlyWhenVibratorIsUnavailable() {
        val manager = HapticFeedbackManager(fakeContext()) { null }
        // Nessuna eccezione su dispositivi privi di vibratore
        manager.onTap()
        manager.onSeek()
        manager.onSkip()
        manager.onHeartBurst()
        manager.onPlayPause()
        manager.cancel()
    }

    @Test
    fun hapticCallsCatchSecurityExceptionGracefully() {
        val manager = HapticFeedbackManager(fakeContext()) {
            throw SecurityException("VIBRATE permission denied")
        }
        manager.onTap()
        manager.onSeek()
        manager.onSkip()
        manager.onHeartBurst()
        manager.onPlayPause()
        manager.cancel()
    }

    @Test
    fun manifestDeclaresVibrateBluetoothConnectModifyAudioAndMedia3ResumptionComponents() {
        val candidates = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        )
        val manifestFile = candidates.firstOrNull { it.isFile }
        assertTrue("AndroidManifest.xml deve esistere nel modulo app", manifestFile != null)
        val xml = manifestFile!!.readText()

        assertTrue("Deve dichiarare android.permission.VIBRATE", xml.contains("android.permission.VIBRATE"))
        assertTrue("Deve dichiarare android.permission.BLUETOOTH_CONNECT", xml.contains("android.permission.BLUETOOTH_CONNECT"))
        assertTrue("Deve dichiarare android.permission.MODIFY_AUDIO_SETTINGS", xml.contains("android.permission.MODIFY_AUDIO_SETTINGS"))
        assertTrue("Deve dichiarare MediaButtonReceiver", xml.contains("androidx.media3.session.MediaButtonReceiver"))
        assertTrue("Deve dichiarare MEDIA_PLAY_FROM_SEARCH", xml.contains("android.media.action.MEDIA_PLAY_FROM_SEARCH"))
    }
}
