package com.stavemusic.player.network

import okhttp3.Call
import okhttp3.Callback
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import java.io.InterruptedIOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class RateLimitInterceptorTest {

    @Test
    fun parseRetryAfterMs_parsesIntegerSecondsAndHttpDate() {
        val nowMs = 1_761_031_680_000L // 2025-10-21 07:28:00 GMT
        assertEquals(5_000L, RateLimitInterceptor.parseRetryAfterMs("5", nowMs))
        assertEquals(0L, RateLimitInterceptor.parseRetryAfterMs("0", nowMs))
        assertNull(RateLimitInterceptor.parseRetryAfterMs("-3", nowMs))
        assertNull(RateLimitInterceptor.parseRetryAfterMs("invalid-header", nowMs))
        assertNull(RateLimitInterceptor.parseRetryAfterMs(null, nowMs))

        val rfc7231Formatter = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        val futureDateHeader = rfc7231Formatter.format(Date(nowMs + 12_000L))
        assertEquals(12_000L, RateLimitInterceptor.parseRetryAfterMs(futureDateHeader, nowMs))

        val pastDateHeader = rfc7231Formatter.format(Date(nowMs - 5_000L))
        assertEquals(0L, RateLimitInterceptor.parseRetryAfterMs(pastDateHeader, nowMs))
    }

    @Test
    fun idempotentGet_retriesOn429HonoringRetryAfterSeconds() {
        val sleeps = mutableListOf<Long>()
        val calls = AtomicInteger(0)
        val interceptor = RateLimitInterceptor(
            maxRetries = 2,
            sleeper = { sleeps.add(it) }
        )

        val req = Request.Builder().url("https://api.example.com/api/search?q=test").get().build()
        val response = interceptor.intercept(fakeChain(req) { r ->
            val attempt = calls.incrementAndGet()
            if (attempt == 1) {
                buildResponse(r, 429, retryAfter = "2")
            } else {
                buildResponse(r, 200)
            }
        })

        assertEquals(200, response.code)
        assertEquals(2, calls.get())
        assertEquals(2_000L, sleeps.sum())
    }

    @Test
    fun idempotentGet_retriesOn429HonoringRfc7231HttpDate() {
        val nowMs = 1_761_031_680_000L
        val rfc7231Formatter = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        val retryHeader = rfc7231Formatter.format(Date(nowMs + 4_000L))

        val sleeps = mutableListOf<Long>()
        val calls = AtomicInteger(0)
        val interceptor = RateLimitInterceptor(
            maxRetries = 2,
            clockMs = { nowMs },
            sleeper = { sleeps.add(it) }
        )

        val req = Request.Builder().url("https://api.example.com/api/explore/charts").get().build()
        val response = interceptor.intercept(fakeChain(req) { r ->
            if (calls.incrementAndGet() == 1) buildResponse(r, 429, retryAfter = retryHeader)
            else buildResponse(r, 200)
        })

        assertEquals(200, response.code)
        assertEquals(4_000L, sleeps.sum())
    }

    @Test
    fun idempotentGet_withoutRetryAfter_usesBoundedExponentialBackoffWithJitter() {
        val sleeps = mutableListOf<Long>()
        val calls = AtomicInteger(0)
        val interceptor = RateLimitInterceptor(
            maxRetries = 2,
            sleeper = { sleeps.add(it) },
            jitterMsProvider = { 150L }
        )

        val req = Request.Builder().url("https://api.example.com/api/search?q=burn").get().build()
        val response = interceptor.intercept(fakeChain(req) { r ->
            calls.incrementAndGet()
            buildResponse(r, 429, retryAfter = null)
        })

        assertEquals(429, response.code)
        // 1 chiamata iniziale + 2 retry = 3 totali, mai loop infinito
        assertEquals(3, calls.get())
        assertEquals(1_150L + 2_150L, sleeps.sum())
    }

    @Test
    fun idempotentGet_abortsRetryAfterWaitImmediatelyWhenCallCanceled() {
        val canceled = AtomicBoolean(false)
        val sleeps = mutableListOf<Long>()
        val calls = AtomicInteger(0)
        val interceptor = RateLimitInterceptor(
            maxRetries = 2,
            sleepChunkMs = 100L,
            sleeper = { chunk ->
                sleeps.add(chunk)
                if (sleeps.size >= 2) {
                    canceled.set(true)
                }
            }
        )

        val req = Request.Builder().url("https://api.example.com/api/search?q=cancel").get().build()
        var thrown: Throwable? = null
        try {
            interceptor.intercept(fakeChain(req, canceled = canceled) { r ->
                calls.incrementAndGet()
                buildResponse(r, 429, retryAfter = "20")
            })
        } catch (t: Throwable) {
            thrown = t
        }

        assertTrue("Deve lanciare InterruptedIOException alla cancellazione", thrown is InterruptedIOException)
        assertEquals("Non deve eseguire retry dopo la cancellazione della Call", 1, calls.get())
        assertTrue("Non deve bloccare per tutti i 20s di Retry-After (atteso <= 200ms, reale=${sleeps.sum()})", sleeps.sum() <= 200L)
    }

    @Test
    fun idempotentGet_whenRetryAfterExceedsMaxCap_doesNotBlockOrRetry() {
        val sleeps = mutableListOf<Long>()
        val calls = AtomicInteger(0)
        val interceptor = RateLimitInterceptor(
            maxRetries = 2,
            maxRetryAfterMs = 30_000L,
            sleeper = { sleeps.add(it) }
        )

        val req = Request.Builder().url("https://api.example.com/api/search?q=heavy").get().build()
        val response = interceptor.intercept(fakeChain(req) { r ->
            calls.incrementAndGet()
            buildResponse(r, 429, retryAfter = "120")
        })

        assertEquals(429, response.code)
        assertEquals(1, calls.get())
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun nonIdempotentMethods_neverRetryOn429() {
        val methods = listOf("POST", "PUT", "PATCH", "DELETE")
        for (method in methods) {
            val sleeps = mutableListOf<Long>()
            val calls = AtomicInteger(0)
            val interceptor = RateLimitInterceptor(
                maxRetries = 2,
                sleeper = { sleeps.add(it) }
            )
            val body = "{}".toRequestBody("application/json".toMediaType())
            val req = Request.Builder()
                .url("https://api.example.com/api/user/sync_delta")
                .method(method, body)
                .build()
            val response = interceptor.intercept(fakeChain(req) { r ->
                calls.incrementAndGet()
                buildResponse(r, 429, retryAfter = "1")
            })

            assertEquals("Metodo $method non deve essere ritentato su 429", 429, response.code)
            assertEquals("Metodo $method deve essere eseguito 1 sola volta", 1, calls.get())
            assertTrue("Nessuna attesa per metodo non idempotente $method", sleeps.isEmpty())
        }
    }

    @Test
    fun networkClient_computeHttpErrorCooldownMs_honorsRetryAfterOn429() {
        val rawOkHttp429 = buildResponse(
            Request.Builder().url("https://api.example.com/api/search").build(),
            429,
            retryAfter = "7"
        )
        val http429 = HttpException(retrofit2.Response.error<String>(rawOkHttp429.body!!, rawOkHttp429))
        assertEquals(7_000L, NetworkClient.computeHttpErrorCooldownMs(http429, defaultCooldownMs = 120_000L))

        val rawOkHttp503 = buildResponse(
            Request.Builder().url("https://api.example.com/api/search").build(),
            503
        )
        val http503 = HttpException(retrofit2.Response.error<String>(rawOkHttp503.body!!, rawOkHttp503))
        assertEquals(120_000L, NetworkClient.computeHttpErrorCooldownMs(http503, defaultCooldownMs = 120_000L))
    }

    private fun buildResponse(request: Request, code: Int, retryAfter: String? = null): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 429) "Too Many Requests" else "OK")
            .body("{}".toResponseBody("application/json".toMediaType()))
        if (retryAfter != null) {
            builder.header("Retry-After", retryAfter)
        }
        return builder.build()
    }

    private fun fakeChain(
        request: Request,
        canceled: AtomicBoolean = AtomicBoolean(false),
        handler: (Request) -> Response
    ): Interceptor.Chain {
        val fakeCall = object : Call {
            override fun request(): Request = request
            override fun execute(): Response = throw UnsupportedOperationException()
            override fun enqueue(responseCallback: Callback) = throw UnsupportedOperationException()
            override fun cancel() { canceled.set(true) }
            override fun isExecuted(): Boolean = false
            override fun isCanceled(): Boolean = canceled.get()
            override fun timeout(): Timeout = Timeout.NONE
            override fun clone(): Call = this
        }
        return object : Interceptor.Chain {
            override fun request(): Request = request
            override fun proceed(request: Request): Response = handler(request)
            override fun connection(): Connection? = null
            override fun call(): Call = fakeCall
            override fun connectTimeoutMillis(): Int = 10_000
            override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
            override fun readTimeoutMillis(): Int = 30_000
            override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
            override fun writeTimeoutMillis(): Int = 30_000
            override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        }
    }
}
