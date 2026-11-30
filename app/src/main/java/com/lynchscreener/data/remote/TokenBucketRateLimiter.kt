package com.lynchscreener.data.remote

import java.io.IOException
import java.io.InputStream
import kotlin.math.min
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Thread-safe coroutine token-bucket rate limiter enforcing a strict upper bound
 * on request rate (default: 8 req/s for SEC EDGAR, safely below SEC's 10 req/s cap).
 */
class TokenBucketRateLimiter(
    private val maxRequestsPerSecond: Int = 8,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val minIntervalMs: Long = (1_000L / maxRequestsPerSecond.coerceAtLeast(1))
    private val mutex = Mutex()
    private var nextAllowedMs = 0L

    suspend fun acquire() {
        val waitMs = mutex.withLock {
            val now = clockMs()
            val scheduled = if (now >= nextAllowedMs) now else nextAllowedMs
            nextAllowedMs = scheduled + minIntervalMs
            (scheduled - now).coerceAtLeast(0L)
        }
        if (waitMs > 0L) delay(waitMs)
    }
}

/** Result of a conditional HTTP GET with `ETag` / `If-Modified-Since` support. */
sealed class ConditionalStreamResult<out T> {
    data object NotModified : ConditionalStreamResult<Nothing>()
    data class Ok<T>(
        val value: T,
        val etag: String?,
        val lastModified: String?,
    ) : ConditionalStreamResult<T>()
}

/**
 * Streaming HTTP GET with:
 *  - Optional [TokenBucketRateLimiter]
 *  - Conditional `If-None-Match` / `If-Modified-Since` (returns [ConditionalStreamResult.NotModified] on 304)
 *  - Exponential backoff + jitter on HTTP 429 (honoring `Retry-After`) and 5xx
 *  - Zero full-body buffering: passes `response.body.byteStream()` directly to [consumer]
 */
suspend fun <T> OkHttpClient.streamConditionalGet(
    url: String,
    headers: Map<String, String> = emptyMap(),
    etag: String? = null,
    lastModified: String? = null,
    rateLimiter: TokenBucketRateLimiter? = null,
    maxAttempts: Int = 4,
    consumer: (InputStream, Long) -> T,
): ConditionalStreamResult<T> = withContext(Dispatchers.IO) {
    var attempt = 0
    var lastError: Exception? = null

    while (attempt < maxAttempts) {
        attempt++
        rateLimiter?.acquire()

        val req = Request.Builder().url(url).get().apply {
            headers.forEach { (k, v) -> header(k, v) }
            if (!etag.isNullOrBlank()) header("If-None-Match", etag)
            if (!lastModified.isNullOrBlank()) header("If-Modified-Since", lastModified)
        }.build()

        var response: Response? = null
        try {
            response = newCall(req).execute()
            val code = response.code
            if (code == 304) {
                response.close()
                return@withContext ConditionalStreamResult.NotModified
            }
            if (code == 429 || code in 500..599) {
                val retryAfterSec = response.header("Retry-After")?.trim()?.toLongOrNull()
                response.close()
                if (attempt >= maxAttempts) {
                    throw IOException("HTTP $code after $attempt attempts for $url")
                }
                val baseMs = retryAfterSec?.times(1_000L)
                    ?: min(30_000L, 1_000L shl (attempt - 1))
                val jitterMs = Random.nextLong(100L, 500L)
                delay(baseMs + jitterMs)
                continue
            }
            if (!response.isSuccessful) {
                val err = IOException("HTTP $code for $url")
                response.close()
                throw err
            }
            val body = response.body ?: throw IOException("Empty response body for $url")
            val newEtag = response.header("ETag")
            val newLastMod = response.header("Last-Modified")
            val parsed = body.byteStream().use { stream ->
                consumer(stream, body.contentLength())
            }
            response.close()
            return@withContext ConditionalStreamResult.Ok(parsed, newEtag, newLastMod)
        } catch (e: CancellationException) {
            runCatching { response?.close() }
            throw e
        } catch (e: IOException) {
            runCatching { response?.close() }
            lastError = e
            if (attempt >= maxAttempts) throw e
            val backoff = min(20_000L, 800L shl (attempt - 1)) + Random.nextLong(100L, 400L)
            delay(backoff)
        }
    }
    throw lastError ?: IOException("Request failed for $url")
}
