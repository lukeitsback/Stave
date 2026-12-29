package com.stavemusic.player.playback

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.stavemusic.player.BuildConfig
import com.stavemusic.player.StaveApp
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.model.Track
import com.stavemusic.player.network.Ipv4FirstDns
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Result of client-side stream extraction.
 */
data class ClientStreamResult(
    val url: String,
    val itag: Int,
    val bitrate: Int,
    val latencyMs: Long,
    val clientName: String = "",
    val loudnessDb: Float? = null,
)

/**
 * Candidate track extracted from InnerTube search response.
 */
internal data class SearchCandidate(
    val videoId: String,
    val title: String? = null,
    val artist: String? = null,
)

/**
 * Parsed audio format from InnerTube player response.
 */
internal data class ParsedAudioFormat(
    val url: String,
    val itag: Int,
    val bitrate: Int,
    val title: String? = null,
    val author: String? = null,
    val clientName: String = "",
)

/**
 * Describes an InnerTube player client profile.
 *
 * Can be updated remotely via a static HTTPS JSON manifest (`BuildConfig.STAVE_STREAM_CONFIG_URL`):
 * ```json
 * {
 *   "version": 1,
 *   "clients": [
 *     {
 *       "clientName": "IOS_PRODUCER",
 *       "clientVersion": "0.147.945",
 *       "clientIdHeader": "92",
 *       "userAgent": "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
 *       "deviceMake": "Apple",
 *       "deviceModel": "iPhone16,2",
 *       "osName": "iPhone",
 *       "osVersion": "18.3.2.22D82",
 *       "hl": "it",
 *       "gl": "IT",
 *       "requiresVisitorData": false
 *     }
 *   ]
 * }
 * ```
 */
internal data class InnerTubeClientProfile(
    val clientName: String,
    val clientVersion: String,
    val clientIdHeader: String,
    val userAgent: String,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val hl: String = "it",
    val gl: String = "IT",
    val androidSdkVersion: Int? = null,
    val requiresVisitorData: Boolean = false,
)

/**
 * On-device native stream resolver for developer builds.
 *
 * Extracts direct Google Video audio streams (Itag 140 - AAC 128 kbps, Itag 251 - Opus 160 kbps,
 * or Itag 18 - AAC 128 kbps in progressive MP4 container) without passing through the backend proxy.
 *
 * Strictly gated by [BuildConfig.ENABLE_CLIENT_STREAM_RESOLVER] and a runtime
 * developer toggle in SharedPreferences.
 */
object ClientStreamResolver {

    const val KEY_CLIENT_STREAM_RESOLVER_ENABLED = "client_stream_resolver_enabled"
    private const val TAG = "ClientStreamResolver"
    private const val PREFS_NAME = "stave_prefs"

    private const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val SEARCH_URL = "https://music.youtube.com/youtubei/v1/search"
    private const val VISITOR_DATA_URL = "https://www.youtube.com/sw.js_data"
    private const val VISITOR_DATA_TTL_MS = 6L * 60L * 60L * 1000L
    private const val CLIENT_FAILURE_COOLDOWN_MS = 5L * 60L * 1000L
    private const val BOT_CHECK_COOLDOWN_MS = 2L * 60L * 1000L
    private const val REMOTE_CONFIG_TTL_MS = 6L * 60L * 60L * 1000L
    private const val KEY_REMOTE_STREAM_CONFIG_JSON = "remote_stream_config_json_v1"
    private const val KEY_REMOTE_STREAM_CONFIG_AT = "remote_stream_config_at_v1"
    private const val MAX_REMOTE_CLIENT_PROFILES = 8
    private const val MAX_TRACK_CLIENT_ENTRIES = 500

    private val VIDEO_ID_REGEX = Regex("^[a-zA-Z0-9_-]{11}$")
    private val VISITOR_DATA_REGEX = Regex("\"(Cg[a-zA-Z0-9_%-]{20,})\"")
    private val STREAM_URL_CLIENT_REGEX = Regex("[?&]c=([A-Za-z0-9_]+)")
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    internal val DEFAULT_CLIENT_PROFILES: List<InnerTubeClientProfile> = listOf(
        InnerTubeClientProfile(
            clientName = "IOS_PRODUCER",
            clientVersion = "0.147.945",
            clientIdHeader = "92",
            userAgent = "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2",
            osName = "iPhone",
            osVersion = "18.3.2.22D82",
            hl = "it",
            gl = "IT",
            requiresVisitorData = false,
        ),
        InnerTubeClientProfile(
            clientName = "VISIONOS",
            clientVersion = "1.02",
            clientIdHeader = "101",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            deviceMake = "Apple",
            deviceModel = "RealityDevice17,1",
            osName = "visionOS",
            osVersion = "26.5.23O471",
            hl = "en",
            gl = "US",
            requiresVisitorData = true,
        ),
    )

    @Volatile
    private var cachedVisitorData: String? = null

    @Volatile
    private var cachedVisitorDataAtMs: Long = 0L

    private val failedClientUntilMs = ConcurrentHashMap<String, Long>()
    private val lastResolvedClientByTrackId = ConcurrentHashMap<String, String>()

    @Volatile
    private var lastBotCheckAtMs: Long = 0L

    private sealed class PlayerStreamAttempt {
        data class Success(val format: ParsedAudioFormat) : PlayerStreamAttempt()
        data object Unplayable : PlayerStreamAttempt()
        data class BotChallenge(val reason: String) : PlayerStreamAttempt()
    }

    @Volatile
    private var remoteClientProfiles: List<InnerTubeClientProfile>? = null

    @Volatile
    private var remoteConfigHydratedFromPrefs: Boolean = false

    @Volatile
    private var remoteConfigCheckedAtMs: Long = 0L

    private val NON_YT_PREFIXES = listOf("dz_", "itunes_", "sp_", "td_", "file_", "test_", "fresh_", "burst_", "local_")

    private val cacheLock = Any()
    private const val MAX_CACHE_ENTRIES = 500
    private val queryToVideoIdCache = object : LinkedHashMap<String, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    private val defaultOkHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(Ipv4FirstDns)
            .connectTimeout(8000, TimeUnit.MILLISECONDS)
            .readTimeout(12000, TimeUnit.MILLISECONDS)
            .writeTimeout(8000, TimeUnit.MILLISECONDS)
            .callTimeout(15000, TimeUnit.MILLISECONDS)
            .connectionPool(ConnectionPool(4, 30, TimeUnit.SECONDS))
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    @set:VisibleForTesting
    internal var client: OkHttpClient = defaultOkHttpClient

    @set:VisibleForTesting
    internal var isEnabledOverride: Boolean? = null

    /**
     * Checks if client-side stream extraction is enabled.
     * Always false in release builds.
     */
    fun isEnabled(context: Context? = null): Boolean {
        isEnabledOverride?.let { return it }
        if (!BuildConfig.ENABLE_CLIENT_STREAM_RESOLVER) {
            return false
        }
        val ctx = context ?: runCatching { StaveApp.instance }.getOrNull() ?: return true
        return runCatching {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.getBoolean(KEY_CLIENT_STREAM_RESOLVER_ENABLED, true)
        }.getOrDefault(true)
    }

    /**
     * Updates the runtime preference toggle (developer settings).
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putBoolean(KEY_CLIENT_STREAM_RESOLVER_ENABLED, enabled).apply()
        }
    }

    /**
     * Clears internal query-to-videoId cache and reset testing overrides.
     */
    fun clearCache() {
        synchronized(cacheLock) {
            queryToVideoIdCache.clear()
        }
        cachedVisitorData = null
        cachedVisitorDataAtMs = 0L
        failedClientUntilMs.clear()
        lastResolvedClientByTrackId.clear()
        lastBotCheckAtMs = 0L
        remoteClientProfiles = null
        remoteConfigHydratedFromPrefs = false
        remoteConfigCheckedAtMs = 0L
        isEnabledOverride = null
        RustStreamBridge.clearCacheIfInitialized()
    }

    /**
     * Extracts the InnerTube client name from a `googlevideo.com` URL query parameter (`c=...`).
     */
    internal fun extractClientNameFromStreamUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return STREAM_URL_CLIENT_REGEX.find(url)?.groupValues?.get(1)?.uppercase()
    }

    /**
     * Returns the last InnerTube client name that resolved a stream for [trackId], if known.
     */
    fun lastResolvedClientForTrack(trackId: String): String? {
        if (trackId.isBlank()) return null
        return lastResolvedClientByTrackId[trackId]
            ?: if (RustStreamBridge.isInitialized()) RustStreamBridge.lastResolvedClientForTrack(trackId) else null
    }

    /**
     * Identifies YouTube anti-bot verification challenges (`LOGIN_REQUIRED` asking to confirm
     * not being a bot). Age-restriction prompts return `false` so existing fallback stays intact.
     */
    internal fun isBotVerificationChallenge(status: String?, reason: String?): Boolean {
        if (!status.equals("LOGIN_REQUIRED", ignoreCase = true)) return false
        val normalized = reason?.lowercase().orEmpty()
        return normalized.contains("not a bot") ||
            normalized.contains("non essere un bot") ||
            (normalized.contains("confirm you") && normalized.contains("bot")) ||
            (normalized.contains("confermare") && normalized.contains("bot"))
    }

    internal fun extractBotChallengeReason(jsonStr: String): String? {
        return runCatching {
            val root = JsonParser.parseString(jsonStr).asJsonObject
            val ps = root.getAsJsonObject("playabilityStatus") ?: return null
            val status = ps.get("status")?.takeUnless { it.isJsonNull }?.asString
            val reason = ps.get("reason")?.takeUnless { it.isJsonNull }?.asString
            if (isBotVerificationChallenge(status, reason)) reason.orEmpty() else null
        }.getOrNull()
    }

    fun isRecentlyBotChallenged(
        windowMs: Long = BOT_CHECK_COOLDOWN_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val ts = lastBotCheckAtMs
        if (ts > 0L && (nowMs - ts) in 0L until windowMs) return true
        return ts <= 0L && RustStreamBridge.isInitialized() && RustStreamBridge.isRecentlyBotChallenged()
    }

    fun wasLastFailureBotChallenge(
        windowMs: Long = 10_000L,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = isRecentlyBotChallenged(windowMs = windowMs, nowMs = nowMs)

    /**
     * Marks the client associated with [failedUrl] or [trackId] as temporarily unhealthy so
     * subsequent resolutions rotate to another InnerTube client.
     */
    fun reportStreamFailure(trackId: String? = null, failedUrl: String? = null): String? {
        val nativeClient = if (RustStreamBridge.isInitialized()) {
            runCatching { RustStreamBridge.reportStreamFailure(trackId, failedUrl) }.getOrNull()
        } else {
            null
        }
        val resolvedClient = extractClientNameFromStreamUrl(failedUrl)
            ?: trackId?.takeIf { it.isNotBlank() }?.let { lastResolvedClientByTrackId[it] }
            ?: nativeClient
        val normalized = resolvedClient?.trim()?.uppercase()?.takeIf { it.isNotBlank() } ?: return null
        failedClientUntilMs[normalized] = System.currentTimeMillis() + CLIENT_FAILURE_COOLDOWN_MS
        AppDiagnostics.log(
            "client_stream",
            "Client InnerTube $normalized messo in cooldown (${CLIENT_FAILURE_COOLDOWN_MS / 1000}s) dopo errore stream"
        )
        return normalized
    }

    /**
     * Parses a remote InnerTube client configuration JSON document.
     * Supports either `{ "clients": [...] }` or a top-level JSON array `[...]`.
     */
    internal fun parseClientProfilesJson(jsonStr: String): List<InnerTubeClientProfile> {
        return try {
            val rootElement = JsonParser.parseString(jsonStr)
            val clientsArray = when {
                rootElement.isJsonObject -> rootElement.asJsonObject.getAsJsonArray("clients")
                rootElement.isJsonArray -> rootElement.asJsonArray
                else -> null
            } ?: return emptyList()

            val results = mutableListOf<InnerTubeClientProfile>()
            val seenNames = mutableSetOf<String>()
            for (elem in clientsArray) {
                if (!elem.isJsonObject) continue
                val obj = elem.asJsonObject
                val clientName = obj.get("clientName")?.takeUnless { it.isJsonNull }?.asString?.trim()?.uppercase()
                val clientVersion = obj.get("clientVersion")?.takeUnless { it.isJsonNull }?.asString?.trim()
                val clientIdHeader = obj.get("clientIdHeader")?.takeUnless { it.isJsonNull }?.asString?.trim()
                val userAgent = obj.get("userAgent")?.takeUnless { it.isJsonNull }?.asString?.trim()

                if (clientName.isNullOrBlank() ||
                    clientVersion.isNullOrBlank() ||
                    clientIdHeader.isNullOrBlank() ||
                    userAgent.isNullOrBlank()
                ) {
                    continue
                }
                if (!seenNames.add(clientName)) continue

                val deviceMake = obj.get("deviceMake")?.takeUnless { it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotBlank() }
                val deviceModel = obj.get("deviceModel")?.takeUnless { it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotBlank() }
                val osName = obj.get("osName")?.takeUnless { it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotBlank() }
                val osVersion = obj.get("osVersion")?.takeUnless { it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotBlank() }
                val hl = obj.get("hl")?.takeUnless { it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotBlank() } ?: "it"
                val gl = obj.get("gl")?.takeUnless { it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotBlank() } ?: "IT"
                val androidSdkVersion = obj.get("androidSdkVersion")?.takeUnless { it.isJsonNull }?.runCatching { asInt }?.getOrNull()
                val requiresVisitorData = obj.get("requiresVisitorData")?.takeUnless { it.isJsonNull }?.runCatching { asBoolean }?.getOrDefault(false) ?: false

                results.add(
                    InnerTubeClientProfile(
                        clientName = clientName,
                        clientVersion = clientVersion,
                        clientIdHeader = clientIdHeader,
                        userAgent = userAgent,
                        deviceMake = deviceMake,
                        deviceModel = deviceModel,
                        osName = osName,
                        osVersion = osVersion,
                        hl = hl,
                        gl = gl,
                        androidSdkVersion = androidSdkVersion,
                        requiresVisitorData = requiresVisitorData,
                    )
                )
                if (results.size >= MAX_REMOTE_CLIENT_PROFILES) break
            }
            results
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * Lazily refreshes InnerTube client profiles from a static HTTPS JSON URL when configured.
     * Returns immediately with `false` when [configUrl] is blank or non-HTTPS.
     */
    suspend fun refreshRemoteConfigIfNeeded(
        context: Context? = null,
        configUrl: String = BuildConfig.STAVE_STREAM_CONFIG_URL,
    ): Boolean {
        val trimmedUrl = configUrl.trim()
        if (trimmedUrl.isBlank() || !trimmedUrl.startsWith("https://", ignoreCase = true)) {
            return false
        }

        val ctx = context ?: runCatching { StaveApp.instance }.getOrNull()
        if (!remoteConfigHydratedFromPrefs) {
            remoteConfigHydratedFromPrefs = true
            if (ctx != null) {
                runCatching {
                    val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val cachedJson = prefs.getString(KEY_REMOTE_STREAM_CONFIG_JSON, null)
                    val cachedAt = prefs.getLong(KEY_REMOTE_STREAM_CONFIG_AT, 0L)
                    if (!cachedJson.isNullOrBlank()) {
                        val parsed = parseClientProfilesJson(cachedJson)
                        if (parsed.isNotEmpty()) {
                            remoteClientProfiles = parsed
                            remoteConfigCheckedAtMs = cachedAt
                        }
                    }
                }
            }
        }

        val now = System.currentTimeMillis()
        if (now - remoteConfigCheckedAtMs < REMOTE_CONFIG_TTL_MS) {
            return false
        }
        remoteConfigCheckedAtMs = now

        val request = Request.Builder()
            .url(trimmedUrl)
            .header("Accept", "application/json")
            .get()
            .build()

        return try {
            val response = client.executeAsync(request)
            response.use { res ->
                if (!res.isSuccessful) return false
                val bodyStr = res.body?.string() ?: return false
                val parsed = parseClientProfilesJson(bodyStr)
                if (parsed.isEmpty()) return false
                remoteClientProfiles = parsed
                if (ctx != null) {
                    runCatching {
                        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        prefs.edit()
                            .putString(KEY_REMOTE_STREAM_CONFIG_JSON, bodyStr)
                            .putLong(KEY_REMOTE_STREAM_CONFIG_AT, System.currentTimeMillis())
                            .apply()
                    }
                }
                AppDiagnostics.log(
                    "client_stream",
                    "Configurazione remota client InnerTube aggiornata (${parsed.size} profili)"
                )
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Returns active InnerTube client profiles ordered with healthy clients ahead of demoted ones,
     * excluding any client names in [excludeClients].
     */
    internal fun getOrderedClientProfiles(
        excludeClients: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
    ): List<InnerTubeClientProfile> {
        val base = remoteClientProfiles?.takeIf { it.isNotEmpty() } ?: DEFAULT_CLIENT_PROFILES
        val excluded = excludeClients.map { it.trim().uppercase() }.filter { it.isNotBlank() }.toSet()
        val filtered = base.filter { it.clientName.uppercase() !in excluded }
        if (filtered.isEmpty()) return emptyList()
        return filtered.sortedBy { profile ->
            val cooldownUntil = failedClientUntilMs[profile.clientName.uppercase()] ?: 0L
            if (cooldownUntil > nowMs) 1 else 0
        }
    }

    @VisibleForTesting
    internal fun getCachedVideoId(key: String): String? = synchronized(cacheLock) {
        queryToVideoIdCache[key]
    }

    @VisibleForTesting
    internal fun putCachedVideoId(key: String, videoId: String) = synchronized(cacheLock) {
        queryToVideoIdCache[key] = videoId
    }

    /**
     * Checks whether an ID string has the structure of a YouTube video ID.
     * Rejects numeric catalog IDs (e.g. 11-digit Deezer IDs) and catalog prefixes.
     */
    internal fun isLikelyYouTubeVideoId(id: String): Boolean {
        val trimmed = id.trim()
        if (trimmed.length != 11 || !VIDEO_ID_REGEX.matches(trimmed)) return false
        // Deezer and other catalog track IDs are purely numeric digits
        if (trimmed.all { it.isDigit() }) return false
        if (NON_YT_PREFIXES.any { trimmed.startsWith(it, ignoreCase = true) }) return false
        return true
    }

    /**
     * Checks if a candidate title matches the target track title.
     * Prevents mismatched songs (e.g. playing "Terr1" instead of "OLÈ") from being accepted.
     */
    @VisibleForTesting
    internal fun isCandidateTitleMatch(targetTitle: String, candidateTitle: String?): Boolean {
        if (candidateTitle.isNullOrBlank()) return true
        val cleanTarget = cleanTitleForMatching(targetTitle)
        val cleanCandidate = cleanTitleForMatching(candidateTitle)

        if (cleanTarget.isBlank() || cleanCandidate.isBlank()) return true

        // 1. Direct containment
        if (cleanCandidate.contains(cleanTarget)) return true

        // 2. Word-boundary exact phrase match
        val phraseRegex = Regex("\\b" + Regex.escape(cleanTarget) + "\\b")
        if (phraseRegex.containsMatchIn(cleanCandidate)) return true

        // 3. Significant words match (words with length >= 3 or containing digits)
        val targetWords = cleanTarget.split(" ").filter { it.length >= 3 || it.any { c -> c.isDigit() } }
        if (targetWords.isNotEmpty()) {
            val allWordsPresent = targetWords.all { word ->
                Regex("\\b" + Regex.escape(word) + "\\b").containsMatchIn(cleanCandidate)
            }
            if (allWordsPresent) return true
        }

        return false
    }

    private fun cleanTitleForMatching(title: String): String {
        val decomposed = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFD)
        val noDiacritics = decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")

        return noDiacritics
            .replace(Regex("(?i)\\s*[\\[\\(](?:feat|featuring|with|prod|official|video|audio|visualizer|lyric|lyrics|testo|remix|edit|version).*?[\\]\\)]"), " ")
            .replace(Regex("(?i)\\s+(?:feat\\.?|featuring|with)\\s+.*$"), " ")
            .replace(Regex("[^a-zA-Z0-9\\s]"), " ")
            .lowercase()
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Resolves an audio stream for [track] directly on device.
     * Returns [ClientStreamResult] on success, or null if disabled, missing, ciphered, or timed out.
     */
    suspend fun resolveStream(
        track: Track,
        excludeClients: Set<String> = emptySet(),
    ): ClientStreamResult? = withContext(Dispatchers.IO) {
        if (!isEnabled()) {
            Log.w(TAG, "resolveStream skipped: isEnabled()=false (BuildConfig=${BuildConfig.ENABLE_CLIENT_STREAM_RESOLVER})")
            return@withContext null
        }

        if (client === defaultOkHttpClient && RustStreamBridge.isAvailable()) {
            when (val nativeOutcome = RustStreamBridge.resolveStream(track, excludeClients)) {
                is NativeResolveOutcome.Success -> {
                    val res = nativeOutcome.result
                    lastBotCheckAtMs = 0L
                    if (track.id.isNotBlank() && res.clientName.isNotBlank()) {
                        if (lastResolvedClientByTrackId.size >= MAX_TRACK_CLIENT_ENTRIES) {
                            lastResolvedClientByTrackId.clear()
                        }
                        lastResolvedClientByTrackId[track.id] = res.clientName.uppercase()
                    }
                    AppDiagnostics.log(
                        "client_stream",
                        "Risolto via stave-ffi itag=${res.itag} (${res.bitrate / 1000} kbps) client=${res.clientName} in ${res.latencyMs}ms per ${track.title}"
                    )
                    return@withContext res
                }
                is NativeResolveOutcome.BotChallenge -> {
                    lastBotCheckAtMs = System.currentTimeMillis()
                    val redactedReason = AppDiagnostics.redactSensitiveData(nativeOutcome.reason)
                    AppDiagnostics.log(
                        "client_stream",
                        "Verifica anti-bot YouTube rilevata via stave-ffi: stop retry ($redactedReason)"
                    )
                    return@withContext null
                }
                is NativeResolveOutcome.NotFound,
                is NativeResolveOutcome.NetworkError -> {
                    return@withContext null
                }
                is NativeResolveOutcome.FallbackToKotlin -> {
                    RustStreamBridge.logFallbackOnce(nativeOutcome.reason)
                }
            }
        }

        refreshRemoteConfigIfNeeded()

        val startMs = System.currentTimeMillis()
        try {
            val candidates = mutableListOf<SearchCandidate>()
            val trackId = track.id.trim()
            val hasDirectYtCandidate = isLikelyYouTubeVideoId(trackId)

            val query = "${track.title} ${track.artist}".trim()
            val cacheKey = if (query.isNotBlank()) query.lowercase() else null

            if (hasDirectYtCandidate) {
                candidates.add(SearchCandidate(trackId, track.title, track.artist))
            } else if (cacheKey != null) {
                getCachedVideoId(cacheKey)?.let { cachedId ->
                    candidates.add(SearchCandidate(cachedId, track.title, track.artist))
                }
            }

            // If no candidate yet, query InnerTube for song candidates
            if (candidates.isEmpty() && query.isNotBlank()) {
                val songCandidates = searchInnerTubeCandidates(query, filterSongsOnly = true, maxCount = 5)
                candidates.addAll(songCandidates)
                if (candidates.isEmpty()) {
                    val unrestricted = searchInnerTubeCandidates(query, filterSongsOnly = false, maxCount = 5)
                    candidates.addAll(unrestricted)
                }
            }

            // Pre-filter candidate list by matching candidate title if present
            val filteredCandidates = candidates.filter { cand ->
                cand.title == null || isCandidateTitleMatch(track.title, cand.title)
            }

            if (filteredCandidates.isEmpty() && candidates.isNotEmpty()) {
                AppDiagnostics.log(
                    "client_stream",
                    "Tutti i candidati primari scartati per discrepanza di titolo con '${track.title}'"
                )
            }

            var successfulVideoId: String? = null
            var parsed: ParsedAudioFormat? = null
            var botChallenged = false

            val candidatesToTry = if (filteredCandidates.isNotEmpty()) filteredCandidates else candidates
            for (candidate in candidatesToTry) {
                if (candidate.title != null && !isCandidateTitleMatch(track.title, candidate.title)) {
                    continue
                }
                coroutineContext.ensureActive()
                val attempt = requestPlayerStreamAttempt(candidate.videoId, excludeClients)
                if (attempt is PlayerStreamAttempt.BotChallenge) {
                    botChallenged = true
                    break
                }
                val candidateParsed = (attempt as? PlayerStreamAttempt.Success)?.format
                if (candidateParsed != null && candidateParsed.url.isNotBlank()) {
                    if (candidateParsed.title != null && !isCandidateTitleMatch(track.title, candidateParsed.title)) {
                        AppDiagnostics.log(
                            "client_stream",
                            "Stream per ${candidate.videoId} scartato: titolo player ('${candidateParsed.title}') non corrisponde a '${track.title}'"
                        )
                        continue
                    }
                    parsed = candidateParsed
                    successfulVideoId = candidate.videoId
                    break
                } else {
                    AppDiagnostics.log(
                        "client_stream",
                        "Candidato ${candidate.videoId} per ${track.title} non riproducibile (age-restricted/cifrato/assente), provo candidato alternativo..."
                    )
                }
            }

            // If primary candidates were unplayable (e.g. 18+ age restriction / no stream),
            // fall back to targeted official audio / topic queries.
            // Never amplify requests when YouTube returned an anti-bot challenge.
            if (parsed == null && !botChallenged && query.isNotBlank()) {
                val fallbackQueries = listOf(
                    "${track.title} ${track.artist} Topic",
                    "${track.title} ${track.artist} official audio"
                )
                val triedIds = candidates.map { it.videoId }.toSet()
                for (fallbackQuery in fallbackQueries) {
                    if (parsed != null || botChallenged) break
                    val fallbackCandidates = searchInnerTubeCandidates(fallbackQuery, filterSongsOnly = false, maxCount = 3)
                    for (candidate in fallbackCandidates) {
                        if (triedIds.contains(candidate.videoId)) continue
                        if (candidate.title != null && !isCandidateTitleMatch(track.title, candidate.title)) {
                            continue
                        }
                        coroutineContext.ensureActive()
                        val attempt = requestPlayerStreamAttempt(candidate.videoId, excludeClients)
                        if (attempt is PlayerStreamAttempt.BotChallenge) {
                            botChallenged = true
                            break
                        }
                        val candidateParsed = (attempt as? PlayerStreamAttempt.Success)?.format
                        if (candidateParsed != null && candidateParsed.url.isNotBlank()) {
                            if (candidateParsed.title != null && !isCandidateTitleMatch(track.title, candidateParsed.title)) {
                                AppDiagnostics.log(
                                    "client_stream",
                                    "Stream fallback ${candidate.videoId} scartato: titolo player ('${candidateParsed.title}') != '${track.title}'"
                                )
                                continue
                            }
                            parsed = candidateParsed
                            successfulVideoId = candidate.videoId
                            break
                        }
                    }
                }
            }

            coroutineContext.ensureActive()
            val latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)

            if (parsed != null && parsed.url.isNotBlank() && successfulVideoId != null) {
                lastBotCheckAtMs = 0L
                if (cacheKey != null) {
                    putCachedVideoId(cacheKey, successfulVideoId)
                }
                if (track.id.isNotBlank() && parsed.clientName.isNotBlank()) {
                    if (lastResolvedClientByTrackId.size >= MAX_TRACK_CLIENT_ENTRIES) {
                        lastResolvedClientByTrackId.clear()
                    }
                    lastResolvedClientByTrackId[track.id] = parsed.clientName.uppercase()
                }
                AppDiagnostics.log(
                    "client_stream",
                    "Risolto itag=${parsed.itag} (${parsed.bitrate / 1000} kbps) via ${parsed.clientName} in ${latencyMs}ms per ${track.title} (vid=$successfulVideoId)"
                )
                ClientStreamResult(
                    url = parsed.url,
                    itag = parsed.itag,
                    bitrate = parsed.bitrate,
                    latencyMs = latencyMs,
                    clientName = parsed.clientName,
                )
            } else {
                AppDiagnostics.log(
                    "client_stream",
                    "Estrazione diretta fallita o titolo non corrispondente per ${track.title} in ${latencyMs}ms, fallback su proxy"
                )
                Log.w(
                    TAG,
                    "resolveStream failed: title='${track.title}' artist='${track.artist}' id='${track.id}' candidates=${candidates.size} filtered=${filteredCandidates.size} latencyMs=$latencyMs"
                )
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            Log.w(TAG, "resolveStream exception for '${track.title}' in ${latency}ms: ${e::class.java.simpleName}: ${e.message}", e)
            AppDiagnostics.log(
                "client_stream",
                "Errore estrazione client stream per ${track.title} in ${latency}ms: ${e.message}",
                e
            )
            null
        }
    }

    /**
     * Resolves the 11-char YouTube video ID for [track].
     */
    suspend fun resolveVideoId(track: Track): String? {
        val trackId = track.id.trim()
        if (isLikelyYouTubeVideoId(trackId)) {
            return trackId
        }

        val query = "${track.title} ${track.artist}".trim()
        if (query.isBlank()) return null
        val cacheKey = query.lowercase()
        getCachedVideoId(cacheKey)?.let { return it }

        val candidates = searchInnerTubeCandidates(query, filterSongsOnly = true, maxCount = 3).ifEmpty {
            searchInnerTubeCandidates(query, filterSongsOnly = false, maxCount = 3)
        }
        val found = candidates.firstOrNull { candidate ->
            VIDEO_ID_REGEX.matches(candidate.videoId) &&
                (candidate.title == null || isCandidateTitleMatch(track.title, candidate.title))
        }
        val foundId = found?.videoId
        if (!foundId.isNullOrBlank()) {
            putCachedVideoId(cacheKey, foundId)
            return foundId
        }
        return null
    }

    /**
     * Executes OkHttp request asynchronously with cooperative coroutine cancellation.
     */
    private suspend fun OkHttpClient.executeAsync(request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = newCall(request)
            continuation.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : Callback {
                override fun onResponse(call: Call, response: Response) {
                    if (!continuation.isActive) {
                        response.close()
                        return
                    }
                    try {
                        continuation.resume(response)
                    } catch (e: Throwable) {
                        response.close()
                    }
                }
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isCancelled) return
                    continuation.resumeWithException(e)
                }
            })
        }

    /**
     * Performs a lightweight WEB_REMIX search for [query] using InnerTube, returning candidate video IDs.
     * When [filterSongsOnly] is false, searches across songs and official videos.
     */
    internal suspend fun searchInnerTubeCandidates(
        query: String,
        filterSongsOnly: Boolean = true,
        maxCount: Int = 6
    ): List<SearchCandidate> {
        val payload = JsonObject().apply {
            val contextObj = JsonObject().apply {
                val clientObj = JsonObject().apply {
                    addProperty("clientName", "WEB_REMIX")
                    addProperty("clientVersion", "1.20230515.01.00")
                    addProperty("hl", "en")
                    addProperty("gl", "US")
                }
                add("client", clientObj)
            }
            add("context", contextObj)
            addProperty("query", query)
            if (filterSongsOnly) {
                addProperty("params", "EgWKAQIIAWoMEA4QChADEAQQCRAF")
            }
        }

        val request = Request.Builder()
            .url(SEARCH_URL)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("Content-Type", "application/json")
            .header("Origin", "https://music.youtube.com")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            val response = client.executeAsync(request)
            response.use { res ->
                if (!res.isSuccessful) {
                    Log.w(TAG, "searchInnerTubeCandidates HTTP ${res.code} for query='$query' songsOnly=$filterSongsOnly")
                    AppDiagnostics.log("client_stream", "InnerTube search HTTP ${res.code} per '$query' (songsOnly=$filterSongsOnly)")
                    return emptyList()
                }
                val bodyStr = res.body?.string() ?: run {
                    Log.w(TAG, "searchInnerTubeCandidates empty body for query='$query'")
                    return emptyList()
                }
                val extracted = extractCandidatesFromSearchResponse(bodyStr, maxCount)
                if (extracted.isEmpty()) {
                    Log.w(TAG, "searchInnerTubeCandidates parsed 0 candidates (bodyLen=${bodyStr.length}) for query='$query'")
                }
                extracted
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "searchInnerTubeCandidates error for query='$query': ${e::class.java.simpleName}: ${e.message}", e)
            AppDiagnostics.log("client_stream", "Errore InnerTube search per '$query': ${e::class.java.simpleName}: ${e.message}")
            emptyList()
        }
    }

    /**
     * Backward-compatible single video ID search.
     */
    internal suspend fun searchInnerTube(query: String, filterSongsOnly: Boolean = true): String? {
        return searchInnerTubeCandidates(query, filterSongsOnly, maxCount = 1).firstOrNull()?.videoId
    }

    /**
     * Extracts up to [maxCount] distinct video IDs from InnerTube search JSON.
     */
    internal fun extractVideoIdsFromSearchResponse(jsonStr: String, maxCount: Int = 6): List<String> {
        return extractCandidatesFromSearchResponse(jsonStr, maxCount).map { it.videoId }
    }

    /**
     * Extracts up to [maxCount] distinct candidates with title & artist from InnerTube search JSON.
     */
    internal fun extractCandidatesFromSearchResponse(jsonStr: String, maxCount: Int = 6): List<SearchCandidate> {
        return try {
            val root = JsonParser.parseString(jsonStr).asJsonObject
            val results = mutableListOf<SearchCandidate>()
            val seenIds = mutableSetOf<String>()
            findCandidatesRecursive(root, results, seenIds, maxCount)
            if (results.isNotEmpty()) {
                results
            } else {
                fallbackRegexExtract(jsonStr, maxCount)
            }
        } catch (_: Throwable) {
            fallbackRegexExtract(jsonStr, maxCount)
        }
    }

    private fun fallbackRegexExtract(jsonStr: String, maxCount: Int = 6): List<SearchCandidate> {
        val candidates = mutableListOf<SearchCandidate>()
        val seen = mutableSetOf<String>()
        val matches = Regex("\"videoId\"\\s*:\\s*\"([a-zA-Z0-9_-]{11})\"").findAll(jsonStr)
        for (m in matches) {
            val vid = m.groupValues[1]
            if (VIDEO_ID_REGEX.matches(vid) && !vid.all { it.isDigit() } && seen.add(vid)) {
                candidates.add(SearchCandidate(vid, null, null))
                if (candidates.size >= maxCount) break
            }
        }
        return candidates
    }

    /**
     * Recursively locates the first video ID from InnerTube search JSON.
     */
    internal fun extractVideoIdFromSearchResponse(jsonStr: String): String? {
        return extractVideoIdsFromSearchResponse(jsonStr, maxCount = 1).firstOrNull()
    }

    private fun findCandidatesRecursive(
        element: JsonElement,
        results: MutableList<SearchCandidate>,
        seenIds: MutableSet<String>,
        maxCount: Int = 6
    ) {
        if (results.size >= maxCount) return
        if (element.isJsonObject) {
            val obj = element.asJsonObject
            if (obj.has("musicResponsiveListItemRenderer")) {
                val item = obj.getAsJsonObject("musicResponsiveListItemRenderer")
                val playlistItemData = item.getAsJsonObject("playlistItemData")
                var vid = playlistItemData?.get("videoId")?.asString
                if (vid.isNullOrBlank()) {
                    val overlay = item.getAsJsonObject("overlay")
                        ?.getAsJsonObject("musicItemThumbnailOverlayRenderer")
                        ?.getAsJsonObject("content")
                        ?.getAsJsonObject("musicPlayButtonRenderer")
                        ?.getAsJsonObject("playNavigationEndpoint")
                        ?.getAsJsonObject("watchEndpoint")
                    vid = overlay?.get("videoId")?.asString
                }
                if (vid.isNullOrBlank()) {
                    val nav = item.getAsJsonObject("navigationEndpoint")?.getAsJsonObject("watchEndpoint")
                    vid = nav?.get("videoId")?.asString
                }

                // Extract title
                var title: String? = null
                val flexCols = item.getAsJsonArray("flexColumns")
                if (flexCols != null && flexCols.size() > 0) {
                    val col0 = flexCols.get(0).asJsonObject
                        .getAsJsonObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.getAsJsonObject("text")
                        ?.getAsJsonArray("runs")
                    if (col0 != null && col0.size() > 0) {
                        title = col0.get(0).asJsonObject.get("text")?.asString
                    }
                }

                // Extract artist
                var artist: String? = null
                if (flexCols != null && flexCols.size() > 1) {
                    val col1 = flexCols.get(1).asJsonObject
                        .getAsJsonObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.getAsJsonObject("text")
                        ?.getAsJsonArray("runs")
                    if (col1 != null) {
                        val sb = StringBuilder()
                        for (r in col1) {
                            if (r.isJsonObject) {
                                val t = r.asJsonObject.get("text")?.asString
                                if (!t.isNullOrBlank()) sb.append(t)
                            }
                        }
                        artist = sb.toString().trim().takeIf { it.isNotBlank() }
                    }
                }

                if (!vid.isNullOrBlank() && VIDEO_ID_REGEX.matches(vid) && !vid.all { it.isDigit() } && seenIds.add(vid)) {
                    results.add(SearchCandidate(vid, title, artist))
                    if (results.size >= maxCount) return
                }
            }
            if (obj.has("watchEndpoint")) {
                val vid = obj.getAsJsonObject("watchEndpoint")?.get("videoId")?.asString
                if (!vid.isNullOrBlank() && VIDEO_ID_REGEX.matches(vid) && !vid.all { it.isDigit() } && seenIds.add(vid)) {
                    results.add(SearchCandidate(vid, null, null))
                    if (results.size >= maxCount) return
                }
            }
            for ((_, child) in obj.entrySet()) {
                findCandidatesRecursive(child, results, seenIds, maxCount)
                if (results.size >= maxCount) return
            }
        } else if (element.isJsonArray) {
            for (child in element.asJsonArray) {
                findCandidatesRecursive(child, results, seenIds, maxCount)
                if (results.size >= maxCount) return
            }
        }
    }

    private fun findVideoIdRecursive(element: JsonElement): String? {
        val list = mutableListOf<SearchCandidate>()
        findCandidatesRecursive(element, list, mutableSetOf(), 1)
        return list.firstOrNull()?.videoId
    }

    /**
     * Fetches and caches a YouTube visitorData token (6-hour TTL) for fallback clients
     * that require it (such as VISIONOS).
     */
    private suspend fun getOrFetchVisitorData(): String? {
        val now = System.currentTimeMillis()
        val cached = cachedVisitorData
        if (!cached.isNullOrBlank() && (now - cachedVisitorDataAtMs) < VISITOR_DATA_TTL_MS) {
            return cached
        }
        val request = Request.Builder()
            .url(VISITOR_DATA_URL)
            .header("User-Agent", "Mozilla/5.0")
            .get()
            .build()
        return try {
            val response = client.executeAsync(request)
            response.use { res ->
                if (!res.isSuccessful) {
                    Log.w(TAG, "getOrFetchVisitorData HTTP ${res.code}")
                    AppDiagnostics.log("client_stream", "Fetch visitorData HTTP ${res.code}")
                    return null
                }
                val bodyStr = res.body?.string() ?: return null
                val token = VISITOR_DATA_REGEX.find(bodyStr)?.groupValues?.get(1)
                    ?.takeIf { it.isNotBlank() }
                    ?: run {
                        Log.w(TAG, "getOrFetchVisitorData token not found (bodyLen=${bodyStr.length})")
                        return null
                    }
                cachedVisitorData = token
                cachedVisitorDataAtMs = System.currentTimeMillis()
                token
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "getOrFetchVisitorData error: ${e::class.java.simpleName}: ${e.message}", e)
            AppDiagnostics.log("client_stream", "Errore fetch visitorData: ${e::class.java.simpleName}: ${e.message}")
            null
        }
    }

    /**
     * Executes the InnerTube player endpoint request across active client profiles in order,
     * skipping any names in [excludeClients] and demoting clients currently in failure cooldown.
     */
    internal suspend fun requestPlayerStream(
        videoId: String,
        excludeClients: Set<String> = emptySet(),
    ): ParsedAudioFormat? {
        return (requestPlayerStreamAttempt(videoId, excludeClients) as? PlayerStreamAttempt.Success)?.format
    }

    private suspend fun requestPlayerStreamAttempt(
        videoId: String,
        excludeClients: Set<String> = emptySet(),
    ): PlayerStreamAttempt {
        val profiles = getOrderedClientProfiles(excludeClients)
        for (profile in profiles) {
            when (val attempt = requestPlayerStreamWithProfile(videoId, profile)) {
                is PlayerStreamAttempt.Success -> {
                    if (attempt.format.url.isNotBlank()) return attempt
                }
                is PlayerStreamAttempt.BotChallenge -> return attempt
                PlayerStreamAttempt.Unplayable -> Unit
            }
        }
        return PlayerStreamAttempt.Unplayable
    }

    private suspend fun requestPlayerStreamWithProfile(
        videoId: String,
        profile: InnerTubeClientProfile,
    ): PlayerStreamAttempt {
        val visitorData = if (profile.requiresVisitorData) getOrFetchVisitorData() else null
        val payload = JsonObject().apply {
            val contextObj = JsonObject().apply {
                val clientObj = JsonObject().apply {
                    addProperty("clientName", profile.clientName)
                    addProperty("clientVersion", profile.clientVersion)
                    profile.deviceMake?.let { addProperty("deviceMake", it) }
                    profile.deviceModel?.let { addProperty("deviceModel", it) }
                    addProperty("userAgent", profile.userAgent)
                    profile.osName?.let { addProperty("osName", it) }
                    profile.osVersion?.let { addProperty("osVersion", it) }
                    profile.androidSdkVersion?.let { addProperty("androidSdkVersion", it) }
                    addProperty("hl", profile.hl)
                    addProperty("gl", profile.gl)
                    if (!visitorData.isNullOrBlank()) {
                        addProperty("visitorData", visitorData)
                    }
                }
                add("client", clientObj)
            }
            add("context", contextObj)
            addProperty("videoId", videoId)
            addProperty("contentCheckOk", true)
            addProperty("racyCheckOk", true)
        }

        val requestBuilder = Request.Builder()
            .url(PLAYER_URL)
            .header("User-Agent", profile.userAgent)
            .header("X-YouTube-Client-Name", profile.clientIdHeader)
            .header("X-YouTube-Client-Version", profile.clientVersion)
            .header("Origin", "https://www.youtube.com")
            .header("Content-Type", "application/json")
        if (!visitorData.isNullOrBlank()) {
            requestBuilder.header("X-Goog-Visitor-Id", visitorData)
        }
        val request = requestBuilder
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            val response = client.executeAsync(request)
            response.use { res ->
                if (!res.isSuccessful) {
                    Log.w(TAG, "player request HTTP ${res.code} profile=${profile.clientName} vid=$videoId")
                    AppDiagnostics.log("client_stream", "Player ${profile.clientName} HTTP ${res.code} per vid=$videoId")
                    return PlayerStreamAttempt.Unplayable
                }
                val bodyStr = res.body?.string() ?: run {
                    Log.w(TAG, "player request empty body profile=${profile.clientName} vid=$videoId")
                    return PlayerStreamAttempt.Unplayable
                }
                val botReason = extractBotChallengeReason(bodyStr)
                if (botReason != null) {
                    lastBotCheckAtMs = System.currentTimeMillis()
                    Log.w(TAG, "Bot verification challenge detected profile=${profile.clientName} vid=$videoId reason=$botReason")
                    AppDiagnostics.log("client_stream", "Verifica anti-bot YouTube rilevata su ${profile.clientName} (vid=$videoId): stop retry")
                    return PlayerStreamAttempt.BotChallenge(botReason)
                }
                val selected = selectAudioStream(bodyStr)
                if (selected == null) {
                    Log.w(TAG, "selectAudioStream returned null profile=${profile.clientName} vid=$videoId bodyLen=${bodyStr.length}")
                    return PlayerStreamAttempt.Unplayable
                }
                PlayerStreamAttempt.Success(selected.copy(clientName = profile.clientName))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "player request error profile=${profile.clientName} vid=$videoId: ${e::class.java.simpleName}: ${e.message}", e)
            AppDiagnostics.log("client_stream", "Errore player ${profile.clientName} per vid=$videoId: ${e::class.java.simpleName}: ${e.message}")
            PlayerStreamAttempt.Unplayable
        }
    }

    /**
     * Filters audio streams from InnerTube player response.
     *
     * Priority 1: Itag 140 (AAC 128 kbps, audio/mp4).
     * Priority 2: Itag 251 (Opus 160 kbps, audio/webm).
     * Priority 3: Itag 18 (AAC 128 kbps, video/mp4 progressive container).
     *
     * Formats lacking a direct "url" property (e.g. signatureCipher) or On-The-Fly (OTF)
     * chunked formats are discarded.
     */
    internal fun selectAudioStream(jsonStr: String): ParsedAudioFormat? {
        return try {
            val root = JsonParser.parseString(jsonStr).asJsonObject
            val playabilityStatus = root.getAsJsonObject("playabilityStatus")
            val status = playabilityStatus?.get("status")?.asString
            if (status != null && status != "OK") {
                val reason = playabilityStatus?.get("reason")?.asString
                Log.w(TAG, "selectAudioStream playabilityStatus=$status reason=$reason")
                AppDiagnostics.log("client_stream", "playabilityStatus=$status reason=$reason")
                return null
            }

            val streamingData = root.getAsJsonObject("streamingData") ?: run {
                Log.w(TAG, "selectAudioStream missing streamingData (status=$status)")
                AppDiagnostics.log("client_stream", "streamingData assente (status=$status)")
                return null
            }
            val adaptiveFormats = streamingData.getAsJsonArray("adaptiveFormats")
            val progressiveFormats = streamingData.getAsJsonArray("formats")

            var format140: ParsedAudioFormat? = null
            var format251: ParsedAudioFormat? = null
            var format18: ParsedAudioFormat? = null

            val videoDetails = root.getAsJsonObject("videoDetails")
            val videoTitle = videoDetails?.get("title")?.asString
            val videoAuthor = videoDetails?.get("author")?.asString

            if (adaptiveFormats != null) {
                for (elem in adaptiveFormats) {
                    if (!elem.isJsonObject) continue
                    val formatObj = elem.asJsonObject
                    val itag = formatObj.get("itag")?.asInt ?: continue

                    // Strict filter: MUST NOT have cipher encryption
                    if (formatObj.has("signatureCipher") || formatObj.has("cipher") || formatObj.has("signature_cipher")) {
                        continue
                    }

                    // Discard On-The-Fly (OTF) chunked streams which cannot be played as progressive media files
                    if (formatObj.has("targetDurationSec") ||
                        (formatObj.has("type") && formatObj.get("type").asString.equals("FORMAT_STREAM_TYPE_OTF", ignoreCase = true))
                    ) {
                        continue
                    }

                    val mime = formatObj.get("mimeType")?.asString
                    if (mime != null && !mime.startsWith("audio/", ignoreCase = true)) {
                        continue
                    }

                    val urlElem = formatObj.get("url")
                    if (urlElem == null || urlElem.isJsonNull) {
                        continue
                    }
                    val url = urlElem.asString.takeIf { it.isNotBlank() && (it.startsWith("http://") || it.startsWith("https://")) } ?: continue

                    val bitrate = formatObj.get("bitrate")?.asInt ?: 0

                    if (itag == 140) {
                        format140 = ParsedAudioFormat(url, 140, if (bitrate > 0) bitrate else 128_000, title = videoTitle, author = videoAuthor)
                    } else if (itag == 251) {
                        format251 = ParsedAudioFormat(url, 251, if (bitrate > 0) bitrate else 160_000, title = videoTitle, author = videoAuthor)
                    }
                }
            }

            if (progressiveFormats != null) {
                for (elem in progressiveFormats) {
                    if (!elem.isJsonObject) continue
                    val formatObj = elem.asJsonObject
                    val itag = formatObj.get("itag")?.asInt ?: continue

                    if (itag != 18) continue

                    // Strict filter: MUST NOT have cipher encryption
                    if (formatObj.has("signatureCipher") || formatObj.has("cipher") || formatObj.has("signature_cipher")) {
                        continue
                    }

                    // Discard On-The-Fly (OTF) chunked streams
                    if (formatObj.has("targetDurationSec") ||
                        (formatObj.has("type") && formatObj.get("type").asString.equals("FORMAT_STREAM_TYPE_OTF", ignoreCase = true))
                    ) {
                        continue
                    }

                    val urlElem = formatObj.get("url")
                    if (urlElem == null || urlElem.isJsonNull) {
                        continue
                    }
                    val url = urlElem.asString.takeIf { it.isNotBlank() && (it.startsWith("http://") || it.startsWith("https://")) } ?: continue

                    val bitrate = formatObj.get("audioBitrate")?.asInt
                        ?: formatObj.get("bitrate")?.asInt
                        ?: 128_000

                    format18 = ParsedAudioFormat(url, 18, if (bitrate > 0) bitrate else 128_000, title = videoTitle, author = videoAuthor)
                }
            }

            // Priority 1: itag 140, Priority 2: itag 251, Priority 3: itag 18
            format140 ?: format251 ?: format18
        } catch (e: Throwable) {
            Log.w(TAG, "selectAudioStream parse error: ${e::class.java.simpleName}: ${e.message}", e)
            AppDiagnostics.log("client_stream", "Errore parse selectAudioStream: ${e::class.java.simpleName}: ${e.message}")
            null
        }
    }
}
