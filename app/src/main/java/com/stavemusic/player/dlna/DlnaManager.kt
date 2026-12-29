package com.stavemusic.player.dlna

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.yinnho.upnpcast.DLNACast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Minimal app-level representation of a discovered DLNA renderer, decoupled from the
 * underlying UPnPCast [DLNACast.Device] type so the UI/ViewModel don't depend on it.
 */
data class DlnaDevice(
    val id: String,
    val name: String,
    val address: String,
    val isTv: Boolean
)

/**
 * Wraps the UPnPCast singleton ([DLNACast]) behind a small coroutine-friendly API and tracks
 * the casting state via a [StateFlow].
 *
 * UPnPCast works by sending the media URL to the renderer, which then fetches the stream
 * itself over HTTP; the phone acts only as a remote control.
 *
 * Note: UPnPCast 1.1.2 is a single-maintainer library. If interoperability issues arise
 * with specific renderers (older Samsung/Sony TVs, consoles), the fallback is Cling 2.1.2 (LGPL).
 */
class DlnaManager {

    @Volatile
    private var initialized = false
    private var multicastLock: WifiManager.MulticastLock? = null
    private var applicationContext: Context? = null
    private val lockMutex = Mutex()

    private val _isCasting = MutableStateFlow(false)
    val isCasting: StateFlow<Boolean> = _isCasting.asStateFlow()

    private val _currentDevice = MutableStateFlow<DlnaDevice?>(null)
    val currentDevice: StateFlow<DlnaDevice?> = _currentDevice.asStateFlow()

    private val discoveredRawDevices = java.util.concurrent.ConcurrentHashMap<String, DLNACast.Device>()

    /** Must be called once (e.g. from the ViewModel init) with the application context. */
    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            runCatching {
                applicationContext = context.applicationContext
                DLNACast.init(context.applicationContext)
                initialized = true
                Log.i(TAG, "DLNACast initialized")
            }.onFailure { Log.e(TAG, "DLNACast init failed: ${it.message}") }
        }
    }

    /**
     * Searches for DLNA renderers on the local network for [timeoutMs] milliseconds.
     * Call this from a coroutine scope.
     */
    suspend fun discoverDevices(timeoutMs: Long = 5000L): List<DlnaDevice> = withContext(Dispatchers.IO) {
        if (!initialized) return@withContext emptyList()
        lockMutex.withLock {
            applicationContext?.let(::acquireMulticastLock)
        }
        try {
            val list = DLNACast.search(timeoutMs)
            list.forEach { dev -> discoveredRawDevices[dev.id] = dev }
            list.map { dev ->
                DlnaDevice(dev.id, dev.name, dev.address, dev.isTV)
            }
        } catch (e: Exception) {
            Log.e(TAG, "search failed: ${e.message}")
            emptyList()
        } finally {
            lockMutex.withLock {
                releaseMulticastLock()
            }
        }
    }

    /**
     * Sends [url] (with [title] as metadata) to the given renderer. Pauses the local player
     * responsibility stays with the caller (the ViewModel).
     * Returns true on success.
     */
    suspend fun castToDevice(device: DlnaDevice, url: String, title: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!initialized) return@withContext false
            runCatching {
                val target = discoveredRawDevices[device.id]
                    ?: DLNACast.search(1500L).firstOrNull { it.id == device.id }?.also { discoveredRawDevices[it.id] = it }
                    ?: return@withContext false
                val ok = DLNACast.castToDevice(target, url, title)
                if (ok) {
                    _isCasting.value = true
                    _currentDevice.value = device
                }
                ok
            }.onFailure { Log.e(TAG, "castToDevice failed: ${it.message}") }.getOrDefault(false)
        }

    suspend fun play(): Boolean = withContext(Dispatchers.IO) {
        runCatching { DLNACast.play() }.getOrDefault(false)
    }

    suspend fun pause(): Boolean = withContext(Dispatchers.IO) {
        runCatching { DLNACast.pause() }.getOrDefault(false)
    }

    suspend fun stop(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val ok = DLNACast.stop()
            if (ok) {
                _isCasting.value = false
                _currentDevice.value = null
            }
            ok
        }.getOrDefault(false)
    }

    suspend fun seek(positionMs: Long): Boolean = withContext(Dispatchers.IO) {
        runCatching { DLNACast.seek(positionMs) }.getOrDefault(false)
    }

    /** Current playback position / duration in milliseconds, or null if unavailable. */
    suspend fun getProgress(): Pair<Long, Long>? = withContext(Dispatchers.IO) {
        runCatching { DLNACast.getProgress() }.getOrNull()
    }

    /** Disconnects from the renderer, returning the last playback position so the caller can resume locally. */
    suspend fun disconnect(): Long = withContext(Dispatchers.IO) {
        val positionMs = runCatching { DLNACast.getProgress()?.first ?: 0L }.getOrDefault(0L)
        runCatching {
            DLNACast.stop()
            _isCasting.value = false
            _currentDevice.value = null
        }
        positionMs
    }

    fun cleanup() {
        runCatching { DLNACast.cleanup() }
        synchronized(this) {
            releaseMulticastLock()
            applicationContext = null
            initialized = false
        }
    }

    /**
     * Acquires a WifiManager.MulticastLock so the device can receive SSDP multicast packets
     * used by DLNA discovery. Android filters multicast by default to save battery.
     */
    private fun acquireMulticastLock(context: Context) {
        if (multicastLock?.isHeld == true) return
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        multicastLock = wifi?.createMulticastLock("stave_dlna")?.apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
        multicastLock = null
    }

    companion object {
        private const val TAG = "DlnaManager"
    }
}
