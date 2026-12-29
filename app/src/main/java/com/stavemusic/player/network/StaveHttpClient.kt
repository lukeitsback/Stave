package com.stavemusic.player.network

import com.stavemusic.player.BuildConfig
import com.stavemusic.player.diagnostics.AppDiagnostics
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Centralized OkHttpClient provider for the Sonora ecosystem.
 *
 * Ensures all HTTP/2 connections, TLS sessions, and socket pools are shared across
 * playback, track downloads, Deezer/iTunes discovery, Party mode, and backend RPCs,
 * preventing connection starvation and reducing handshake latency.
 *
 * Security boundary (F-02):
 * - [baseClient] / [newClientBuilder] are strictly for trusted Sonora backend hosts.
 *   JWT 401 refresh and debug-only API key injection are gated by [isTrustedStaveHost].
 * - [externalClientBuilder] shares the connection pool and IPv4 DNS without any Sonora
 *   authenticator or credentials, preventing token/key exfiltration to third-party APIs.
 */
object StaveHttpClient {

    /**
     * Shared ConnectionPool: keeps up to 8 idle connections alive for 5 minutes.
     */
    val pool: ConnectionPool = ConnectionPool(8, 5, TimeUnit.MINUTES)

    private val PRODUCTION_TRUSTED_HOSTS: Set<String> = buildSet {
        BuildConfig.STAVE_REMOTE_BACKEND_URL
            .trim()
            .toHttpUrlOrNull()
            ?.takeIf { it.isHttps }
            ?.host
            ?.lowercase(Locale.US)
            ?.let(::add)
    }

    private val DEBUG_LOCAL_HOSTS: Set<String> = setOf("10.0.2.2", "localhost", "127.0.0.1")

    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Stave/"

    /**
     * Determina se [url] appartiene a un backend Sonora fidato.
     * - In release: ammessi solo gli host HTTPS di produzione in allowlist.
     * - In debug: ammessi anche `10.0.2.2`, `localhost`, `127.0.0.1` (HTTP/HTTPS) per sviluppo locale.
     */
    internal fun isTrustedStaveHost(
        url: HttpUrl,
        isDebugBuild: Boolean = BuildConfig.DEBUG
    ): Boolean {
        val host = url.host.lowercase(Locale.US)
        if (host in DEBUG_LOCAL_HOSTS) {
            return isDebugBuild
        }
        return url.isHttps && host in PRODUCTION_TRUSTED_HOSTS
    }

    internal fun shouldAttachApiKey(
        url: HttpUrl,
        isDebugBuild: Boolean = BuildConfig.DEBUG,
        apiKey: String = BuildConfig.STAVE_API_KEY
    ): Boolean {
        return isDebugBuild && apiKey.isNotBlank() && isTrustedStaveHost(url, isDebugBuild)
    }

    /**
     * Callback iniettato da [com.stavemusic.player.account.AuthManager]: riceve il token
     * fallito (per double-check locking sotto mutex), rinnova la sessione e restituisce il nuovo
     * access token, oppure null se il rinnovo non è possibile.
     */
    @Volatile
    var accessTokenRefresher: (suspend (failedToken: String?) -> String?)? = null

    /**
     * Header marcatore usato per impedire retry infiniti: una richiesta già ritentata
     * dopo un refresh non deve riattivare l'Authenticator se il server risponde ancora 401.
     */
    private const val AUTH_RETRY_HEADER = "X-Stave-Auth-Retry"

    /**
     * Dispatcher condiviso con limiti per-host elevati. Il refresh token invocato
     * dall'Authenticator gira in modo bloccante dentro un thread OkHttp e deve poter
     * accodare la richiesta di refresh verso lo stesso host senza rischiare uno stallo
     * sul limite `maxRequestsPerHost` (deadlock da saturazione slot).
     */
    private val dispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 32
    }

    /**
     * Interceptor per Smart-Pull ETag su /api/user/sync_delta:
     * Assicura che eventuali risposte HTTP 304 Not Modified transitino inalterate
     * senza essere mascherate, riscritte o aggregate con vecchi body da cache HTTP locali di OkHttp,
     * azzerando scritture su Room, carico CPU e decodifiche JSON.
     */
    val smartSyncEtagInterceptor: Interceptor = Interceptor { chain ->
        val request = chain.request()
        val isSyncDelta = request.url.encodedPath.contains("api/user/sync_delta")
        val requestToProceed = if (isSyncDelta) {
            // Forza no-cache / no-store sulla richiesta per impedire la trasformazione da 304 a 200 sintetico
            request.newBuilder()
                .header("Cache-Control", "no-cache, no-store")
                .build()
        } else {
            request
        }
        val response = chain.proceed(requestToProceed)
        if (isSyncDelta && response.code == 304) {
            AppDiagnostics.log(
                "network",
                "Smart-Pull Interceptor: HTTP 304 Not Modified transitato inalterato al coordinator (0 byte payload, zero Room write)"
            )
        }
        response
    }

    /**
     * Interceptor per User-Agent e iniezione strettamente host-scoped di X-API-Key
     * (solo build debug verso host Sonora fidati).
     */
    internal val staveHeadersInterceptor: Interceptor = Interceptor { chain ->
        val original = chain.request()
        val requestBuilder = original.newBuilder()
        if (original.header("User-Agent").isNullOrBlank()) {
            requestBuilder.header("User-Agent", DEFAULT_USER_AGENT)
        }
        if (original.header("X-API-Key").isNullOrBlank() && shouldAttachApiKey(original.url)) {
            requestBuilder.header("X-API-Key", BuildConfig.STAVE_API_KEY)
        }
        chain.proceed(requestBuilder.build())
    }

    private val externalHeadersInterceptor: Interceptor = Interceptor { chain ->
        val original = chain.request()
        val requestBuilder = original.newBuilder()
        if (original.header("User-Agent").isNullOrBlank()) {
            requestBuilder.header("User-Agent", DEFAULT_USER_AGENT)
        }
        chain.proceed(requestBuilder.build())
    }

    /**
     * Authenticator globale: intercetta ogni 401 ESCLUSIVAMENTE sugli host Sonora fidati
     * (esclusi `/api/auth/`, `/api/audio`, `/api/stream`), delega il rinnovo passando il token
     * fallito ad [accessTokenRefresher] e ripete la richiesta originale con il nuovo bearer.
     */
    internal val sessionRefreshAuthenticator: Authenticator = object : Authenticator {
        override fun authenticate(route: Route?, response: Response): Request? {
            val request = response.request
            // Sicurezza P0 (F-02): mai inviare il JWT Sonora a host esterni non fidati (debug o release).
            if (!isTrustedStaveHost(request.url)) return null
            // Evita ricorsione: gli endpoint di autenticazione non attivano mai il refresh.
            if (request.url.encodedPath.startsWith("/api/auth/")) return null
            // I proxy audio/stream usano Signed URL HMAC, non il bearer: un 401 segnala solo
            // un URL scaduto, già gestito da recoverFromPlaybackError, e non va ritentato qui.
            if (request.url.encodedPath.startsWith("/api/audio") ||
                request.url.encodedPath.startsWith("/api/stream")
            ) return null
            // Un solo tentativo di retry per singola chiamata.
            if (request.header(AUTH_RETRY_HEADER) != null) return null
            val refresher = accessTokenRefresher ?: return null
            val failedToken = request.header("Authorization")
                ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
                ?.substring(7)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            val newToken = runCatching { runBlocking { refresher.invoke(failedToken) } }.getOrNull()
            if (newToken.isNullOrBlank()) return null
            return request.newBuilder()
                .header("Authorization", "Bearer $newToken")
                .header(AUTH_RETRY_HEADER, "1")
                .build()
        }
    }

    internal val rateLimitInterceptor: RateLimitInterceptor = RateLimitInterceptor()

    /**
     * Base client for trusted Sonora backend calls: IPv4-first DNS, shared pool,
     * host-scoped 401 session refresher, HTTP 429 Retry-After handling, and Smart-Pull ETag handling.
     */
    val baseClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(dispatcher)
        .dns(Ipv4FirstDns)
        .connectionPool(pool)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .authenticator(sessionRefreshAuthenticator)
        .addInterceptor(smartSyncEtagInterceptor)
        .addInterceptor(staveHeadersInterceptor)
        .addInterceptor(rateLimitInterceptor)
        .build()

    /**
     * Base client for untrusted/third-party external hosts (Spotify, TIDAL, Deezer, iTunes,
     * Audius, CDNs, downloads): shares [pool] and [Ipv4FirstDns] WITHOUT Sonora Authenticator
     * or Sonora credentials.
     */
    private val externalBaseClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(dispatcher)
        .dns(Ipv4FirstDns)
        .connectionPool(pool)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(externalHeadersInterceptor)
        .addInterceptor(rateLimitInterceptor)
        .build()

    /**
     * Returns a new builder initialized with all settings from [baseClient] (trusted Sonora backend),
     * strictly preserving the shared [pool] and [Ipv4FirstDns].
     */
    fun newClientBuilder(): OkHttpClient.Builder = baseClient.newBuilder()

    /**
     * Returns a new builder for external third-party APIs or CDN streams, preserving [pool] and
     * [Ipv4FirstDns] while guaranteeing zero Sonora JWT refresh or API-key injection.
     */
    fun externalClientBuilder(): OkHttpClient.Builder = externalBaseClient.newBuilder()

    /**
     * Specialized client for offline track downloads via WorkManager.
     * Built on [externalClientBuilder] so redirects to CDNs never trigger Sonora auth headers.
     */
    val downloadClient: OkHttpClient by lazy {
        externalClientBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.MINUTES)
            .build()
    }

    /**
     * Specialized client for Media3 ExoPlayer audio playback.
     * Built on [externalClientBuilder] (audio streams use HMAC signed URLs or direct CDN URLs).
     */
    val playbackClient: OkHttpClient by lazy {
        externalClientBuilder()
            .retryOnConnectionFailure(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
