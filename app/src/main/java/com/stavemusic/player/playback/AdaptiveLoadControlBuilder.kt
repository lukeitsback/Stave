package com.stavemusic.player.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator

/**
 * Calibrazione anti-jitter di DefaultLoadControl bilanciata per avvio percepito immediato:
 * - Wi-Fi / Ethernet: minBufferMs=10s, maxBufferMs=45s, bufferForPlaybackMs=250ms,
 *   bufferForPlaybackAfterRebufferMs=600ms, backBuffer=20s (con fast-start chunk 32KB).
 * - Rete Mobile (4G/5G): minBufferMs=15s, maxBufferMs=45s, bufferForPlaybackMs=450ms,
 *   bufferForPlaybackAfterRebufferMs=1000ms, backBuffer=20s per assorbire handover/jitter.
 */
@OptIn(UnstableApi::class)
object AdaptiveLoadControlBuilder {

    data class BufferCalibration(
        val minBufferMs: Int,
        val maxBufferMs: Int,
        val bufferForPlaybackMs: Int,
        val bufferForPlaybackAfterRebufferMs: Int,
        val backBufferDurationMs: Int,
        val retainBackBufferFromKeyframe: Boolean,
        val allocatorSegmentBytes: Int,
    )

    fun calibrationFor(isCellular: Boolean): BufferCalibration = BufferCalibration(
        minBufferMs = if (isCellular) 15_000 else 10_000,
        maxBufferMs = 45_000,
        bufferForPlaybackMs = if (isCellular) 450 else 250,
        bufferForPlaybackAfterRebufferMs = if (isCellular) 1_000 else 600,
        backBufferDurationMs = 20_000,
        retainBackBufferFromKeyframe = true,
        allocatorSegmentBytes = 32 * 1024,
    )

    fun build(isCellular: Boolean): DefaultLoadControl {
        val c = calibrationFor(isCellular)
        return DefaultLoadControl.Builder()
            .setAllocator(DefaultAllocator(true, c.allocatorSegmentBytes))
            .setBufferDurationsMs(
                /* minBufferMs = */ c.minBufferMs,
                /* maxBufferMs = */ c.maxBufferMs,
                /* bufferForPlaybackMs = */ c.bufferForPlaybackMs,
                /* bufferForPlaybackAfterRebufferMs = */ c.bufferForPlaybackAfterRebufferMs,
            )
            .setBackBuffer(
                /* backBufferDurationMs = */ c.backBufferDurationMs,
                /* retainBackBufferFromKeyframe = */ c.retainBackBufferFromKeyframe,
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
    }


    fun isCellularConnection(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}
