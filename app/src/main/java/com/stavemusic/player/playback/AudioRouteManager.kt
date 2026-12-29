package com.stavemusic.player.playback

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.stavemusic.player.diagnostics.AppDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Gestore dell'itinerario audio hardware e rilevatore di codec Bluetooth / DAC USB.
 * Fornisce un audiophile HUD con informazioni in tempo reale sul percorso acustico attivo.
 */
object AudioRouteManager {

    enum class RouteType {
        USB_DAC,
        WIRED_HEADPHONES,
        BLUETOOTH,
        BUILTIN_SPEAKER,
        OTHER
    }

    data class AudioRouteInfo(
        val deviceName: String = "Altoparlante Smartphone",
        val routeType: RouteType = RouteType.BUILTIN_SPEAKER,
        val codecLabel: String = "Internal DAC",
        val isHiResCapable: Boolean = false,
        val badge: String = "SPEAKER"
    )

    private val _currentRoute = MutableStateFlow(AudioRouteInfo())
    val currentRoute: StateFlow<AudioRouteInfo> = _currentRoute.asStateFlow()

    private var appContext: Context? = null
    private var audioManager: AudioManager? = null
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothA2dp: BluetoothA2dp? = null
    private var isInitialized = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            updateRoute()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            updateRoute()
        }
    }

    private val bluetoothProfileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile == BluetoothProfile.A2DP) {
                bluetoothA2dp = proxy as? BluetoothA2dp
                updateRoute()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.A2DP) {
                bluetoothA2dp = null
                updateRoute()
            }
        }
    }

    @Synchronized
    fun initialize(context: Context) {
        if (isInitialized) return
        val ctx = context.applicationContext
        appContext = ctx
        audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        audioManager?.registerAudioDeviceCallback(deviceCallback, null)

        val btManager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        @Suppress("DEPRECATION")
        val btAdapter = btManager?.adapter ?: BluetoothAdapter.getDefaultAdapter()
        bluetoothAdapter = btAdapter
        if (btAdapter != null && hasBluetoothConnectPermission(ctx)) {
            runCatching {
                btAdapter.getProfileProxy(ctx, bluetoothProfileListener, BluetoothProfile.A2DP)
            }.onFailure { e ->
                AppDiagnostics.log("route", "Impossibile collegare BluetoothA2dp proxy: ${e.message}")
            }
        }

        isInitialized = true
        updateRoute()
    }

    @Synchronized
    fun release() {
        if (!isInitialized) return
        runCatching { audioManager?.unregisterAudioDeviceCallback(deviceCallback) }
        val adapter = bluetoothAdapter
        val a2dp = bluetoothA2dp
        if (adapter != null && a2dp != null) {
            runCatching { adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dp) }
        }
        bluetoothA2dp = null
        bluetoothAdapter = null
        audioManager = null
        appContext = null
        isInitialized = false
    }

    private fun hasBluetoothConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun updateRoute() {
        val am = audioManager ?: return
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

        // Priorità: USB DAC > Cuffie con cavo > Bluetooth A2DP > Speaker
        val usbDevice = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
        if (usbDevice != null) {
            val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) usbDevice.productName.toString() else "DAC USB"
            _currentRoute.value = AudioRouteInfo(
                deviceName = if (name.isNotBlank()) name else "USB DAC Esterno",
                routeType = RouteType.USB_DAC,
                codecLabel = "USB Audio Direct (PCM 24/32-bit)",
                isHiResCapable = true,
                badge = "USB DAC HI-RES"
            )
            return
        }

        val wiredDevice = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES }
        if (wiredDevice != null) {
            _currentRoute.value = AudioRouteInfo(
                deviceName = "Cuffie Analogiche (Jack 3.5mm)",
                routeType = RouteType.WIRED_HEADPHONES,
                codecLabel = "Direct Analog Output",
                isHiResCapable = false,
                badge = "WIRED"
            )
            return
        }

        val btDevice = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
        if (btDevice != null) {
            val codecInfo = resolveBluetoothCodec(btDevice)
            val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) btDevice.productName.toString() else "Cuffie Bluetooth"
            _currentRoute.value = AudioRouteInfo(
                deviceName = if (name.isNotBlank()) name else "Dispositivo Bluetooth",
                routeType = RouteType.BLUETOOTH,
                codecLabel = codecInfo.label,
                isHiResCapable = codecInfo.isHiRes,
                badge = codecInfo.badge
            )
            return
        }

        _currentRoute.value = AudioRouteInfo(
            deviceName = "Altoparlante Smartphone",
            routeType = RouteType.BUILTIN_SPEAKER,
            codecLabel = "Standard Speaker Output",
            isHiResCapable = false,
            badge = "SPEAKER"
        )
    }

    private data class CodecInfo(val label: String, val isHiRes: Boolean, val badge: String)

    @SuppressLint("MissingPermission")
    private fun queryFirstConnectedA2dpDevice(a2dp: BluetoothA2dp): BluetoothDevice? =
        a2dp.connectedDevices.firstOrNull()

    private fun resolveBluetoothCodec(audioDeviceInfo: AudioDeviceInfo): CodecInfo {
        val a2dp = bluetoothA2dp ?: return CodecInfo("Bluetooth A2DP", false, "BT AUDIO")
        val ctx = appContext ?: runCatching { com.stavemusic.player.StaveApp.instance }.getOrNull()
            ?: return CodecInfo("Bluetooth A2DP", false, "BT AUDIO")

        if (!hasBluetoothConnectPermission(ctx)) {
            // Degradazione silenziosa su Android 12+ se BLUETOOTH_CONNECT non è concesso a runtime
            return CodecInfo("Bluetooth A2DP", false, "BLUETOOTH")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val activeDevice: BluetoothDevice? = queryFirstConnectedA2dpDevice(a2dp)

                if (activeDevice != null) {
                    val getCodecStatusMethod = a2dp.javaClass.methods.firstOrNull { it.name == "getCodecStatus" }
                    val codecStatus = getCodecStatusMethod?.invoke(a2dp, activeDevice)
                    val getCodecConfigMethod = codecStatus?.javaClass?.methods?.firstOrNull { it.name == "getCodecConfig" }
                    val currentConfig = getCodecConfigMethod?.invoke(codecStatus)
                    val getCodecTypeMethod = currentConfig?.javaClass?.methods?.firstOrNull { it.name == "getCodecType" }
                    val codecType = (getCodecTypeMethod?.invoke(currentConfig) as? Number)?.toInt()

                    if (codecType != null) {
                        return when (codecType) {
                            4 -> CodecInfo("Sony LDAC (fino a 990 kbps • 24-bit/96kHz)", true, "LDAC HI-RES")
                            2 -> CodecInfo("Qualcomm aptX HD (576 kbps • 24-bit/48kHz)", true, "aptX HD")
                            1 -> CodecInfo("Qualcomm aptX (352 kbps)", false, "aptX")
                            3 -> CodecInfo("AAC HD (fino a 320 kbps)", false, "AAC BT")
                            0 -> CodecInfo("SBC Standard (328 kbps)", false, "SBC")
                            else -> CodecInfo("Bluetooth Hi-Fi Stream", false, "BT AUDIO")
                        }
                    }
                }
            } catch (e: SecurityException) {
                AppDiagnostics.log("route", "Permesso BLUETOOTH_CONNECT non concesso per leggere codec status", e)
            } catch (e: Exception) {
                AppDiagnostics.log("route", "Errore risoluzione codec bluetooth", e)
            }
        }

        return CodecInfo("Bluetooth A2DP", false, "BLUETOOTH")
    }
}
