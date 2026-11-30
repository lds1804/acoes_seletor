package com.lynchscreener.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.lynchscreener.data.remote.FundamentusClient
import com.lynchscreener.data.remote.HttpConfig
import com.lynchscreener.data.remote.parser.CvmStreamParser
import com.lynchscreener.data.remote.parser.FundamentusParser
import com.lynchscreener.data.repository.AssetRepository
import com.lynchscreener.data.repository.ScreenerRepository
import com.lynchscreener.domain.model.Market
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * Discovers liquid domestic B3 tickers (excluding BDRs) and updates catalog/liquidity
 * metadata in both `companies` and legacy `assets`. Does NOT persist pre-calculated
 * multiples into `financial_periods`.
 */
class B3TableWorker(
    appContext: Context,
    params: WorkerParameters,
    private val client: FundamentusClient,
    private val repository: AssetRepository,
    private val screenerRepository: ScreenerRepository? = null,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = try {
        SyncEventLog.log("B3: buscando universo líquido (excluindo BDRs)")
        val html = client.fetchResultTable()
        val rows = FundamentusParser.parseResultTable(html)
        SyncEventLog.log("B3: ${rows.size} linhas lidas")
        if (rows.isEmpty()) throw IOException("Tabela do Fundamentus vazia")

        val kept = repository.replaceB3Table(rows)
        if (screenerRepository != null) {
            for (row in rows) {
                if ((row.liquidity ?: 0.0) < HttpConfig.MIN_B3_LIQUIDITY) continue
                if (!CvmStreamParser.isDomesticB3EquityTicker(row.ticker)) continue
                screenerRepository.syncCompanyMetadata(
                    ticker = row.ticker,
                    market = Market.BR,
                    liquidity = row.liquidity,
                )
                if (row.price != null && row.price > 0.0) {
                    screenerRepository.saveMarketSnapshot(
                        ticker = row.ticker,
                        price = row.price,
                        splits = emptyList(),
                        dividendYieldTtm = row.dividendYield,
                    )
                }
            }
        }
        SyncEventLog.log("B3: $kept ativos domésticos gravados (liquidez ≥ R$ 500 mil)")
        Result.success(workDataOf("kept" to kept))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SyncEventLog.log("B3: falha — ${e.message ?: e.javaClass.simpleName}")
        Result.retry()
    }
}
