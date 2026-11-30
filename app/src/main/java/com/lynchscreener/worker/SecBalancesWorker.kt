package com.lynchscreener.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lynchscreener.data.remote.SecClient
import com.lynchscreener.data.repository.AssetRepository
import com.lynchscreener.data.repository.ScreenerRepository
import com.lynchscreener.domain.model.Market
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Cadence A (US Fundamentals — quarterly / Wi-Fi):
 * Streams SEC EDGAR `companyfacts/CIK{cik10}.json` via Gson `JsonReader` (zero OOM),
 * respecting <= 8 req/s token bucket and `ETag`/`If-Modified-Since` caching, stores
 * raw `FinancialPeriodEntity` rows, and recomputes S&P 500 scores locally in < 20 ms.
 */
class SecBalancesWorker(
    appContext: Context,
    params: WorkerParameters,
    private val client: SecClient,
    private val repository: AssetRepository,
    private val screenerRepository: ScreenerRepository? = null,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = try {
        val batch = repository.nextSecBalanceBatch()
        SyncEventLog.log("SEC streaming: lote de ${batch.size} empresas (<= 8 req/s)")
        var succeeded = 0
        var periodsSaved = 0

        for (asset in batch) {
            val cik = asset.cik ?: continue
            repository.setSyncing(asset.ticker)
            try {
                screenerRepository?.syncCompanyMetadata(
                    ticker = asset.ticker,
                    market = Market.US,
                    name = asset.name,
                    sector = asset.sector,
                    industry = asset.subsector,
                    cik = cik,
                )

                val parsed = client.streamCompanyFacts(
                    ticker = asset.ticker,
                    cik = cik,
                    cacheDao = screenerRepository?.httpCacheDao,
                )
                if (parsed != null && parsed.periods.isNotEmpty()) {
                    screenerRepository?.saveFinancialPeriods(
                        periods = parsed.periods,
                        markSyncedTickers = setOf(asset.ticker),
                    )
                    periodsSaved += parsed.periods.size
                }
                repository.setSynced(asset.ticker)
                succeeded++
            } catch (e: CancellationException) {
                withContext(NonCancellable) { repository.resetIfSyncing(asset.ticker) }
                throw e
            } catch (e: Exception) {
                repository.markError(asset.ticker, e.message ?: "Erro SEC streaming")
            } finally {
                withContext(NonCancellable) { repository.resetIfSyncing(asset.ticker) }
            }
        }

        if (periodsSaved > 0) {
            screenerRepository?.recomputeMarket(Market.US)
        }

        val pending = repository.countPendingFundamentals(Market.US)
        if (succeeded > 0 && pending > 0) {
            SyncEventLog.log("SEC: $pending empresas restantes — enfileirando próximo lote")
            SyncScheduler.continueSec(applicationContext)
        } else if (pending == 0 && batch.isNotEmpty()) {
            SyncEventLog.log("SEC: balanços brutos concluídos para o S&P 500 ($periodsSaved períodos)")
        }

        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SyncEventLog.log("SEC: falha — ${e.message ?: e.javaClass.simpleName}")
        Result.retry()
    }
}
