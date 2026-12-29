package com.stavemusic.player.network

import com.stavemusic.player.account.AuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Connection
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class StaveHttpClientTest {

    @After
    fun tearDown() {
        AuthManager.resetRefreshTestHooks()
        StaveHttpClient.accessTokenRefresher = null
    }

    @Test
    fun testSharedConnectionPoolAcrossAllClients() {
        val pool = StaveHttpClient.pool
        assertSame(pool, StaveHttpClient.baseClient.connectionPool)
        assertSame(pool, StaveHttpClient.downloadClient.connectionPool)
        assertSame(pool, StaveHttpClient.playbackClient.connectionPool)

        val customClient = StaveHttpClient.newClientBuilder().readTimeout(5, TimeUnit.SECONDS).build()
        assertSame(pool, customClient.connectionPool)

        val externalClient = StaveHttpClient.externalClientBuilder().readTimeout(5, TimeUnit.SECONDS).build()
        assertSame(pool, externalClient.connectionPool)
        assertSame(Authenticator.NONE, externalClient.authenticator)
    }

    @Test
    fun testClientSpecificTimeoutsAndFlags() {
        val download = StaveHttpClient.downloadClient
        assertEquals(45_000, download.readTimeoutMillis)
        assertEquals(12_000, download.connectTimeoutMillis)
        assertTrue(download.followRedirects)
        assertTrue(download.followSslRedirects)

        val playback = StaveHttpClient.playbackClient
        assertEquals(30_000, playback.readTimeoutMillis)
        assertEquals(10_000, playback.connectTimeoutMillis)
        assertTrue(playback.retryOnConnectionFailure)
    }

    @Test
    fun testTrustedHostAllowlistEnforcesHttpsAndDebugLocalOnly() {
        val configuredBase = com.stavemusic.player.BuildConfig.STAVE_REMOTE_BACKEND_URL.trim().trimEnd('/')
        if (configuredBase.startsWith("https://")) {
            val httpVariant = "http://" + configuredBase.removePrefix("https://")
            // Configured HTTPS production host allowed in both debug and release
            assertTrue(StaveHttpClient.isTrustedStaveHost("$configuredBase/api/user/sync_delta".toHttpUrl(), isDebugBuild = false))
            assertTrue(StaveHttpClient.isTrustedStaveHost("$configuredBase/api/user/sync_delta".toHttpUrl(), isDebugBuild = true))
            // HTTP cleartext toward production host is always rejected
            assertFalse(StaveHttpClient.isTrustedStaveHost("$httpVariant/api/user/sync_delta".toHttpUrl(), isDebugBuild = false))
            assertFalse(StaveHttpClient.isTrustedStaveHost("$httpVariant/api/user/sync_delta".toHttpUrl(), isDebugBuild = true))
        }

        // Localhost / emulatore ammessi SOLO in debug
        assertTrue(StaveHttpClient.isTrustedStaveHost("http://10.0.2.2:8000/api/user/me".toHttpUrl(), isDebugBuild = true))
        assertTrue(StaveHttpClient.isTrustedStaveHost("http://localhost:8000/api/user/me".toHttpUrl(), isDebugBuild = true))
        assertTrue(StaveHttpClient.isTrustedStaveHost("http://127.0.0.1:8000/api/user/me".toHttpUrl(), isDebugBuild = true))
        assertFalse(StaveHttpClient.isTrustedStaveHost("http://10.0.2.2:8000/api/user/me".toHttpUrl(), isDebugBuild = false))
        assertFalse(StaveHttpClient.isTrustedStaveHost("http://localhost:8000/api/user/me".toHttpUrl(), isDebugBuild = false))
        assertFalse(StaveHttpClient.isTrustedStaveHost("http://127.0.0.1:8000/api/user/me".toHttpUrl(), isDebugBuild = false))

        // Host terzi o dismessi (inclusi ex host Oracle VPS) sempre rifiutati (debug e release)
        listOf(
            "https://legacy-api.example.com/api/user/sync_delta",
            "https://203.0.113.10.nip.io/api/user/sync_delta",
            "https://api.spotify.com/v1/me/playlists",
            "https://accounts.spotify.com/api/token",
            "https://openapi.tidal.com/v2/playlists",
            "https://api.deezer.com/chart",
            "https://evil.example.com/api/user/me",
            "https://api.example.com.evil.com/api/user/me"
        ).forEach { externalUrl ->
            assertFalse("Host terzo deve essere rifiutato in release: $externalUrl", StaveHttpClient.isTrustedStaveHost(externalUrl.toHttpUrl(), isDebugBuild = false))
            assertFalse("Host terzo deve essere rifiutato in debug: $externalUrl", StaveHttpClient.isTrustedStaveHost(externalUrl.toHttpUrl(), isDebugBuild = true))
        }
    }

    @Test
    fun testApiKeyNeverAttachedToExternalHostsOrReleaseBuilds() {
        val dummyKey = "secret-dev-key-123"
        val configuredBase = com.stavemusic.player.BuildConfig.STAVE_REMOTE_BACKEND_URL.trim().trimEnd('/')
        if (configuredBase.startsWith("https://")) {
            assertTrue(StaveHttpClient.shouldAttachApiKey("$configuredBase/api/search".toHttpUrl(), isDebugBuild = true, apiKey = dummyKey))
            assertFalse(StaveHttpClient.shouldAttachApiKey("$configuredBase/api/search".toHttpUrl(), isDebugBuild = false, apiKey = dummyKey))
        }
        assertTrue(StaveHttpClient.shouldAttachApiKey("http://10.0.2.2:8000/api/search".toHttpUrl(), isDebugBuild = true, apiKey = dummyKey))
        // Host terzi: mai allegata nemmeno in debug
        assertFalse(StaveHttpClient.shouldAttachApiKey("https://api.spotify.com/v1/me/playlists".toHttpUrl(), isDebugBuild = true, apiKey = dummyKey))
        assertFalse(StaveHttpClient.shouldAttachApiKey("https://api.deezer.com/search".toHttpUrl(), isDebugBuild = true, apiKey = dummyKey))
        assertFalse(StaveHttpClient.shouldAttachApiKey("https://openapi.tidal.com/v2/tracks".toHttpUrl(), isDebugBuild = true, apiKey = dummyKey))

        // Verifica anche l'interceptor reale verso Spotify/Deezer
        val externalReq = Request.Builder().url("https://api.spotify.com/v1/me/playlists").build()
        var forwarded: Request? = null
        val chain = fakeChain(externalReq) { req ->
            forwarded = req
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK").build()
        }
        StaveHttpClient.staveHeadersInterceptor.intercept(chain)
        assertNull("X-API-Key non deve mai essere inviata ad api.spotify.com", forwarded?.header("X-API-Key"))
    }

    @Test
    fun testAuthenticatorNeverLeaksJwtToExternalHostsOn401() {
        val refreshInvocations = AtomicInteger(0)
        StaveHttpClient.accessTokenRefresher = {
            refreshInvocations.incrementAndGet()
            "sonora_super_secret_jwt"
        }

        val externalUrls = listOf(
            "https://api.spotify.com/v1/me/playlists",
            "https://openapi.tidal.com/v2/playlists",
            "https://api.deezer.com/user/me",
            "https://evil.example.com/steal-token"
        )

        for (url in externalUrls) {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer external_oauth_token")
                .build()
            val response401 = Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(401)
                .message("Unauthorized")
                .build()

            val retry = StaveHttpClient.sessionRefreshAuthenticator.authenticate(null, response401)
            assertNull("Authenticator deve restituire null su 401 da host terzo: $url", retry)
        }
        assertEquals("accessTokenRefresher non deve mai essere chiamato per 401 esterni", 0, refreshInvocations.get())
    }

    @Test
    fun testAuthenticatorPassesFailedTokenAndRetriesTrustedHost() {
        var capturedFailedToken: String? = null
        StaveHttpClient.accessTokenRefresher = { failedToken ->
            capturedFailedToken = failedToken
            "fresh_jwt_t1"
        }

        val req = Request.Builder()
            .url((com.stavemusic.player.BuildConfig.STAVE_REMOTE_BACKEND_URL.trim().trimEnd('/').ifBlank { "http://localhost:8000" } + "/api/user/sync_delta"))
            .header("Authorization", "Bearer expired_jwt_t0")
            .build()
        val response401 = Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(401)
            .message("Unauthorized")
            .build()

        val retry = StaveHttpClient.sessionRefreshAuthenticator.authenticate(null, response401)
        assertNotNull(retry)
        assertEquals("expired_jwt_t0", capturedFailedToken)
        assertEquals("Bearer fresh_jwt_t1", retry?.header("Authorization"))
        assertEquals("1", retry?.header("X-Stave-Auth-Retry"))
    }

    @Test
    fun testConcurrent401RefreshesRotateTokenExactlyOnce() = runBlocking {
        val refreshCalls = AtomicInteger(0)
        val dummyUser = AuthUser(
            id = "u_concurrent_1",
            username = "luca",
            email = "luca@example.com",
            account_tier = "pro"
        )
        AuthManager.configureRefreshTestSession(
            accessToken = "expired_jwt_t0",
            refreshToken = "refresh_r0",
            user = dummyUser
        ) { refreshToken, _ ->
            val callNum = refreshCalls.incrementAndGet()
            // Simula latenza di rete per forzare sovrapposizione delle coroutine sul mutex
            delay(60L)
            AuthResponse(
                success = true,
                token = "fresh_jwt_t$callNum",
                refresh_token = "refresh_r$callNum",
                user = dummyUser
            )
        }

        fun make401Response(): Response {
            val req = Request.Builder()
                .url((com.stavemusic.player.BuildConfig.STAVE_REMOTE_BACKEND_URL.trim().trimEnd('/').ifBlank { "http://localhost:8000" } + "/api/user/sync_delta"))
                .header("Authorization", "Bearer expired_jwt_t0")
                .build()
            return Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(401)
                .message("Unauthorized")
                .build()
        }

        // 1. 10 chiamate 401 veramente concorrenti con lo stesso token scaduto
        val concurrentRetries = (1..10).map {
            async(Dispatchers.Default) {
                StaveHttpClient.sessionRefreshAuthenticator.authenticate(null, make401Response())
            }
        }.awaitAll()

        // 2. Ulteriori 2 chiamate 401 in ritardo (arrivate DOPO la chiusura del primo refresh)
        val lateRetries = (1..2).map {
            StaveHttpClient.sessionRefreshAuthenticator.authenticate(null, make401Response())
        }

        val allRetries = concurrentRetries + lateRetries
        assertEquals("Il refresh token deve essere ruotato una sola volta su 12 risposte 401", 1, refreshCalls.get())
        allRetries.forEach { retryReq ->
            assertNotNull(retryReq)
            assertEquals("Bearer fresh_jwt_t1", retryReq?.header("Authorization"))
        }
    }

    @Test
    fun testSmartSyncEtagInterceptorForcesNoCacheOnSyncDelta() {
        val syncRequest = Request.Builder()
            .url("https://sonora.test/api/user/sync_delta?since_revision=10")
            .header("If-None-Match", "\"etag-test-123\"")
            .build()

        var interceptedRequest: Request? = null
        val chain = fakeChain(syncRequest) { req ->
            interceptedRequest = req
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(304)
                .message("Not Modified")
                .header("ETag", "\"etag-test-123\"")
                .build()
        }

        val response = StaveHttpClient.smartSyncEtagInterceptor.intercept(chain)
        assertEquals(304, response.code)
        assertEquals("\"etag-test-123\"", response.header("ETag"))
        assertEquals("no-cache, no-store", interceptedRequest?.header("Cache-Control"))
    }

    @Test
    fun testSmartSyncEtagInterceptorPreservesOtherRequests() {
        val otherRequest = Request.Builder()
            .url("https://sonora.test/api/stream?video_id=abc")
            .build()

        var interceptedRequest: Request? = null
        val chain = fakeChain(otherRequest) { req ->
            interceptedRequest = req
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .build()
        }

        val response = StaveHttpClient.smartSyncEtagInterceptor.intercept(chain)
        assertEquals(200, response.code)
        assertNull(interceptedRequest?.header("Cache-Control"))
    }

    private fun fakeChain(request: Request, onProceed: (Request) -> Response): Interceptor.Chain {
        return object : Interceptor.Chain {
            override fun request(): Request = request
            override fun proceed(req: Request): Response = onProceed(req)
            override fun connection(): Connection? = null
            override fun call(): Call = throw UnsupportedOperationException()
            override fun connectTimeoutMillis(): Int = 0
            override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
            override fun readTimeoutMillis(): Int = 0
            override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
            override fun writeTimeoutMillis(): Int = 0
            override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        }
    }
}
