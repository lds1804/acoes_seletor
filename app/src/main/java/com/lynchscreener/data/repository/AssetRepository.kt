package com.lynchscreener.data.repository

import android.content.Context
import androidx.room.withTransaction
import com.lynchscreener.data.local.AppDatabase
import com.lynchscreener.data.local.dao.AssetDao
import com.lynchscreener.data.local.dao.FundamentalsDao
import com.lynchscreener.data.local.entity.AssetEntity
import com.lynchscreener.data.local.entity.FundamentalsEntity
import com.lynchscreener.data.remote.HttpConfig
import com.lynchscreener.data.remote.dto.B3Details
import com.lynchscreener.data.remote.dto.B3TableRow
import com.lynchscreener.data.remote.dto.CvmCompanyRaw
import com.lynchscreener.data.remote.dto.CvmEarnings
import com.lynchscreener.data.remote.dto.EarningsBasis
import com.lynchscreener.data.remote.dto.SecFundamentals
import com.lynchscreener.data.remote.dto.Sp500Entry
import com.lynchscreener.data.remote.parser.CvmStreamParser
import com.lynchscreener.domain.LynchScoringEngine
import com.lynchscreener.domain.TtmEarnings
import com.lynchscreener.domain.Units
import com.lynchscreener.domain.model.Financials
import com.lynchscreener.domain.model.LynchCategory
import com.lynchscreener.domain.model.LynchFlag
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.RankedCompany
import com.lynchscreener.domain.model.ScoreComponent
import com.lynchscreener.worker.SyncEventLog
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Single entry point for merging scraped data into Room, recomputing the
 * Lynch score, and driving the incremental queues used by the workers.
 */
class AssetRepository(
    private val assetDao: AssetDao,
    private val fundamentalsDao: FundamentalsDao,
    private val engine: LynchScoringEngine,
    private val database: AppDatabase? = null,
) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private suspend fun <R> tx(block: suspend () -> R): R =
        if (database != null) database.withTransaction(block) else block()

    /**
     * Trailing-twelve-month summary from the stored quarterly series.
     *
     * Falls back to the annual history only when fewer than eight quarters exist,
     * and the fallback is marked as such ([TtmEarnings.Result.quarterly] == false)
     * so the UI does not present a fiscal-year comparison as a rolling window.
     */
    private fun ttmSummary(quarterlyJson: String?, historyJson: String?): TtmEarnings.Result {
        val quarters = decodeQuarters(quarterlyJson)
        val annual = decodeAnnual(historyJson)
        return TtmEarnings.compute(quarters, annual)
    }

    private fun decodeQuarters(raw: String?): List<TtmEarnings.Quarter> {
        if (raw.isNullOrBlank() || raw == "{}") return emptyList()
        val map = runCatching {
            json.decodeFromString<Map<String, Double>>(raw)
        }.getOrNull() ?: return emptyList()
        // Keys look like "2026Q3".
        return map.mapNotNull { (key, value) ->
            val year = key.substringBefore('Q').toIntOrNull()
            val quarter = key.substringAfter('Q').toIntOrNull()
            if (year == null || quarter == null || quarter !in 1..4) null
            else TtmEarnings.Quarter(year, quarter, value)
        }
    }

    private fun decodeAnnual(raw: String?): Map<Int, Double> {
        if (raw.isNullOrBlank() || raw == "{}") return emptyMap()
        val map = runCatching {
            json.decodeFromString<Map<String, Double>>(raw)
        }.getOrNull() ?: return emptyMap()
        return map.mapNotNull { (year, value) ->
            year.toIntOrNull()?.let { it to value }
        }.toMap()
    }

    private fun encodeQuarters(map: Map<String, Double>): String? =
        if (map.isEmpty()) null else runCatching { json.encodeToString(map) }.getOrNull()

    // -----------------------------------------------------------------
    // Queue cursors (checkpointing by timestamp)
    // -----------------------------------------------------------------

    suspend fun nextB3DetailsBatch(): List<AssetEntity> =
        assetDao.nextFundamentalsBatch(Market.BR.code, HttpConfig.B3_DETAILS_BATCH)

    suspend fun nextSecBalanceBatch(): List<AssetEntity> =
        assetDao.nextSecBalanceBatch(
            cutoff = System.currentTimeMillis() - HttpConfig.SEC_STALENESS_MS,
            limit = HttpConfig.SEC_BALANCE_BATCH,
        )

    suspend fun nextPriceBatch(market: Market): List<AssetEntity> =
        assetDao.nextPriceBatch(market.code, HttpConfig.PRICE_BATCH)

    suspend fun getAsset(ticker: String): AssetEntity? =
        assetDao.getByTicker(ticker)

    suspend fun setSyncing(ticker: String) =
        assetDao.setSyncStatus(ticker, AssetEntity.SyncStatus.SYNCING)

    suspend fun setSynced(ticker: String) =
        assetDao.setSyncStatus(ticker, AssetEntity.SyncStatus.SYNCED)

    suspend fun resetStuckSyncing(): Int =
        assetDao.resetStuckSyncing()

    suspend fun resetIfSyncing(ticker: String) =
        assetDao.resetIfSyncing(ticker)

    suspend fun markError(ticker: String, message: String) =
        assetDao.markError(ticker, message)

    /** Number of tickers in [market] that already have fundamentals (for progress). */
    suspend fun countWithFundamentals(market: Market): Int =
        assetDao.countWithFundamentals(market.code)

    /** Number of tickers in [market] that already have a price (for progress). */
    suspend fun countWithPrice(market: Market): Int =
        assetDao.countWithPrice(market.code)

    /** Tickers still missing fundamentals — used by the self-chaining workers. */
    suspend fun countPendingFundamentals(market: Market): Int =
        assetDao.countPendingFundamentals(market.code)

    /** Tickers still missing a price. */
    suspend fun countPendingPrices(): Int = assetDao.countPendingPrices()

    // -----------------------------------------------------------------
    // B3: CVM earnings history (5-year net-income CAGR + consistency)
    // -----------------------------------------------------------------

    /** B3 tickers whose CVM earnings history has not been ingested yet. */
    suspend fun pendingEarningsTickers(): List<String> = assetDao.pendingEarningsTickers()

    suspend fun countPendingEarnings(): Int = assetDao.countPendingEarnings()

    /**
     * Applies the CVM data to the fundamentals of each ticker and recomputes the
     * Lynch score.
     *
     * Besides the earnings history (PEGY + consistency), this rebases P/L, P/VP
     * and ROE on the PARENT-COMPANY slice when the balance sheet is available:
     * all three are then derived from the same figures, so the identity
     * `P/L = P/VP / ROE` holds by construction instead of depending on three
     * independently scraped numbers.
     */
    suspend fun applyEarningsBatch(tickerToData: Map<String, CvmCompanyRaw>): Int = tx {
        var updated = 0
        for ((ticker, raw) in tickerToData) {
            val asset = assetDao.getByTicker(ticker) ?: continue
            val prev = fundamentalsDao.getByTicker(ticker) ?: continue

            // No earnings found (e.g. no CNPJ match): still mark as attempted
            // ("{}") so the costly CVM download is not retried forever, but never
            // throw away a series already on disk.
            if (raw.isEmpty) {
                fundamentalsDao.upsert(
                    prev.copy(
                        earningsHistoryJson = prev.earningsHistoryJson ?: "{}",
                        quarterlyJson = prev.quarterlyJson ?: "{}",
                    )
                )
                continue
            }

            val earnings = CvmEarnings.from(raw.netIncomeByYear)
            val historyJson = encodeEarnings(earnings.netIncomeByYear)
            // Keep whatever quarterly series is already stored when this run did
            // not bring any: the DFP-only packages must not erase the ITR series.
            // "{}" records a finished attempt so the ticker leaves the pending set.
            val quarterlyJson =
                encodeQuarters(raw.quarterlyNetIncome) ?: prev.quarterlyJson ?: "{}"
            val ttm = ttmSummary(quarterlyJson, historyJson)
            val cap = effectiveMarketCap(
                ticker = ticker,
                price = asset.price,
                shares = prev.sharesOutstanding,
                stored = asset.marketCap,
            )
            if (cap != null && cap > 0.0 && asset.marketCap != cap) {
                val factor = asset.marketCap?.takeIf { it > 0.0 }?.let { cap / it }
                if (factor == null || kotlin.math.abs(factor - 1.0) > 0.01) {
                    assetDao.upsert(asset.copy(marketCap = cap))
                }
            }
            val statement = parentBasis(prev, cap, raw, earnings, ttm)

            val financials = Financials(
                ticker = ticker,
                market = Market.BR,
                sector = asset.sector,
                subsector = asset.subsector,
                price = asset.price ?: 0.0,
                pe = statement.pe,
                pb = statement.pb,
                roe = statement.roe,
                roic = prev.roic,
                dividendYield = prev.dividendYield,
                cagr5y = prev.cagr5y,
                earningsCagr5y = earnings.cagr5y,
                earningsConsistent = earnings.consistent,
                earningsYoy = ttm.yoy,
                netDebt = prev.netDebt,
                totalDebt = null,
                cashAndEquivalents = null,
                equity = statement.equity,
                netIncome12m = statement.netIncome,
                sharesOutstanding = prev.sharesOutstanding,
                marketCap = cap,
                liquidity = prev.liquidity,
            )
            val score = engine.score(financials)

            fundamentalsDao.upsert(
                prev.copy(
                    pe = statement.pe,
                    pb = statement.pb,
                    roe = statement.roe,
                    equity = statement.equity,
                    netIncome12m = statement.netIncome,
                    equityControllers = raw.equityControllers,
                    earningsBasis = raw.basis.name,
                    earningsCagr5y = earnings.cagr5y,
                    earningsConsistent = earnings.consistent,
                    earningsYoy = ttm.yoy,
                    quarterlyJson = quarterlyJson,
                    ttmNetIncome = ttm.ttmCurrent,
                    ttmPrevious = ttm.ttmPrevious,
                    ttmQuarter = ttm.latestQuarter,
                    alertFlags = LynchFlag.toCodes(score.flags),
                    earningsHistoryJson = historyJson,
                    pegy = score.pegy,
                    netCashToMarketCap = score.netCashToMarketCap,
                    lynchScore = score.totalScore,
                    lynchCategory = score.category.label,
                    breakdownJson = encodeBreakdown(score.components),
                )
            )
            updated++
        }
        updated
    }

    /**
     * Ratios derived from the trailing twelve months and from the parent-company
     * equity.
     *
     * All three ratios share the same numerator/denominator on purpose: P/L uses
     * [`income`] over the market cap, P/VP the same cap over [`equity`], and ROE is
     * the ratio of the two — so `P/L = P/VP / ROE` is an identity, not a
     * coincidence. Fallback keeps previously scraped values when the CVM statement
     * is missing or the company reports a loss (a loss makes P/L meaningless, and
     * the engine disqualifies it anyway).
     */
    private data class StatementBasis(
        val pe: Double?,
        val pb: Double?,
        val roe: Double?,
        val equity: Double?,
        val netIncome: Double?,
    )

    private fun parentBasis(
        prev: FundamentalsEntity,
        marketCap: Double?,
        raw: CvmCompanyRaw,
        earnings: CvmEarnings,
        ttm: TtmEarnings.Result,
    ): StatementBasis {
        val annual = raw.latestNetIncome
            ?: earnings.netIncomeByYear.maxByOrNull { it.key }?.value
        val equity = raw.equityControllers
        val cap = marketCap

        // The trailing twelve months is the only window that pairs today's market
        // cap with the last four reported quarters. A closed fiscal year alone is
        // not enough: right after the TTM refactor a stale merged balance made the
        // app divide today's cap by the profit of FY2021, inflating P/L 2x-4x.
        var income = ttm.ttmCurrent?.takeIf { it > 0.0 } ?: annual

        if (income == null || income <= 0.0 || equity == null || equity <= 0.0 ||
            cap == null || cap <= 0.0
        ) {
            // Keep what we had, but still repair a leaked quarterly income.
            val repairedIncome = impliedIncome(prev.pe, cap) ?: prev.netIncome12m
            return StatementBasis(prev.pe, prev.pb, prev.roe, prev.equity, repairedIncome)
        }

        // Sanity gate: a TTM three to four times away from the last closed fiscal
        // year is a partial sum or a series that changed basis, not growth. In that
        // case the multiples are rebuilt on the audited annual figure.
        if (ttm.quarterly && annual != null && annual > 0.0) {
            val ratio = income / annual
            if (ratio < 0.25 || ratio > 4.0) {
                SyncEventLog.log(
                    "B3 ${prev.ticker}: TTM ${fmt(income)} fora da faixa do ano fiscal " +
                        "${fmt(annual)} (${(ratio * 100).toInt()}%) — múltiplos na base anual",
                )
                income = annual
            }
        }

        // Same income for P/L and ROE, same equity for P/VP and ROE, so the
        // accounting identity `P/L = P/VP / ROE` holds by construction instead of
        // depending on three independently scraped numbers.
        val pe = cap / income
        val pb = cap / equity
        val roe = income / equity

        // Guard the identity itself: if a future code path mixes bases, the three
        // multiples would silently disagree again.
        val identityPe = if (roe > 0.0) pb / roe else null
        if (identityPe != null && kotlin.math.abs(identityPe / pe - 1.0) > 0.25) {
            SyncEventLog.log(
                "B3 ${prev.ticker}: P/L ${fmt(pe)} não bate com P/VP ${fmt(pb)} / ROE " +
                    "${fmt(roe * 100)}% (esperado ${fmt(identityPe)}) — base inconsistente",
            )
        }

        // A CNPJ mismatch (or a stale merge) shows up as a balance from a year that
        // is not the newest year of the series.
        val newestYear = raw.netIncomeByYear.keys.maxOrNull()
        if (raw.latestYear != null && newestYear != null && raw.latestYear < newestYear) {
            SyncEventLog.log(
                "B3 ${prev.ticker}: base contábil de ${raw.latestYear} mas série vai até " +
                    "$newestYear — reingestão recomendada",
            )
        }

        // The scraped multiples came from a different basis (consolidated, other
        // date). Log when the rebase is material so a wrong CNPJ match is visible.
        val previousPe = prev.pe
        if (previousPe != null && previousPe > 0.0) {
            val shift = kotlin.math.abs(pe / previousPe - 1.0)
            if (shift > 0.40) {
                SyncEventLog.log(
                    "B3 ${prev.ticker}: P/L rebaseado ${fmt(previousPe)} → ${fmt(pe)} " +
                        "(${raw.basis.label}, ${ttm.latestQuarter ?: "FY?"})",
                )
            }
        }

        return StatementBasis(pe = pe, pb = pb, roe = roe, equity = equity, netIncome = income)
    }

    /**
     * Market cap to use for the multiples, repairing the Unit multiplier.
     *
     * A Unit certificate (`BPAC11` = 1 ON + 2 PN) is quoted per certificate while
     * the share count is per individual share, so a cap persisted by an older
     * version can be 2x/3x/5x too high. Recomputing from the quoted price and the
     * individual share count is deterministic and idempotent.
     */
    private fun effectiveMarketCap(
        ticker: String,
        price: Double?,
        shares: Double?,
        stored: Double?,
    ): Double? {
        // A published market cap is company-wide and already accounts for the
        // Unit composition, so it always wins.
        if (stored != null && stored > 0.0) return stored
        if (!Units.isUnitTicker(ticker)) return stored
        return Units.marketCap(ticker, price, shares)
    }

    private fun fmt(value: Double): String = "%.2f".format(value)

    // -----------------------------------------------------------------
    // Sanity checks shared by B3 and US
    // -----------------------------------------------------------------

    /**
     * Net income implied by the P/L multiple. Fundamentus' "Lucro Líquido" cell is
     * a PERIOD value for some companies (a single quarter), which produced
     * P/L = 25.9 next to ROE = 65% — the income must match the multiple.
     */
    private fun impliedIncome(pe: Double?, marketCap: Double?): Double? {
        if (pe == null || pe <= 0.0) return null
        if (marketCap == null || marketCap <= 0.0) return null
        return marketCap / pe
    }

    /**
     * Logs when `P/L ≈ P/VP / ROE` does not hold. The three multiples describe the
     * same balance sheet, so a >15% deviation means they came from different
     * periods or different shareholder bases.
     */
    private fun coherenceWarning(
        ticker: String,
        market: String,
        pe: Double?,
        pb: Double?,
        roe: Double?,
        expectedPe: Double?,
    ) {
        if (pe == null || pb == null || roe == null) return
        if (pe <= 0.0 || pb <= 0.0 || roe <= 0.0) return
        val expected = expectedPe ?: (pb / roe)
        if (expected <= 0.0) return
        val deviation = kotlin.math.abs(pe / expected - 1.0)
        if (deviation <= 0.15) return
        SyncEventLog.log(
            "Aviso $market $ticker: P/L ${fmt(pe)} vs P/VP ${fmt(pb)} / ROE " +
                "${fmt(roe * 100)}% => esperado ${fmt(expected)} " +
                "(desvio ${(deviation * 100).toInt()}%)",
        )
    }

    // -----------------------------------------------------------------
    // Scoring-engine migration
    // -----------------------------------------------------------------

    /**
     * Recomputes every persisted score with the current engine rules.
     *
     * Called once after the app is upgraded, so a rule change (PEGY cap, score
     * ceilings, sector exception) reaches rows collected by older versions. The
     * user portfolio table is untouched.
     *
     * Also invalidates CVM histories that predate the parent-company basis: their
     * JSON only holds numbers, with no way to know which shareholder group they
     * belong to, so they must be re-ingested.
     *
     * Finally it repairs the multiples themselves. Rows written while the CVM
     * merge picked the OLDEST fiscal year held "today's market cap over FY2021
     * profit"; as long as the twelve-month profit and the equity are on disk, P/L,
     * P/VP and ROE can be rebuilt from them without downloading anything again.
     * When the stored profit clearly belongs to another fiscal year, the row is
     * invalidated so the CVM worker rebuilds the series.
     *
     * @return number of fundamentals re-scored.
     */
    suspend fun rescoreAll(): Int = tx {
        val assets = assetDao.getAll().associateBy { it.ticker }
        val all = fundamentalsDao.getAll()
        val updatedRows = ArrayList<FundamentalsEntity>(all.size)
        val stale = mutableListOf<String>()

        for (prev in all) {
            val asset = assets[prev.ticker] ?: continue
            val market = Market.fromCode(asset.market)
            // Skip unseeded US placeholder rows that have no fundamentals yet.
            val hasFundamentals = prev.pe != null || prev.roe != null ||
                prev.netIncome12m != null || prev.equity != null || prev.pb != null
            if (!hasFundamentals) continue

            // Momentum is derived from data already on disk, so a rule change is
            // picked up without downloading anything again.
            val ttm = ttmSummary(prev.quarterlyJson, prev.earningsHistoryJson)
            val yoy = ttm.yoy ?: prev.earningsYoy
            val cap = effectiveMarketCap(
                ticker = prev.ticker,
                price = asset.price,
                shares = prev.sharesOutstanding,
                stored = asset.marketCap,
            )

            // A profit that cannot belong to the newest fiscal year on file means
            // the balance came from a stale package: report it and rebuild.
            val newestAnnual = decodeAnnual(prev.earningsHistoryJson)
                .maxByOrNull { it.key }?.value
            val storedIncome = prev.netIncome12m
            if (market == Market.BR && newestAnnual != null && newestAnnual > 0.0 &&
                storedIncome != null && storedIncome > 0.0
            ) {
                val ratio = storedIncome / newestAnnual
                if (ratio < 0.5 || ratio > 2.0) stale += prev.ticker
            }

            val income = ttm.ttmCurrent?.takeIf { it > 0.0 }
                ?: storedIncome
            val equity = prev.equity
            // Rebuild the three multiples from one base: market cap over the last
            // twelve months, and the same equity for P/VP and ROE.
            val repairable = market == Market.BR && income != null && income > 0.0 &&
                equity != null && equity > 0.0 && cap != null && cap > 0.0
            val pe = if (repairable) cap!! / income!! else prev.pe
            val pb = if (repairable) cap!! / equity!! else prev.pb
            val roe = if (repairable) income!! / equity!! else prev.roe

            val financials = Financials(
                ticker = prev.ticker,
                market = market,
                sector = asset.sector,
                subsector = asset.subsector,
                price = asset.price ?: 0.0,
                pe = pe,
                pb = pb,
                roe = roe,
                roic = prev.roic,
                dividendYield = prev.dividendYield,
                cagr5y = prev.cagr5y,
                earningsCagr5y = prev.earningsCagr5y,
                earningsConsistent = prev.earningsConsistent,
                earningsYoy = yoy,
                netDebt = prev.netDebt,
                totalDebt = null,
                cashAndEquivalents = null,
                equity = equity,
                netIncome12m = income,
                sharesOutstanding = prev.sharesOutstanding,
                marketCap = cap,
                liquidity = prev.liquidity,
            )
            val score = engine.score(financials)
            updatedRows += prev.copy(
                pe = pe,
                pb = pb,
                roe = roe,
                netIncome12m = income,
                earningsYoy = yoy,
                ttmNetIncome = ttm.ttmCurrent ?: prev.ttmNetIncome,
                ttmPrevious = ttm.ttmPrevious ?: prev.ttmPrevious,
                ttmQuarter = ttm.latestQuarter ?: prev.ttmQuarter,
                alertFlags = LynchFlag.toCodes(score.flags),
                pegy = score.pegy,
                netCashToMarketCap = score.netCashToMarketCap,
                lynchScore = score.totalScore,
                lynchCategory = score.category.label,
                breakdownJson = encodeBreakdown(score.components),
            )
        }

        if (updatedRows.isNotEmpty()) {
            fundamentalsDao.upsertAll(updatedRows)
        }

        if (stale.isNotEmpty()) {
            stale.chunked(SQL_CHUNK).forEach { fundamentalsDao.resetEarnings(it) }
            SyncEventLog.log(
                "Motor de score: ${stale.size} ativo(s) com base contábil defasada — " +
                    "série da CVM marcada para reingestão",
            )
        }
        fundamentalsDao.resetPreBasisEarnings()
        updatedRows.size
    }

    // -----------------------------------------------------------------
    // Read models for the UI (Etapa 3)
    // -----------------------------------------------------------------

    /** Companies (with fundamentals) of a market, sorted by Lynch score desc. */
    fun observeRanked(market: Market): Flow<List<RankedCompany>> =
        assetDao.observeRanked(market.code)

    /** All ranked companies across both markets (for Portfolio). */
    fun observeAllRanked(): Flow<List<RankedCompany>> =
        assetDao.observeAllRanked()

    /** A single company projection (with fundamentals), or null. */
    fun observeCompany(ticker: String): Flow<RankedCompany?> =
        assetDao.observeRankedByTicker(ticker)

    /** Tickers currently failing sync (for the error log). */
    fun observeErrors(): Flow<List<AssetEntity>> =
        assetDao.observeErrors()

    /** Reactive stream of sync counters (totals vs. processed). */
    fun observeSyncSnapshot(): Flow<SyncSnapshot> =
        assetDao.observeSyncSnapshot()

    /** Snapshot of sync progress (totals vs. processed) for the sync screen. */
    suspend fun syncSnapshot(): SyncSnapshot = SyncSnapshot(
        brTotal = assetDao.countByMarket(Market.BR.code),
        brWithFundamentals = assetDao.countWithFundamentals(Market.BR.code),
        brWithPrice = assetDao.countWithPrice(Market.BR.code),
        usTotal = assetDao.countByMarket(Market.US.code),
        usWithFundamentals = assetDao.countWithFundamentals(Market.US.code),
        usWithPrice = assetDao.countWithPrice(Market.US.code),
    )

    // -----------------------------------------------------------------
    // Seed US universe from bundled assets
    // -----------------------------------------------------------------

    suspend fun seedUsUniverse(context: Context) {
        val text = runCatching {
            context.assets.open("sp500_universe.json").bufferedReader().use { it.readText() }
        }.getOrNull() ?: return

        val entries = runCatching { json.decodeFromString<List<Sp500Entry>>(text) }.getOrNull() ?: return
        if (entries.isEmpty()) return

        tx {
            // Insert only missing tickers so existing US prices & SEC timestamps
            // are NEVER wiped when a seed runs again.
            assetDao.insertIgnoreAll(
                entries.map { entry ->
                    AssetEntity(
                        ticker = entry.ticker,
                        market = Market.US.code,
                        name = entry.name,
                        sector = entry.sector,
                        subsector = null,
                        cik = entry.cik,
                        price = null,
                        marketCap = null,
                        priceUpdatedAt = null,
                        fundamentalsUpdatedAt = null,
                        syncStatus = AssetEntity.SyncStatus.PENDING,
                        lastError = null,
                    )
                }
            )
            // Backfill metadata (CIK/sector/name) if the bundled file changed.
            for (entry in entries) {
                assetDao.updateSeedMetadata(entry.ticker, entry.name, entry.sector, entry.cik)
            }

            // Placeholder fundamentals so the US list is visible immediately after
            // the seed. IGNORE keeps any fundamentals already collected from SEC.
            fundamentalsDao.insertIgnoreAll(
                entries.map { entry ->
                    FundamentalsEntity(
                        ticker = entry.ticker,
                        pe = null,
                        pb = null,
                        roe = null,
                        roic = null,
                        dividendYield = null,
                        cagr5y = null,
                        pegy = null,
                        netDebt = null,
                        netCashToMarketCap = null,
                        equity = null,
                        netIncome12m = null,
                        sharesOutstanding = null,
                        dividendPerShare = null,
                        liquidity = null,
                        lynchScore = 0,
                        lynchCategory = LynchCategory.UNRATED.label,
                        overallRank = null,
                        sectorRank = null,
                        breakdownJson = null,
                    )
                }
            )
        }
    }

    // -----------------------------------------------------------------
    // B3: full table (fast queue)
    // -----------------------------------------------------------------

    suspend fun replaceB3Table(rows: List<B3TableRow>): Int {
        val valid = rows.filter {
            it.liquidity != null &&
                it.liquidity >= HttpConfig.MIN_B3_LIQUIDITY &&
                CvmStreamParser.isDomesticB3EquityTicker(it.ticker)
        }
        if (valid.isEmpty()) return 0

        return tx {
            val tickers = valid.map { it.ticker }
            val tickerSet = tickers.toHashSet()
            val prevAssets = assetDao.getByMarket(Market.BR.code).associateBy { it.ticker }
            val prevFunds = tickers.chunked(SQL_CHUNK)
                .flatMap { fundamentalsDao.getByTickers(it) }
                .associateBy { it.ticker }
            val now = System.currentTimeMillis()

            // Prune delisted / newly illiquid papers only when the scraped universe
            // looks healthy (>= 100 liquid stocks), preventing accidental wipes.
            if (valid.size >= MIN_VALID_B3_UNIVERSE) {
                val dropped = prevAssets.keys.filter { it !in tickerSet }
                dropped.chunked(SQL_CHUNK).forEach { assetDao.deleteByTickers(it) }
            }

            val updatedAssets = valid.map { row ->
                val prev = prevAssets[row.ticker]
                val prevFund = prevFunds[row.ticker]
                val price = row.price
                val scaledCap = when {
                    price != null && price > 0.0 && prev?.marketCap != null &&
                        prev.price != null && prev.price > 0.0 ->
                        prev.marketCap * (price / prev.price)
                    else -> Units.marketCap(row.ticker, price, prevFund?.sharesOutstanding)
                        ?: prev?.marketCap
                }
                AssetEntity(
                    ticker = row.ticker,
                    market = Market.BR.code,
                    name = prev?.name,
                    sector = prev?.sector,
                    subsector = prev?.subsector,
                    cik = null,
                    price = price,
                    marketCap = scaledCap,
                    priceUpdatedAt = now,
                    fundamentalsUpdatedAt = prev?.fundamentalsUpdatedAt,
                    syncStatus = AssetEntity.SyncStatus.SYNCED,
                    lastError = null,
                )
            }
            val capByTicker = updatedAssets.associate { it.ticker to it.marketCap }
            assetDao.upsertAll(updatedAssets)

            fundamentalsDao.upsertAll(
                valid.map { row ->
                    val prev = prevFunds[row.ticker]
                    val cap = capByTicker[row.ticker]
                    // Preserve CVM parent-company / TTM basis when already ingested,
                    // rescaling P/L and P/VP to the new price instead of overwriting
                    // them with Fundamentus' mixed-basis numbers.
                    val hasCvmBasis = prev != null &&
                        prev.earningsBasis != null &&
                        prev.netIncome12m != null && prev.netIncome12m > 0.0 &&
                        prev.equity != null && prev.equity > 0.0 &&
                        cap != null && cap > 0.0
                    val pe = if (hasCvmBasis) cap!! / prev!!.netIncome12m!! else row.pe
                    val pb = if (hasCvmBasis) cap!! / prev!!.equity!! else row.pb
                    val roe = if (hasCvmBasis) prev!!.netIncome12m!! / prev.equity!! else row.roe
                    val yoy = ttmSummary(prev?.quarterlyJson, prev?.earningsHistoryJson).yoy
                        ?: prev?.earningsYoy
                    // Do not let revenue CAGR stand in for earnings growth when CVM
                    // already proved the company is losing money / inconsistent.
                    val revCagr = if (
                        prev?.earningsHistoryJson != null && prev.earningsHistoryJson != "{}" &&
                        prev.earningsCagr5y == null && prev.earningsConsistent == false
                    ) {
                        null
                    } else {
                        row.cagr5y
                    }

                    val financials = Financials(
                        ticker = row.ticker,
                        market = Market.BR,
                        sector = prevAssets[row.ticker]?.sector,
                        subsector = prevAssets[row.ticker]?.subsector,
                        price = row.price ?: 0.0,
                        pe = pe,
                        pb = pb,
                        roe = roe,
                        roic = row.roic,
                        dividendYield = row.dividendYield,
                        cagr5y = revCagr,
                        earningsCagr5y = prev?.earningsCagr5y,
                        earningsConsistent = prev?.earningsConsistent,
                        earningsYoy = yoy,
                        netDebt = prev?.netDebt,
                        totalDebt = null,
                        cashAndEquivalents = null,
                        equity = prev?.equity,
                        netIncome12m = prev?.netIncome12m,
                        sharesOutstanding = prev?.sharesOutstanding,
                        marketCap = cap,
                        liquidity = row.liquidity,
                    )
                    val score = engine.score(financials)
                    FundamentalsEntity(
                        ticker = row.ticker,
                        pe = pe,
                        pb = pb,
                        roe = roe,
                        roic = row.roic,
                        dividendYield = row.dividendYield,
                        cagr5y = row.cagr5y,
                        earningsCagr5y = prev?.earningsCagr5y,
                        earningsConsistent = prev?.earningsConsistent,
                        earningsHistoryJson = prev?.earningsHistoryJson,
                        equityControllers = prev?.equityControllers,
                        earningsBasis = prev?.earningsBasis,
                        earningsYoy = yoy,
                        quarterlyJson = prev?.quarterlyJson,
                        ttmNetIncome = prev?.ttmNetIncome,
                        ttmPrevious = prev?.ttmPrevious,
                        ttmQuarter = prev?.ttmQuarter,
                        alertFlags = LynchFlag.toCodes(score.flags),
                        pegy = score.pegy,
                        netDebt = prev?.netDebt,
                        netCashToMarketCap = score.netCashToMarketCap,
                        equity = prev?.equity,
                        netIncome12m = prev?.netIncome12m,
                        sharesOutstanding = prev?.sharesOutstanding,
                        dividendPerShare = deriveDps(row.dividendYield, row.price, prev?.dividendPerShare),
                        liquidity = row.liquidity,
                        lynchScore = score.totalScore,
                        lynchCategory = score.category.label,
                        overallRank = null,
                        sectorRank = null,
                        breakdownJson = encodeBreakdown(score.components),
                    )
                }
            )
            valid.size
        }
    }

    // -----------------------------------------------------------------
    // B3: details enrichment (slow queue)
    // -----------------------------------------------------------------

    suspend fun applyB3Details(ticker: String, details: B3Details): Boolean = tx {
        val asset = assetDao.getByTicker(ticker) ?: return@tx false
        val prev = fundamentalsDao.getByTicker(ticker)

        val price = asset.price
        val normalizedShares =
            Units.individualShares(ticker, price, details.marketCap, details.shares)
        val marketCap = details.marketCap
            ?: Units.marketCap(ticker, price, normalizedShares)
            ?: asset.marketCap
        val shares = normalizedShares
            ?: Units.sharesFromMarketCap(ticker, details.marketCap, price)
            ?: prev?.sharesOutstanding

        // Keep CVM parent-company equity & TTM income when already ingested so
        // B3DetailsWorker never overwrites audited CVM figures with Fundamentus'.
        val hasCvmBasis = prev?.earningsBasis != null &&
            prev.netIncome12m != null && prev.equity != null
        val implied = impliedIncome(prev?.pe, marketCap)
        val reportedIncome = if (hasCvmBasis) prev?.netIncome12m else (details.netIncome12m ?: prev?.netIncome12m)
        val netIncome = when {
            hasCvmBasis -> prev?.netIncome12m
            implied == null || implied <= 0.0 -> reportedIncome
            reportedIncome == null || reportedIncome <= 0.0 -> implied
            kotlin.math.abs(reportedIncome / implied - 1.0) > 0.15 -> implied
            else -> reportedIncome
        }

        val equity = if (hasCvmBasis) prev?.equity else (details.equity ?: prev?.equity)
        val yoy = ttmSummary(prev?.quarterlyJson, prev?.earningsHistoryJson).yoy ?: prev?.earningsYoy
        val financials = Financials(
            ticker = ticker,
            market = Market.BR,
            sector = details.sector ?: asset.sector,
            subsector = details.subsector ?: asset.subsector,
            price = price ?: 0.0,
            pe = prev?.pe,
            pb = prev?.pb,
            roe = prev?.roe,
            roic = prev?.roic,
            dividendYield = prev?.dividendYield,
            cagr5y = prev?.cagr5y,
            earningsCagr5y = prev?.earningsCagr5y,
            earningsConsistent = prev?.earningsConsistent,
            earningsYoy = yoy,
            netDebt = details.netDebt ?: prev?.netDebt,
            totalDebt = null,
            cashAndEquivalents = details.cash,
            equity = equity,
            netIncome12m = netIncome,
            sharesOutstanding = shares,
            marketCap = marketCap,
            liquidity = prev?.liquidity,
        )
        val score = engine.score(financials)
        coherenceWarning(ticker, "B3", prev?.pe, prev?.pb, prev?.roe, expectedPe = null)

        assetDao.upsert(
            asset.copy(
                name = details.name ?: asset.name,
                sector = details.sector ?: asset.sector,
                subsector = details.subsector ?: asset.subsector,
                marketCap = marketCap,
                fundamentalsUpdatedAt = System.currentTimeMillis(),
            )
        )

        fundamentalsDao.upsert(
            FundamentalsEntity(
                ticker = ticker,
                pe = prev?.pe,
                pb = prev?.pb,
                roe = prev?.roe,
                roic = prev?.roic,
                earningsCagr5y = prev?.earningsCagr5y,
                earningsConsistent = prev?.earningsConsistent,
                earningsHistoryJson = prev?.earningsHistoryJson,
                equityControllers = prev?.equityControllers,
                earningsBasis = prev?.earningsBasis,
                earningsYoy = yoy,
                quarterlyJson = prev?.quarterlyJson,
                ttmNetIncome = prev?.ttmNetIncome,
                ttmPrevious = prev?.ttmPrevious,
                ttmQuarter = prev?.ttmQuarter,
                alertFlags = LynchFlag.toCodes(score.flags),
                dividendYield = prev?.dividendYield,
                cagr5y = prev?.cagr5y,
                pegy = score.pegy,
                netDebt = details.netDebt ?: prev?.netDebt,
                netCashToMarketCap = score.netCashToMarketCap,
                equity = equity,
                netIncome12m = netIncome,
                sharesOutstanding = shares,
                dividendPerShare = prev?.dividendPerShare,
                liquidity = prev?.liquidity,
                lynchScore = score.totalScore,
                lynchCategory = score.category.label,
                overallRank = null,
                sectorRank = null,
                breakdownJson = encodeBreakdown(score.components),
            )
        )
        true
    }

    // -----------------------------------------------------------------
    // US: SEC balances (slow queue)
    // -----------------------------------------------------------------

    suspend fun applySecFundamentals(ticker: String, sec: SecFundamentals): Boolean = tx {
        val asset = assetDao.getByTicker(ticker) ?: return@tx false
        val prev = fundamentalsDao.getByTicker(ticker)

        val price = asset.price
        val shares = sec.sharesOutstanding ?: prev?.sharesOutstanding
        val marketCap = when {
            price != null && price > 0.0 && shares != null && shares > 0.0 -> price * shares
            else -> asset.marketCap
        }

        val earningsFromMap = if (sec.netIncomeByYear.isNotEmpty()) {
            CvmEarnings.from(sec.netIncomeByYear)
        } else {
            null
        }
        val historyJson = if (sec.netIncomeByYear.isNotEmpty()) {
            encodeEarnings(earningsFromMap?.netIncomeByYear ?: sec.netIncomeByYear)
        } else {
            prev?.earningsHistoryJson
        }
        val quarterlyJson = encodeQuarters(sec.quarterlyNetIncome) ?: prev?.quarterlyJson ?: "{}"
        val ttm = ttmSummary(quarterlyJson, historyJson)

        val annualIncome = sec.netIncomeHistory.lastOrNull()
        val netIncome = ttm.ttmCurrent?.takeIf {
            // Sanity gate against partial/broken quarterly sums vs latest 10-K.
            annualIncome == null || annualIncome <= 0.0 ||
                (it > 0.0 && (it / annualIncome) in 0.25..4.0)
        } ?: annualIncome ?: prev?.netIncome12m

        val equity = sec.equity ?: prev?.equity
        val cash = sec.cash
        val totalDebt = sec.totalDebt
        val netCash = if (cash != null && totalDebt != null) cash - totalDebt else null
        val netDebt = netCash?.let { -it } ?: prev?.netDebt

        val cagr = earningsFromMap?.cagr5y
            ?: cagrFromNetIncome(sec.netIncomeHistory)
            ?: prev?.earningsCagr5y
        val consistent = earningsFromMap?.consistent ?: if (sec.netIncomeHistory.size >= 2) {
            sec.netIncomeHistory.all { it > 0.0 }
        } else {
            prev?.earningsConsistent
        }
        val yoy = ttm.yoy ?: run {
            val history = sec.netIncomeHistory
            if (history.size < 2) return@run prev?.earningsYoy
            val previous = history[history.size - 2]
            if (previous <= 0.0) null else history.last() / previous - 1.0
        }
        val roe = if (netIncome != null && equity != null && equity != 0.0) netIncome / equity else prev?.roe
        val pe = if (netIncome != null && netIncome > 0.0 && marketCap != null && marketCap > 0.0) marketCap / netIncome else prev?.pe
        val pb = if (marketCap != null && marketCap > 0.0 && equity != null && equity != 0.0) marketCap / equity else prev?.pb
        val dy = if (sec.dividendPerShare != null && price != null && price > 0.0) sec.dividendPerShare / price else prev?.dividendYield

        val financials = Financials(
            ticker = ticker,
            market = Market.US,
            sector = asset.sector,
            subsector = asset.subsector,
            price = price ?: 0.0,
            pe = pe,
            pb = pb,
            roe = roe,
            roic = prev?.roic,
            dividendYield = dy,
            cagr5y = cagr,
            earningsCagr5y = cagr,
            earningsConsistent = consistent,
            earningsYoy = yoy,
            netDebt = netDebt,
            totalDebt = totalDebt,
            cashAndEquivalents = cash,
            equity = equity,
            netIncome12m = netIncome,
            sharesOutstanding = shares,
            marketCap = marketCap,
            liquidity = prev?.liquidity,
        )
        val score = engine.score(financials)

        assetDao.upsert(
            asset.copy(
                name = sec.entityName ?: asset.name,
                marketCap = marketCap,
                fundamentalsUpdatedAt = System.currentTimeMillis(),
            )
        )

        fundamentalsDao.upsert(
            FundamentalsEntity(
                ticker = ticker,
                pe = pe,
                pb = pb,
                roe = roe,
                roic = prev?.roic,
                earningsCagr5y = cagr,
                earningsConsistent = consistent,
                earningsHistoryJson = historyJson,
                equityControllers = prev?.equityControllers,
                earningsBasis = EarningsBasis.CONSOLIDATED.name,
                earningsYoy = yoy,
                quarterlyJson = quarterlyJson,
                ttmNetIncome = ttm.ttmCurrent ?: netIncome,
                ttmPrevious = ttm.ttmPrevious,
                ttmQuarter = ttm.latestQuarter,
                alertFlags = LynchFlag.toCodes(score.flags),
                dividendYield = dy,
                cagr5y = cagr,
                pegy = score.pegy,
                netDebt = netDebt,
                netCashToMarketCap = score.netCashToMarketCap,
                equity = equity,
                netIncome12m = netIncome,
                sharesOutstanding = shares,
                dividendPerShare = sec.dividendPerShare ?: prev?.dividendPerShare,
                liquidity = prev?.liquidity,
                lynchScore = score.totalScore,
                lynchCategory = score.category.label,
                overallRank = null,
                sectorRank = null,
                breakdownJson = encodeBreakdown(score.components),
            )
        )
        true
    }

    // -----------------------------------------------------------------
    // Prices (fast queue, both markets)
    // -----------------------------------------------------------------

    suspend fun applyPrice(ticker: String, market: Market, price: Double, timestampSec: Long?) {
        if (price <= 0.0 || !price.isFinite()) return
        tx {
            val asset = assetDao.getByTicker(ticker) ?: return@tx
            val prev = fundamentalsDao.getByTicker(ticker)

            val shares = prev?.sharesOutstanding

            Units.detectMultiplier(ticker, price, shares, asset.marketCap)?.let { factor ->
                SyncEventLog.log(
                    "B3 $ticker: valor de mercado $factor vezes o informado — possível " +
                        "Unit ausente de Units.MULTIPLIER",
                )
            }

            val marketCap = when {
                Units.isUnitTicker(ticker) && asset.marketCap != null &&
                    asset.price != null && asset.price > 0.0 ->
                    asset.marketCap * (price / asset.price)

                else -> Units.marketCap(ticker, price, shares) ?: asset.marketCap
            }
            val netIncome = prev?.netIncome12m
            val equity = prev?.equity

            val pe = if (netIncome != null && netIncome > 0.0 && marketCap != null) marketCap / netIncome else prev?.pe
            val pb = if (marketCap != null && equity != null && equity != 0.0) marketCap / equity else prev?.pb
            val dy = if (prev?.dividendPerShare != null && price > 0.0) prev.dividendPerShare / price else prev?.dividendYield

            assetDao.updatePrice(ticker, price, marketCap, System.currentTimeMillis())

            val hasFundamentals = prev != null && (
                prev.pe != null || prev.roe != null || prev.netIncome12m != null ||
                    prev.equity != null || prev.pb != null
                )

            if (prev != null && hasFundamentals) {
                val yoy = ttmSummary(prev.quarterlyJson, prev.earningsHistoryJson).yoy ?: prev.earningsYoy
                val financials = Financials(
                    ticker = ticker,
                    market = market,
                    sector = asset.sector,
                    subsector = asset.subsector,
                    price = price,
                    pe = pe,
                    pb = pb,
                    roe = prev.roe,
                    earningsCagr5y = prev.earningsCagr5y,
                    earningsConsistent = prev.earningsConsistent,
                    earningsYoy = yoy,
                    roic = prev.roic,
                    dividendYield = dy,
                    cagr5y = prev.cagr5y,
                    netDebt = prev.netDebt,
                    totalDebt = null,
                    cashAndEquivalents = null,
                    equity = equity,
                    netIncome12m = netIncome,
                    sharesOutstanding = shares,
                    marketCap = marketCap,
                    liquidity = prev.liquidity,
                )
                val score = engine.score(financials)
                fundamentalsDao.upsert(
                    prev.copy(
                        pe = pe,
                        pb = pb,
                        dividendYield = dy,
                        earningsYoy = yoy,
                        alertFlags = LynchFlag.toCodes(score.flags),
                        pegy = score.pegy,
                        netCashToMarketCap = score.netCashToMarketCap,
                        lynchScore = score.totalScore,
                        lynchCategory = score.category.label,
                        breakdownJson = encodeBreakdown(score.components),
                    )
                )
            }
        }
    }

    // -----------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------

    private fun cagrFromNetIncome(history: List<Double>): Double? {
        if (history.size < 2) return null
        val first = history.first()
        val last = history.last()
        if (first <= 0.0 || last <= 0.0) return null
        val years = (history.size - 1).toDouble()
        return Math.pow(last / first, 1.0 / years) - 1.0
    }

    /** DPS ≈ DY × price (both from the same snapshot), falling back to the previous value. */
    private fun deriveDps(dividendYield: Double?, price: Double?, previous: Double?): Double? {
        if (dividendYield != null && price != null && price > 0.0) {
            val dps = dividendYield * price
            if (dps > 0.0) return dps
        }
        return previous
    }

    /** Year→net-income map serialized with string keys (JSON object keys). */
    private fun encodeEarnings(byYear: Map<Int, Double>): String? =
        runCatching {
            json.encodeToString(byYear.entries.associate { it.key.toString() to it.value })
        }.getOrNull()

    private fun encodeBreakdown(components: List<ScoreComponent>): String? =
        runCatching { json.encodeToString(components) }.getOrNull()

    private companion object {
        /** Stay well below SQLite's 999 bind-parameter limit. */
        const val SQL_CHUNK = 400
        const val MIN_VALID_B3_UNIVERSE = 100
    }
}
