package com.stavemusic.player.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.stavemusic.player.MainActivity
import com.stavemusic.player.R
import com.stavemusic.player.StaveApp
import com.stavemusic.player.model.Track
import com.stavemusic.player.playback.MusicPlaybackService
import coil.imageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class StaveWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId, cachedTrack, cachedIsPlaying)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        // Sicurezza F-23: StaveWidgetProvider resta esportato solo per APPWIDGET_UPDATE.
        // I comandi media sono gestiti esclusivamente da StaveWidgetActionReceiver (exported=false).
        super.onReceive(context, intent)
    }

    companion object {
        const val ACTION_PLAY_PAUSE = "com.sonoramusic.player.widget.ACTION_PLAY_PAUSE"
        const val ACTION_NEXT = "com.sonoramusic.player.widget.ACTION_NEXT"
        const val ACTION_PREV = "com.sonoramusic.player.widget.ACTION_PREV"

        private var cachedTrack: Track? = null
        private var cachedIsPlaying: Boolean = false
        private val fallbackScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

        fun updateWidget(context: Context, track: Track?, isPlaying: Boolean) {
            cachedTrack = track
            cachedIsPlaying = isPlaying

            val appWidgetManager = AppWidgetManager.getInstance(context)
            val componentName = ComponentName(context, StaveWidgetProvider::class.java)
            val appWidgetIds = appWidgetManager.getAppWidgetIds(componentName)
            if (appWidgetIds.isEmpty()) return

            val scope = (context.applicationContext as? StaveApp)?.applicationScope ?: fallbackScope

            scope.launch(Dispatchers.IO) {
                var coverBitmap: Bitmap? = null
                if (track != null && track.coverUrl.isNotBlank()) {
                    try {
                        val loader = context.imageLoader
                        val request = coil.request.ImageRequest.Builder(context)
                            .data(track.coverUrl)
                            .allowHardware(false)
                            .size(192, 192)
                            .build()
                        val result = (loader.execute(request) as? coil.request.SuccessResult)?.drawable
                        coverBitmap = (result as? BitmapDrawable)?.bitmap
                    } catch (_: Exception) {
                        coverBitmap = null
                    }
                }

                for (appWidgetId in appWidgetIds) {
                    updateAppWidget(context, appWidgetManager, appWidgetId, track, isPlaying, coverBitmap)
                }
            }
        }

        private fun updateAppWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            track: Track?,
            isPlaying: Boolean,
            coverBitmap: Bitmap? = null,
        ) {
            val views = RemoteViews(context.packageName, R.layout.widget_stave_player)

            if (track != null) {
                views.setTextViewText(R.id.widget_track_title, track.title)
                views.setTextViewText(R.id.widget_track_artist, track.artist)
            } else {
                views.setTextViewText(R.id.widget_track_title, context.getString(R.string.widget_no_track))
                views.setTextViewText(R.id.widget_track_artist, "Stave Music")
            }

            views.setImageViewResource(
                R.id.widget_btn_play_pause,
                if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
            )

            if (coverBitmap != null) {
                views.setImageViewBitmap(R.id.widget_album_art, coverBitmap)
            } else {
                views.setImageViewResource(R.id.widget_album_art, R.drawable.stave_logo)
            }

            // Click to open main app
            val appIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val appPendingIntent = PendingIntent.getActivity(
                context,
                0,
                appIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, appPendingIntent)

            // Play / Pause button -> target non-exported StaveWidgetActionReceiver
            val playPauseIntent = Intent(context, StaveWidgetActionReceiver::class.java).apply {
                action = ACTION_PLAY_PAUSE
            }
            val playPausePendingIntent = PendingIntent.getBroadcast(
                context,
                1,
                playPauseIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_btn_play_pause, playPausePendingIntent)

            // Next button
            val nextIntent = Intent(context, StaveWidgetActionReceiver::class.java).apply {
                action = ACTION_NEXT
            }
            val nextPendingIntent = PendingIntent.getBroadcast(
                context,
                2,
                nextIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_btn_next, nextPendingIntent)

            // Prev button
            val prevIntent = Intent(context, StaveWidgetActionReceiver::class.java).apply {
                action = ACTION_PREV
            }
            val prevPendingIntent = PendingIntent.getBroadcast(
                context,
                3,
                prevIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_btn_prev, prevPendingIntent)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}

/**
 * Receiver non esportato (`android:exported="false"`) che gestisce i comandi playback
 * emessi dai PendingIntent del widget Sonora, impedendo spoofing da app di terze parti.
 */
class StaveWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val keyCode = when (intent.action) {
            StaveWidgetProvider.ACTION_PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            StaveWidgetProvider.ACTION_NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            StaveWidgetProvider.ACTION_PREV -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> null
        } ?: return

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val sessionToken = SessionToken(
            appContext,
            ComponentName(appContext, MusicPlaybackService::class.java),
        )
        val controllerFuture = MediaController.Builder(appContext, sessionToken).buildAsync()
        controllerFuture.addListener({
            try {
                val controller = runCatching { controllerFuture.get() }.getOrNull()
                if (controller != null) {
                    when (keyCode) {
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                            if (controller.isPlaying) controller.pause() else controller.play()
                        }
                        KeyEvent.KEYCODE_MEDIA_NEXT -> {
                            if (controller.hasNextMediaItem()) controller.seekToNextMediaItem()
                        }
                        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                            if (controller.hasPreviousMediaItem()) controller.seekToPreviousMediaItem()
                        }
                    }
                }
            } finally {
                MediaController.releaseFuture(controllerFuture)
                pendingResult.finish()
            }
        }, ContextCompat.getMainExecutor(appContext))
    }
}
