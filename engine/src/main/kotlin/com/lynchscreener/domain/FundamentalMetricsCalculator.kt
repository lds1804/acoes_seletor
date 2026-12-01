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
        val hasShareBasisMismatch: Boolean = false,
        val annualNetIncomeHistory: Map<Int, Double>,
    )

    fun compute(
        input: CompanyScoringInput,
        asOfDate: String? = null,
        growthWindowYears: Int = 7,
    ): ComputedMetrics {
        val scratch = scratchHolder.get()
        val splits = input.snapshot.splits
        val hasSplits = splits.isNotEmpty()
        val ttmScratch = scratch.ttmScratch
        val series = TtmReconstructor.reconstructInto(input.periods, splits, asOfDate, ttmScratch)
        val annuals = series.annuals
        val annualDays = ttmScratch.annualEpochDays
        val nAnn = annuals.size
        val ttm = series.currentTtm
        val prior = series.priorTtm
        val bal = series.latestBalance
        val priorBal = series.priorYearBalance

        val price = input.snapshot.price?.takeIf { it > 0.0 && it.isFinite() }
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
            fcf - (ttm?.stockBasedCompensation?.let { abs(it) } ?: 0.0)
        } else {
            null
        }

        val fcfYield = if (ev != null && ev > 0.0 && adjFcf != null) {
            adjFcf / ev
        } else {
            null
        }

        val taxRate = effectiveTaxRate(ttm?.taxExpense, ttm?.pretaxIncome, ttm?.netIncome)
        val nopat = ttm?.ebit?.let { it * (1.0 - taxRate) }

        val icCurr = investedCapital(debt, equity, minority, cash)
        val icPrev = priorBal?.let {
            investedCapital(
                it.totalDebt,
                it.shareholdersEquity,
                it.minorityInterest?.takeIf { m -> m > 0.0 } ?: 0.0,
                it.cashAndEquivalents,
            )
        }
        val avgIc = if (icCurr != null && icPrev != null && icCurr > 0.0 && icPrev > 0.0) {
            (icCurr + icPrev) / 2.0
        } else {
            icCurr
        }

        val isCapitalNegativeTtm = avgIc != null && avgIc <= 0.0 && nopat != null && nopat > 0.0
        val roic = if (nopat != null && avgIc != null && avgIc > 0.0) nopat / avgIc else null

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
        var prevEqForBasis: Double? = null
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
            val peSh = p.periodEndShares?.takeIf { it > 0.0 }
            val dilSh = p.dilutedShares?.takeIf { it > 0.0 }
            val inShareWindow = i >= shareCheckStart
            val currEq = p.shareholdersEquity?.takeIf { it > 0.0 }
            if (inShareWindow && peSh != null && dilSh != null) {
                val basisRatio = if (peSh >= dilSh) peSh / dilSh else dilSh / peSh
                if (basisRatio >= 1.35 && !isLegitimateMaBasisGap(peSh, dilSh, prevEqForBasis, currEq)) {
                    hasShareBasisMismatch = true
                }
            }
            if (inShareWindow && peSh != null) {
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

            val rawSh = dilSh ?: peSh
            if (rawSh != null && rawSh > 0.0) {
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
            if (currEq != null) prevEqForBasis = currEq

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
                    val pFcf = p.operatingCashFlow - abs(p.capex) - (p.stockBasedCompensation?.let { abs(it) } ?: 0.0)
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
                    val pIcCurr = investedCapital(
                        p.totalDebt,
                        p.shareholdersEquity,
                        p.minorityInterest?.takeIf { m -> m > 0.0 } ?: 0.0,
                        p.cashAndEquivalents,
                    )
                    if (pIcCurr != null) {
                        val pTax = effectiveTaxRate(p.taxExpense, p.pretaxIncome, ni)
                        val pNopat = p.ebit * (1.0 - pTax)
                        val pPrev = if (i > 0) annuals[i - 1] else null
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
        val roe5yStdDev = if (roe5Cnt >= 3) stdDevArray(roe5Buf, roe5Cnt) else null

        val pbAdjustedByRoe = if (pb != null && roe3yAvg != null && roe3yAvg > 0.0) {
            pb / roe3yAvg
        } else if (pb != null && roe != null && roe > 0.0) {
            pb / roe
        } else {
            null
        }

        val cashConversionTtm = if (adjFcf != null && ttm?.netIncome != null && ttm.netIncome > 0.0) {
            adjFcf / ttm.netIncome
        } else {
            null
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

        val dyTtm = input.snapshot.dividendYieldTtm?.takeIf { it >= 0.0 && it.isFinite() }
            ?: if (marketCap != null && ttm?.dividendsPaid != null) {
                abs(ttm.dividendsPaid) / marketCap
            } else {
                null
            }

        val robustGrowth = computeRobustGrowthCore(annuals, annualDays, splits, hasSplits, growthWindowYears, scratch)
        val pegy = computePegy(pe, robustGrowth, dyTtm)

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

        val shareDilution3y = if (!baseShare3y.isNaN() && !lastShare.isNaN() &&
            baseShare3yDay != Long.MIN_VALUE && lastShareDay != Long.MIN_VALUE && baseShare3yDay != lastShareDay
        ) {
            val days = (lastShareDay - baseShare3yDay).toDouble()
            if (days / 365.25 >= 0.75) {
                (lastShare / baseShare3y).pow(365.25 / days) - 1.0
            } else {
                null
            }
        } else {
            null
        }
        // Also check share jumps between latest annual and newer quarters / snapshot.sharesOutstanding
        val latestAnnEnd = if (nAnn > 0) annuals[nAnn - 1].periodEnd else ""
        val quarters = series.quarters
        for (qi in quarters.indices) {
            val q = quarters[qi]
            if (q.periodEnd <= latestAnnEnd) continue
            val qFac = TtmReconstructor.cumulativeSplitFactorForPeriod(q, splits)
            val qPe = q.periodEndShares?.takeIf { it > 0.0 }
            val qDil = q.dilutedShares?.takeIf { it > 0.0 }
            val qEq = q.shareholdersEquity?.takeIf { it > 0.0 }
            if (qPe != null && qDil != null) {
                val r = if (qPe >= qDil) qPe / qDil else qDil / qPe
                if (r >= 1.35 && !isLegitimateMaBasisGap(qPe, qDil, prevEqForBasis, qEq)) {
                    hasShareBasisMismatch = true
                }
            }
            val qRaw = qDil ?: qPe
            if (qRaw != null) {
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
            if (qEq != null) prevEqForBasis = qEq
        }
        val snapSh = input.snapshot.sharesOutstanding?.takeIf { it > 0.0 && it.isFinite() }
        if (snapSh != null && !prevShares.isNaN()) {
            val r = if (snapSh >= prevShares) snapSh / prevShares else prevShares / snapSh
            val jump = r - 1.0
            if (jump > maxShareJump) maxShareJump = jump
            hasShareJump = true
        }
        if (series.latestPeriodEndShares != null && series.latestDilutedShares != null &&
            series.latestPeriodEndShares > 0.0 && series.latestDilutedShares > 0.0
        ) {
            val a = series.latestPeriodEndShares
            val b = series.latestDilutedShares
            val r = if (a >= b) a / b else b / a
            val prevBalEq = series.priorYearBalance?.shareholdersEquity?.takeIf { it > 0.0 }
            val latestBalEq = series.latestBalance?.shareholdersEquity?.takeIf { it > 0.0 }
            if (r >= 1.35 && !isLegitimateMaBasisGap(a, b, prevBalEq, latestBalEq)) {
                hasShareBasisMismatch = true
            }
        }

        val maxConsecutiveShareJump = if (hasShareJump) maxShareJump else null

        val medianOpMargin = medianArray(opMarginBuf, opMarginCnt)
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

        val medianNetMargin = medianArray(netMarginBuf, netMarginCnt)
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

        val profitConsistencyRatio = if (prof5Cnt > 0) prof5PosCnt.toDouble() / prof5Cnt.toDouble() else null
        val earningsVolatility = if (prof5Cnt >= 3) {
            var absSum = 0.0
            for (k in 0 until prof5Cnt) absSum += abs(prof5Buf[k])
            val meanAbs = absSum / prof5Cnt
            if (meanAbs > 0.0) stdDevArray(prof5Buf, prof5Cnt) / meanAbs else null
        } else {
            null
        }
        val payoutCoherence = computePayoutCoherence(ttm?.dividendsPaid, ttm?.netIncome)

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
            validAnnualCount = nAnn,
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
            hasShareBasisMismatch = hasShareBasisMismatch,
            annualNetIncomeHistory = if (histCnt == 0) emptyMap() else CompactIntDoubleMap(histYears, histVals, histCnt),
        )
    }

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

    fun computeRobustGrowth(
        annuals: List<RawPeriod>,
        splits: List<SplitEvent>,
        growthWindowYears: Int = 7,
    ): Double? = computeRobustGrowthCore(
        annuals = annuals,
        annualDays = null,
        splits = splits,
        hasSplits = splits.isNotEmpty(),
        growthWindowYears = growthWindowYears,
        scratch = scratchHolder.get(),
    )

    private fun computeRobustGrowthCore(
        annuals: List<RawPeriod>,
        annualDays: LongArray?,
        splits: List<SplitEvent>,
        hasSplits: Boolean,
        growthWindowYears: Int,
        scratch: MetricsScratch,
    ): Double? {
        val total = annuals.size
        if (total < 3) return null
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
        if (niCount < 3) return null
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
        return medianArray(yoyBuf, yoyCnt)
    }

    fun computePegy(pe: Double?, robustGrowth: Double?, dyTtm: Double?): Double? {
        if (pe == null || pe <= 0.0 || robustGrowth == null) return null
        val cappedGrowth = robustGrowth.coerceIn(0.0, PEGY_GROWTH_CAP)
        val cappedDy = (dyTtm ?: 0.0).coerceIn(0.0, PEGY_DY_CAP)
        val denomPct = (cappedGrowth + cappedDy) * 100.0
        if (denomPct < 1.0) return null
        return pe / denomPct
    }

    private fun computePayoutCoherence(dividendsPaid: Double?, netIncome: Double?): Double? {
        if (dividendsPaid == null || netIncome == null || netIncome <= 0.0) return null
        val payout = abs(dividendsPaid) / netIncome
        return when {
            payout in 0.25..0.65 -> 0.0
            payout < 0.25 -> 0.25 - payout
            else -> payout - 0.65
        }
    }

    private fun medianArray(buf: DoubleArray, count: Int): Double? {
        if (count == 0) return null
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
        prevEq: Double?,
        currEq: Double?,
    ): Boolean {
        if (periodEndShares <= dilutedShares) return false
        val ratio = periodEndShares / dilutedShares
        if (ratio > 2.10) return false
        if (prevEq == null || currEq == null || prevEq <= 0.0 || currEq <= 0.0) return false
        val eqRatio = currEq / prevEq
        return eqRatio >= 1.25 && eqRatio >= 0.72 * ratio
    }

    private val EMPTY_INT_ARRAY = IntArray(0)
    private val EMPTY_DOUBLE_ARRAY = DoubleArray(0)

    private class MetricsScratch {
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
