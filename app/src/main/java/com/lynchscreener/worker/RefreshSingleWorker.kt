package com.lynchscreener.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lynchscreener.data.remote.FundamentusClient
import com.lynchscreener.data.remote.PriceClient
import com.lynchscreener.data.remote.SecClient
import com.lynchscreener.data.remote.parser.FundamentusParser
import com.lynchscreener.data.repository.AssetRepository
import com.lynchscreener.data.repository.ScreenerRepository
import com.lynchscreener.domain.model.Market
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * On-demand refresh of a single ticker (used by the "Atualizar agora" button).
 * Refreshes both the live quote AND the latest fundamentals (Fundamentus details
 * for BR, SEC XBRL facts for US) so the detail screen updates completely.
 */
class RefreshSingleWorker(
    appContext: Context,
    params: WorkerParameters,
    private val priceClient: PriceClient,
    private val fundamentusClient: FundamentusClient,
    private val secClient: SecClient,
    private val repository: AssetRepository,
    private val screenerRepository: ScreenerRepository? = null,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ticker = inputData.getString(KEY_TICKER) ?: return Result.failure()
        val market = Market.fromCode(inputData.getString(KEY_MARKET) ?: Market.BR.code)

        repository.setSyncing(ticker)
        return try {
            val quote = priceClient.fetchPrice(ticker, market)
            if (quote != null) {
                repository.applyPrice(ticker, market, quote.price, quote.timestampSec)
            }

            val fundamentalsOk = runCatching {
                when (market) {
                    Market.BR -> {
                        val html = fundamentusClient.fetchDetails(ticker)
                        val details = FundamentusParser.parseDetails(html)
                        repository.applyB3Details(ticker, details)
                    }
                    Market.US -> {
                        val cik = repository.getAsset(ticker)?.cik
                        val sr = screenerRepository
                        if (cik != null && sr != null) {
                            val parsed = secClient.streamCompanyFacts(
                                ticker = ticker,
                                cik = cik,
                                cacheDao = sr.httpCacheDao,
                            )
                            if (parsed != null && parsed.periods.isNotEmpty()) {
                                sr.saveFinancialPeriods(parsed.periods, setOf(ticker))
                                sr.recomputeMarket(Market.US)
                                true
                            } else {
                                parsed == null // 304 Not Modified = up-to-date
                            }
                        } else {
                            false
                        }
                    }
                }
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)

            if (quote != null || fundamentalsOk) {
                repository.setSynced(ticker)
                SyncEventLog.log("$ticker atualizado com sucesso")
                Result.success()
            } else {
                repository.markError(ticker, "Sem cotação ou balanço disponível")
                Result.failure()
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { repository.resetIfSyncing(ticker) }
            throw e
        } catch (e: Exception) {
            repository.markError(ticker, e.message ?: "Erro ao atualizar")
            Result.failure()
        } finally {
            withContext(NonCancellable) { repository.resetIfSyncing(ticker) }
        }
    }

    companion object {
        const val KEY_TICKER = "ticker"
        const val KEY_MARKET = "market"
    }
}
