package com.lynchscreener.data.remote

import com.lynchscreener.data.local.dao.SyncHttpCacheDao
import com.lynchscreener.data.local.entity.SyncHttpCacheEntity
import com.lynchscreener.data.remote.HttpConfig.SEC_COMPANY_FACTS
import com.lynchscreener.data.remote.HttpConfig.SEC_USER_AGENT
import com.lynchscreener.data.remote.parser.SecEdgarStreamParser
import okhttp3.OkHttpClient

/**
 * SEC EDGAR client with strict <= 8 req/s token-bucket rate limiting,
 * exponential backoff on HTTP 429/5xx, `ETag`/`If-Modified-Since` caching,
 * and zero-OOM pull streaming via [SecEdgarStreamParser].
 */
class SecClient(
    private val client: OkHttpClient,
    private val rateLimiter: TokenBucketRateLimiter = TokenBucketRateLimiter(maxRequestsPerSecond = 8),
) {

    /**
     * Streams `companyfacts/CIK{cik10}.json` directly through Gson's [JsonReader]
     * without materializing the 10–15 MB JSON body in RAM.
     *
     * Returns `null` when HTTP 304 Not Modified indicates no new SEC filings.
     */
    suspend fun streamCompanyFacts(
        ticker: String,
        cik: String,
        cacheDao: SyncHttpCacheDao? = null,
    ): SecEdgarStreamParser.ParsedSecCompany? {
        require(cik.length == 10) { "CIK must be zero-padded to 10 digits, got '$cik'" }
        val url = SEC_COMPANY_FACTS.format(cik)
        val cached = cacheDao?.get(url)
        val result = client.streamConditionalGet(
            url = url,
            headers = mapOf("User-Agent" to SEC_USER_AGENT),
            etag = cached?.etag,
            lastModified = cached?.lastModified,
            rateLimiter = rateLimiter,
        ) { stream, _ ->
            SecEdgarStreamParser.parseStream(ticker = ticker, inputStream = stream)
        }

        return when (result) {
            is ConditionalStreamResult.NotModified -> {
                cacheDao?.upsert(
                    SyncHttpCacheEntity(
                        url = url,
                        etag = cached?.etag,
                        lastModified = cached?.lastModified,
                        checkedAt = System.currentTimeMillis(),
                    ),
                )
                null
            }
            is ConditionalStreamResult.Ok -> {
                cacheDao?.upsert(
                    SyncHttpCacheEntity(
                        url = url,
                        etag = result.etag ?: cached?.etag,
                        lastModified = result.lastModified ?: cached?.lastModified,
                        checkedAt = System.currentTimeMillis(),
                    ),
                )
                result.value
            }
        }
    }

    /** Legacy helper retained for single-ticker fallback callers. */
    suspend fun fetchCompanyFacts(cik: String): String {
        require(cik.length == 10) { "CIK must be zero-padded to 10 digits, got '$cik'" }
        rateLimiter.acquire()
        return client.get(
            SEC_COMPANY_FACTS.format(cik),
            mapOf("User-Agent" to SEC_USER_AGENT),
        )
    }
}
