package com.stavemusic.player.network

import com.stavemusic.player.diagnostics.AppDiagnostics
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random

/**
 * Eccezione esplicita sollevata quando tutti i backend configurati sono in cooldown attivo
 * per HTTP 429 (`Retry-After`), evitando di martellare il server ignorando il rate limit.
 */
class RateLimitedException(
    val retryAfterMs: Long,
    message: String = "Troppe richieste. Riprova tra ${(retryAfterMs / 1000L).coerceAtLeast(1L)}s."
) : IOException(message)

/**
 * Interceptor OkHttp per la gestione sicura di HTTP 429 Too Many Requests (F-28):
 * - Ritenta **esclusivamente** metodi idempotenti (`GET`, `HEAD`, `OPTIONS`), evitando duplicazioni
 *   di mutazioni su `POST`/`PUT`/`PATCH`/`DELETE`.
 * - Rispetta l'header `Retry-After` sia in secondi interi sia in formato HTTP-date (RFC 7231),
 *   con tetto massimo di attesa ([maxRetryAfterMs], default 30s): se il server chiede un'attesa
 *   superiore, restituisce immediatamente il 429 senza bloccare i thread del pool OkHttp.
 * - In assenza di `Retry-After`, applica backoff esponenziale con jitter per massimo [maxRetries]
 *   tentativi (default 2).
 */
class RateLimitInterceptor(
    private val maxRetries: Int = MAX_RETRIES,
    private val maxRetryAfterMs: Long = MAX_RETRY_AFTER_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val sleepChunkMs: Long = DEFAULT_SLEEP_CHUNK_MS,
    private val jitterMsProvider: (Long) -> Long = { bound ->
        if (bound <= 0L) 0L else Random.nextLong(bound)
    }
) : Interceptor {

    companion object {
        const val MAX_RETRIES = 2
        const val MAX_RETRY_AFTER_MS = 30_000L
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_JITTER_MS = 500L
        internal const val DEFAULT_SLEEP_CHUNK_MS = 100L
        val IDEMPOTENT_METHODS: Set<String> = setOf("GET", "HEAD", "OPTIONS")

        private val HTTP_DATE_PATTERNS = arrayOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz", // RFC 7231 / IMF-fixdate
            "EEEE, dd-MMM-yy HH:mm:ss zzz",  // RFC 850 (obsoleto ma ancora usato)
            "EEE MMM d HH:mm:ss yyyy"        // ANSI C asctime()
        )

        /**
         * Parsa l'header HTTP `Retry-After` restituendo il ritardo in millisecondi:
         * - secondi interi non negativi (es. `"5"` -> `5000L`)
         * - data HTTP RFC 7231 (es. `"Wed, 21 Oct 2026 07:28:00 GMT"`) -> `(date - nowMs).coerceAtLeast(0L)`
         * Restituisce `null` se l'header è assente o non valido.
         */
        internal fun parseRetryAfterMs(
            headerValue: String?,
            nowMs: Long = System.currentTimeMillis()
        ): Long? {
            val trimmed = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            trimmed.toLongOrNull()?.let { seconds ->
                if (seconds < 0L) return null
                return seconds.coerceAtMost(Long.MAX_VALUE / 1000L) * 1000L
            }
            val gmt = TimeZone.getTimeZone("GMT")
            for (pattern in HTTP_DATE_PATTERNS) {
                val parser = SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = gmt
                }
                val pos = ParsePosition(0)
                val parsedDate = parser.parse(trimmed, pos)
                if (parsedDate != null && pos.index == trimmed.length) {
                    return (parsedDate.time - nowMs).coerceAtLeast(0L)
                }
            }
            return null
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        var response = chain.proceed(request)
        if (response.code != 429) return response

        val method = request.method.uppercase(Locale.US)
        if (method !in IDEMPOTENT_METHODS) {
            // Mai ritentare automaticamente richieste non idempotenti (POST/PUT/PATCH/DELETE)
            return response
        }

        for (attempt in 0 until maxRetries) {
            val retryAfterMs = parseRetryAfterMs(response.header("Retry-After"), clockMs())
            if (retryAfterMs != null && retryAfterMs > maxRetryAfterMs) {
                AppDiagnostics.log(
                    "network",
                    "HTTP 429 su ${request.url.encodedPath}: Retry-After=${retryAfterMs}ms supera soglia ${maxRetryAfterMs}ms, nessun retry bloccante"
                )
                return response
            }

            val delayMs = retryAfterMs ?: (
                (INITIAL_BACKOFF_MS * (1L shl attempt)) + jitterMsProvider(MAX_JITTER_MS)
            ).coerceAtMost(maxRetryAfterMs)

            AppDiagnostics.log(
                "network",
                "HTTP 429 su $method ${request.url.encodedPath}: retry ${attempt + 1}/$maxRetries tra ${delayMs}ms"
            )
            response.close()

            if (delayMs > 0L) {
                val call = chain.call()
                val chunkStep = sleepChunkMs.coerceAtLeast(1L)
                var remaining = delayMs
                while (remaining > 0L) {
                    if (call.isCanceled()) {
                        throw InterruptedIOException("Richiesta cancellata durante backoff HTTP 429")
                    }
                    val chunk = minOf(remaining, chunkStep)
                    try {
                        sleeper(chunk)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw InterruptedIOException("Richiesta interrotta durante backoff HTTP 429")
                    }
                    remaining -= chunk
                }
                if (call.isCanceled()) {
                    throw InterruptedIOException("Richiesta cancellata durante backoff HTTP 429")
                }
            }

            response = chain.proceed(request)
            if (response.code != 429) return response
        }

        return response
    }
}
