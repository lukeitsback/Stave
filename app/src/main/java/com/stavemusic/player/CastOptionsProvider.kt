package com.stavemusic.player

import android.content.Context
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.NotificationOptions

/**
 * Provides configuration for the Google Cast framework.
 *
 * Registered in AndroidManifest via:
 *   <meta-data
 *       android:name="com.google.android.gms.cast.framework.OPTIONS_PROVIDER_CLASS_NAME"
 *       android:value="com.stavemusic.player.CastOptionsProvider" />
 *
 * The App ID comes from BuildConfig.CAST_APP_ID.
 * Until you register your own receiver app on https://cast.google.com/publish,
 * the default "PLACEHOLDER" is used, so Cast discovery/connection won't find a receiver.
 */
class CastOptionsProvider : OptionsProvider {

    override fun getCastOptions(context: Context): CastOptions {
        // Use the configured App ID, or fall back to the default media receiver if unset.
        val appId = if (BuildConfig.CAST_APP_ID == "PLACEHOLDER" || BuildConfig.CAST_APP_ID.isBlank()) {
            CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID
        } else {
            BuildConfig.CAST_APP_ID
        }

        val notificationOptions = NotificationOptions.Builder()
            .build()

        val castMediaOptions = CastMediaOptions.Builder()
            .setNotificationOptions(notificationOptions)
            .build()

        return CastOptions.Builder()
            .setReceiverApplicationId(appId)
            .setCastMediaOptions(castMediaOptions)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}
