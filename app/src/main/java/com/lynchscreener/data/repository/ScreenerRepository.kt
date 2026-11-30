package com.lynchscreener.data.repository

import androidx.room.withTransaction
import com.lynchscreener.data.local.AppDatabase
import com.lynchscreener.data.local.toMarketSnapshot
import com.lynchscreener.data.local.toRawPeriod
import com.lynchscreener.data.local.dao.CompanyDao
import com.lynchscreener.data.local.dao.FinancialPeriodDao
import com.lynchscreener.data.local.dao.MarketSnapshotDao
import com.lynchscreener.data.local.dao.ScreenerResultDao
import com.lynchscreener.data.local.dao.SyncHttpCacheDao
import com.lynchscreener.data.local.entity.CompanyEntity
import com.lynchscreener.data.local.entity.FinancialPeriodEntity
import com.lynchscreener.data.local.entity.MarketSnapshotEntity
import com.lynchscreener.data.local.entity.ScreenerResultEntity
import com.lynchscreener.data.remote.parser.CvmStreamParser
import com.lynchscreener.domain.LynchScoringEngine
import com.lynchscreener.domain.ScreenerEvaluation
import com.lynchscreener.domain.model.AssetClass
import com.lynchscreener.domain.model.AssetClassClassifier
import com.lynchscreener.domain.model.CompanyScoringInput
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.MarketSnapshot
import com.lynchscreener.domain.model.QualityFlag
import com.lynchscreener.domain.model.RawPeriod
import com.lynchscreener.domain.model.SplitEvent
import com.lynchscreener.worker.SyncEventLog
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Offline-first repository for the Phase 1–4 raw-accounting schema:
 * `companies`, `financial_periods`, `market_snapshots`, `screener_results`, and `sync_http_cache`.
 *
 * Recomputes an entire market through [DataQualityGate] + [LynchScoringEngine.scoreUniverse]
 * locally in < 20 ms whenever prices, splits, or filings update.
 */
class ScreenerRepository(
    private val companyDao: CompanyDao,
    private val periodDao: FinancialPeriodDao,
    private val snapshotDao: MarketSnapshotDao,
    private val resultDao: ScreenerResultDao,
    val httpCacheDao: SyncHttpCacheDao,
    private val engine: LynchScoringEngine,
    private val database: AppDatabase,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Serializable
    private data class SplitDto(val date: String, val factor: Double)

    fun marketKey(market: Market): String = if (market == Market.US) "US" else "B3"

    suspend fun getCompanies(market: Market): List<CompanyEntity> =
        companyDao.getByMarket(marketKey(market))

    suspend fun syncCompanyMetadata(
        ticker: String,
        market: Market,
        name: String? = null,
        sector: String? = null,
        industry: String? = null,
        cik: String? = null,
        cvmCode: String? = null,
        cnpj: String? = null,
        liquidity: Double? = null,
    ) {
        if (market == Market.BR && !CvmStreamParser.isDomesticB3EquityTicker(ticker)) return
        val existing = companyDao.getByTicker(ticker)
        val effSector = sector ?: existing?.sector
        val effIndustry = industry ?: existing?.industry
        val ac = AssetClassClassifier.classify(effSector, effIndustry)
        companyDao.upsert(
            CompanyEntity(
                ticker = ticker,
                market = marketKey(market),
                name = name ?: existing?.name,
                cik = cik ?: existing?.cik,
                cvmCode = cvmCode ?: existing?.cvmCode,
                cnpj = cnpj ?: existing?.cnpj,
                sector = effSector,
                industry = effIndustry,
                assetClass = ac.name,
                currency = if (market == Market.US) "USD" else "BRL",
                liquidity = liquidity ?: existing?.liquidity,
                lastFundamentalsSyncAt = existing?.lastFundamentalsSyncAt,
                lastPriceSyncAt = existing?.lastPriceSyncAt,
                syncStatus = existing?.syncStatus ?: CompanyEntity.SyncStatus.PENDING,
                lastError = existing?.lastError,
            ),
        )
    }

    suspend fun updateCvmIds(mapping: CvmStreamParser.FcaMapping): Map<String, CvmStreamParser.TargetIssuer> {
        val companies = companyDao.getByMarket("B3")
        val byCnpj = HashMap<String, MutableList<String>>(companies.size)
        val classByCnpj = HashMap<String, AssetClass>(companies.size)

        database.withTransaction {
            for (c in companies) {
                val resolved = mapping.resolve(c.ticker)
                val cnpj = resolved?.cnpj ?: c.cnpj ?: continue
                val cvmCode = resolved?.cvmCode ?: c.cvmCode
                if (c.cnpj != cnpj || c.cvmCode != cvmCode) {
                    companyDao.updateCvmIds(c.ticker, cnpj, cvmCode)
                }
                byCnpj.getOrPut(cnpj) { mutableListOf() }.add(c.ticker)
                classByCnpj.putIfAbsent(cnpj, AssetClass.fromName(c.assetClass))
            }
        }

        return byCnpj.mapValues { (cnpj, tickers) ->
            CvmStreamParser.TargetIssuer(
                tickers = tickers,
                assetClass = classByCnpj[cnpj] ?: AssetClass.NON_FINANCIAL,
            )
        }
    }

    suspend fun getCvmTargets(): Map<String, CvmStreamParser.TargetIssuer> {
        val companies = companyDao.getByMarket("B3")
        val byCnpj = HashMap<String, MutableList<String>>(companies.size)
        val classByCnpj = HashMap<String, AssetClass>(companies.size)
        for (c in companies) {
            val cnpj = c.cnpj ?: continue
            byCnpj.getOrPut(cnpj) { mutableListOf() }.add(c.ticker)
            classByCnpj.putIfAbsent(cnpj, AssetClass.fromName(c.assetClass))
        }
        return byCnpj.mapValues { (cnpj, tickers) ->
            CvmStreamParser.TargetIssuer(
                tickers = tickers,
                assetClass = classByCnpj[cnpj] ?: AssetClass.NON_FINANCIAL,
            )
        }
    }

    suspend fun getFinancialPeriodsForMarket(market: Market): List<FinancialPeriodEntity> =
        periodDao.getForMarket(marketKey(market))

    suspend fun saveFinancialPeriods(periods: List<FinancialPeriodEntity>, markSyncedTickers: Set<String> = emptySet()) {
        if (periods.isEmpty() && markSyncedTickers.isEmpty()) return
        val now = System.currentTimeMillis()
        database.withTransaction {
            periods.chunked(400).forEach { periodDao.upsertAll(it) }
            for (ticker in markSyncedTickers) {
                companyDao.markFundamentalsSynced(ticker, now)
            }
        }
    }

    suspend fun saveMarketSnapshot(
        ticker: String,
        price: Double?,
        splits: List<SplitEvent>,
        dividendYieldTtm: Double?,
        sharesOutstanding: Double? = null,
        marketCap: Double? = null,
    ) {
        val now = System.currentTimeMillis()
        val prev = snapshotDao.getByTicker(ticker)
        val splitJson = if (splits.isNotEmpty()) {
            runCatching { json.encodeToString(splits.map { SplitDto(it.date, it.factor) }) }.getOrNull()
        } else {
            prev?.adjustedPriceHistoryJson
        }
        val lastSplit = splits.maxByOrNull { it.date }

        database.withTransaction {
            snapshotDao.upsert(
                MarketSnapshotEntity(
                    ticker = ticker,
                    price = price ?: prev?.price,
                    adjustedPriceHistoryJson = splitJson,
                    sharesOutstanding = sharesOutstanding ?: prev?.sharesOutstanding,
                    marketCap = marketCap ?: prev?.marketCap,
                    dividendYieldTtm = dividendYieldTtm ?: prev?.dividendYieldTtm,
                    lastSplitFactor = lastSplit?.factor ?: prev?.lastSplitFactor,
                    lastSplitDate = lastSplit?.date ?: prev?.lastSplitDate,
                    updatedAt = now,
                ),
            )
            companyDao.markPriceSynced(ticker, now)
        }
    }

    /**
     * Recomputes the full cross-sectional ranking for [market] locally from raw
     * `financial_periods` + `market_snapshots` and persists into `screener_results`.
     */
    suspend fun recomputeMarket(market: Market): Int {
        val mKey = marketKey(market)
        val companies = companyDao.getByMarket(mKey)
        if (companies.isEmpty()) return 0

        val allPeriods = periodDao.getForMarket(mKey).groupBy { it.ticker }
        val allSnapshots = snapshotDao.getForMarket(mKey).associateBy { it.ticker }

        // Only evaluate companies that already have at least 1 raw financial period ingested;
        // others stay untouched until Worker A ingests their filings.
        val inputs = ArrayList<CompanyScoringInput>(companies.size)
        for (c in companies) {
            val rawEntities = allPeriods[c.ticker]
            if (rawEntities.isNullOrEmpty()) continue
            val snapEntity = allSnapshots[c.ticker]
            val splits = decodeSplits(snapEntity?.adjustedPriceHistoryJson)
            inputs.add(
                CompanyScoringInput(
                    ticker = c.ticker,
                    market = market,
                    sector = c.sector,
                    industry = c.industry,
                    assetClass = AssetClass.fromName(c.assetClass),
                    currency = c.currency,
                    periods = rawEntities.map { it.toRawPeriod() },
                    snapshot = snapEntity.toMarketSnapshot(splits),
                ),
            )
        }
        if (inputs.isEmpty()) return 0

        val t0 = System.nanoTime()
        val evaluated = engine.scoreUniverse(inputs)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        val now = System.currentTimeMillis()

        val entities = evaluated.map { ev -> toEntity(ev, now) }
        database.withTransaction {
            entities.chunked(400).forEach { resultDao.upsertAll(it) }
        }

        val quarantined = evaluated.count { it.qualityStatus.name == "QUARANTINED" }
        SyncEventLog.log(
            "Motor v7 (${market.code}): ${evaluated.size} ativos recalculados em " +
                "${"%.1f".format(elapsedMs)} ms ($quarantined em quarentena)",
        )
        return entities.size
    }

    private fun toEntity(ev: ScreenerEvaluation, now: Long): ScreenerResultEntity {
        val m = ev.metrics
        val historyJson = if (m.annualNetIncomeHistory.isNotEmpty()) {
            runCatching {
                json.encodeToString(m.annualNetIncomeHistory.mapKeys { it.key.toString() })
            }.getOrNull()
        } else {
            null
        }
        val breakdownJson = runCatching { json.encodeToString(ev.components) }.getOrNull()

        return ScreenerResultEntity(
            ticker = ev.ticker,
            score = ev.score,
            category = ev.category.label,
            qualityStatus = ev.qualityStatus.name,
            qualityFlags = QualityFlag.toCodes(ev.qualityFlags),
            valuationPercentile = ev.valuationPercentile,
            profitabilityPercentile = ev.profitabilityPercentile,
            growthPercentile = ev.growthPercentile,
            qualityPercentile = ev.qualityPercentile,
            metricCoverage = ev.metricCoverage,
            pe = m.pe,
            pb = m.pb,
            evToEbit = m.evToEbit,
            fcfYield = m.fcfYield,
            roic = m.roic,
            roe = m.roe,
            cashConversion = m.cashConversion3y,
            robustGrowth = m.robustGrowth,
            pegy = m.pegy,
            revenueYoY = m.revenueYoY,
            marginDeltaYoY = m.marginDeltaYoY,
            netDebtToEbit = m.netDebtToEbit,
            netCashToMarketCap = m.netCashToMarketCap,
            shareDilution3y = m.shareDilution3y,
            normalizedEbit = m.normalizedEbit,
            ttmQuarter = m.ttmLabel,
            ttmNetIncome = m.ttmNetIncome,
            ttmPreviousNetIncome = m.ttmPreviousNetIncome,
            earningsYoy = m.earningsYoY,
            earningsHistoryJson = historyJson,
            breakdownJson = breakdownJson,
            computedAt = now,
        )
    }

    private fun decodeSplits(raw: String?): List<SplitEvent> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<SplitDto>>(raw).map { SplitEvent(it.date, it.factor) }
        }.getOrDefault(emptyList())
    }
}
