package com.stavemusic.player.diagnostics

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.stavemusic.player.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

object AppDiagnostics {
    private const val MAX_LOG_BYTES = 1_000_000L
    private const val FREEZE_THRESHOLD_MS = 8_000L
    private const val LOG_CHANNEL_CAPACITY = 256
    private const val CRASH_LOCK_TIMEOUT_MS = 500L
    private val fileLock = ReentrantLock()
    private val handlingCrash = AtomicBoolean(false)
    private val timestampFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    // Regex di redazione PII e credenziali (F-20)
    private val JWT_REGEX = Regex("""eyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}""")
    private val BEARER_REGEX = Regex("""(?i)(authorization\s*[:=]\s*)?bearer\s+[A-Za-z0-9\-._~+/]+=*""")
    private val COOKIE_REGEX = Regex("""(?i)(set-cookie|cookie)\s*[:=]\s*[^\r\n]+""")
    private val SENSITIVE_PARAM_REGEX = Regex(
        """(?i)("?(?:sig|signature|token|access_token|refresh_token|auth_token|api_key|apikey|x-api-key|x-admin-key|x-party-host-token|x-party-license-code|hosttoken|license_code|licensecode|password|passwd|secret)"?\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^\s&,;}\]]+)"""
    )
    private val EMAIL_REGEX = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    private val IPV4_REGEX = Regex("""\b(?:(?:25[0-5]|2[0-4]\d|[01]?\d\d?)\.){3}(?:25[0-5]|2[0-4]\d|[01]?\d\d?)\b""")
    private val IPV6_FULL_REGEX = Regex("""(?i)\b(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}\b""")
    private val IPV6_COMPRESSED_REGEX = Regex(
        """(?i)(?:(?:\b(?:[0-9a-f]{1,4}:){1,6}:[0-9a-f]{1,4}(?::[0-9a-f]{1,4})*\b)|(?:(?<![A-Za-z0-9_])::(?:ffff:)?[0-9a-f]{1,4}(?::[0-9a-f]{1,4})*\b))"""
    )

    private val diagnosticsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var logChannel = Channel<String>(capacity = LOG_CHANNEL_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    @Volatile private var writerJob: Job? = null
    @Volatile private var watchdogJob: Job? = null
    @Volatile private var watchdogObserverRegistered = false

    @Volatile private var initialized = false
    @Volatile private var resumedActivities = 0
    @Volatile private var lastMainHeartbeat = 0L
    @Volatile private var lastFreezeReport = 0L
    @Volatile private var logFile: File? = null
    @Volatile private var diagnosticsDir: File? = null

    /**
     * Redige sistematicamente segreti e PII (JWT, Authorization/Bearer, Cookie, email,
     * IPv4/IPv6 e parametri/chiavi sensibili come `sig=`, `token=`, `api_key=`, `password=`)
     * prima di scrivere su disco o inviare report al backend.
     */
    internal fun redactSensitiveData(input: String): String {
        if (input.isEmpty()) return input
        var out = input
        out = JWT_REGEX.replace(out, "[REDACTED_JWT]")
        out = BEARER_REGEX.replace(out) { match ->
            val authPrefix = match.groupValues[1]
            "${authPrefix}Bearer [REDACTED]"
        }
        out = COOKIE_REGEX.replace(out) { match ->
            "${match.groupValues[1]}: [REDACTED]"
        }
        out = SENSITIVE_PARAM_REGEX.replace(out) { match ->
            "${match.groupValues[1]}[REDACTED]"
        }
        out = EMAIL_REGEX.replace(out, "[REDACTED_EMAIL]")
        out = IPV4_REGEX.replace(out, "[REDACTED_IP]")
        out = IPV6_FULL_REGEX.replace(out, "[REDACTED_IP]")
        out = IPV6_COMPRESSED_REGEX.replace(out, "[REDACTED_IP]")
        return out
    }

    fun initialize(application: Application) {
        if (initialized) return
        val dir = File(application.filesDir, "diagnostics").apply { mkdirs() }
        diagnosticsDir = dir
        logFile = File(dir, "stave-diagnostics.txt")
        initialized = true
        lastMainHeartbeat = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
        startAsyncLogWriter()
        log(
            "app",
            "Avvio Stave ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}); " +
                "Android ${Build.VERSION.RELEASE}; dispositivo ${Build.MANUFACTURER} ${Build.MODEL}"
        )
        installCrashHandler()
        monitorActivityVisibility(application)
        startFreezeWatchdog()
    }

    internal fun initializeForTesting(dir: File) {
        dir.mkdirs()
        fileLock.withLock {
            writerJob?.cancel()
            writerJob = null
            logChannel.close()
            logChannel = Channel(capacity = LOG_CHANNEL_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)
            diagnosticsDir = dir
            logFile = File(dir, "stave-diagnostics.txt")
            handlingCrash.set(false)
            initialized = true
        }
        startAsyncLogWriter()
    }

    internal fun flushPendingForTesting() {
        drainChannelToDiskSynchronously()
    }

    internal fun resetForTesting() {
        fileLock.withLock {
            writerJob?.cancel()
            writerJob = null
            watchdogJob?.cancel()
            watchdogJob = null
            logChannel.close()
            logChannel = Channel(capacity = LOG_CHANNEL_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)
            handlingCrash.set(false)
            initialized = false
            logFile = null
            diagnosticsDir = null
        }
    }

    internal fun acquireFileLockForTesting(): ReentrantLock = fileLock

    private fun startAsyncLogWriter() {
        fileLock.withLock {
            if (writerJob?.isActive == true) return
            val activeChannel = logChannel
            writerJob = diagnosticsScope.launch {
                val batch = StringBuilder()
                for (firstLine in activeChannel) {
                    batch.setLength(0)
                    batch.append(firstLine)
                    // Raggruppa eventuali righe già in coda per ridurre le syscall di I/O su Flash
                    while (batch.length < 32_768) {
                        val next = activeChannel.tryReceive().getOrNull() ?: break
                        batch.append(next)
                    }
                    writeChunkToDiskLocked(batch.toString())
                }
            }
        }
    }

    private fun writeChunkToDiskLocked(chunk: String) {
        if (chunk.isEmpty()) return
        fileLock.withLock {
            val file = logFile ?: return
            rotateIfNeededLocked(file)
            runCatching { file.appendText(chunk) }
        }
    }

    private fun tryWriteChunkOnCrash(chunk: String) {
        if (chunk.isEmpty()) return
        val acquired = runCatching {
            fileLock.tryLock(CRASH_LOCK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (!acquired) return
        try {
            val file = logFile ?: return
            rotateIfNeededLocked(file)
            runCatching { file.appendText(chunk) }
        } finally {
            runCatching { fileLock.unlock() }
        }
    }

    private fun drainChannelToDiskSynchronously(onCrash: Boolean = false) {
        val pending = StringBuilder()
        while (true) {
            val next = logChannel.tryReceive().getOrNull() ?: break
            pending.append(next)
        }
        if (pending.isNotEmpty()) {
            if (onCrash) {
                tryWriteChunkOnCrash(pending.toString())
            } else {
                writeChunkToDiskLocked(pending.toString())
            }
        }
    }

    private fun formatRedactedEntry(category: String, message: String, error: Throwable?): String {
        val raw = buildString {
            val fmt = timestampFormat.get() ?: SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            append(fmt.format(Date()))
            append(" [")
            append(Thread.currentThread().name)
            append("] ")
            append(category.uppercase(Locale.US))
            append(": ")
            append(message.replace('\n', ' '))
            if (error != null) {
                append('\n')
                append(error.stackTraceToString())
            }
            append('\n')
        }
        return redactSensitiveData(raw)
    }

    /**
     * Registra una voce diagnostica in modo completamente non bloccante (zero I/O sul Main Thread):
     * i dati sensibili vengono redatti prima dell'accodamento sul canale asincrono `Dispatchers.IO`.
     */
    fun log(category: String, message: String, error: Throwable? = null) {
        if (!initialized) return
        val sanitized = formatRedactedEntry(category, message, error)
        logChannel.trySend(sanitized)
    }

    fun share(context: Context): Boolean = runCatching {
        val file = logFile
        if (!initialized || file == null || !file.exists()) error("Registro diagnostico non disponibile")
        drainChannelToDiskSynchronously()
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Diagnostica Stave")
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Condividi diagnostica Stave"))
    }.isSuccess

    /**
     * Invia automaticamente al server backend l'eventuale crash report salvato nella sessione precedente.
     */
    suspend fun uploadPendingCrashReport(context: Context): Boolean =
        withContext(Dispatchers.IO) {
            val pendingFile = File(context.filesDir, "diagnostics/pending_crash.json")
            if (!pendingFile.exists()) return@withContext false
            try {
                val json = pendingFile.readText()
                val parsed = com.stavemusic.player.util.appGson.fromJson(
                    json,
                    com.stavemusic.player.network.CrashReportRequest::class.java
                ) ?: return@withContext false
                // Defense-in-depth: redige anche report eventualmente salvati da versioni precedenti
                val sanitizedRequest = parsed.copy(
                    error_message = parsed.error_message?.let(::redactSensitiveData),
                    stack_trace = parsed.stack_trace?.let(::redactSensitiveData),
                    log_excerpt = parsed.log_excerpt?.let(::redactSensitiveData)
                )
                val success = com.stavemusic.player.network.NetworkClient.sendCrashReport(sanitizedRequest)
                if (success) {
                    pendingFile.delete()
                    log("crash", "Crash report precedente inviato con successo al server")
                }
                success
            } catch (e: Exception) {
                log("crash", "Impossibile inviare crash report pendente al server", e)
                false
            }
        }

    /**
     * Invia manualmente le informazioni di diagnostica correnti direttamente al backend.
     */
    suspend fun sendManualDiagnosticReport(context: Context): Boolean =
        withContext(Dispatchers.IO) {
            try {
                drainChannelToDiskSynchronously()
                val logs = redactSensitiveData(readRecentLogs(150))
                val request = com.stavemusic.player.network.CrashReportRequest(
                    device_id = Build.FINGERPRINT.take(64),
                    app_version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    device_model = "${Build.MANUFACTURER} ${Build.MODEL}",
                    android_version = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                    error_message = "SEGNALAZIONE DIAGNOSTICA MANUALE UTENTE",
                    stack_trace = "INVIO_MANUALE_DA_IMPOSTAZIONI",
                    log_excerpt = logs.ifBlank { "Nessun log recente registrato." }
                )
                val success = com.stavemusic.player.network.NetworkClient.sendCrashReport(request)
                if (success) {
                    log("diagnostics", "Rapporto diagnostico manuale inviato con successo al server")
                }
                success
            } catch (e: Exception) {
                log("diagnostics", "Errore invio rapporto diagnostico manuale al server: ${e.message}", e)
                false
            }
        }

    private fun readRecentLogs(maxLines: Int): String {
        return runCatching {
            val file = logFile ?: return ""
            if (!file.exists()) return ""
            fileLock.withLock {
                redactSensitiveData(file.readLines().takeLast(maxLines).joinToString("\n"))
            }
        }.getOrDefault("")
    }

    private fun tryReadRecentLogsOnCrash(maxLines: Int): String {
        val file = logFile ?: return ""
        if (!file.exists()) return ""
        val acquired = runCatching {
            fileLock.tryLock(CRASH_LOCK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (!acquired) return ""
        return try {
            runCatching {
                redactSensitiveData(file.readLines().takeLast(maxLines).joinToString("\n"))
            }.getOrDefault("")
        } finally {
            runCatching { fileLock.unlock() }
        }
    }

    private fun installCrashHandler() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            handleUncaughtCrash(thread, error, previousHandler)
        }
    }

    internal fun handleUncaughtCrash(
        thread: Thread,
        error: Throwable,
        previousHandler: Thread.UncaughtExceptionHandler?
    ) {
        try {
            if (handlingCrash.compareAndSet(false, true)) {
                runCatching {
                    drainChannelToDiskSynchronously(onCrash = true)
                    val crashEntry = formatRedactedEntry("crash", "Arresto anomalo nel thread ${thread.name}", error)
                    tryWriteChunkOnCrash(crashEntry)
                }
                savePendingCrash(thread, error)
            }
        } catch (_: Throwable) {
            // Mai mascherare o interrompere il crash handler precedente
        } finally {
            previousHandler?.uncaughtException(thread, error)
        }
    }

    private fun savePendingCrash(thread: Thread, error: Throwable) {
        runCatching {
            val dir = diagnosticsDir ?: return
            val request = com.stavemusic.player.network.CrashReportRequest(
                device_id = Build.FINGERPRINT.take(64),
                app_version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                device_model = "${Build.MANUFACTURER} ${Build.MODEL}",
                android_version = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                error_message = redactSensitiveData(
                    "${error.javaClass.simpleName}: ${error.message.orEmpty()} [Thread: ${thread.name}]"
                ),
                stack_trace = redactSensitiveData(error.stackTraceToString().take(32768)),
                log_excerpt = redactSensitiveData(tryReadRecentLogsOnCrash(50))
            )
            val json = com.stavemusic.player.util.appGson.toJson(request)
            File(dir, "pending_crash.json").writeText(json)
        }
    }

    private fun monitorActivityVisibility(application: Application) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                lastMainHeartbeat = SystemClock.elapsedRealtime()
            }

            override fun onActivityResumed(activity: Activity) {
                resumedActivities++
                lastMainHeartbeat = SystemClock.elapsedRealtime()
            }

            override fun onActivityPaused(activity: Activity) {
                resumedActivities = (resumedActivities - 1).coerceAtLeast(0)
            }

            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /**
     * Watchdog anti-freeze agganciato a [ProcessLifecycleOwner]: attivo SOLO in foreground,
     * completamente sospeso in background per non interferire con Doze / deep sleep.
     */
    private fun startFreezeWatchdog() {
        if (watchdogObserverRegistered) return
        watchdogObserverRegistered = true

        val mainHandler = Handler(Looper.getMainLooper())
        val heartbeat = object : Runnable {
            override fun run() {
                lastMainHeartbeat = SystemClock.elapsedRealtime()
                mainHandler.postDelayed(this, 2_000L)
            }
        }

        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                lastMainHeartbeat = SystemClock.elapsedRealtime()
                mainHandler.removeCallbacks(heartbeat)
                mainHandler.post(heartbeat)
                watchdogJob?.cancel()
                watchdogJob = diagnosticsScope.launch {
                    while (isActive) {
                        delay(4_000L)
                        val now = SystemClock.elapsedRealtime()
                        val stalledFor = now - lastMainHeartbeat
                        val processInfo = ActivityManager.RunningAppProcessInfo()
                        ActivityManager.getMyMemoryState(processInfo)
                        val appIsActuallyForeground =
                            processInfo.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                        if (
                            resumedActivities > 0 &&
                            appIsActuallyForeground &&
                            stalledFor >= FREEZE_THRESHOLD_MS &&
                            now - lastFreezeReport >= 30_000L
                        ) {
                            lastFreezeReport = now
                            // Interroghiamo SOLO lo stack del Main Thread per evitare sospensioni JVMTI.
                            val mainTrace = runCatching {
                                Looper.getMainLooper().thread.stackTrace.take(15).joinToString(" | ")
                            }.getOrDefault("N/A")
                            log("freeze", "Interfaccia non responsiva da ${stalledFor}ms; MainThread: $mainTrace")
                        }
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                mainHandler.removeCallbacks(heartbeat)
                watchdogJob?.cancel()
                watchdogJob = null
            }
        }

        val attach = {
            runCatching {
                ProcessLifecycleOwner.get().lifecycle.addObserver(observer)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            attach()
        } else {
            mainHandler.post { attach() }
        }
    }

    private fun rotateIfNeededLocked(file: File) {
        if (file.exists() && file.length() >= MAX_LOG_BYTES) {
            val previous = File(file.parentFile, "stave-diagnostics-previous.txt")
            if (previous.exists()) previous.delete()
            file.renameTo(previous)
        }
    }
}
