package com.lynchscreener.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lynchscreener.data.remote.HttpConfig
import com.lynchscreener.data.remote.PriceClient
import com.lynchscreener.data.repository.AssetRepository
import com.lynchscreener.data.repository.ScreenerRepository
import com.lynchscreener.domain.model.Market
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Cadence B (Daily / On-demand Prices, Splits & Dividends):
 * Updates `MarketSnapshotEntity` (spot price, 10y split history, trailing DY) via
 * Yahoo Finance (Stooq fallback) and runs local universe recomputation in < 20 ms.
 */
class PriceRefreshWorker(
    appContext: Context,
    params: WorkerParameters,
    private val client: PriceClient,
    private val repository: AssetRepository,
    private val screenerRepository: ScreenerRepository? = null,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = try {
        var succeeded = 0
        for (market in listOf(Market.BR, Market.US)) {
            val batch = repository.nextPriceBatch(market)
            if (batch.isNotEmpty()) SyncEventLog.log("Cotações/Splits ${market.code}: lote de ${batch.size}")
            var marketUpdated = 0
            for (asset in batch) {
                repository.setSyncing(asset.ticker)
                try {
                    val snap = client.fetchMarketSnapshot(asset.ticker, market)
                    if (snap != null) {
                        repository.applyPrice(asset.ticker, market, snap.price, snap.timestampSec)
                        screenerRepository?.syncCompanyMetadata(
                            ticker = asset.ticker,
                            market = market,
                            name = asset.name,
                            sector = asset.sector,
                            industry = asset.subsector,
                            cik = asset.cik,
                        )
                        screenerRepository?.saveMarketSnapshot(
                            ticker = asset.ticker,
                            price = snap.price,
                            splits = snap.splits,
                            dividendYieldTtm = snap.dividendYieldTtm,
                        )
                        repository.setSynced(asset.ticker)
                        succeeded++
                        marketUpdated++
                    } else {
                        repository.markError(asset.ticker, "Sem cotação disponível")
                    }
                } catch (e: CancellationException) {
                    withContext(NonCancellable) { repository.resetIfSyncing(asset.ticker) }
                    throw e
                } catch (e: Exception) {
                    repository.markError(asset.ticker, e.message ?: "Erro de cotação")
                } finally {
                    withContext(NonCancellable) { repository.resetIfSyncing(asset.ticker) }
                }
                delay(HttpConfig.PRICE_MIN_INTERVAL_MS)
            }
            if (marketUpdated > 0) {
                screenerRepository?.recomputeMarket(market)
            }
        }

        val pending = repository.countPendingPrices()
        if (succeeded > 0 && pending > 0) {
            SyncEventLog.log("Cotações: $pending restantes — enfileirando próximo lote")
            SyncScheduler.continuePrices(applicationContext)
        }

        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SyncEventLog.log("Cotações: falha — ${e.message ?: e.javaClass.simpleName}")
        Result.retry()
    }
}
