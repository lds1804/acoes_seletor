package com.lynchscreener.domain

import com.lynchscreener.domain.model.AssetClass
import com.lynchscreener.domain.model.CompanyScoringInput
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.RawPeriod
import com.lynchscreener.domain.model.SplitEvent
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Pure accounting metric calculator built exclusively from raw financial statements
 * and daily market snapshots.
 *
 * Rules enforced:
 *  - ZERO silent `?: 0.0` on missing `totalDebt`, `cashAndEquivalents`, or `capex`.
 *  - Sign-normalized `FCF = OCF - abs(capex)` and `EffectiveTaxRate` across both
 *    CVM (often negative CapEx/tax outflows) and SEC EDGAR (often positive outflows).
 *  - Calendar-agnostic: uses real elapsed years (`days / 365.25`) in log-linear
 *    EPS growth regression and handles 52/53-week non-calendar fiscal years.
 *  - Capital-negative compounder detection (`InvestedCapital <= 0 && NOPAT > 0`)
 *    without numerical explosion.
 */
object FundamentalMetricsCalculator {

    const val MIN_TAX_RATE = 0.15
    const val MAX_TAX_RATE = 0.35
    const val DEFAULT_TAX_RATE = 0.25
    const val PEGY_GROWTH_CAP = 0.35
    const val PEGY_DY_CAP = 0.08

    data class ComputedMetrics(
        val ticker: String,
        val market: Market,
        val sector: String?,
        val assetClass: AssetClass,
        val price: Double?,
        val effectiveShares: Double?,
        val marketCap: Double?,
        val enterpriseValue: Double?,
        val pe: Double?,
        val pb: Double?,
        val pbAdjustedByRoe: Double?,
        val evToEbit: Double?,
        val fcf: Double?,
        val adjFcf: Double?,
        val fcfYield: Double?,
        val effectiveTaxRate: Double,
        val nopat: Double?,
        val investedCapital: Double?,
        val roic: Double?,
        val roic3yAvg: Double?,
        val isCapitalNegativeCompounder: Boolean,
        val roe: Double?,
        val roe3yAvg: Double?,
        val roe5yStdDev: Double?,
        val cashConversion: Double?,
        val cashConversion3y: Double?,
        val robustGrowth: Double?,
        val pegy: Double?,
        val dividendYieldTtm: Double?,
        val revenueYoY: Double?,
        val earningsYoY: Double?,
        val marginDeltaYoY: Double?,
        val netDebtToEbit: Double?,
        val netCashToMarketCap: Double?,
        val shareDilution3y: Double?,
        val normalizedEbit: Double?,
        val evToNormalizedEbit: Double?,
        val peNormalized: Double?,
        val profitConsistencyRatio: Double?,
        val earningsVolatility: Double?,
        val payoutCoherence: Double?,
        val lossYearsInLast5: Int,
        val validAnnualCount: Int,
        val ttmLabel: String?,
        val ttmNetIncome: Double?,
        val ttmPreviousNetIncome: Double?,
        val ttmRevenue: Double?,
        val ttmEbit: Double?,
        val ttmOcf: Double?,
        val ttmCapex: Double?,
        val latestEquity: Double?,
        val latestDebt: Double?,
        val latestCash: Double?,
        val maxConsecutiveShareJump: Double?,
        val annualNetIncomeHistory: Map<Int, Double>,
    )

    fun compute(
        input: CompanyScoringInput,
        asOfDate: String? = null,
    ): ComputedMetrics {
        val splits = input.snapshot.splits
        val series = TtmReconstructor.reconstruct(input.periods, splits, asOfDate)
        val ttm = series.currentTtm
        val prior = series.priorTtm
        val bal = series.latestBalance
        val priorBal = series.priorYearBalance

        val price = input.snapshot.price?.takeIf { it > 0.0 && it.isFinite() }
        // Period-end basic/common shares win for MarketCap / P/VP; diluted is fallback only.
        val effectiveShares = input.snapshot.sharesOutstanding?.takeIf { it > 0.0 }
            ?: series.latestPeriodEndShares
            ?: series.latestDilutedShares

        val unitDivisor = if (input.market == Market.BR) Units.shareCountDivisor(input.ticker) else 1
        val marketCap = input.snapshot.marketCap?.takeIf { it > 0.0 && it.isFinite() }
            ?: if (price != null && effectiveShares != null) {
                price * effectiveShares / unitDivisor
            } else {
                null
            }

        val debt = bal?.totalDebt?.takeIf { it.isFinite() }
        val cash = bal?.cashAndEquivalents?.takeIf { it.isFinite() }
        val equity = bal?.shareholdersEquity?.takeIf { it.isFinite() }
        val minority = bal?.minorityInterest?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0

        // Enterprise Value: NEVER fabricate totalDebt=0 or cash=0 when missing.
        val ev = if (marketCap != null && debt != null && cash != null) {
            marketCap + debt + minority - cash
        } else {
            null
        }

        val pe = if (marketCap != null && ttm?.netIncome != null && ttm.netIncome > 0.0) {
            marketCap / ttm.netIncome
        } else {
            null
        }

        val pb = if (marketCap != null && equity != null && equity > 0.0) {
            marketCap / equity
        } else {
            null
        }

        // Double-negative guard: NEVER produce positive ROE from (-loss) / (-equity).
        val roe = if (ttm?.netIncome != null && equity != null && equity > 0.0) {
            ttm.netIncome / equity
        } else {
            null
        }

        val evToEbit = if (ev != null && ev > 0.0 && ttm?.ebit != null && ttm.ebit > 0.0) {
            ev / ttm.ebit
        } else {
            null
        }

        // FCF & AdjFCF: NEVER silently treat missing capex as 0.0.
        val fcf = if (ttm?.operatingCashFlow != null && ttm.capex != null) {
            ttm.operatingCashFlow - abs(ttm.capex)
        } else {
            null
        }
        val adjFcf = if (fcf != null) {
            val sbc = if (input.market == Market.US) {
                ttm?.stockBasedCompensation?.let { abs(it) } ?: 0.0
            } else {
                ttm?.stockBasedCompensation?.let { abs(it) } ?: 0.0
            }
            fcf - sbc
        } else {
            null
        }

        val fcfYield = if (ev != null && ev > 0.0 && adjFcf != null) {
            adjFcf / ev
        } else {
            null
        }

        val taxRate = effectiveTaxRate(
            taxExpense = ttm?.taxExpense,
            pretaxIncome = ttm?.pretaxIncome,
            netIncome = ttm?.netIncome,
        )
        val nopat = ttm?.ebit?.let { it * (1.0 - taxRate) }

        val icCurr = investedCapital(debt, equity, minority, cash)
        val icPrev = priorBal?.let {
            investedCapital(
                debt = it.totalDebt,
                equity = it.shareholdersEquity,
                minority = it.minorityInterest?.takeIf { m -> m > 0.0 } ?: 0.0,
                cash = it.cashAndEquivalents,
            )
        }
        val avgIc = when {
            icCurr != null && icPrev != null && icCurr > 0.0 && icPrev > 0.0 -> (icCurr + icPrev) / 2.0
            else -> icCurr
        }

        val isCapitalNegativeTtm = avgIc != null && avgIc <= 0.0 && nopat != null && nopat > 0.0
        val roic = if (nopat != null && avgIc != null && avgIc > 0.0) nopat / avgIc else null

        // Multi-year ROIC (last 3 annuals)
        val recent3Annuals = series.annuals.takeLast(3)
        var capNegAnnualCount = 0
        val annualRoics = ArrayList<Double>(3)
        for (i in series.annuals.indices) {
            if (i < series.annuals.size - 3) continue
            val p = series.annuals[i]
            val pPrev = series.annuals.getOrNull(i - 1)
            val pTax = effectiveTaxRate(p.taxExpense, p.pretaxIncome, p.netIncome)
            val pNopat = p.ebit?.let { it * (1.0 - pTax) } ?: continue
            val pIcCurr = investedCapital(
                p.totalDebt,
                p.shareholdersEquity,
                p.minorityInterest?.takeIf { m -> m > 0.0 } ?: 0.0,
                p.cashAndEquivalents,
            ) ?: continue
            val pIcPrev = pPrev?.let {
                investedCapital(
                    it.totalDebt,
                    it.shareholdersEquity,
                    it.minorityInterest?.takeIf { m -> m > 0.0 } ?: 0.0,
                    it.cashAndEquivalents,
                )
            }
            val pAvgIc = if (pIcPrev != null && pIcCurr > 0.0 && pIcPrev > 0.0) {
                (pIcCurr + pIcPrev) / 2.0
            } else {
                pIcCurr
            }
            if (pAvgIc <= 0.0 && pNopat > 0.0) {
                capNegAnnualCount++
            } else if (pAvgIc > 0.0) {
                annualRoics.add(pNopat / pAvgIc)
            }
        }
        val isCapitalNegativeCompounder = isCapitalNegativeTtm || (capNegAnnualCount >= 2 && annualRoics.isEmpty())
        val roic3yAvg = if (annualRoics.isNotEmpty()) annualRoics.average() else roic

        // Multi-year ROE (for financials)
        val annualRoes3 = recent3Annuals.mapNotNull { p ->
            if (p.netIncome != null && p.shareholdersEquity != null && p.shareholdersEquity > 0.0) {
                p.netIncome / p.shareholdersEquity
            } else {
                null
            }
        }
        val roe3yAvg = if (annualRoes3.isNotEmpty()) annualRoes3.average() else roe

        val annualRoes5 = series.annuals.takeLast(5).mapNotNull { p ->
            if (p.netIncome != null && p.shareholdersEquity != null && p.shareholdersEquity > 0.0) {
                p.netIncome / p.shareholdersEquity
            } else {
                null
            }
        }
        val roe5yStdDev = if (annualRoes5.size >= 3) stdDev(annualRoes5) else null

        val pbAdjustedByRoe = if (pb != null && roe3yAvg != null && roe3yAvg > 0.0) {
            pb / roe3yAvg
        } else if (pb != null && roe != null && roe > 0.0) {
            pb / roe
        } else {
            null
        }

        // Cash conversion (TTM & 2–3y average)
        val cashConversionTtm = if (adjFcf != null && ttm?.netIncome != null && ttm.netIncome > 0.0) {
            adjFcf / ttm.netIncome
        } else {
            null
        }
        val annualCashConversions = recent3Annuals.mapNotNull { p ->
            if (p.operatingCashFlow != null && p.capex != null && p.netIncome != null && p.netIncome > 0.0) {
                val pFcf = p.operatingCashFlow - abs(p.capex) - (p.stockBasedCompensation?.let { abs(it) } ?: 0.0)
                pFcf / p.netIncome
            } else {
                null
            }
        }
        val cashConversion3y = if (annualCashConversions.size >= 2) {
            annualCashConversions.average()
        } else {
            annualCashConversions.firstOrNull() ?: cashConversionTtm
        }

        // Dividend yield TTM: prefer market snapshot DY; fallback to cash dividends paid / MarketCap.
        val dyTtm = input.snapshot.dividendYieldTtm?.takeIf { it >= 0.0 && it.isFinite() }
            ?: if (marketCap != null && ttm?.dividendsPaid != null) {
                abs(ttm.dividendsPaid) / marketCap
            } else {
                null
            }

        // Robust growth: log-linear regression on split-adjusted diluted EPS over 5–7 annuals
        val robustGrowth = computeRobustGrowth(series.annuals.takeLast(7), splits)

        val pegy = computePegy(pe, robustGrowth, dyTtm)

        // Momentum: Revenue YoY, Earnings YoY, Operating Margin Delta YoY
        val revenueYoY = if (ttm?.revenue != null && prior?.revenue != null && prior.revenue > 0.0) {
            (ttm.revenue / prior.revenue) - 1.0
        } else {
            null
        }
        val earningsYoY = if (ttm?.netIncome != null && prior?.netIncome != null && prior.netIncome > 0.0) {
            (ttm.netIncome / prior.netIncome) - 1.0
        } else {
            null
        }
        val currentOpMargin = if (ttm?.ebit != null && ttm.revenue != null && ttm.revenue > 0.0) {
            ttm.ebit / ttm.revenue
        } else {
            null
        }
        val priorOpMargin = if (prior?.ebit != null && prior.revenue != null && prior.revenue > 0.0) {
            prior.ebit / prior.revenue
        } else {
            null
        }
        val marginDeltaYoY = if (currentOpMargin != null && priorOpMargin != null) {
            currentOpMargin - priorOpMargin
        } else {
            null
        }

        // Balance sheet strength
        val netDebtToEbit = if (debt != null && cash != null && ttm?.ebit != null && ttm.ebit > 0.0) {
            (debt - cash) / ttm.ebit
        } else {
            null
        }
        val netCashToMarketCap = if (input.assetClass != AssetClass.FINANCIAL && debt != null && cash != null && marketCap != null) {
            (cash - debt) / marketCap
        } else {
            null
        }

        // Share dilution over ~3 years (annualized; negative = net buybacks)
        val shareDilution3y = computeShareDilution3y(series.splitAdjustedAnnualShares)
        val maxConsecutiveShareJump = computeMaxShareJump(series.splitAdjustedAnnualShares)

        // Cyclical normalized cycle earnings (5–10y median margin × current revenue)
        val cycleAnnuals = series.annuals.takeLast(10)
        val opMargins = cycleAnnuals.mapNotNull { p ->
            if (p.ebit != null && p.revenue != null && p.revenue > 0.0) p.ebit / p.revenue else null
        }
        val medianOpMargin = median(opMargins)
        val normalizedEbit = if (ttm?.revenue != null && ttm.revenue > 0.0 && medianOpMargin != null && medianOpMargin > 0.0) {
            ttm.revenue * medianOpMargin
        } else {
            null
        }
        val evToNormalizedEbit = if (ev != null && ev > 0.0 && normalizedEbit != null && normalizedEbit > 0.0) {
            ev / normalizedEbit
        } else {
            null
        }

        val netMargins = cycleAnnuals.mapNotNull { p ->
            if (p.netIncome != null && p.revenue != null && p.revenue > 0.0) p.netIncome / p.revenue else null
        }
        val medianNetMargin = median(netMargins)
        val normalizedNetIncome = if (ttm?.revenue != null && ttm.revenue > 0.0 && medianNetMargin != null && medianNetMargin > 0.0) {
            ttm.revenue * medianNetMargin
        } else {
            null
        }
        val peNormalized = if (marketCap != null && normalizedNetIncome != null && normalizedNetIncome > 0.0) {
            marketCap / normalizedNetIncome
        } else {
            null
        }

        // Financial quality metrics
        val last5Annuals = series.annuals.takeLast(5)
        val lossYearsInLast5 = last5Annuals.count { (it.netIncome ?: 0.0) <= 0.0 && it.netIncome != null }
        val profitYearsWithData = last5Annuals.mapNotNull { it.netIncome }
        val profitConsistencyRatio = if (profitYearsWithData.isNotEmpty()) {
            profitYearsWithData.count { it > 0.0 }.toDouble() / profitYearsWithData.size.toDouble()
        } else {
            null
        }
        val earningsVolatility = if (profitYearsWithData.size >= 3) {
            val meanAbs = profitYearsWithData.map { abs(it) }.average()
            if (meanAbs > 0.0) stdDev(profitYearsWithData) / meanAbs else null
        } else {
            null
        }
        val payoutCoherence = computePayoutCoherence(ttm?.dividendsPaid, ttm?.netIncome)

        val annualHistory = LinkedHashMap<Int, Double>(series.annuals.size)
        for (p in series.annuals) {
            val yr = p.periodEnd.take(4).toIntOrNull()
            val ni = p.netIncome
            if (yr != null && ni != null) {
                annualHistory[yr] = ni
            }
        }

        return ComputedMetrics(
            ticker = input.ticker,
            market = input.market,
            sector = input.sector,
            assetClass = input.assetClass,
            price = price,
            effectiveShares = effectiveShares,
            marketCap = marketCap,
            enterpriseValue = ev,
            pe = pe,
            pb = pb,
            pbAdjustedByRoe = pbAdjustedByRoe,
            evToEbit = evToEbit,
            fcf = fcf,
            adjFcf = adjFcf,
            fcfYield = fcfYield,
            effectiveTaxRate = taxRate,
            nopat = nopat,
            investedCapital = avgIc,
            roic = roic,
            roic3yAvg = roic3yAvg,
            isCapitalNegativeCompounder = isCapitalNegativeCompounder,
            roe = roe,
            roe3yAvg = roe3yAvg,
            roe5yStdDev = roe5yStdDev,
            cashConversion = cashConversionTtm,
            cashConversion3y = cashConversion3y,
            robustGrowth = robustGrowth,
            pegy = pegy,
            dividendYieldTtm = dyTtm,
            revenueYoY = revenueYoY,
            earningsYoY = earningsYoY,
            marginDeltaYoY = marginDeltaYoY,
            netDebtToEbit = netDebtToEbit,
            netCashToMarketCap = netCashToMarketCap,
            shareDilution3y = shareDilution3y,
            normalizedEbit = normalizedEbit,
            evToNormalizedEbit = evToNormalizedEbit,
            peNormalized = peNormalized,
            profitConsistencyRatio = profitConsistencyRatio,
            earningsVolatility = earningsVolatility,
            payoutCoherence = payoutCoherence,
            lossYearsInLast5 = lossYearsInLast5,
            validAnnualCount = series.annuals.size,
            ttmLabel = ttm?.label,
            ttmNetIncome = ttm?.netIncome,
            ttmPreviousNetIncome = prior?.netIncome,
            ttmRevenue = ttm?.revenue,
            ttmEbit = ttm?.ebit,
            ttmOcf = ttm?.operatingCashFlow,
            ttmCapex = ttm?.capex,
            latestEquity = equity,
            latestDebt = debt,
            latestCash = cash,
            maxConsecutiveShareJump = maxConsecutiveShareJump,
            annualNetIncomeHistory = annualHistory,
        )
    }

    /**
     * Effective tax rate clamped to `[0.15, 0.35]` (default `0.25`).
     *
     * Handles inverted signs automatically: CVM DRE `3.08` frequently reports tax
     * expense as negative (`pretax + tax = netIncome`), whereas SEC EDGAR reports
     * tax expense as positive (`pretax - tax = netIncome`).
     */
    fun effectiveTaxRate(
        taxExpense: Double?,
        pretaxIncome: Double?,
        netIncome: Double?,
    ): Double {
        if (taxExpense == null || pretaxIncome == null || pretaxIncome <= 0.0) {
            return DEFAULT_TAX_RATE
        }
        val normalizedTax = if (taxExpense < 0.0 && netIncome != null) {
            val errIfNegativeMeansExpense = abs((pretaxIncome + taxExpense) - netIncome)
            val errIfNegativeMeansBenefit = abs((pretaxIncome - taxExpense) - netIncome)
            if (errIfNegativeMeansExpense < errIfNegativeMeansBenefit) -taxExpense else taxExpense
        } else {
            taxExpense
        }
        return (normalizedTax / pretaxIncome).coerceIn(MIN_TAX_RATE, MAX_TAX_RATE)
    }

    private fun investedCapital(
        debt: Double?,
        equity: Double?,
        minority: Double,
        cash: Double?,
    ): Double? {
        if (debt == null || equity == null || cash == null) return null
        return debt + equity + minority - cash
    }

    /**
     * Log-linear OLS regression slope over `ln(EPS_diluted_split_adjusted)` across
     * the last 5–7 fiscal years, using actual elapsed years (`days / 365.25`) so
     * non-calendar fiscal years align cleanly.
     *
     * Falls back to median winsorized annual YoY changes when 1–2 years are non-positive.
     */
    fun computeRobustGrowth(
        annuals: List<RawPeriod>,
        splits: List<SplitEvent>,
    ): Double? {
        if (annuals.size < 3) return null

        val firstEnd = annuals.first().periodEnd
        val epsSeries = ArrayList<Pair<Double, Double>>(annuals.size) // (elapsedYears, eps)
        val allEps = ArrayList<Double>(annuals.size)

        for (p in annuals) {
            val ni = p.netIncome ?: continue
            val shares = (p.dilutedShares ?: p.periodEndShares)?.takeIf { it > 0.0 }
                ?.times(TtmReconstructor.cumulativeSplitFactor(p.periodEnd, splits))
            // Use EPS when shares are present; otherwise net income on identical basis.
            val perShare = if (shares != null) ni / shares else ni
            allEps.add(perShare)
            if (perShare > 0.0) {
                val days = TtmReconstructor.daysBetween(firstEnd, p.periodEnd)?.toDouble() ?: continue
                epsSeries.add((days / 365.25) to perShare)
            }
        }

        // Primary: OLS on ln(EPS) when every year (or at least 4 of 5+) is positive and no recent loss breaks log scale
        if (epsSeries.size == allEps.size && epsSeries.size >= 3) {
            val n = epsSeries.size
            var sumX = 0.0
            var sumY = 0.0
            for (i in 0 until n) {
                sumX += epsSeries[i].first
                sumY += ln(epsSeries[i].second)
            }
            val meanX = sumX / n
            val meanY = sumY / n
            var num = 0.0
            var den = 0.0
            for (i in 0 until n) {
                val dx = epsSeries[i].first - meanX
                val dy = ln(epsSeries[i].second) - meanY
                num += dx * dy
                den += dx * dx
            }
            if (den > 1e-9) {
                val slope = num / den
                val g = exp(slope) - 1.0
                if (g.isFinite()) return g
            }
        }

        // Fallback: median of winsorized annual YoY changes when 1–2 years had losses
        val yoyChanges = ArrayList<Double>(allEps.size)
        for (i in 1 until allEps.size) {
            val prev = allEps[i - 1]
            val curr = allEps[i]
            if (prev > 0.0) {
                val change = ((curr / prev) - 1.0).coerceIn(-0.60, 1.00)
                yoyChanges.add(change)
            }
        }
        return median(yoyChanges)
    }

    fun computePegy(pe: Double?, robustGrowth: Double?, dyTtm: Double?): Double? {
        if (pe == null || pe <= 0.0 || robustGrowth == null) return null
        val cappedGrowth = robustGrowth.coerceIn(0.0, PEGY_GROWTH_CAP)
        val cappedDy = (dyTtm ?: 0.0).coerceIn(0.0, PEGY_DY_CAP)
        val denomPct = (cappedGrowth + cappedDy) * 100.0
        // Require at least 1% combined growth+yield so near-zero denominators do not explode to 600+
        if (denomPct < 1.0) return null
        return pe / denomPct
    }

    private fun computeShareDilution3y(sharesByEnd: List<Pair<String, Double>>): Double? {
        if (sharesByEnd.size < 2) return null
        val latest = sharesByEnd.last()
        val targetIdx = (sharesByEnd.size - 4).coerceAtLeast(0)
        val base = sharesByEnd[targetIdx]
        if (base.second <= 0.0 || latest.second <= 0.0) return null
        val days = TtmReconstructor.daysBetween(base.first, latest.first)?.toDouble() ?: return null
        val years = days / 365.25
        if (years < 0.75) return null
        return (latest.second / base.second).pow(1.0 / years) - 1.0
    }

    private fun computeMaxShareJump(sharesByEnd: List<Pair<String, Double>>): Double? {
        if (sharesByEnd.size < 2) return null
        var maxJump = 0.0
        for (i in 1 until sharesByEnd.size) {
            val prev = sharesByEnd[i - 1].second
            val curr = sharesByEnd[i].second
            if (prev > 0.0 && curr > 0.0) {
                val jump = abs(curr / prev - 1.0)
                if (jump > maxJump) maxJump = jump
            }
        }
        return maxJump
    }

    /**
     * Payout coherence for financials: distance from a healthy 25%–65% payout band.
     * Lower is better (`0.0` inside `[0.25, 0.65]`; grows outside that band).
     */
    private fun computePayoutCoherence(dividendsPaid: Double?, netIncome: Double?): Double? {
        if (dividendsPaid == null || netIncome == null || netIncome <= 0.0) return null
        val payout = abs(dividendsPaid) / netIncome
        return when {
            payout in 0.25..0.65 -> 0.0
            payout < 0.25 -> 0.25 - payout
            else -> payout - 0.65
        }
    }

    internal fun median(values: List<Double>): Double? {
        val n = values.size
        if (n == 0) return null
        val arr = DoubleArray(n) { values[it] }
        arr.sort()
        val mid = n / 2
        return if (n % 2 == 1) arr[mid] else (arr[mid - 1] + arr[mid]) / 2.0
    }

    internal fun stdDev(values: List<Double>): Double {
        val n = values.size
        if (n < 2) return 0.0
        var sum = 0.0
        for (v in values) sum += v
        val mean = sum / n
        var sq = 0.0
        for (v in values) {
            val d = v - mean
            sq += d * d
        }
        return sqrt(sq / n)
    }
}
