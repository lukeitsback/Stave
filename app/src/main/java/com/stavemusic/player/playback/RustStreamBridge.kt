package com.stavemusic.player.playback

import android.os.Build
import androidx.annotation.VisibleForTesting
import com.stavemusic.player.BuildConfig
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.Track
import uniffi.stave_ffi.FfiStaveException
import uniffi.stave_ffi.FfiTrackInput
import uniffi.stave_ffi.InternalException
import uniffi.stave_ffi.StaveCoreBridge
import java.util.concurrent.atomic.AtomicBoolean

internal sealed class NativeResolveOutcome {
    data class Success(val result: ClientStreamResult) : NativeResolveOutcome()
    data class BotChallenge(val reason: String) : NativeResolveOutcome()
    data class NotFound(val reason: String) : NativeResolveOutcome()
    data class NetworkError(val reason: String) : NativeResolveOutcome()
    data class FallbackToKotlin(val reason: String) : NativeResolveOutcome()
}

internal interface NativeStreamEngine {
    fun resolveStream(track: Track, excludeClients: Set<String>): NativeResolveOutcome
    fun reportStreamFailure(trackId: String?, failedUrl: String?): String?
    fun lastResolvedClientForTrack(trackId: String): String?
    fun isRecentlyBotChallenged(): Boolean
    fun clearCache()
    fun clientUserAgentFor(clientName: String): String?
    fun exportRedactedDiagnostics(): String
    fun versionTag(): String
}

internal class UniFfiStreamEngine(
    private val remoteConfigUrl: String? = BuildConfig.STAVE_STREAM_CONFIG_URL.takeIf { it.isNotBlank() },
) : NativeStreamEngine {

    private val lock = Any()

    @Volatile
    private var bridge: StaveCoreBridge? = null

    @Volatile
    private var loadFailed: Boolean = false

    private val loadErrorLogged = AtomicBoolean(false)

    private fun isSupportedAbi(): Boolean {
        val abis = runCatching { Build.SUPPORTED_ABIS }.getOrNull()
        // On JVM unit tests with returnDefaultValues=true, Build.SUPPORTED_ABIS is null or empty.
        if (abis == null || abis.isEmpty()) return true
        return abis.any { it == "arm64-v8a" || it == "x86_64" }
    }

    fun isInitialized(): Boolean = bridge != null

    fun canAttemptLoad(): Boolean = !loadFailed && isSupportedAbi()

    private fun logLoadFailureOnce(reason: String, error: Throwable? = null) {
        if (loadErrorLogged.compareAndSet(false, true)) {
            val redacted = AppDiagnostics.redactSensitiveData(reason)
            AppDiagnostics.log("rust_ffi", "stave-ffi non disponibile, fallback a Kotlin InnerTube: $redacted", error)
        }
    }

    private fun getOrInitBridge(): StaveCoreBridge? {
        bridge?.let { return it }
        if (loadFailed) return null
        if (!isSupportedAbi()) {
            loadFailed = true
            logLoadFailureOnce("ABI non supportata (richiesto arm64-v8a o x86_64)")
            return null
        }
        return synchronized(lock) {
            bridge?.let { return it }
            if (loadFailed) return null
            try {
                StaveCoreBridge(remoteConfigUrl).also { created ->
                    bridge = created
                }
            } catch (e: UnsatisfiedLinkError) {
                loadFailed = true
                logLoadFailureOnce("UnsatisfiedLinkError: ${e.message}", e)
                null
            } catch (e: NoClassDefFoundError) {
                loadFailed = true
                logLoadFailureOnce("NoClassDefFoundError: ${e.message}", e)
                null
            } catch (e: ExceptionInInitializerError) {
                loadFailed = true
                logLoadFailureOnce("ExceptionInInitializerError: ${e.message}", e)
                null
            } catch (e: Throwable) {
                loadFailed = true
                logLoadFailureOnce("init error (${e::class.java.simpleName}): ${e.message}", e)
                null
            }
        }
    }

    override fun resolveStream(track: Track, excludeClients: Set<String>): NativeResolveOutcome {
        val core = getOrInitBridge()
            ?: return NativeResolveOutcome.FallbackToKotlin("stave-ffi unavailable")

        val input = FfiTrackInput(
            id = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationSeconds = track.durationSeconds,
        )
        return try {
            val res = core.resolveStream(input, excludeClients.toList())
            val clientResult = ClientStreamResult(
                url = res.url,
                itag = res.itag,
                bitrate = res.bitrate.coerceAtMost(Int.MAX_VALUE.toULong()).toInt(),
                latencyMs = res.latencyMs.coerceAtMost(Long.MAX_VALUE.toULong()).toLong(),
                clientName = res.clientName,
                loudnessDb = res.loudnessDb?.takeIf { it.isFinite() },
            )
            NativeResolveOutcome.Success(clientResult)
        } catch (e: FfiStaveException.BotChallenge) {
            NativeResolveOutcome.BotChallenge(e.msg)
        } catch (e: FfiStaveException.NotFound) {
            NativeResolveOutcome.NotFound(e.msg)
        } catch (e: FfiStaveException.InvalidInput) {
            NativeResolveOutcome.NotFound(e.msg)
        } catch (e: FfiStaveException.Network) {
            NativeResolveOutcome.NetworkError(e.msg)
        } catch (e: FfiStaveException.AuthExpired) {
            NativeResolveOutcome.NetworkError("auth_expired: ${e.msg}")
        } catch (e: FfiStaveException.Internal) {
            NativeResolveOutcome.FallbackToKotlin(e.msg)
        } catch (e: InternalException) {
            NativeResolveOutcome.FallbackToKotlin("panic: ${e.message ?: "unknown"}")
        } catch (e: UnsatisfiedLinkError) {
            loadFailed = true
            logLoadFailureOnce("UnsatisfiedLinkError: ${e.message}", e)
            NativeResolveOutcome.FallbackToKotlin("UnsatisfiedLinkError")
        } catch (e: Throwable) {
            NativeResolveOutcome.FallbackToKotlin("${e::class.java.simpleName}: ${e.message ?: "error"}")
        }
    }

    override fun reportStreamFailure(trackId: String?, failedUrl: String?): String? {
        val core = bridge ?: return null
        return runCatching { core.reportStreamFailure(trackId, failedUrl) }.getOrNull()
    }

    override fun lastResolvedClientForTrack(trackId: String): String? {
        if (trackId.isBlank()) return null
        val core = bridge ?: return null
        return runCatching { core.lastResolvedClientForTrack(trackId) }.getOrNull()
    }

    override fun isRecentlyBotChallenged(): Boolean {
        val core = bridge ?: return false
        return runCatching { core.isRecentlyBotChallenged() }.getOrDefault(false)
    }

    override fun clearCache() {
        clearCacheIfInitialized()
    }

    fun clearCacheIfInitialized() {
        val core = bridge ?: return
        runCatching { core.clearCache() }
    }

    override fun clientUserAgentFor(clientName: String): String? {
        val core = getOrInitBridge() ?: return null
        return runCatching { core.clientUserAgentFor(clientName) }.getOrNull()
    }

    override fun exportRedactedDiagnostics(): String {
        val core = bridge ?: return ""
        return runCatching { core.exportRedactedDiagnostics() }.getOrDefault("")
    }

    override fun versionTag(): String {
        val core = getOrInitBridge() ?: return ""
        return runCatching { core.versionTag() }.getOrDefault("")
    }
}

object RustStreamBridge {

    private val defaultEngine by lazy { UniFfiStreamEngine() }
    private val fallbackLogged = AtomicBoolean(false)

    @VisibleForTesting
    internal var engineOverride: NativeStreamEngine? = null

    @VisibleForTesting
    internal var allowNativeLoad: Boolean = true

    @VisibleForTesting
    internal fun resetLoggingStateForTesting() {
        fallbackLogged.set(false)
    }

    fun isAvailable(): Boolean {
        if (engineOverride != null) return true
        if (!allowNativeLoad) return false
        return defaultEngine.canAttemptLoad()
    }

    fun isInitialized(): Boolean {
        if (engineOverride != null) return true
        if (!allowNativeLoad) return false
        return defaultEngine.isInitialized()
    }

    private fun activeEngineOrNull(): NativeStreamEngine? {
        engineOverride?.let { return it }
        if (!allowNativeLoad) return null
        return if (defaultEngine.canAttemptLoad()) defaultEngine else null
    }

    internal fun logFallbackOnce(reason: String) {
        if (fallbackLogged.compareAndSet(false, true)) {
            val redacted = AppDiagnostics.redactSensitiveData(reason)
            AppDiagnostics.log("client_stream", "Fallback stave-ffi -> Kotlin InnerTube: $redacted")
        }
    }

    internal fun resolveStream(track: Track, excludeClients: Set<String> = emptySet()): NativeResolveOutcome {
        val engine = activeEngineOrNull()
            ?: return NativeResolveOutcome.FallbackToKotlin("stave-ffi disabled or unavailable")
        return engine.resolveStream(track, excludeClients)
    }

    fun reportStreamFailure(trackId: String?, failedUrl: String?): String? {
        engineOverride?.let { return it.reportStreamFailure(trackId, failedUrl) }
        if (!allowNativeLoad || !defaultEngine.isInitialized()) return null
        return defaultEngine.reportStreamFailure(trackId, failedUrl)
    }

    fun lastResolvedClientForTrack(trackId: String): String? {
        if (trackId.isBlank()) return null
        engineOverride?.let { return it.lastResolvedClientForTrack(trackId) }
        if (!allowNativeLoad || !defaultEngine.isInitialized()) return null
        return defaultEngine.lastResolvedClientForTrack(trackId)
    }

    fun isRecentlyBotChallenged(): Boolean {
        engineOverride?.let { return it.isRecentlyBotChallenged() }
        if (!allowNativeLoad || !defaultEngine.isInitialized()) return false
        return defaultEngine.isRecentlyBotChallenged()
    }

    fun clearCache() {
        clearCacheIfInitialized()
    }

    fun clearCacheIfInitialized() {
        engineOverride?.let {
            it.clearCache()
            return
        }
        if (!allowNativeLoad) return
        // Do not force-initialize the lazy defaultEngine or native library just to clear cache.
        if (defaultEngine.isInitialized()) {
            defaultEngine.clearCacheIfInitialized()
        }
    }

    fun clientUserAgentFor(clientName: String): String? {
        val engine = activeEngineOrNull() ?: return null
        return engine.clientUserAgentFor(clientName)
    }

    fun exportRedactedDiagnostics(): String {
        engineOverride?.let { return it.exportRedactedDiagnostics() }
        if (!allowNativeLoad || !defaultEngine.isInitialized()) return ""
        return defaultEngine.exportRedactedDiagnostics()
    }

    fun versionTag(): String {
        val engine = activeEngineOrNull() ?: return ""
        return engine.versionTag()
    }
}
