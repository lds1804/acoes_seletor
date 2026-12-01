package com.lynchscreener.domain

import com.lynchscreener.domain.model.AssetClass
import com.lynchscreener.domain.model.CompanyScoringInput
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.RawPeriod
import com.lynchscreener.domain.model.SplitEvent
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Pure accounting metric calculator built exclusively from raw financial statements
 * and daily market snapshots.
 *
 * Hot-path optimized with direct index loops and primitive arrays so 1,000 companies
 * evaluate in single-digit milliseconds without intermediate collection GC churn.
 */
object FundamentalMetricsCalculator {

    const val MIN_TAX_RATE = 0.15
    const val MAX_TAX_RATE = 0.35
    const val DEFAULT_TAX_RATE = 0.25
    const val PEGY_GROWTH_CAP = 0.35
    const val PEGY_DY_CAP = 0.08

    class ComputedMetrics(
        val ticker: String,
        val market: Market,
        val sector: String?,
        val assetClass: AssetClass,
        internal val _price: Double,
        internal val _effectiveShares: Double,
        internal val _marketCap: Double,
        internal val _enterpriseValue: Double,
        internal val _pe: Double,
        internal val _pb: Double,
        internal val _pbAdjustedByRoe: Double,
        internal val _evToEbit: Double,
        internal val _fcf: Double,
        internal val _adjFcf: Double,
        internal val _fcfYield: Double,
        val effectiveTaxRate: Double,
        internal val _nopat: Double,
        internal val _investedCapital: Double,
        internal val _roic: Double,
        internal val _roic3yAvg: Double,
        val isCapitalNegativeCompounder: Boolean,
        internal val _roe: Double,
        internal val _roe3yAvg: Double,
        internal val _roe5yStdDev: Double,
        internal val _cashConversion: Double,
        internal val _cashConversion3y: Double,
        internal val _robustGrowth: Double,
        internal val _pegy: Double,
        internal val _dividendYieldTtm: Double,
        internal val _revenueYoY: Double,
        internal val _earningsYoY: Double,
        internal val _marginDeltaYoY: Double,
        internal val _netDebtToEbit: Double,
        internal val _netCashToMarketCap: Double,
        internal val _shareDilution3y: Double,
        internal val _normalizedEbit: Double,
        internal val _evToNormalizedEbit: Double,
        internal val _peNormalized: Double,
        internal val _profitConsistencyRatio: Double,
        internal val _earningsVolatility: Double,
        internal val _payoutCoherence: Double,
        val lossYearsInLast5: Int,
        val validAnnualCount: Int,
        val ttmLabel: String?,
        internal val _ttmNetIncome: Double,
        internal val _ttmPreviousNetIncome: Double,
        internal val _ttmRevenue: Double,
        internal val _ttmEbit: Double,
        internal val _ttmOcf: Double,
        internal val _ttmCapex: Double,
        internal val _latestEquity: Double,
        internal val _latestDebt: Double,
        internal val _latestCash: Double,
        internal val _maxConsecutiveShareJump: Double,
        val hasShareBasisMismatch: Boolean = false,
        val annualNetIncomeHistory: Map<Int, Double>,
    ) {
        val price: Double? get() = unbox(_price)
        val effectiveShares: Double? get() = unbox(_effectiveShares)
        val marketCap: Double? get() = unbox(_marketCap)
        val enterpriseValue: Double? get() = unbox(_enterpriseValue)
        val pe: Double? get() = unbox(_pe)
        val pb: Double? get() = unbox(_pb)
        val pbAdjustedByRoe: Double? get() = unbox(_pbAdjustedByRoe)
        val evToEbit: Double? get() = unbox(_evToEbit)
        val fcf: Double? get() = unbox(_fcf)
        val adjFcf: Double? get() = unbox(_adjFcf)
        val fcfYield: Double? get() = unbox(_fcfYield)
        val nopat: Double? get() = unbox(_nopat)
        val investedCapital: Double? get() = unbox(_investedCapital)
        val roic: Double? get() = unbox(_roic)
        val roic3yAvg: Double? get() = unbox(_roic3yAvg)
        val roe: Double? get() = unbox(_roe)
        val roe3yAvg: Double? get() = unbox(_roe3yAvg)
        val roe5yStdDev: Double? get() = unbox(_roe5yStdDev)
        val cashConversion: Double? get() = unbox(_cashConversion)
        val cashConversion3y: Double? get() = unbox(_cashConversion3y)
        val robustGrowth: Double? get() = unbox(_robustGrowth)
        val pegy: Double? get() = unbox(_pegy)
        val dividendYieldTtm: Double? get() = unbox(_dividendYieldTtm)
        val revenueYoY: Double? get() = unbox(_revenueYoY)
        val earningsYoY: Double? get() = unbox(_earningsYoY)
        val marginDeltaYoY: Double? get() = unbox(_marginDeltaYoY)
        val netDebtToEbit: Double? get() = unbox(_netDebtToEbit)
        val netCashToMarketCap: Double? get() = unbox(_netCashToMarketCap)
        val shareDilution3y: Double? get() = unbox(_shareDilution3y)
        val normalizedEbit: Double? get() = unbox(_normalizedEbit)
        val evToNormalizedEbit: Double? get() = unbox(_evToNormalizedEbit)
        val peNormalized: Double? get() = unbox(_peNormalized)
        val profitConsistencyRatio: Double? get() = unbox(_profitConsistencyRatio)
        val earningsVolatility: Double? get() = unbox(_earningsVolatility)
        val payoutCoherence: Double? get() = unbox(_payoutCoherence)
        val ttmNetIncome: Double? get() = unbox(_ttmNetIncome)
        val ttmPreviousNetIncome: Double? get() = unbox(_ttmPreviousNetIncome)
        val ttmRevenue: Double? get() = unbox(_ttmRevenue)
        val ttmEbit: Double? get() = unbox(_ttmEbit)
        val ttmOcf: Double? get() = unbox(_ttmOcf)
        val ttmCapex: Double? get() = unbox(_ttmCapex)
        val latestEquity: Double? get() = unbox(_latestEquity)
        val latestDebt: Double? get() = unbox(_latestDebt)
        val latestCash: Double? get() = unbox(_latestCash)
        val maxConsecutiveShareJump: Double? get() = unbox(_maxConsecutiveShareJump)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ComputedMetrics) return false
            return ticker == other.ticker &&
                market == other.market &&
                sector == other.sector &&
                assetClass == other.assetClass &&
                dEq(_price, other._price) &&
                dEq(_effectiveShares, other._effectiveShares) &&
                dEq(_marketCap, other._marketCap) &&
                dEq(_enterpriseValue, other._enterpriseValue) &&
                dEq(_pe, other._pe) &&
                dEq(_pb, other._pb) &&
                dEq(_pbAdjustedByRoe, other._pbAdjustedByRoe) &&
                dEq(_evToEbit, other._evToEbit) &&
                dEq(_fcf, other._fcf) &&
                dEq(_adjFcf, other._adjFcf) &&
                dEq(_fcfYield, other._fcfYield) &&
                effectiveTaxRate == other.effectiveTaxRate &&
                dEq(_nopat, other._nopat) &&
                dEq(_investedCapital, other._investedCapital) &&
                dEq(_roic, other._roic) &&
                dEq(_roic3yAvg, other._roic3yAvg) &&
                isCapitalNegativeCompounder == other.isCapitalNegativeCompounder &&
                dEq(_roe, other._roe) &&
                dEq(_roe3yAvg, other._roe3yAvg) &&
                dEq(_roe5yStdDev, other._roe5yStdDev) &&
                dEq(_cashConversion, other._cashConversion) &&
                dEq(_cashConversion3y, other._cashConversion3y) &&
                dEq(_robustGrowth, other._robustGrowth) &&
                dEq(_pegy, other._pegy) &&
                dEq(_dividendYieldTtm, other._dividendYieldTtm) &&
                dEq(_revenueYoY, other._revenueYoY) &&
                dEq(_earningsYoY, other._earningsYoY) &&
                dEq(_marginDeltaYoY, other._marginDeltaYoY) &&
                dEq(_netDebtToEbit, other._netDebtToEbit) &&
                dEq(_netCashToMarketCap, other._netCashToMarketCap) &&
                dEq(_shareDilution3y, other._shareDilution3y) &&
                dEq(_normalizedEbit, other._normalizedEbit) &&
                dEq(_evToNormalizedEbit, other._evToNormalizedEbit) &&
                dEq(_peNormalized, other._peNormalized) &&
                dEq(_profitConsistencyRatio, other._profitConsistencyRatio) &&
                dEq(_earningsVolatility, other._earningsVolatility) &&
                dEq(_payoutCoherence, other._payoutCoherence) &&
                lossYearsInLast5 == other.lossYearsInLast5 &&
                validAnnualCount == other.validAnnualCount &&
                ttmLabel == other.ttmLabel &&
                dEq(_ttmNetIncome, other._ttmNetIncome) &&
                dEq(_ttmPreviousNetIncome, other._ttmPreviousNetIncome) &&
                dEq(_ttmRevenue, other._ttmRevenue) &&
                dEq(_ttmEbit, other._ttmEbit) &&
                dEq(_ttmOcf, other._ttmOcf) &&
                dEq(_ttmCapex, other._ttmCapex) &&
                dEq(_latestEquity, other._latestEquity) &&
                dEq(_latestDebt, other._latestDebt) &&
                dEq(_latestCash, other._latestCash) &&
                dEq(_maxConsecutiveShareJump, other._maxConsecutiveShareJump) &&
                hasShareBasisMismatch == other.hasShareBasisMismatch &&
                annualNetIncomeHistory == other.annualNetIncomeHistory
        }

        override fun hashCode(): Int {
            var r = ticker.hashCode()
            r = 31 * r + market.hashCode()
            r = 31 * r + (sector?.hashCode() ?: 0)
            r = 31 * r + assetClass.hashCode()
            r = 31 * r + dHash(_pe)
            r = 31 * r + dHash(_roic)
            r = 31 * r + dHash(_robustGrowth)
            r = 31 * r + validAnnualCount
            return r
        }

        override fun toString(): String = "ComputedMetrics(ticker=$ticker, market=$market, pe=$pe, roic=$roic)"
    }

    private inline fun unbox(v: Double): Double? = if (v.isNaN()) null else v

    private inline fun dEq(a: Double, b: Double): Boolean = (a.isNaN() && b.isNaN()) || a == b

    private inline fun dHash(a: Double): Int = if (a.isNaN()) 0 else a.hashCode()

    fun compute(
        input: CompanyScoringInput,
        asOfDate: String? = null,
        growthWindowYears: Int = 7,
    ): ComputedMetrics = computeInto(input, asOfDate, growthWindowYears, scratchHolder.get())

    internal fun computeInto(
        input: CompanyScoringInput,
        asOfDate: String?,
        growthWindowYears: Int,
        scratch: MetricsScratch,
    ): ComputedMetrics {
        val splits = input.snapshot.splits
        val hasSplits = splits.isNotEmpty()
        val ttmScratch = scratch.ttmScratch
        TtmReconstructor.reconstructInto(input.periods, splits, asOfDate, ttmScratch)
        val annuals = ttmScratch.annuals
        val annualDays = ttmScratch.annualEpochDays
        val nAnn = annuals.size
        val bal = ttmScratch.latestBalance
        val priorBal = ttmScratch.priorYearBalance

        val hasTtm = ttmScratch.hasCurr
        val ttmRev = ttmScratch.currRevenue
        val ttmEbit = ttmScratch.currEbit
        val ttmNi = ttmScratch.currNetIncome
        val ttmOcf = ttmScratch.currOcf
        val ttmCapex = ttmScratch.currCapex
        val ttmSbc = ttmScratch.currSbc
        val ttmDiv = ttmScratch.currDividends
        val ttmTax = ttmScratch.currTax
        val ttmPretax = ttmScratch.currPretax
        val ttmLabel = if (hasTtm) ttmScratch.currLabel else null

        val priorRev = ttmScratch.priorRevenue
        val priorEbit = ttmScratch.priorEbit
        val priorNi = ttmScratch.priorNetIncome

        val pRaw = input.snapshot.price
        val price = if (pRaw != null && pRaw > 0.0 && pRaw.isFinite()) pRaw else Double.NaN
        val shSnapRaw = input.snapshot.sharesOutstanding
        val effectiveShares = if (shSnapRaw != null && shSnapRaw > 0.0) shSnapRaw
        else if (!ttmScratch.latestPeriodEndShares.isNaN()) ttmScratch.latestPeriodEndShares
        else ttmScratch.latestDilutedShares

        val unitDivisor = if (input.market == Market.BR) Units.shareCountDivisor(input.ticker) else 1
        val mcSnapRaw = input.snapshot.marketCap
        val marketCap = if (mcSnapRaw != null && mcSnapRaw > 0.0 && mcSnapRaw.isFinite()) mcSnapRaw
        else if (!price.isNaN() && !effectiveShares.isNaN()) price * effectiveShares / unitDivisor
        else Double.NaN

        val debtRaw = bal?.totalDebt
        val debt = if (debtRaw != null && debtRaw.isFinite()) debtRaw else Double.NaN
        val cashRaw = bal?.cashAndEquivalents
        val cash = if (cashRaw != null && cashRaw.isFinite()) cashRaw else Double.NaN
        val eqRaw = bal?.shareholdersEquity
        val equity = if (eqRaw != null && eqRaw.isFinite()) eqRaw else Double.NaN
        val minRaw = bal?.minorityInterest
        val minority = if (minRaw != null && minRaw.isFinite() && minRaw > 0.0) minRaw else 0.0

        // Enterprise Value: NEVER fabricate totalDebt=0 or cash=0 when missing.
        val ev = if (!marketCap.isNaN() && !debt.isNaN() && !cash.isNaN()) {
            marketCap + debt + minority - cash
        } else {
            Double.NaN
        }

        val pe = if (!marketCap.isNaN() && !ttmNi.isNaN() && ttmNi > 0.0) {
            marketCap / ttmNi
        } else {
            Double.NaN
        }

        val pb = if (!marketCap.isNaN() && !equity.isNaN() && equity > 0.0) {
            marketCap / equity
        } else {
            Double.NaN
        }

        // Double-negative guard: NEVER produce positive ROE from (-loss) / (-equity).
        val roe = if (!ttmNi.isNaN() && !equity.isNaN() && equity > 0.0) {
            ttmNi / equity
        } else {
            Double.NaN
        }

        val evToEbit = if (!ev.isNaN() && ev > 0.0 && !ttmEbit.isNaN() && ttmEbit > 0.0) {
            ev / ttmEbit
        } else {
            Double.NaN
        }

        // FCF & AdjFCF: NEVER silently treat missing capex as 0.0.
        val fcf = if (!ttmOcf.isNaN() && !ttmCapex.isNaN()) {
            ttmOcf - abs(ttmCapex)
        } else {
            Double.NaN
        }
        val adjFcf = if (!fcf.isNaN()) {
            fcf - (if (!ttmSbc.isNaN()) abs(ttmSbc) else 0.0)
        } else {
            Double.NaN
        }

        val fcfYield = if (!ev.isNaN() && ev > 0.0 && !adjFcf.isNaN()) {
            adjFcf / ev
        } else {
            Double.NaN
        }

        val taxRate = effectiveTaxRateD(ttmTax, ttmPretax, ttmNi)
        val nopat = if (!ttmEbit.isNaN()) ttmEbit * (1.0 - taxRate) else Double.NaN

        val icCurr = investedCapitalD(debt, equity, minority, cash)
        val icPrev = if (priorBal != null) {
            val pm = priorBal.minorityInterest
            val pMin = if (pm != null && pm > 0.0) pm else 0.0
            investedCapitalD(
                priorBal.totalDebt ?: Double.NaN,
                priorBal.shareholdersEquity ?: Double.NaN,
                pMin,
                priorBal.cashAndEquivalents ?: Double.NaN,
            )
        } else {
            Double.NaN
        }
        val avgIc = if (!icCurr.isNaN() && !icPrev.isNaN() && icCurr > 0.0 && icPrev > 0.0) {
            (icCurr + icPrev) / 2.0
        } else {
            icCurr
        }

        val isCapitalNegativeTtm = !avgIc.isNaN() && avgIc <= 0.0 && !nopat.isNaN() && nopat > 0.0
        val roic = if (!nopat.isNaN() && !avgIc.isNaN() && avgIc > 0.0) nopat / avgIc else Double.NaN

        // Single-pass over annuals for ROIC 3y, ROE 3y/5y, CashConv 3y, margins, losses, and shares
        val start3 = (nAnn - 3).coerceAtLeast(0)
        val start5 = (nAnn - 5).coerceAtLeast(0)
        val start10 = (nAnn - 10).coerceAtLeast(0)

        var roic3Sum = 0.0
        var roic3Cnt = 0
        var capNegAnnualCount = 0

        var roe3Sum = 0.0
        var roe3Cnt = 0
        val roe5Buf = scratch.roe5Buf
        var roe5Cnt = 0

        var cc3FcfSum = 0.0
        var cc3NiSum = 0.0
        var cc3Cnt = 0
        val cc3Ratios = scratch.cc3Ratios

        var lossYearsInLast5 = 0
        val prof5Buf = scratch.prof5Buf
        var prof5Cnt = 0
        var prof5PosCnt = 0

        val opMarginBuf = scratch.opMarginBuf
        var opMarginCnt = 0
        val netMarginBuf = scratch.netMarginBuf
        var netMarginCnt = 0

        var prevShares = Double.NaN
        var prevPeriodEndShares = Double.NaN
        var prevSharePeriod: RawPeriod? = null
        var prevPePeriod: RawPeriod? = null
        var prevEqForBasis = Double.NaN
        var maxShareJump = 0.0
        var hasShareJump = false
        var hasShareBasisMismatch = false
        var baseShare3y = Double.NaN
        var baseShare3yDay = Long.MIN_VALUE
        var lastShare = Double.NaN
        var lastShareDay = Long.MIN_VALUE
        val target3yIdx = (nAnn - 4).coerceAtLeast(0)
        // Only evaluate share-jump / basis-mismatch over the active recent 4-year window
        // so ancient 6-10y-old EPS glitches do not permanently quarantine clean 5-year series.
        val shareCheckStart = (nAnn - 4).coerceAtLeast(0)

        val histYears = if (nAnn > 0) IntArray(nAnn) else EMPTY_INT_ARRAY
        val histVals = if (nAnn > 0) DoubleArray(nAnn) else EMPTY_DOUBLE_ARRAY
        var histCnt = 0

        for (i in 0 until nAnn) {
            val p = annuals[i]

            // Annual net income history (dedup ascending year in compact primitive arrays)
            val ni = p.netIncome
            if (ni != null) {
                val yr = TtmReconstructor.parseYearOrNeg(p.periodEnd)
                if (yr >= 0) {
                    if (histCnt == 0 || yr > histYears[histCnt - 1]) {
                        histYears[histCnt] = yr
                        histVals[histCnt] = ni
                        histCnt++
                    } else if (histYears[histCnt - 1] == yr) {
                        histVals[histCnt - 1] = ni
                    } else {
                        var foundIdx = -1
                        for (k in 0 until histCnt) {
                            if (histYears[k] == yr) {
                                foundIdx = k
                                break
                            }
                        }
                        if (foundIdx >= 0) {
                            histVals[foundIdx] = ni
                        } else {
                            histYears[histCnt] = yr
                            histVals[histCnt] = ni
                            histCnt++
                        }
                    }
                }
            }

            // Split-adjusted shares for symmetric jump (active window), mismatch, & 3y dilution
            val splitFac = if (hasSplits) TtmReconstructor.cumulativeSplitFactorForPeriod(p, splits) else 1.0
            val peShRaw = p.periodEndShares
            val peSh = if (peShRaw != null && peShRaw > 0.0) peShRaw else Double.NaN
            val dilShRaw = p.dilutedShares
            val dilSh = if (dilShRaw != null && dilShRaw > 0.0) dilShRaw else Double.NaN
            val inShareWindow = i >= shareCheckStart
            val currEqRaw = p.shareholdersEquity
            val currEq = if (currEqRaw != null && currEqRaw > 0.0) currEqRaw else Double.NaN
            if (inShareWindow && !peSh.isNaN() && !dilSh.isNaN()) {
                val basisRatio = if (peSh >= dilSh) peSh / dilSh else dilSh / peSh
                if (basisRatio >= 1.35 && !isLegitimateMaBasisGap(peSh, dilSh, prevEqForBasis, currEq)) {
                    hasShareBasisMismatch = true
                }
            }
            if (inShareWindow && !peSh.isNaN()) {
                val adjPeSh = peSh * splitFac
                if (!prevPeriodEndShares.isNaN()) {
                    val ratio = if (adjPeSh >= prevPeriodEndShares) adjPeSh / prevPeriodEndShares else prevPeriodEndShares / adjPeSh
                    if (ratio < 1.45 || !isLegitimateMaShareJump(prevPePeriod, p, prevPeriodEndShares, adjPeSh)) {
                        val jump = ratio - 1.0
                        if (jump > maxShareJump) maxShareJump = jump
                        hasShareJump = true
                    }
                }
                prevPeriodEndShares = adjPeSh
                prevPePeriod = p
            }

            val rawSh = if (!dilSh.isNaN()) dilSh else peSh
            if (!rawSh.isNaN() && rawSh > 0.0) {
                val adjSh = rawSh * splitFac
                if (inShareWindow) {
                    if (!prevShares.isNaN()) {
                        val ratio = if (adjSh >= prevShares) adjSh / prevShares else prevShares / adjSh
                        if (ratio < 1.45 || !isLegitimateMaShareJump(prevSharePeriod, p, prevShares, adjSh)) {
                            val jump = ratio - 1.0
                            if (jump > maxShareJump) maxShareJump = jump
                            hasShareJump = true
                        }
                    }
                    prevShares = adjSh
                    prevSharePeriod = p
                }
                if (i == target3yIdx || (baseShare3y.isNaN() && i >= target3yIdx)) {
                    baseShare3y = adjSh
                    baseShare3yDay = annualDays[i]
                }
                lastShare = adjSh
                lastShareDay = annualDays[i]
            }
            if (!currEq.isNaN()) prevEqForBasis = currEq

            // Last 10y margins (for Cyclical normalized EBIT/E)
            if (i >= start10 && p.revenue != null && p.revenue > 0.0) {
                if (p.ebit != null && opMarginCnt < 10) {
                    opMarginBuf[opMarginCnt++] = p.ebit / p.revenue
                }
                if (ni != null && netMarginCnt < 10) {
                    netMarginBuf[netMarginCnt++] = ni / p.revenue
                }
            }

            // Last 5y ROE stability & profit consistency
            if (i >= start5) {
                if (ni != null) {
                    if (ni <= 0.0) lossYearsInLast5++ else prof5PosCnt++
                    if (prof5Cnt < 5) prof5Buf[prof5Cnt++] = ni
                    if (p.shareholdersEquity != null && p.shareholdersEquity > 0.0 && roe5Cnt < 5) {
                        roe5Buf[roe5Cnt++] = ni / p.shareholdersEquity
                    }
                }
            }

            // Last 3y ROIC, ROE, CashConversion
            if (i >= start3) {
                if (ni != null && p.shareholdersEquity != null && p.shareholdersEquity > 0.0) {
                    roe3Sum += ni / p.shareholdersEquity
                    roe3Cnt++
                }
                if (p.operatingCashFlow != null && p.capex != null && ni != null) {
                    val sbcVal = p.stockBasedCompensation
                    val pFcf = p.operatingCashFlow - abs(p.capex) - (if (sbcVal != null) abs(sbcVal) else 0.0)
                    cc3FcfSum += pFcf
                    cc3NiSum += ni
                    val yrRatio = when {
                        ni > 0.0 -> pFcf / ni
                        pFcf < 0.0 -> -1.0
                        else -> 0.0
                    }
                    if (cc3Cnt < cc3Ratios.size) cc3Ratios[cc3Cnt] = yrRatio
                    cc3Cnt++
                }
                if (p.ebit != null) {
                    val pMinRaw = p.minorityInterest
                    val pIcCurr = investedCapitalD(
                        p.totalDebt ?: Double.NaN,
                        p.shareholdersEquity ?: Double.NaN,
                        if (pMinRaw != null && pMinRaw > 0.0) pMinRaw else 0.0,
                        p.cashAndEquivalents ?: Double.NaN,
                    )
                    if (!pIcCurr.isNaN()) {
                        val pTax = effectiveTaxRateD(
                            p.taxExpense ?: Double.NaN,
                            p.pretaxIncome ?: Double.NaN,
                            ni ?: Double.NaN,
                        )
                        val pNopat = p.ebit * (1.0 - pTax)
                        val pPrev = if (i > 0) annuals[i - 1] else null
                        val pIcPrev = if (pPrev != null) {
                            val ppMinRaw = pPrev.minorityInterest
                            investedCapitalD(
                                pPrev.totalDebt ?: Double.NaN,
                                pPrev.shareholdersEquity ?: Double.NaN,
                                if (ppMinRaw != null && ppMinRaw > 0.0) ppMinRaw else 0.0,
                                pPrev.cashAndEquivalents ?: Double.NaN,
                            )
                        } else {
                            Double.NaN
                        }
                        val pAvgIc = if (!pIcPrev.isNaN() && pIcCurr > 0.0 && pIcPrev > 0.0) {
                            (pIcCurr + pIcPrev) / 2.0
                        } else {
                            pIcCurr
                        }
                        if (pAvgIc <= 0.0 && pNopat > 0.0) {
                            capNegAnnualCount++
                        } else if (pAvgIc > 0.0) {
                            roic3Sum += pNopat / pAvgIc
                            roic3Cnt++
                        }
                    }
                }
            }
        }

        val isCapitalNegativeCompounder = isCapitalNegativeTtm || (capNegAnnualCount >= 2 && roic3Cnt == 0)
        val roic3yAvg = if (roic3Cnt > 0) roic3Sum / roic3Cnt else roic
        val roe3yAvg = if (roe3Cnt > 0) roe3Sum / roe3Cnt else roe
        val roe5yStdDev = if (roe5Cnt >= 3) stdDevArray(roe5Buf, roe5Cnt) else Double.NaN

        val pbAdjustedByRoe = if (!pb.isNaN() && !roe3yAvg.isNaN() && roe3yAvg > 0.0) {
            pb / roe3yAvg
        } else if (!pb.isNaN() && !roe.isNaN() && roe > 0.0) {
            pb / roe
        } else {
            Double.NaN
        }

        val cashConversionTtm = if (!adjFcf.isNaN() && !ttmNi.isNaN() && ttmNi > 0.0) {
            adjFcf / ttmNi
        } else {
            Double.NaN
        }
        val cashConversion3y = if (cc3Cnt > 0) {
            val cumRatio = when {
                cc3NiSum > 0.0 -> cc3FcfSum / cc3NiSum
                cc3FcfSum < 0.0 -> -1.0
                else -> 0.0
            }
            if (cc3Cnt >= 2) {
                java.util.Arrays.sort(cc3Ratios, 0, cc3Cnt)
                val med = if (cc3Cnt % 2 == 1) cc3Ratios[cc3Cnt / 2]
                else 0.5 * (cc3Ratios[cc3Cnt / 2 - 1] + cc3Ratios[cc3Cnt / 2])
                minOf(cumRatio, med)
            } else {
                cumRatio
            }
        } else {
            cashConversionTtm
        }

        val dySnapRaw = input.snapshot.dividendYieldTtm
        val dyTtm = if (dySnapRaw != null && dySnapRaw >= 0.0 && dySnapRaw.isFinite()) dySnapRaw
        else if (!marketCap.isNaN() && !ttmDiv.isNaN()) abs(ttmDiv) / marketCap
        else Double.NaN

        val robustGrowth = computeRobustGrowthD(annuals, annualDays, splits, hasSplits, growthWindowYears, scratch)
        val pegy = computePegyD(pe, robustGrowth, dyTtm)

        val revenueYoY = if (!ttmRev.isNaN() && !priorRev.isNaN() && priorRev > 0.0) {
            (ttmRev / priorRev) - 1.0
        } else {
            Double.NaN
        }
        val earningsYoY = if (!ttmNi.isNaN() && !priorNi.isNaN() && priorNi > 0.0) {
            (ttmNi / priorNi) - 1.0
        } else {
            Double.NaN
        }
        val currentOpMargin = if (!ttmEbit.isNaN() && !ttmRev.isNaN() && ttmRev > 0.0) {
            ttmEbit / ttmRev
        } else {
            Double.NaN
        }
        val priorOpMargin = if (!priorEbit.isNaN() && !priorRev.isNaN() && priorRev > 0.0) {
            priorEbit / priorRev
        } else {
            Double.NaN
        }
        val marginDeltaYoY = if (!currentOpMargin.isNaN() && !priorOpMargin.isNaN()) {
            currentOpMargin - priorOpMargin
        } else {
            Double.NaN
        }

        val netDebtToEbit = if (!debt.isNaN() && !cash.isNaN() && !ttmEbit.isNaN() && ttmEbit > 0.0) {
            (debt - cash) / ttmEbit
        } else {
            Double.NaN
        }
        val netCashToMarketCap = if (input.assetClass != AssetClass.FINANCIAL && !debt.isNaN() && !cash.isNaN() && !marketCap.isNaN()) {
            (cash - debt) / marketCap
        } else {
            Double.NaN
        }

        val shareDilution3y = if (!baseShare3y.isNaN() && !lastShare.isNaN() &&
            baseShare3yDay != Long.MIN_VALUE && lastShareDay != Long.MIN_VALUE && baseShare3yDay != lastShareDay
        ) {
            val days = (lastShareDay - baseShare3yDay).toDouble()
            if (days / 365.25 >= 0.75) {
                (lastShare / baseShare3y).pow(365.25 / days) - 1.0
            } else {
                Double.NaN
            }
        } else {
            Double.NaN
        }
        // Also check share jumps between latest annual and newer quarters / snapshot.sharesOutstanding
        val latestAnnEnd = if (nAnn > 0) annuals[nAnn - 1].periodEnd else ""
        val quarters = ttmScratch.quartersResult
        for (qi in quarters.indices) {
            val q = quarters[qi]
            if (q.periodEnd <= latestAnnEnd) continue
            val qFac = if (hasSplits) TtmReconstructor.cumulativeSplitFactorForPeriod(q, splits) else 1.0
            val qPeRaw = q.periodEndShares
            val qPe = if (qPeRaw != null && qPeRaw > 0.0) qPeRaw else Double.NaN
            val qDilRaw = q.dilutedShares
            val qDil = if (qDilRaw != null && qDilRaw > 0.0) qDilRaw else Double.NaN
            val qEqRaw = q.shareholdersEquity
            val qEq = if (qEqRaw != null && qEqRaw > 0.0) qEqRaw else Double.NaN
            if (!qPe.isNaN() && !qDil.isNaN()) {
                val r = if (qPe >= qDil) qPe / qDil else qDil / qPe
                if (r >= 1.35 && !isLegitimateMaBasisGap(qPe, qDil, prevEqForBasis, qEq)) {
                    hasShareBasisMismatch = true
                }
            }
            val qRaw = if (!qDil.isNaN()) qDil else qPe
            if (!qRaw.isNaN()) {
                val adjQ = qRaw * qFac
                if (!prevShares.isNaN()) {
                    val r = if (adjQ >= prevShares) adjQ / prevShares else prevShares / adjQ
                    if (r < 1.45 || !isLegitimateMaShareJump(prevSharePeriod, q, prevShares, adjQ)) {
                        val jump = r - 1.0
                        if (jump > maxShareJump) maxShareJump = jump
                        hasShareJump = true
                    }
                }
                prevShares = adjQ
                prevSharePeriod = q
            }
            if (!qEq.isNaN()) prevEqForBasis = qEq
        }
        val snapShRaw2 = input.snapshot.sharesOutstanding
        if (snapShRaw2 != null && snapShRaw2 > 0.0 && snapShRaw2.isFinite() && !prevShares.isNaN()) {
            val r = if (snapShRaw2 >= prevShares) snapShRaw2 / prevShares else prevShares / snapShRaw2
            val jump = r - 1.0
            if (jump > maxShareJump) maxShareJump = jump
            hasShareJump = true
        }
        val lPeSh = ttmScratch.latestPeriodEndShares
        val lDilSh = ttmScratch.latestDilutedShares
        if (!lPeSh.isNaN() && !lDilSh.isNaN() && lPeSh > 0.0 && lDilSh > 0.0) {
            val r = if (lPeSh >= lDilSh) lPeSh / lDilSh else lDilSh / lPeSh
            val pbeRaw = priorBal?.shareholdersEquity
            val prevBalEq = if (pbeRaw != null && pbeRaw > 0.0) pbeRaw else Double.NaN
            val lbeRaw = bal?.shareholdersEquity
            val latestBalEq = if (lbeRaw != null && lbeRaw > 0.0) lbeRaw else Double.NaN
            if (r >= 1.35 && !isLegitimateMaBasisGap(lPeSh, lDilSh, prevBalEq, latestBalEq)) {
                hasShareBasisMismatch = true
            }
        }

        val maxConsecutiveShareJump = if (hasShareJump) maxShareJump else Double.NaN

        val medianOpMargin = medianArrayD(opMarginBuf, opMarginCnt)
        val normalizedEbit = if (!ttmRev.isNaN() && ttmRev > 0.0 && !medianOpMargin.isNaN() && medianOpMargin > 0.0) {
            ttmRev * medianOpMargin
        } else {
            Double.NaN
        }
        val evToNormalizedEbit = if (!ev.isNaN() && ev > 0.0 && !normalizedEbit.isNaN() && normalizedEbit > 0.0) {
            ev / normalizedEbit
        } else {
            Double.NaN
        }

        val medianNetMargin = medianArrayD(netMarginBuf, netMarginCnt)
        val normalizedNetIncome = if (!ttmRev.isNaN() && ttmRev > 0.0 && !medianNetMargin.isNaN() && medianNetMargin > 0.0) {
            ttmRev * medianNetMargin
        } else {
            Double.NaN
        }
        val peNormalized = if (!marketCap.isNaN() && !normalizedNetIncome.isNaN() && normalizedNetIncome > 0.0) {
            marketCap / normalizedNetIncome
        } else {
            Double.NaN
        }

        val profitConsistencyRatio = if (prof5Cnt > 0) prof5PosCnt.toDouble() / prof5Cnt.toDouble() else Double.NaN
        val earningsVolatility = if (prof5Cnt >= 3) {
            var absSum = 0.0
            for (k in 0 until prof5Cnt) absSum += abs(prof5Buf[k])
            val meanAbs = absSum / prof5Cnt
            if (meanAbs > 0.0) stdDevArray(prof5Buf, prof5Cnt) / meanAbs else Double.NaN
        } else {
            Double.NaN
        }
        val payoutCoherence = computePayoutCoherenceD(ttmDiv, ttmNi)

        return ComputedMetrics(
            ticker = input.ticker,
            market = input.market,
            sector = input.sector,
            assetClass = input.assetClass,
            _price = price,
            _effectiveShares = effectiveShares,
            _marketCap = marketCap,
            _enterpriseValue = ev,
            _pe = pe,
            _pb = pb,
            _pbAdjustedByRoe = pbAdjustedByRoe,
            _evToEbit = evToEbit,
            _fcf = fcf,
            _adjFcf = adjFcf,
            _fcfYield = fcfYield,
            effectiveTaxRate = taxRate,
            _nopat = nopat,
            _investedCapital = avgIc,
            _roic = roic,
            _roic3yAvg = roic3yAvg,
            isCapitalNegativeCompounder = isCapitalNegativeCompounder,
            _roe = roe,
            _roe3yAvg = roe3yAvg,
            _roe5yStdDev = roe5yStdDev,
            _cashConversion = cashConversionTtm,
            _cashConversion3y = cashConversion3y,
            _robustGrowth = robustGrowth,
            _pegy = pegy,
            _dividendYieldTtm = dyTtm,
            _revenueYoY = revenueYoY,
            _earningsYoY = earningsYoY,
            _marginDeltaYoY = marginDeltaYoY,
            _netDebtToEbit = netDebtToEbit,
            _netCashToMarketCap = netCashToMarketCap,
            _shareDilution3y = shareDilution3y,
            _normalizedEbit = normalizedEbit,
            _evToNormalizedEbit = evToNormalizedEbit,
            _peNormalized = peNormalized,
            _profitConsistencyRatio = profitConsistencyRatio,
            _earningsVolatility = earningsVolatility,
            _payoutCoherence = payoutCoherence,
            lossYearsInLast5 = lossYearsInLast5,
            validAnnualCount = nAnn,
            ttmLabel = ttmLabel,
            _ttmNetIncome = ttmNi,
            _ttmPreviousNetIncome = priorNi,
            _ttmRevenue = ttmRev,
            _ttmEbit = ttmEbit,
            _ttmOcf = ttmOcf,
            _ttmCapex = ttmCapex,
            _latestEquity = equity,
            _latestDebt = debt,
            _latestCash = cash,
            _maxConsecutiveShareJump = maxConsecutiveShareJump,
            hasShareBasisMismatch = hasShareBasisMismatch,
            annualNetIncomeHistory = if (histCnt == 0) emptyMap() else CompactIntDoubleMap(histYears, histVals, histCnt),
        )
    }

    fun effectiveTaxRate(
        taxExpense: Double?,
        pretaxIncome: Double?,
        netIncome: Double?,
    ): Double = effectiveTaxRateD(
        taxExpense ?: Double.NaN,
        pretaxIncome ?: Double.NaN,
        netIncome ?: Double.NaN,
    )

    private fun effectiveTaxRateD(
        taxExpense: Double,
        pretaxIncome: Double,
        netIncome: Double,
    ): Double {
        if (taxExpense.isNaN() || pretaxIncome.isNaN() || pretaxIncome <= 0.0) {
            return DEFAULT_TAX_RATE
        }
        val normalizedTax = if (taxExpense < 0.0 && !netIncome.isNaN()) {
            val errIfNegativeMeansExpense = abs((pretaxIncome + taxExpense) - netIncome)
            val errIfNegativeMeansBenefit = abs((pretaxIncome - taxExpense) - netIncome)
            if (errIfNegativeMeansExpense < errIfNegativeMeansBenefit) -taxExpense else taxExpense
        } else {
            taxExpense
        }
        return (normalizedTax / pretaxIncome).coerceIn(MIN_TAX_RATE, MAX_TAX_RATE)
    }

    private fun investedCapitalD(
        debt: Double,
        equity: Double,
        minority: Double,
        cash: Double,
    ): Double {
        if (debt.isNaN() || equity.isNaN() || cash.isNaN()) return Double.NaN
        return debt + equity + minority - cash
    }

    fun computeRobustGrowth(
        annuals: List<RawPeriod>,
        splits: List<SplitEvent>,
        growthWindowYears: Int = 7,
    ): Double? {
        val g = computeRobustGrowthD(
            annuals = annuals,
            annualDays = null,
            splits = splits,
            hasSplits = splits.isNotEmpty(),
            growthWindowYears = growthWindowYears,
            scratch = scratchHolder.get(),
        )
        return if (g.isNaN()) null else g
    }

    private fun computeRobustGrowthD(
        annuals: List<RawPeriod>,
        annualDays: LongArray?,
        splits: List<SplitEvent>,
        hasSplits: Boolean,
        growthWindowYears: Int,
        scratch: MetricsScratch,
    ): Double {
        val total = annuals.size
        if (total < 3) return Double.NaN
        val win = growthWindowYears.coerceIn(3, 10)
        val startIdx = (total - win).coerceAtLeast(0)

        // Basis consistency guard: NEVER mix raw netIncome with per-share EPS in the same
        // log-linear regression! Use EPS only across periods that have valid share counts
        // (when >= 3 share-bearing periods exist); otherwise regress raw netIncome consistently.
        var niCount = 0
        var shareBearingCount = 0
        for (i in startIdx until total) {
            val p = annuals[i]
            if (p.netIncome == null) continue
            niCount++
            val sh = p.dilutedShares ?: p.periodEndShares
            if (sh != null && sh > 0.0) shareBearingCount++
        }
        if (niCount < 3) return Double.NaN
        val useEpsMode = shareBearingCount >= 3

        val xs = scratch.xs
        val ys = scratch.ys
        val allSeries = scratch.allSeries
        var posCnt = 0
        var allCnt = 0
        var firstDay = Long.MIN_VALUE

        for (i in startIdx until total) {
            val p = annuals[i]
            val ni = p.netIncome ?: continue
            val value: Double
            if (useEpsMode) {
                val rawSh = p.dilutedShares ?: p.periodEndShares
                if (rawSh == null || rawSh <= 0.0) continue
                val adjSh = if (hasSplits) rawSh * TtmReconstructor.cumulativeSplitFactorForPeriod(p, splits) else rawSh
                value = ni / adjSh
            } else {
                value = ni
            }
            allSeries[allCnt++] = value
            if (value > 0.0) {
                val day = if (annualDays != null) annualDays[i] else TtmReconstructor.isoToEpochDayOrMin(p.periodEnd)
                if (day == Long.MIN_VALUE) continue
                if (firstDay == Long.MIN_VALUE) firstDay = day
                xs[posCnt] = (day - firstDay) / 365.25
                ys[posCnt] = ln(value)
                posCnt++
            }
        }

        if (posCnt == allCnt && posCnt >= 3) {
            var sumX = 0.0
            var sumY = 0.0
            for (k in 0 until posCnt) {
                sumX += xs[k]
                sumY += ys[k]
            }
            val meanX = sumX / posCnt
            val meanY = sumY / posCnt
            var num = 0.0
            var den = 0.0
            for (k in 0 until posCnt) {
                val dx = xs[k] - meanX
                num += dx * (ys[k] - meanY)
                den += dx * dx
            }
            if (den > 1e-9) {
                val g = exp(num / den) - 1.0
                if (g.isFinite()) return g
            }
        }

        val yoyBuf = scratch.yoyBuf
        var yoyCnt = 0
        for (k in 1 until allCnt) {
            val prev = allSeries[k - 1]
            if (prev > 0.0) {
                yoyBuf[yoyCnt++] = ((allSeries[k] / prev) - 1.0).coerceIn(-0.60, 1.00)
            }
        }
        return medianArrayD(yoyBuf, yoyCnt)
    }

    fun computePegy(pe: Double?, robustGrowth: Double?, dyTtm: Double?): Double? {
        val v = computePegyD(pe ?: Double.NaN, robustGrowth ?: Double.NaN, dyTtm ?: Double.NaN)
        return if (v.isNaN()) null else v
    }

    private fun computePegyD(pe: Double, robustGrowth: Double, dyTtm: Double): Double {
        if (pe.isNaN() || pe <= 0.0 || robustGrowth.isNaN()) return Double.NaN
        val cappedGrowth = robustGrowth.coerceIn(0.0, PEGY_GROWTH_CAP)
        val cappedDy = (if (dyTtm.isNaN()) 0.0 else dyTtm).coerceIn(0.0, PEGY_DY_CAP)
        val denomPct = (cappedGrowth + cappedDy) * 100.0
        if (denomPct < 1.0) return Double.NaN
        return pe / denomPct
    }

    private fun computePayoutCoherenceD(dividendsPaid: Double, netIncome: Double): Double {
        if (dividendsPaid.isNaN() || netIncome.isNaN() || netIncome <= 0.0) return Double.NaN
        val payout = abs(dividendsPaid) / netIncome
        return when {
            payout in 0.25..0.65 -> 0.0
            payout < 0.25 -> 0.25 - payout
            else -> payout - 0.65
        }
    }

    private fun medianArrayD(buf: DoubleArray, count: Int): Double {
        if (count == 0) return Double.NaN
        if (count == 1) return buf[0]
        Arrays.sort(buf, 0, count)
        val mid = count ushr 1
        return if ((count and 1) == 1) buf[mid] else (buf[mid - 1] + buf[mid]) * 0.5
    }

    private fun stdDevArray(buf: DoubleArray, count: Int): Double {
        if (count < 2) return 0.0
        var sum = 0.0
        for (i in 0 until count) sum += buf[i]
        val mean = sum / count
        var sq = 0.0
        for (i in 0 until count) {
            val d = buf[i] - mean
            sq += d * d
        }
        return sqrt(sq / count)
    }

    /**
     * Distinguishes a genuine equity-funded acquisition / capital raise (`currShares > prevShares`)
     * from unadjusted stock splits or 1000x unit errors: in M&A, real balance-sheet equity expands
     * proportionally (`currEq / prevEq >= 0.72 * shareRatio` and `< 3.5x`), whereas splits leave
     * total ShareholdersEquity unchanged (`~1.0x`) and reverse splits shrink share count (`curr < prev`).
     */
    private fun isLegitimateMaShareJump(
        prevPeriod: RawPeriod?,
        currPeriod: RawPeriod,
        prevShares: Double,
        currShares: Double,
    ): Boolean {
        if (currShares <= prevShares || prevPeriod == null) return false
        val ratio = currShares / prevShares
        if (ratio >= 3.5) return false
        val prevEq = prevPeriod.shareholdersEquity ?: return false
        val currEq = currPeriod.shareholdersEquity ?: return false
        if (prevEq <= 0.0 || currEq <= 0.0) return false
        val eqRatio = currEq / prevEq
        return eqRatio >= 1.25 && eqRatio >= 0.72 * ratio
    }

    /**
     * During an acquisition closing late in the year, period-end shares immediately reflect 100% of
     * issued consideration shares while weighted-average diluted shares only time-weight them
     * (`periodEndShares > dilutedShares` in `1.35..2.10` accompanied by >=1.25x equity expansion).
     */
    private fun isLegitimateMaBasisGap(
        periodEndShares: Double,
        dilutedShares: Double,
        prevEq: Double,
        currEq: Double,
    ): Boolean {
        if (periodEndShares <= dilutedShares) return false
        val ratio = periodEndShares / dilutedShares
        if (ratio > 2.10) return false
        if (prevEq.isNaN() || currEq.isNaN() || prevEq <= 0.0 || currEq <= 0.0) return false
        val eqRatio = currEq / prevEq
        return eqRatio >= 1.25 && eqRatio >= 0.72 * ratio
    }

    private val EMPTY_INT_ARRAY = IntArray(0)
    private val EMPTY_DOUBLE_ARRAY = DoubleArray(0)

    internal class MetricsScratch {
        val ttmScratch = TtmReconstructor.ReconstructScratch()
        val roe5Buf = DoubleArray(5)
        val prof5Buf = DoubleArray(5)
        val cc3Ratios = DoubleArray(3)
        val opMarginBuf = DoubleArray(10)
        val netMarginBuf = DoubleArray(10)
        val xs = DoubleArray(10)
        val ys = DoubleArray(10)
        val allSeries = DoubleArray(10)
        val yoyBuf = DoubleArray(10)
    }

    private val scratchHolder = object : ThreadLocal<MetricsScratch>() {
        override fun initialValue(): MetricsScratch = MetricsScratch()
    }

    private class CompactIntDoubleMap(
        private val keyArr: IntArray,
        private val valArr: DoubleArray,
        private val count: Int,
    ) : kotlin.collections.AbstractMap<Int, Double>() {
        override val size: Int get() = count

        override fun get(key: Int): Double? {
            for (i in 0 until count) {
                if (keyArr[i] == key) return valArr[i]
            }
            return null
        }

        override fun containsKey(key: Int): Boolean {
            for (i in 0 until count) {
                if (keyArr[i] == key) return true
            }
            return false
        }

        override val entries: Set<Map.Entry<Int, Double>>
            get() = object : kotlin.collections.AbstractSet<Map.Entry<Int, Double>>() {
                override val size: Int get() = count
                override fun iterator(): Iterator<Map.Entry<Int, Double>> =
                    object : Iterator<Map.Entry<Int, Double>> {
                        private var idx = 0
                        override fun hasNext(): Boolean = idx < count
                        override fun next(): Map.Entry<Int, Double> {
                            if (idx >= count) throw NoSuchElementException()
                            val i = idx++
                            return java.util.AbstractMap.SimpleImmutableEntry(keyArr[i], valArr[i])
                        }
                    }
            }
    }
}
