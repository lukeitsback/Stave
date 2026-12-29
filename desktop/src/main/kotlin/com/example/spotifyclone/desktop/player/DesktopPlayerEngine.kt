package com.example.spotifyclone.desktop.player

import com.example.spotifyclone.desktop.data.DesktopDataRepository
import com.example.spotifyclone.desktop.model.DesktopTrack
import com.example.spotifyclone.desktop.network.FullAudioResolver
import javafx.application.Platform
import javafx.scene.media.Media
import javafx.scene.media.MediaPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.net.URI
import javax.sound.sampled.*


class DesktopPlayerEngine {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _currentTrack = MutableStateFlow<DesktopTrack?>(null)
    val currentTrack: StateFlow<DesktopTrack?> = _currentTrack.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _progressSeconds = MutableStateFlow(0)
    val progressSeconds: StateFlow<Int> = _progressSeconds.asStateFlow()

    private val _volume = MutableStateFlow(0.8f) // 0.0f to 1.0f
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1.0f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    private val playbackQueue = mutableListOf<DesktopTrack>()
    private var currentQueueIndex: Int = -1

    private var mediaPlayer: MediaPlayer? = null
    private var sourceDataLine: SourceDataLine? = null
    private var nativeProcess: Process? = null
    private var playbackJob: Job? = null
    private var progressJob: Job? = null
    private var isPaused = false

    init {
        LocalAudioStreamer.start()
        NativeIpcServer.start(
            onTimeUpdate = { time ->
                _progressSeconds.value = time
            },
            onEof = {
                if (scope.isActive && _isPlaying.value && !isPaused) {
                    _currentTrack.value?.let { DesktopDataRepository.addHistory(it) }
                    _isPlaying.value = false
                    _progressSeconds.value = 0
                    scope.launch(Dispatchers.Default) {
                        nextTrack()
                    }
                }
            }
        )
        try {
            Platform.startup {
                try { Platform.setImplicitExit(false) } catch (e: Exception) {}
            }
        } catch (e: Exception) {
            try { Platform.setImplicitExit(false) } catch (ex: Exception) {}
        }
    }

    private fun runOnFxThread(block: () -> Unit) {
        try {
            if (Platform.isFxApplicationThread()) {
                block()
            } else {
                Platform.runLater(block)
            }
        } catch (e: Exception) {
            // Ignore if FX thread unreachable
        }
    }

    fun setQueueAndPlay(tracks: List<DesktopTrack>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        playbackQueue.clear()
        playbackQueue.addAll(tracks)
        currentQueueIndex = startIndex.coerceIn(0, tracks.size - 1)
        playTrack(playbackQueue[currentQueueIndex])
    }

    fun playTrack(track: DesktopTrack) {
        stopInternal()
        _currentTrack.value = track
        _progressSeconds.value = 0
        _isPlaying.value = true
        isPaused = false

        if (playbackQueue.isEmpty() || !playbackQueue.contains(track)) {
            playbackQueue.clear()
            playbackQueue.add(track)
            currentQueueIndex = 0
        } else {
            currentQueueIndex = playbackQueue.indexOfFirst { it.id == track.id || (it.title == track.title && it.artist == track.artist) }
        }

        playbackJob = scope.launch {
            try {
                var resolvedUrl: String?
                if (com.example.spotifyclone.desktop.data.EncryptedAudioCache.isCached(track.id)) {
                    resolvedUrl = LocalAudioStreamer.getStreamUrl(track.id)
                    System.out.println("Riproduzione offline da cache criptata: ${track.title}")
                } else {
                    resolvedUrl = FullAudioResolver.resolveFullStreamUrl(track.artist, track.title) ?: track.streamUrl
                    if (!resolvedUrl.isNullOrBlank()) {
                        scope.launch { com.example.spotifyclone.desktop.data.EncryptedAudioCache.cacheAndEncryptTrack(track.id, resolvedUrl) }
                    }
                }

                if (resolvedUrl.isNullOrBlank()) {
                    System.err.println("Impossibile risolvere lo stream audio per '${track.title}'")
                    _isPlaying.value = false
                    return@launch
                }

                // If stream is remote HTTP/HTTPS, download to local cache file for zero-latency, 100% reliable local playback
                val audioFileUri: String = withContext(Dispatchers.IO) {
                    if (resolvedUrl.startsWith("http://") || resolvedUrl.startsWith("https://")) {
                        try {
                            val cacheDir = java.io.File(System.getProperty("user.home"), ".sonora_desktop/audio_cache").apply { mkdirs() }
                            val cleanId = track.id.replace(Regex("[^a-zA-Z0-9]"), "_")
                            val streamFile = java.io.File(cacheDir, "stream_$cleanId.mp3")
                            if (!streamFile.exists() || streamFile.length() < 1000L) {
                                val req = okhttp3.Request.Builder().url(resolvedUrl).build()
                                val client = okhttp3.OkHttpClient.Builder()
                                    .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                                    .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                                    .build()
                                client.newCall(req).execute().use { resp ->
                                    val body = resp.body
                                    if (body != null) {
                                        streamFile.outputStream().use { fos -> body.byteStream().copyTo(fos) }
                                    }
                                }
                            }
                            if (streamFile.exists() && streamFile.length() > 1000L) {
                                streamFile.toURI().toString()
                            } else {
                                resolvedUrl
                            }
                        } catch (e: Exception) {
                            resolvedUrl
                        }
                    } else {
                        resolvedUrl
                    }
                }

                runOnFxThread {
                    try {
                        val media = Media(audioFileUri)
                        val player = MediaPlayer(media).apply {
                            volume = _volume.value.toDouble()
                            rate = _playbackSpeed.value.toDouble()
                            setOnPlaying {
                                _isPlaying.value = true
                                isPaused = false
                                startProgressTimer(track.durationSeconds.takeIf { it > 0 } ?: 300)
                            }
                            setOnEndOfMedia {
                                DesktopDataRepository.addHistory(track)
                                _isPlaying.value = false
                                _progressSeconds.value = 0
                                scope.launch(Dispatchers.Default) {
                                    nextTrack()
                                }
                            }
                            setOnError {
                                System.err.println("JavaFX MediaPlayer Error for '${track.title}': ${error?.message}")
                                scope.launch { playWithNativeOrJavaSound(audioFileUri, track) }
                            }
                        }
                        mediaPlayer = player
                        applyEqualizer()
                        player.play()
                    } catch (e: Exception) {
                        System.err.println("JavaFX Init Error: ${e.message}")
                        scope.launch { playWithNativeOrJavaSound(audioFileUri, track) }
                    }
                }
            } catch (e: Exception) {
                System.err.println("DesktopPlayerEngine error for '${track.title}': ${e.message}")
                _isPlaying.value = false
                DesktopDataRepository.addHistory(track)
                delay(1000)
                if (isActive) {
                    withContext(Dispatchers.Default) {
                        nextTrack()
                    }
                }
            }
        }
    }

    fun applyEqualizer() {
        runOnFxThread {
            val eq = mediaPlayer?.audioEqualizer ?: return@runOnFxThread
            val isEnabled = DesktopDataRepository.isEqEnabled
            eq.isEnabled = isEnabled
            if (isEnabled && eq.bands.size >= 10) {
                val gains = DesktopDataRepository.eqBandGains
                val bassExtra = (DesktopDataRepository.eqBassBoost / 100f) * 12.0
                
                eq.bands[0].gain = gains.getOrElse(0) { 0 }.toDouble() + bassExtra
                eq.bands[1].gain = gains.getOrElse(0) { 0 }.toDouble() + bassExtra
                
                eq.bands[2].gain = gains.getOrElse(1) { 0 }.toDouble()
                eq.bands[3].gain = gains.getOrElse(1) { 0 }.toDouble()
                
                eq.bands[4].gain = gains.getOrElse(2) { 0 }.toDouble()
                eq.bands[5].gain = gains.getOrElse(2) { 0 }.toDouble()
                
                eq.bands[6].gain = gains.getOrElse(3) { 0 }.toDouble()
                eq.bands[7].gain = gains.getOrElse(3) { 0 }.toDouble()
                
                eq.bands[8].gain = gains.getOrElse(4) { 0 }.toDouble()
                eq.bands[9].gain = gains.getOrElse(4) { 0 }.toDouble()
            }
        }
    }

    private suspend fun playWithNativeOrJavaSound(fullUrl: String, track: DesktopTrack) {
        if (startNativeWindowsPlayer(fullUrl)) {
            return
        }
        playWithJavaSound(fullUrl, track)
    }

    private fun getSonoraDir(): java.io.File {
        return java.io.File(System.getProperty("user.home"), ".sonora_desktop").apply { mkdirs() }
    }

    private fun sendNativeCommand(cmd: String) {
        if (nativeProcess == null) return
        NativeIpcServer.sendCommand(cmd)
    }

    private fun startNativeWindowsPlayer(fileOrUri: String, startSeconds: Int = 0): Boolean {
        if (!System.getProperty("os.name").lowercase().contains("win")) return false
        try {
            stopNativeWindowsPlayer()
            val file = if (fileOrUri.startsWith("file:")) {
                java.io.File(URI.create(fileOrUri))
            } else {
                java.io.File(fileOrUri)
            }
            if (!file.exists()) return false

            val dir = getSonoraDir()
            val daemonFile = java.io.File(dir, "native_daemon.ps1")

            val path = file.absolutePath.replace("'", "''")
            val vol = _volume.value
            val seekCmd = if (startSeconds > 0) "\$player.Position = [TimeSpan]::FromSeconds($startSeconds);" else ""
            val port = NativeIpcServer.port.get()

            val psContent = """
Add-Type -AssemblyName PresentationCore, PresentationFramework, WindowsBase
${'$'}player = New-Object System.Windows.Media.MediaPlayer
${'$'}file = "${path.replace("\\", "\\\\")}"

${'$'}player.Open([System.Uri]${'$'}file)
${'$'}player.Volume = $vol
$seekCmd
${'$'}player.Play()

${'$'}client = New-Object System.Net.Sockets.TcpClient("127.0.0.1", $port)
${'$'}stream = ${'$'}client.GetStream()
${'$'}reader = New-Object System.IO.StreamReader(${'$'}stream)
${'$'}writer = New-Object System.IO.StreamWriter(${'$'}stream)
${'$'}writer.AutoFlush = ${'$'}true

${'$'}timer = New-Object System.Windows.Threading.DispatcherTimer
${'$'}timer.Interval = [TimeSpan]::FromMilliseconds(150)
${'$'}timer.Add_Tick({
    try {
        if (${'$'}stream.DataAvailable) {
            ${'$'}cmd = ${'$'}reader.ReadLine()
            if (${'$'}cmd -ne ${'$'}null) {
                if (${'$'}cmd.StartsWith("VOL:")) {
                    ${'$'}val = [double]::Parse(${'$'}cmd.Substring(4), [System.Globalization.CultureInfo]::InvariantCulture)
                    ${'$'}player.Volume = ${'$'}val
                } elseif (${'$'}cmd.StartsWith("SEEK:")) {
                    ${'$'}sec = [double]::Parse(${'$'}cmd.Substring(5), [System.Globalization.CultureInfo]::InvariantCulture)
                    ${'$'}player.Position = [TimeSpan]::FromSeconds(${'$'}sec)
                } elseif (${'$'}cmd -eq "PAUSE") {
                    ${'$'}player.Pause()
                } elseif (${'$'}cmd -eq "PLAY") {
                    ${'$'}player.Play()
                } elseif (${'$'}cmd -eq "STOP") {
                    ${'$'}player.Stop()
                    [System.Windows.Threading.Dispatcher]::ExitAllFrames()
                }
            }
        }
        if (${'$'}player.NaturalDuration.HasTimeSpan) {
            ${'$'}pos = [math]::Floor(${'$'}player.Position.TotalSeconds)
            ${'$'}writer.WriteLine("TIME:${'$'}pos")
            if (${'$'}player.Position -ge ${'$'}player.NaturalDuration.TimeSpan) {
                ${'$'}writer.WriteLine("EOF")
                [System.Windows.Threading.Dispatcher]::ExitAllFrames()
            }
        }
    } catch {
        [System.Windows.Threading.Dispatcher]::ExitAllFrames()
    }
})
${'$'}timer.Start()
[System.Windows.Threading.Dispatcher]::Run()
            """.trimIndent()

            daemonFile.writeText(psContent)

            val pb = ProcessBuilder("powershell", "-Sta", "-ExecutionPolicy", "Bypass", "-File", daemonFile.absolutePath)
                .redirectErrorStream(true)
            nativeProcess = pb.start()
            // Drain the merged stdout/stderr on a background thread. Without this the OS pipe
            // buffer fills up and the powershell process deadlocks (classic ProcessBuilder pitfall),
            // leaving zombie powershell.exe + System.Windows.Media.MediaPlayer processes behind.
            val drain = Thread {
                try {
                    nativeProcess?.inputStream?.bufferedReader()?.use { reader ->
                        while (reader.readLine() != null) { /* discard */ }
                    }
                } catch (_: Throwable) {
                    // Process gone — expected on stop.
                }
            }.apply { isDaemon = true; name = "ps-daemon-drain" }
            drain.start()
            _isPlaying.value = true
            isPaused = false
            val maxSec = _currentTrack.value?.durationSeconds?.takeIf { it > 0 } ?: 300
            startProgressTimer(maxSec)
            return true
        } catch (e: Exception) {
            System.err.println("Native Windows Player failed: ${e.message}")
            return false
        }
    }

    private fun stopNativeWindowsPlayer() {
        try {
            sendNativeCommand("STOP")
            nativeProcess?.let { proc ->
                // Give the process a moment to exit cleanly after STOP, then force-kill.
                if (!proc.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                    proc.waitFor(1, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
            nativeProcess = null
        } catch (e: Exception) {
            // Ignore
        }
    }

    private suspend fun playWithJavaSound(fullUrl: String, track: DesktopTrack) = withContext(Dispatchers.IO) {
        try {
            val inputStream = BufferedInputStream(URI.create(fullUrl).toURL().openStream())
            val audioStream = AudioSystem.getAudioInputStream(inputStream)
            val baseFormat = audioStream.format

            val decodedFormat = AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                baseFormat.sampleRate,
                16,
                baseFormat.channels,
                baseFormat.channels * 2,
                baseFormat.sampleRate,
                false
            )

            val decodedAudioStream = AudioSystem.getAudioInputStream(decodedFormat, audioStream)
            val info = DataLine.Info(SourceDataLine::class.java, decodedFormat)
            val line = AudioSystem.getLine(info) as SourceDataLine
            line.open(decodedFormat)
            line.start()
            sourceDataLine = line

            setLineVolume(line, _volume.value)
            startProgressTimer(track.durationSeconds.takeIf { it > 0 } ?: 300)

            val buffer = ByteArray(4096)
            var bytesRead: Int
            while (isActive && _isPlaying.value) {
                while (isPaused && isActive && _isPlaying.value) {
                    delay(100)
                }
                bytesRead = decodedAudioStream.read(buffer)
                if (bytesRead == -1) break
                if (bytesRead > 0) {
                    line.write(buffer, 0, bytesRead)
                }
            }

            line.drain()
            line.close()

            if (isActive && _isPlaying.value && !isPaused) {
                DesktopDataRepository.addHistory(track)
                _isPlaying.value = false
                _progressSeconds.value = 0
                withContext(Dispatchers.Default) {
                    nextTrack()
                }
            }
        } catch (e: Exception) {
            System.err.println("JavaSound fallback failed for '${track.title}': ${e.message}")
        }
    }

    fun nextTrack() {
        if (playbackQueue.isNotEmpty()) {
            currentQueueIndex = (currentQueueIndex + 1) % playbackQueue.size
            playTrack(playbackQueue[currentQueueIndex])
        }
    }

    fun previousTrack() {
        if (playbackQueue.isNotEmpty()) {
            currentQueueIndex = if (currentQueueIndex - 1 < 0) playbackQueue.size - 1 else currentQueueIndex - 1
            playTrack(playbackQueue[currentQueueIndex])
        }
    }

    fun togglePlayPause() {
        val current = _isPlaying.value
        if (current) {
            isPaused = true
            _isPlaying.value = false
            sourceDataLine?.stop()
            sendNativeCommand("PAUSE")
            runOnFxThread { mediaPlayer?.pause() }
        } else {
            isPaused = false
            _isPlaying.value = true
            sourceDataLine?.start()
            sendNativeCommand("PLAY")
            runOnFxThread { mediaPlayer?.play() }
        }
    }

    fun stop() {
        stopInternal()
        _currentTrack.value = null
        playbackQueue.clear()
        currentQueueIndex = -1
    }

    private fun stopInternal() {
        playbackJob?.cancel()
        progressJob?.cancel()
        sourceDataLine?.stop()
        sourceDataLine?.close()
        sourceDataLine = null
        stopNativeWindowsPlayer()
        runOnFxThread {
            try {
                mediaPlayer?.stop()
                mediaPlayer?.dispose()
            } catch (e: Exception) {
                // Ignore
            }
            mediaPlayer = null
        }
        _isPlaying.value = false
        _progressSeconds.value = 0
    }

    fun setVolume(vol: Float) {
        val clamped = vol.coerceIn(0.0f, 1.0f)
        _volume.value = clamped
        sourceDataLine?.let { setLineVolume(it, clamped) }
        runOnFxThread { mediaPlayer?.volume = clamped.toDouble() }
        sendNativeCommand("VOL:$clamped")
    }

    fun setSpeed(speed: Float) {
        _playbackSpeed.value = speed
        runOnFxThread { mediaPlayer?.rate = speed.toDouble() }
    }

    fun seekTo(seconds: Int) {
        val track = _currentTrack.value ?: return
        val maxSeconds = track.durationSeconds.takeIf { it > 0 } ?: 300
        val clamped = seconds.coerceIn(0, maxSeconds)
        _progressSeconds.value = clamped

        runOnFxThread {
            try {
                mediaPlayer?.seek(javafx.util.Duration.seconds(clamped.toDouble()))
            } catch (e: Exception) {
                // Ignore
            }
        }

        if (nativeProcess != null && _isPlaying.value) {
            sendNativeCommand("SEEK:$clamped")
        }
        startProgressTimer(maxSeconds)
    }

    private fun setLineVolume(line: SourceDataLine, vol: Float) {
        try {
            if (line.isControlSupported(FloatControl.Type.MASTER_GAIN)) {
                val gainControl = line.getControl(FloatControl.Type.MASTER_GAIN) as FloatControl
                val min = gainControl.minimum
                val max = gainControl.maximum
                val dB = if (vol == 0f) min else (Math.log10(vol.toDouble()) * 20.0).toFloat().coerceIn(min, max)
                gainControl.value = dB
            }
        } catch (e: Exception) {
            // Ignore gain control errors
        }
    }

    private fun startProgressTimer(maxSeconds: Int) {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive && _progressSeconds.value < maxSeconds) {
                delay(250)
                if (_isPlaying.value && !isPaused) {
                    var updated = false
                    
                    // Native player updates are handled by NativeIpcServer callback automatically
                    
                    if (!updated) {
                        val fxTime = mediaPlayer?.currentTime?.toSeconds()?.toInt()
                        if (fxTime != null && fxTime > 0 && Math.abs(fxTime - _progressSeconds.value) > 2) {
                            _progressSeconds.value = fxTime
                            updated = true
                        }
                    }
                    if (!updated && nativeProcess == null) {
                        _progressSeconds.value += 1 // Fallback tick for JavaSound
                        delay(750)
                    }
                }
            }
            if (isActive && _isPlaying.value && !isPaused) {
                // End of track logic for manual tick fallback
            }
        }
    }
}
