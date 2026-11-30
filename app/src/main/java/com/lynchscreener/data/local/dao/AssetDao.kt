package com.lynchscreener.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.lynchscreener.data.local.entity.AssetEntity
import com.lynchscreener.data.repository.SyncSnapshot
import com.lynchscreener.domain.model.RankedCompany
import kotlinx.coroutines.flow.Flow

@Dao
interface AssetDao {

    /**
     * Uses [@Upsert] instead of `REPLACE` so updating an asset NEVER triggers
     * `ON DELETE CASCADE` on `fundamentals`.
     */
    @Upsert
    suspend fun upsert(asset: AssetEntity)

    @Upsert
    suspend fun upsertAll(assets: List<AssetEntity>)

    /** Inserts only new tickers, preserving prices/timestamps of existing ones. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreAll(assets: List<AssetEntity>)

    @Query(
        """
        UPDATE assets
        SET name = COALESCE(:name, name),
            sector = COALESCE(:sector, sector),
            cik = COALESCE(:cik, cik)
        WHERE ticker = :ticker
        """
    )
    suspend fun updateSeedMetadata(ticker: String, name: String?, sector: String?, cik: String?)

    @Query("SELECT * FROM assets WHERE ticker = :ticker")
    suspend fun getByTicker(ticker: String): AssetEntity?

    @Query("SELECT * FROM assets WHERE market = :market ORDER BY ticker")
    fun observeByMarket(market: String): Flow<List<AssetEntity>>

    @Query("SELECT * FROM assets WHERE market = :market")
    suspend fun getByMarket(market: String): List<AssetEntity>

    /** Every asset, used by the scoring-engine migration (re-score all). */
    @Query("SELECT * FROM assets")
    suspend fun getAll(): List<AssetEntity>

    /**
     * Next batch for the slow fundamentals queue: least-recently-updated first,
     * excluding the ones currently being synced. This is the checkpoint cursor
     * used by the incremental [androidx.work.CoroutineWorker]s (Etapa 2).
     */
    @Query(
        """
        SELECT * FROM assets
        WHERE market = :market
          AND syncStatus != 'SYNCING'
        ORDER BY fundamentalsUpdatedAt IS NULL DESC, fundamentalsUpdatedAt ASC
        LIMIT :limit
        """
    )
    suspend fun nextFundamentalsBatch(market: String, limit: Int): List<AssetEntity>

    /** Next batch for the fast price queue. */
    @Query(
        """
        SELECT * FROM assets
        WHERE market = :market
          AND syncStatus != 'SYNCING'
        ORDER BY priceUpdatedAt IS NULL DESC, priceUpdatedAt ASC
        LIMIT :limit
        """
    )
    suspend fun nextPriceBatch(market: String, limit: Int): List<AssetEntity>

    @Query("UPDATE assets SET syncStatus = :status WHERE ticker = :ticker")
    suspend fun setSyncStatus(ticker: String, status: String)

    /** Recovers tickers left in SYNCING if a worker was killed mid-flight. */
    @Query("UPDATE assets SET syncStatus = 'PENDING' WHERE syncStatus = 'SYNCING'")
    suspend fun resetStuckSyncing(): Int

    /** Resets a single ticker back to PENDING only if it is still marked SYNCING. */
    @Query("UPDATE assets SET syncStatus = 'PENDING' WHERE ticker = :ticker AND syncStatus = 'SYNCING'")
    suspend fun resetIfSyncing(ticker: String)

    @Query("UPDATE assets SET lastError = :error, syncStatus = 'ERROR' WHERE ticker = :ticker")
    suspend fun markError(ticker: String, error: String)

    @Query(
        """
        UPDATE assets
        SET price = :price, marketCap = :marketCap, priceUpdatedAt = :now,
            syncStatus = 'SYNCED', lastError = NULL
        WHERE ticker = :ticker
        """
    )
    suspend fun updatePrice(ticker: String, price: Double, marketCap: Double?, now: Long)

    @Query("DELETE FROM assets WHERE market = :market")
    suspend fun deleteByMarket(market: String)

    @Query("DELETE FROM assets WHERE ticker IN (:tickers)")
    suspend fun deleteByTickers(tickers: List<String>)

    @Query("SELECT COUNT(*) FROM assets WHERE market = :market")
    suspend fun countByMarket(market: String): Int

    /**
     * Next US batch for the SEC balances queue. Only returns companies whose
     * fundamentals are stale (older than the [cutoff] timestamp), so we skip
     * the ones refreshed recently (balances change only quarterly).
     */
    @Query(
        """
        SELECT * FROM assets
        WHERE market = 'US'
          AND (fundamentalsUpdatedAt IS NULL OR fundamentalsUpdatedAt < :cutoff)
          AND syncStatus != 'SYNCING'
        ORDER BY fundamentalsUpdatedAt IS NULL DESC, fundamentalsUpdatedAt ASC
        LIMIT :limit
        """
    )
    suspend fun nextSecBalanceBatch(cutoff: Long, limit: Int): List<AssetEntity>

    @Query("SELECT COUNT(*) FROM assets WHERE market = :market AND fundamentalsUpdatedAt IS NOT NULL")
    suspend fun countWithFundamentals(market: String): Int

    /** Assets still missing fundamentals (drives the self-chaining workers). */
    @Query("SELECT COUNT(*) FROM assets WHERE market = :market AND fundamentalsUpdatedAt IS NULL")
    suspend fun countPendingFundamentals(market: String): Int

    /** Assets still missing a price. */
    @Query("SELECT COUNT(*) FROM assets WHERE priceUpdatedAt IS NULL")
    suspend fun countPendingPrices(): Int

    /**
     * B3 tickers whose CVM earnings history was not ingested yet.
     *
     * The INNER JOIN is essential: the history is written into `fundamentals`,
     * so an asset without that row could never be marked as processed and would
     * stay pending forever (the worker self-chains, so that would loop).
     *
     * `quarterlyJson IS NULL` means the ITR packages were never read for this
     * company — either because the install predates the quarterly series or
     * because the run stopped halfway. `"{}"` is written once the attempt is
     * made, so a company without ITR filings stops being pending instead of
     * looping forever.
     */
    @Query(
        """
        SELECT a.ticker FROM assets a
        INNER JOIN fundamentals f ON a.ticker = f.ticker
        WHERE a.market = 'BR'
          AND (f.earningsHistoryJson IS NULL OR f.quarterlyJson IS NULL)
        """
    )
    suspend fun pendingEarningsTickers(): List<String>

    @Query(
        """
        SELECT COUNT(*) FROM assets a
        INNER JOIN fundamentals f ON a.ticker = f.ticker
        WHERE a.market = 'BR'
          AND (f.earningsHistoryJson IS NULL OR f.quarterlyJson IS NULL)
        """
    )
    suspend fun countPendingEarnings(): Int

    @Query("SELECT COUNT(*) FROM assets WHERE market = :market AND priceUpdatedAt IS NOT NULL")
    suspend fun countWithPrice(market: String): Int

    /**
     * Companies with fundamentals, ordered by Lynch score descending.
     * The [RankedCompany] projection feeds the ranking screen; overall and
     * sector positions are computed in [com.lynchscreener.domain.Ranking].
     */
    @Query(
        """
        SELECT a.ticker AS ticker, a.market AS market, a.name AS name,
               a.sector AS sector, a.subsector AS subsector,
               COALESCE(ms.price, a.price) AS price,
               COALESCE(ms.marketCap, a.marketCap) AS marketCap,
               COALESCE(sr.pe, f.pe) AS pe,
               COALESCE(sr.pb, f.pb) AS pb,
               COALESCE(sr.roe, f.roe) AS roe,
               COALESCE(sr.roic, f.roic) AS roic,
               COALESCE(ms.dividendYieldTtm, f.dividendYield) AS dividendYield,
               f.cagr5y AS cagr5y,
               COALESCE(sr.pegy, f.pegy) AS pegy,
               f.netDebt AS netDebt,
               COALESCE(sr.netCashToMarketCap, f.netCashToMarketCap) AS netCashToMarketCap,
               f.equity AS equity,
               COALESCE(sr.ttmNetIncome, f.netIncome12m) AS netIncome12m,
               COALESCE(ms.sharesOutstanding, f.sharesOutstanding) AS sharesOutstanding,
               f.dividendPerShare AS dividendPerShare,
               f.liquidity AS liquidity,
               COALESCE(sr.score, f.lynchScore) AS lynchScore,
               COALESCE(sr.category, f.lynchCategory) AS lynchCategory,
               COALESCE(sr.breakdownJson, f.breakdownJson) AS breakdownJson,
               COALESCE(sr.robustGrowth, f.earningsCagr5y) AS earningsCagr5y,
               f.earningsConsistent AS earningsConsistent,
               COALESCE(sr.earningsHistoryJson, f.earningsHistoryJson) AS earningsHistoryJson,
               f.earningsBasis AS earningsBasis,
               COALESCE(sr.earningsYoy, f.earningsYoy) AS earningsYoy,
               COALESCE(sr.ttmNetIncome, f.ttmNetIncome) AS ttmNetIncome,
               COALESCE(sr.ttmPreviousNetIncome, f.ttmPrevious) AS ttmPrevious,
               COALESCE(sr.ttmQuarter, f.ttmQuarter) AS ttmQuarter,
               f.alertFlags AS alertFlags,
               COALESCE(ms.updatedAt, a.priceUpdatedAt) AS priceUpdatedAt,
               a.fundamentalsUpdatedAt AS fundamentalsUpdatedAt,
               sr.qualityStatus AS qualityStatus,
               sr.qualityFlags AS qualityFlags,
               sr.evToEbit AS evToEbit,
               sr.fcfYield AS fcfYield,
               sr.cashConversion AS cashConversion,
               sr.robustGrowth AS robustGrowth,
               sr.valuationPercentile AS valuationPercentile,
               sr.profitabilityPercentile AS profitabilityPercentile,
               sr.growthPercentile AS growthPercentile,
               sr.qualityPercentile AS qualityPercentile
        FROM assets a
        INNER JOIN fundamentals f ON a.ticker = f.ticker
        LEFT JOIN market_snapshots ms ON a.ticker = ms.ticker
        LEFT JOIN screener_results sr ON a.ticker = sr.ticker
        WHERE a.market = :market
        ORDER BY CASE WHEN sr.qualityStatus = 'QUARANTINED' THEN 1 ELSE 0 END ASC,
                 COALESCE(sr.score, f.lynchScore) DESC, a.ticker ASC
        """
    )
    fun observeRanked(market: String): Flow<List<RankedCompany>>

    @Query(
        """
        SELECT a.ticker AS ticker, a.market AS market, a.name AS name,
               a.sector AS sector, a.subsector AS subsector,
               COALESCE(ms.price, a.price) AS price,
               COALESCE(ms.marketCap, a.marketCap) AS marketCap,
               COALESCE(sr.pe, f.pe) AS pe,
               COALESCE(sr.pb, f.pb) AS pb,
               COALESCE(sr.roe, f.roe) AS roe,
               COALESCE(sr.roic, f.roic) AS roic,
               COALESCE(ms.dividendYieldTtm, f.dividendYield) AS dividendYield,
               f.cagr5y AS cagr5y,
               COALESCE(sr.pegy, f.pegy) AS pegy,
               f.netDebt AS netDebt,
               COALESCE(sr.netCashToMarketCap, f.netCashToMarketCap) AS netCashToMarketCap,
               f.equity AS equity,
               COALESCE(sr.ttmNetIncome, f.netIncome12m) AS netIncome12m,
               COALESCE(ms.sharesOutstanding, f.sharesOutstanding) AS sharesOutstanding,
               f.dividendPerShare AS dividendPerShare,
               f.liquidity AS liquidity,
               COALESCE(sr.score, f.lynchScore) AS lynchScore,
               COALESCE(sr.category, f.lynchCategory) AS lynchCategory,
               COALESCE(sr.breakdownJson, f.breakdownJson) AS breakdownJson,
               COALESCE(sr.robustGrowth, f.earningsCagr5y) AS earningsCagr5y,
               f.earningsConsistent AS earningsConsistent,
               COALESCE(sr.earningsHistoryJson, f.earningsHistoryJson) AS earningsHistoryJson,
               f.earningsBasis AS earningsBasis,
               COALESCE(sr.earningsYoy, f.earningsYoy) AS earningsYoy,
               COALESCE(sr.ttmNetIncome, f.ttmNetIncome) AS ttmNetIncome,
               COALESCE(sr.ttmPreviousNetIncome, f.ttmPrevious) AS ttmPrevious,
               COALESCE(sr.ttmQuarter, f.ttmQuarter) AS ttmQuarter,
               f.alertFlags AS alertFlags,
               COALESCE(ms.updatedAt, a.priceUpdatedAt) AS priceUpdatedAt,
               a.fundamentalsUpdatedAt AS fundamentalsUpdatedAt,
               sr.qualityStatus AS qualityStatus,
               sr.qualityFlags AS qualityFlags,
               sr.evToEbit AS evToEbit,
               sr.fcfYield AS fcfYield,
               sr.cashConversion AS cashConversion,
               sr.robustGrowth AS robustGrowth,
               sr.valuationPercentile AS valuationPercentile,
               sr.profitabilityPercentile AS profitabilityPercentile,
               sr.growthPercentile AS growthPercentile,
               sr.qualityPercentile AS qualityPercentile
        FROM assets a
        INNER JOIN fundamentals f ON a.ticker = f.ticker
        LEFT JOIN market_snapshots ms ON a.ticker = ms.ticker
        LEFT JOIN screener_results sr ON a.ticker = sr.ticker
        WHERE a.ticker = :ticker
        LIMIT 1
        """
    )
    fun observeRankedByTicker(ticker: String): Flow<RankedCompany?>

    /** Tickers currently in ERROR state, for the sync screen error log. */
    @Query("SELECT * FROM assets WHERE syncStatus = 'ERROR' ORDER BY ticker LIMIT 50")
    fun observeErrors(): Flow<List<AssetEntity>>

    /** All ranked companies across both markets (used by Portfolio). */
    @Query(
        """
        SELECT a.ticker AS ticker, a.market AS market, a.name AS name,
               a.sector AS sector, a.subsector AS subsector,
               COALESCE(ms.price, a.price) AS price,
               COALESCE(ms.marketCap, a.marketCap) AS marketCap,
               COALESCE(sr.pe, f.pe) AS pe,
               COALESCE(sr.pb, f.pb) AS pb,
               COALESCE(sr.roe, f.roe) AS roe,
               COALESCE(sr.roic, f.roic) AS roic,
               COALESCE(ms.dividendYieldTtm, f.dividendYield) AS dividendYield,
               f.cagr5y AS cagr5y,
               COALESCE(sr.pegy, f.pegy) AS pegy,
               f.netDebt AS netDebt,
               COALESCE(sr.netCashToMarketCap, f.netCashToMarketCap) AS netCashToMarketCap,
               f.equity AS equity,
               COALESCE(sr.ttmNetIncome, f.netIncome12m) AS netIncome12m,
               COALESCE(ms.sharesOutstanding, f.sharesOutstanding) AS sharesOutstanding,
               f.dividendPerShare AS dividendPerShare,
               f.liquidity AS liquidity,
               COALESCE(sr.score, f.lynchScore) AS lynchScore,
               COALESCE(sr.category, f.lynchCategory) AS lynchCategory,
               COALESCE(sr.breakdownJson, f.breakdownJson) AS breakdownJson,
               COALESCE(sr.robustGrowth, f.earningsCagr5y) AS earningsCagr5y,
               f.earningsConsistent AS earningsConsistent,
               COALESCE(sr.earningsHistoryJson, f.earningsHistoryJson) AS earningsHistoryJson,
               f.earningsBasis AS earningsBasis,
               COALESCE(sr.earningsYoy, f.earningsYoy) AS earningsYoy,
               COALESCE(sr.ttmNetIncome, f.ttmNetIncome) AS ttmNetIncome,
               COALESCE(sr.ttmPreviousNetIncome, f.ttmPrevious) AS ttmPrevious,
               COALESCE(sr.ttmQuarter, f.ttmQuarter) AS ttmQuarter,
               f.alertFlags AS alertFlags,
               COALESCE(ms.updatedAt, a.priceUpdatedAt) AS priceUpdatedAt,
               a.fundamentalsUpdatedAt AS fundamentalsUpdatedAt,
               sr.qualityStatus AS qualityStatus,
               sr.qualityFlags AS qualityFlags,
               sr.evToEbit AS evToEbit,
               sr.fcfYield AS fcfYield,
               sr.cashConversion AS cashConversion,
               sr.robustGrowth AS robustGrowth,
               sr.valuationPercentile AS valuationPercentile,
               sr.profitabilityPercentile AS profitabilityPercentile,
               sr.growthPercentile AS growthPercentile,
               sr.qualityPercentile AS qualityPercentile
        FROM assets a
        INNER JOIN fundamentals f ON a.ticker = f.ticker
        LEFT JOIN market_snapshots ms ON a.ticker = ms.ticker
        LEFT JOIN screener_results sr ON a.ticker = sr.ticker
        ORDER BY CASE WHEN sr.qualityStatus = 'QUARANTINED' THEN 1 ELSE 0 END ASC,
                 COALESCE(sr.score, f.lynchScore) DESC, a.ticker ASC
        """
    )
    fun observeAllRanked(): Flow<List<RankedCompany>>

    /** Reactive single-query sync counters (replaces 2-second SQL polling). */
    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN market = 'BR' THEN 1 ELSE 0 END), 0) AS brTotal,
            COALESCE(SUM(CASE WHEN market = 'BR' AND fundamentalsUpdatedAt IS NOT NULL THEN 1 ELSE 0 END), 0) AS brWithFundamentals,
            COALESCE(SUM(CASE WHEN market = 'BR' AND priceUpdatedAt IS NOT NULL THEN 1 ELSE 0 END), 0) AS brWithPrice,
            COALESCE(SUM(CASE WHEN market = 'US' THEN 1 ELSE 0 END), 0) AS usTotal,
            COALESCE(SUM(CASE WHEN market = 'US' AND fundamentalsUpdatedAt IS NOT NULL THEN 1 ELSE 0 END), 0) AS usWithFundamentals,
            COALESCE(SUM(CASE WHEN market = 'US' AND priceUpdatedAt IS NOT NULL THEN 1 ELSE 0 END), 0) AS usWithPrice
        FROM assets
        """
    )
    fun observeSyncSnapshot(): Flow<SyncSnapshot>
}
