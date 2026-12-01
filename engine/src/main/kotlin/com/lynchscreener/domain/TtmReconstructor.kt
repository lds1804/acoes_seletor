package com.lynchscreener.domain

import com.lynchscreener.domain.model.PeriodType
import com.lynchscreener.domain.model.RawPeriod
import com.lynchscreener.domain.model.SplitEvent
import java.time.LocalDate
import kotlin.math.abs

/**
 * Chronological, calendar-agnostic TTM (trailing twelve months) reconstructor
 * and split-factor normalizer.
 *
 * Works natively for non-calendar fiscal years (e.g. NVDA Jan 28, WMT Jan 31,
 * AAPL Sep 28, MSFT Jun 30, RAIZ4 Mar 31) by keying strictly on ISO `periodEnd`
 * dates and real day durations instead of calendar years.
 *
 * Hot-path engineered with zero-allocation integer epoch-day math and direct
 * index scans so 1,000 multi-year companies evaluate well under 20 ms.
 */
object TtmReconstructor {

    private const val MIN_ANNUAL_DAYS = 330L
    private const val MAX_ANNUAL_DAYS = 385L
    private const val MIN_QUARTER_DAYS = 68L
    private const val MAX_QUARTER_DAYS = 112L
    private const val MIN_QUARTER_STEP_DAYS = 70L
    private const val MAX_QUARTER_STEP_DAYS = 115L

    data class TtmWindow(
        val periodEnd: String,
        val label: String,
        val isQuarterly: Boolean,
        val revenue: Double?,
        val ebit: Double?,
        val netIncome: Double?,
        val operatingCashFlow: Double?,
        val capex: Double?,
        val stockBasedCompensation: Double?,
        val dividendsPaid: Double?,
        val taxExpense: Double?,
        val pretaxIncome: Double?,
        val dilutedShares: Double?,
    )

    data class ReconstructedSeries(
        /** Valid full-year annual periods sorted oldest -> newest, filtered by `asOfDate`. */
        val annuals: List<RawPeriod>,
        /** Valid isolated quarterly periods sorted oldest -> newest, filtered by `asOfDate`. */
        val quarters: List<RawPeriod>,
        /** Most recent 12-month flow window (rolling 4Q when newer than latest annual, else latest annual). */
        val currentTtm: TtmWindow?,
        /** Prior 12-month flow window (for YoY revenue, margin delta, and earnings momentum). */
        val priorTtm: TtmWindow?,
        /** Most recent balance-sheet snapshot (across annual + quarterly). */
        val latestBalance: RawPeriod?,
        /** Balance-sheet snapshot ~1 year earlier (used for average Invested Capital). */
        val priorYearBalance: RawPeriod?,
        /** Latest period-end share count normalized to current post-split basis. */
        val latestPeriodEndShares: Double?,
        /** Latest diluted share count normalized to current post-split basis. */
        val latestDilutedShares: Double?,
    )

    fun cumulativeSplitFactor(periodEnd: String, splits: List<SplitEvent>): Double {
        val n = splits.size
        if (n == 0) return 1.0
        var factor = 1.0
        for (i in 0 until n) {
            val split = splits[i]
            if (split.factor > 0.0 && split.factor.isFinite() && split.date > periodEnd) {
                factor *= split.factor
            }
        }
        return factor
    }

    /**
     * Split factor for a specific [RawPeriod], accounting for GAAP/IFRS post-split
     * restatement: filings submitted AFTER a split (`split.date <= filingDate`) already
     * report share counts on the post-split basis, so only splits strictly after
     * `max(periodEnd, filingDate)` are applied.
     */
    fun cumulativeSplitFactorForPeriod(period: RawPeriod, splits: List<SplitEvent>): Double {
        if (splits.isEmpty()) return 1.0
        val refDate = if (period.filingDate.isNotBlank() && period.filingDate >= period.periodEnd) {
            period.filingDate
        } else {
            period.periodEnd
        }
        return cumulativeSplitFactor(refDate, splits)
    }

    internal class ReconstructScratch {
        val annuals = ArrayList<RawPeriod>(16)
        val rawQuarters = ArrayList<RawPeriod>(16)
        var annualEpochDays = LongArray(16)

        var quartersResult: List<RawPeriod> = emptyList()
        var latestBalance: RawPeriod? = null
        var priorYearBalance: RawPeriod? = null
        var latestPeriodEndShares: Double = Double.NaN
        var latestDilutedShares: Double = Double.NaN

        var hasCurr: Boolean = false
        var currPeriodEnd: String = ""
        var currLabel: String = ""
        var currIsQuarterly: Boolean = false
        var currRevenue: Double = Double.NaN
        var currEbit: Double = Double.NaN
        var currNetIncome: Double = Double.NaN
        var currOcf: Double = Double.NaN
        var currCapex: Double = Double.NaN
        var currSbc: Double = Double.NaN
        var currDividends: Double = Double.NaN
        var currTax: Double = Double.NaN
        var currPretax: Double = Double.NaN
        var currDilutedShares: Double = Double.NaN

        var hasPrior: Boolean = false
        var priorPeriodEnd: String = ""
        var priorLabel: String = ""
        var priorIsQuarterly: Boolean = false
        var priorRevenue: Double = Double.NaN
        var priorEbit: Double = Double.NaN
        var priorNetIncome: Double = Double.NaN
        var priorOcf: Double = Double.NaN
        var priorCapex: Double = Double.NaN
        var priorSbc: Double = Double.NaN
        var priorDividends: Double = Double.NaN
        var priorTax: Double = Double.NaN
        var priorPretax: Double = Double.NaN
        var priorDilutedShares: Double = Double.NaN

        fun clear() {
            annuals.clear()
            rawQuarters.clear()
            quartersResult = emptyList()
            latestBalance = null
            priorYearBalance = null
            latestPeriodEndShares = Double.NaN
            latestDilutedShares = Double.NaN
            hasCurr = false
            currPeriodEnd = ""
            currLabel = ""
            currIsQuarterly = false
            currRevenue = Double.NaN
            currEbit = Double.NaN
            currNetIncome = Double.NaN
            currOcf = Double.NaN
            currCapex = Double.NaN
            currSbc = Double.NaN
            currDividends = Double.NaN
            currTax = Double.NaN
            currPretax = Double.NaN
            currDilutedShares = Double.NaN
            hasPrior = false
            priorPeriodEnd = ""
            priorLabel = ""
            priorIsQuarterly = false
            priorRevenue = Double.NaN
            priorEbit = Double.NaN
            priorNetIncome = Double.NaN
            priorOcf = Double.NaN
            priorCapex = Double.NaN
            priorSbc = Double.NaN
            priorDividends = Double.NaN
            priorTax = Double.NaN
            priorPretax = Double.NaN
            priorDilutedShares = Double.NaN
        }

        fun ensureAnnualDaysCapacity(size: Int) {
            if (annualEpochDays.size < size) {
                annualEpochDays = LongArray(maxOf(size, annualEpochDays.size * 2))
            }
        }

        fun toReconstructedSeries(): ReconstructedSeries = ReconstructedSeries(
            annuals = annuals,
            quarters = quartersResult,
            currentTtm = if (hasCurr) TtmWindow(
                periodEnd = currPeriodEnd,
                label = currLabel,
                isQuarterly = currIsQuarterly,
                revenue = if (currRevenue.isNaN()) null else currRevenue,
                ebit = if (currEbit.isNaN()) null else currEbit,
                netIncome = if (currNetIncome.isNaN()) null else currNetIncome,
                operatingCashFlow = if (currOcf.isNaN()) null else currOcf,
                capex = if (currCapex.isNaN()) null else currCapex,
                stockBasedCompensation = if (currSbc.isNaN()) null else currSbc,
                dividendsPaid = if (currDividends.isNaN()) null else currDividends,
                taxExpense = if (currTax.isNaN()) null else currTax,
                pretaxIncome = if (currPretax.isNaN()) null else currPretax,
                dilutedShares = if (currDilutedShares.isNaN()) null else currDilutedShares,
            ) else null,
            priorTtm = if (hasPrior) TtmWindow(
                periodEnd = priorPeriodEnd,
                label = priorLabel,
                isQuarterly = priorIsQuarterly,
                revenue = if (priorRevenue.isNaN()) null else priorRevenue,
                ebit = if (priorEbit.isNaN()) null else priorEbit,
                netIncome = if (priorNetIncome.isNaN()) null else priorNetIncome,
                operatingCashFlow = if (priorOcf.isNaN()) null else priorOcf,
                capex = if (priorCapex.isNaN()) null else priorCapex,
                stockBasedCompensation = if (priorSbc.isNaN()) null else priorSbc,
                dividendsPaid = if (priorDividends.isNaN()) null else priorDividends,
                taxExpense = if (priorTax.isNaN()) null else priorTax,
                pretaxIncome = if (priorPretax.isNaN()) null else priorPretax,
                dilutedShares = if (priorDilutedShares.isNaN()) null else priorDilutedShares,
            ) else null,
            latestBalance = latestBalance,
            priorYearBalance = priorYearBalance,
            latestPeriodEndShares = if (latestPeriodEndShares.isNaN()) null else latestPeriodEndShares,
            latestDilutedShares = if (latestDilutedShares.isNaN()) null else latestDilutedShares,
        )
    }

    fun reconstruct(
        rawPeriods: List<RawPeriod>,
        splits: List<SplitEvent> = emptyList(),
        asOfDate: String? = null,
    ): ReconstructedSeries {
        val scratch = ReconstructScratch()
        reconstructInto(rawPeriods, splits, asOfDate, scratch)
        return scratch.toReconstructedSeries()
    }

    internal fun reconstructInto(
        rawPeriods: List<RawPeriod>,
        splits: List<SplitEvent>,
        asOfDate: String?,
        scratch: ReconstructScratch,
    ) {
        scratch.clear()
        if (rawPeriods.isEmpty()) return

        val hasCutoff = !asOfDate.isNullOrBlank()
        val hasSplits = splits.isNotEmpty()
        val annuals = scratch.annuals
        val rawQuarters = scratch.rawQuarters

        // Single-pass filter + in-place dedup (keeps newest filingDate per (periodEnd, periodType))
        for (i in rawPeriods.indices) {
            val p = rawPeriods[i]
            if (hasCutoff && (p.filingDate.isBlank() || p.filingDate > asOfDate!!)) continue
            if (p.periodType == PeriodType.ANNUAL) {
                val endDay = isoToEpochDayOrMin(p.periodEnd)
                if (isValidAnnualDuration(p, endDay)) {
                    insertDedupSortedWithDay(annuals, p, endDay, scratch)
                }
            } else {
                val endDay = isoToEpochDayOrMin(p.periodEnd)
                if (isValidQuarterDuration(p, endDay)) {
                    insertDedupSorted(rawQuarters, p)
                }
            }
        }

        val quarters: List<RawPeriod> = if (rawQuarters.isEmpty()) emptyList() else if (rawQuarters.size >= 3 && annuals.isNotEmpty()) {
            synthesizeMissingQ4s(annuals, rawQuarters)
        } else {
            rawQuarters
        }
        scratch.quartersResult = quarters

        val nAnn = annuals.size
        val latestAnnual = if (nAnn > 0) annuals[nAnn - 1] else null
        val latest4QStart = if (quarters.size >= 4) findContiguous4QStart(quarters, quarters.size) else -1
        val useQuarterlyCurrent = latest4QStart >= 0 &&
            (latestAnnual == null || quarters[quarters.size - 1].periodEnd > latestAnnual.periodEnd)

        if (useQuarterlyCurrent) {
            fillQuartersInto(quarters, latest4QStart, splits, fallbackAnnual = latestAnnual, scratch = scratch, isCurr = true)
            val prior4QStart = findContiguous4QStart(quarters, quarters.size - 4)
            if (prior4QStart >= 0) {
                fillQuartersInto(quarters, prior4QStart, splits, fallbackAnnual = null, scratch = scratch, isCurr = false)
            } else if (latestAnnual != null) {
                val gap = daysBetweenOrMin(latestAnnual.periodEnd, scratch.currPeriodEnd)
                if (gap in 330L..400L) {
                    fillAnnualInto(latestAnnual, splits, hasSplits, scratch, isCurr = false)
                }
            }
        } else if (latestAnnual != null) {
            fillAnnualInto(latestAnnual, splits, hasSplits, scratch, isCurr = true)
            if (nAnn >= 2) {
                fillAnnualInto(annuals[nAnn - 2], splits, hasSplits, scratch, isCurr = false)
            }
        }

        // Reverse scan over sorted annuals stops immediately on newest valid balance/shares (typically 1 step)
        var latestBalance: RawPeriod? = null
        var latestBalanceDay = Long.MIN_VALUE
        var latestSharePeriod: RawPeriod? = null
        var latestDilutedPeriod: RawPeriod? = null

        for (i in nAnn - 1 downTo 0) {
            val p = annuals[i]
            if (latestBalance == null && (p.shareholdersEquity != null || p.totalDebt != null || p.cashAndEquivalents != null)) {
                latestBalance = p
                latestBalanceDay = scratch.annualEpochDays[i]
            }
            if (latestSharePeriod == null && p.periodEndShares != null && p.periodEndShares > 0.0) {
                latestSharePeriod = p
            }
            if (latestDilutedPeriod == null && p.dilutedShares != null && p.dilutedShares > 0.0) {
                latestDilutedPeriod = p
            }
            if (latestBalance != null && latestSharePeriod != null && latestDilutedPeriod != null) break
        }
        if (rawQuarters.isNotEmpty()) {
            for (i in rawQuarters.indices) {
                val p = rawQuarters[i]
                if (p.shareholdersEquity != null || p.totalDebt != null || p.cashAndEquivalents != null) {
                    if (latestBalance == null || p.periodEnd >= latestBalance.periodEnd) {
                        latestBalance = p
                        latestBalanceDay = isoToEpochDayOrMin(p.periodEnd)
                    }
                }
                if (p.periodEndShares != null && p.periodEndShares > 0.0) {
                    if (latestSharePeriod == null || p.periodEnd >= latestSharePeriod.periodEnd) {
                        latestSharePeriod = p
                    }
                }
                if (p.dilutedShares != null && p.dilutedShares > 0.0) {
                    if (latestDilutedPeriod == null || p.periodEnd >= latestDilutedPeriod.periodEnd) {
                        latestDilutedPeriod = p
                    }
                }
            }
        }

        scratch.latestBalance = latestBalance
        scratch.priorYearBalance = findBalanceOneYearPrior(annuals, scratch.annualEpochDays, rawQuarters, latestBalance, latestBalanceDay)

        scratch.latestPeriodEndShares = if (latestSharePeriod != null) {
            val sh = latestSharePeriod.periodEndShares!!
            if (hasSplits) sh * cumulativeSplitFactorForPeriod(latestSharePeriod, splits) else sh
        } else Double.NaN
        scratch.latestDilutedShares = if (latestDilutedPeriod != null) {
            val sh = latestDilutedPeriod.dilutedShares!!
            if (hasSplits) sh * cumulativeSplitFactorForPeriod(latestDilutedPeriod, splits) else sh
        } else Double.NaN
    }

    /** Maintains ascending `periodEnd` order and parallel `annualEpochDays` array when scratch is provided. */
    private fun insertDedupSortedWithDay(
        target: ArrayList<RawPeriod>,
        p: RawPeriod,
        endDay: Long,
        scratch: ReconstructScratch?,
    ) {
        val n = target.size
        if (n == 0) {
            target.add(p)
            if (scratch != null) {
                scratch.ensureAnnualDaysCapacity(1)
                scratch.annualEpochDays[0] = endDay
            }
            return
        }
        val last = target[n - 1]
        val lastDay = if (scratch != null) scratch.annualEpochDays[n - 1] else Long.MIN_VALUE
        if (endDay != Long.MIN_VALUE && lastDay != Long.MIN_VALUE) {
            if (endDay > lastDay) {
                target.add(p)
                scratch!!.ensureAnnualDaysCapacity(n + 1)
                scratch.annualEpochDays[n] = endDay
                return
            }
            if (endDay == lastDay && p.periodEnd == last.periodEnd) {
                if (p.filingDate >= last.filingDate) {
                    target[n - 1] = p
                    scratch!!.annualEpochDays[n - 1] = endDay
                }
                return
            }
        }
        val cmpLast = p.periodEnd.compareTo(last.periodEnd)
        if (cmpLast > 0) {
            target.add(p)
            if (scratch != null) {
                scratch.ensureAnnualDaysCapacity(n + 1)
                scratch.annualEpochDays[n] = endDay
            }
            return
        }
        if (cmpLast == 0) {
            if (p.filingDate >= last.filingDate) {
                target[n - 1] = p
                if (scratch != null) scratch.annualEpochDays[n - 1] = endDay
            }
            return
        }
        for (i in 0 until n) {
            val cmp = p.periodEnd.compareTo(target[i].periodEnd)
            if (cmp == 0) {
                if (p.filingDate >= target[i].filingDate) {
                    target[i] = p
                    if (scratch != null) scratch.annualEpochDays[i] = endDay
                }
                return
            }
            if (cmp < 0) {
                target.add(i, p)
                if (scratch != null) {
                    scratch.ensureAnnualDaysCapacity(n + 1)
                    System.arraycopy(scratch.annualEpochDays, i, scratch.annualEpochDays, i + 1, n - i)
                    scratch.annualEpochDays[i] = endDay
                }
                return
            }
        }
        target.add(p)
        if (scratch != null) {
            scratch.ensureAnnualDaysCapacity(n + 1)
            scratch.annualEpochDays[n] = endDay
        }
    }

    /** Maintains ascending `periodEnd` order and deduplicates by newest `filingDate` in O(1) for pre-sorted inputs. */
    private fun insertDedupSorted(target: ArrayList<RawPeriod>, p: RawPeriod) {
        val n = target.size
        if (n == 0) {
            target.add(p)
            return
        }
        val last = target[n - 1]
        val cmpLast = p.periodEnd.compareTo(last.periodEnd)
        if (cmpLast > 0) {
            target.add(p)
            return
        }
        if (cmpLast == 0) {
            if (p.filingDate >= last.filingDate) target[n - 1] = p
            return
        }
        for (i in 0 until n) {
            val cmp = p.periodEnd.compareTo(target[i].periodEnd)
            if (cmp == 0) {
                if (p.filingDate >= target[i].filingDate) target[i] = p
                return
            }
            if (cmp < 0) {
                target.add(i, p)
                return
            }
        }
        target.add(p)
    }

    private fun synthesizeMissingQ4s(
        annuals: List<RawPeriod>,
        quarters: List<RawPeriod>,
    ): List<RawPeriod> {
        val augmented = ArrayList<RawPeriod>(quarters.size + annuals.size)
        augmented.addAll(quarters)
        var addedAny = false

        for (ai in annuals.indices) {
            val fy = annuals[ai]
            val fyEndDay = isoToEpochDayOrMin(fy.periodEnd)
            if (fyEndDay == Long.MIN_VALUE) continue
            var hasQ4 = false
            for (qi in augmented.indices) {
                val qDay = isoToEpochDayOrMin(augmented[qi].periodEnd)
                if (qDay != Long.MIN_VALUE && abs(fyEndDay - qDay) <= 10L) {
                    hasQ4 = true
                    break
                }
            }
            if (hasQ4) continue

            val fyStart = fy.periodStart
            var q0: RawPeriod? = null
            var q1: RawPeriod? = null
            var q2: RawPeriod? = null
            var count = 0
            for (qi in quarters.indices) {
                val q = quarters[qi]
                val qDay = isoToEpochDayOrMin(q.periodEnd)
                if (qDay == Long.MIN_VALUE) continue
                val before = fyEndDay - qDay
                if (before in 70L..305L && (fyStart == null || q.periodEnd > fyStart)) {
                    when (count) {
                        0 -> q0 = q
                        1 -> q1 = q
                        2 -> q2 = q
                    }
                    count++
                }
            }
            if (count != 3 || q0 == null || q1 == null || q2 == null) continue
            val d0 = isoToEpochDayOrMin(q0.periodEnd)
            val d1 = isoToEpochDayOrMin(q1.periodEnd)
            val d2 = isoToEpochDayOrMin(q2.periodEnd)
            if (d0 == Long.MIN_VALUE || d1 == Long.MIN_VALUE || d2 == Long.MIN_VALUE) continue
            if ((d1 - d0) !in MIN_QUARTER_STEP_DAYS..MAX_QUARTER_STEP_DAYS ||
                (d2 - d1) !in MIN_QUARTER_STEP_DAYS..MAX_QUARTER_STEP_DAYS ||
                (fyEndDay - d2) !in MIN_QUARTER_STEP_DAYS..MAX_QUARTER_STEP_DAYS
            ) {
                continue
            }

            val q4Start = LocalDate.ofEpochDay(d2 + 1L).toString()
            insertDedupSorted(
                augmented,
                RawPeriod(
                    periodEnd = fy.periodEnd,
                    periodType = PeriodType.QUARTERLY,
                    periodStart = q4Start,
                    filingDate = fy.filingDate,
                    filingVersion = fy.filingVersion,
                    accountingBasis = fy.accountingBasis,
                    revenue = diffStrict(fy.revenue, q0.revenue, q1.revenue, q2.revenue),
                    ebit = diffStrict(fy.ebit, q0.ebit, q1.ebit, q2.ebit),
                    netIncome = diffStrict(fy.netIncome, q0.netIncome, q1.netIncome, q2.netIncome),
                    operatingCashFlow = diffStrict(fy.operatingCashFlow, q0.operatingCashFlow, q1.operatingCashFlow, q2.operatingCashFlow),
                    capex = diffStrict(fy.capex, q0.capex, q1.capex, q2.capex),
                    stockBasedCompensation = diffStrict(fy.stockBasedCompensation, q0.stockBasedCompensation, q1.stockBasedCompensation, q2.stockBasedCompensation),
                    totalDebt = fy.totalDebt,
                    cashAndEquivalents = fy.cashAndEquivalents,
                    shareholdersEquity = fy.shareholdersEquity,
                    minorityInterest = fy.minorityInterest,
                    periodEndShares = fy.periodEndShares,
                    dilutedShares = fy.dilutedShares,
                    dividendsPaid = diffStrict(fy.dividendsPaid, q0.dividendsPaid, q1.dividendsPaid, q2.dividendsPaid),
                    taxExpense = diffStrict(fy.taxExpense, q0.taxExpense, q1.taxExpense, q2.taxExpense),
                    pretaxIncome = diffStrict(fy.pretaxIncome, q0.pretaxIncome, q1.pretaxIncome, q2.pretaxIncome),
                    source = fy.source,
                ),
            )
            addedAny = true
        }
        return if (addedAny) augmented else quarters
    }

    private fun diffStrict(a: Double?, v1: Double?, v2: Double?, v3: Double?): Double? =
        if (a != null && v1 != null && v2 != null && v3 != null) a - (v1 + v2 + v3) else null

    private fun findContiguous4QStart(quarters: List<RawPeriod>, endExclusive: Int): Int {
        if (endExclusive < 4 || endExclusive > quarters.size) return -1
        val start = endExclusive - 4
        var prevDay = isoToEpochDayOrMin(quarters[start].periodEnd)
        if (prevDay == Long.MIN_VALUE) return -1
        for (i in start + 1 until endExclusive) {
            val day = isoToEpochDayOrMin(quarters[i].periodEnd)
            if (day == Long.MIN_VALUE || (day - prevDay) !in MIN_QUARTER_STEP_DAYS..MAX_QUARTER_STEP_DAYS) return -1
            prevDay = day
        }
        return start
    }

    private fun fillQuartersInto(
        quarters: List<RawPeriod>,
        start: Int,
        splits: List<SplitEvent>,
        fallbackAnnual: RawPeriod?,
        scratch: ReconstructScratch,
        isCurr: Boolean,
    ) {
        val q0 = quarters[start]
        val q1 = quarters[start + 1]
        val q2 = quarters[start + 2]
        val q3 = quarters[start + 3]
        val end = q3.periodEnd
        // NEVER mix stale FY OCF/CapEx/SBC/dividends with a newer rolling 4Q TTM window.
        // Only fall back to fallbackAnnual when it ends on the exact same period (<= 10d).
        val endGap = if (fallbackAnnual != null) daysBetweenOrMin(fallbackAnnual.periodEnd, end) else Long.MIN_VALUE
        val canFallback = endGap != Long.MIN_VALUE && abs(endGap) <= 10L

        var shSum = 0.0
        var shCnt = 0
        for (idx in start until start + 4) {
            val q = quarters[idx]
            val sh = q.dilutedShares
            if (sh != null && sh > 0.0) {
                shSum += sh * cumulativeSplitFactorForPeriod(q, splits)
                shCnt++
            }
        }

        val lbl = quarterLabel(end)
        val rev = sum4D(q0.revenue, q1.revenue, q2.revenue, q3.revenue, null, false)
        val eb = sum4D(q0.ebit, q1.ebit, q2.ebit, q3.ebit, null, false)
        val ni = sum4D(q0.netIncome, q1.netIncome, q2.netIncome, q3.netIncome, null, false)
        val ocf = sum4D(q0.operatingCashFlow, q1.operatingCashFlow, q2.operatingCashFlow, q3.operatingCashFlow, fallbackAnnual?.operatingCashFlow, canFallback)
        val cpx = sum4D(q0.capex, q1.capex, q2.capex, q3.capex, fallbackAnnual?.capex, canFallback)
        val sbc = sum4SbcD(q0.stockBasedCompensation, q1.stockBasedCompensation, q2.stockBasedCompensation, q3.stockBasedCompensation, fallbackAnnual?.stockBasedCompensation, canFallback)
        val div = sum4D(q0.dividendsPaid, q1.dividendsPaid, q2.dividendsPaid, q3.dividendsPaid, fallbackAnnual?.dividendsPaid, canFallback)
        val tax = sum4D(q0.taxExpense, q1.taxExpense, q2.taxExpense, q3.taxExpense, fallbackAnnual?.taxExpense, canFallback)
        val pre = sum4D(q0.pretaxIncome, q1.pretaxIncome, q2.pretaxIncome, q3.pretaxIncome, fallbackAnnual?.pretaxIncome, canFallback)
        val dil = if (shCnt > 0) shSum / shCnt else Double.NaN
        setScratchWindow(scratch, isCurr, end, lbl, true, rev, eb, ni, ocf, cpx, sbc, div, tax, pre, dil)
    }

    private fun sum4D(a: Double?, b: Double?, c: Double?, d: Double?, fb: Double?, canFallback: Boolean): Double =
        if (a != null && b != null && c != null && d != null) a + b + c + d
        else if (canFallback && fb != null) fb else Double.NaN

    /**
     * Sums quarterly SBC with proportional annualization when 3/4 quarters are reported
     * (prevents a single missing SEC YTD fact from silently zeroing TTM SBC to 0.0),
     * falling back to the latest FY SBC if available.
     */
    private fun sum4SbcD(a: Double?, b: Double?, c: Double?, d: Double?, fb: Double?, canFallback: Boolean): Double {
        var sum = 0.0
        var cnt = 0
        if (a != null) { sum += a; cnt++ }
        if (b != null) { sum += b; cnt++ }
        if (c != null) { sum += c; cnt++ }
        if (d != null) { sum += d; cnt++ }
        return when {
            cnt == 4 -> sum
            canFallback && fb != null -> fb
            cnt == 3 -> sum * (4.0 / 3.0)
            fb != null -> fb
            else -> Double.NaN
        }
    }

    private fun fillAnnualInto(
        p: RawPeriod,
        splits: List<SplitEvent>,
        hasSplits: Boolean,
        scratch: ReconstructScratch,
        isCurr: Boolean,
    ) {
        val sh = p.dilutedShares
        val adjDiluted = if (sh != null && sh > 0.0) {
            if (hasSplits) sh * cumulativeSplitFactorForPeriod(p, splits) else sh
        } else Double.NaN
        setScratchWindow(
            scratch = scratch,
            isCurr = isCurr,
            periodEnd = p.periodEnd,
            label = fyLabel(p.periodEnd),
            isQuarterly = false,
            revenue = p.revenue ?: Double.NaN,
            ebit = p.ebit ?: Double.NaN,
            netIncome = p.netIncome ?: Double.NaN,
            ocf = p.operatingCashFlow ?: Double.NaN,
            capex = p.capex ?: Double.NaN,
            sbc = p.stockBasedCompensation ?: Double.NaN,
            dividends = p.dividendsPaid ?: Double.NaN,
            tax = p.taxExpense ?: Double.NaN,
            pretax = p.pretaxIncome ?: Double.NaN,
            dilutedShares = adjDiluted,
        )
    }

    private fun setScratchWindow(
        scratch: ReconstructScratch,
        isCurr: Boolean,
        periodEnd: String,
        label: String,
        isQuarterly: Boolean,
        revenue: Double,
        ebit: Double,
        netIncome: Double,
        ocf: Double,
        capex: Double,
        sbc: Double,
        dividends: Double,
        tax: Double,
        pretax: Double,
        dilutedShares: Double,
    ) {
        if (isCurr) {
            scratch.hasCurr = true
            scratch.currPeriodEnd = periodEnd
            scratch.currLabel = label
            scratch.currIsQuarterly = isQuarterly
            scratch.currRevenue = revenue
            scratch.currEbit = ebit
            scratch.currNetIncome = netIncome
            scratch.currOcf = ocf
            scratch.currCapex = capex
            scratch.currSbc = sbc
            scratch.currDividends = dividends
            scratch.currTax = tax
            scratch.currPretax = pretax
            scratch.currDilutedShares = dilutedShares
        } else {
            scratch.hasPrior = true
            scratch.priorPeriodEnd = periodEnd
            scratch.priorLabel = label
            scratch.priorIsQuarterly = isQuarterly
            scratch.priorRevenue = revenue
            scratch.priorEbit = ebit
            scratch.priorNetIncome = netIncome
            scratch.priorOcf = ocf
            scratch.priorCapex = capex
            scratch.priorSbc = sbc
            scratch.priorDividends = dividends
            scratch.priorTax = tax
            scratch.priorPretax = pretax
            scratch.priorDilutedShares = dilutedShares
        }
    }

    private fun findBalanceOneYearPrior(
        annuals: List<RawPeriod>,
        annualEpochDays: LongArray?,
        quarters: List<RawPeriod>,
        latest: RawPeriod?,
        latestDayPrecomputed: Long,
    ): RawPeriod? {
        if (latest == null) return null
        val latestDay = if (latestDayPrecomputed != Long.MIN_VALUE) latestDayPrecomputed else isoToEpochDayOrMin(latest.periodEnd)
        if (latestDay == Long.MIN_VALUE) return null
        var best: RawPeriod? = null
        var bestDist = Long.MAX_VALUE

        for (i in annuals.indices) {
            val b = annuals[i]
            if (b.shareholdersEquity == null && b.totalDebt == null && b.cashAndEquivalents == null) continue
            val d = if (annualEpochDays != null) annualEpochDays[i] else isoToEpochDayOrMin(b.periodEnd)
            if (d == Long.MIN_VALUE) continue
            val days = latestDay - d
            if (days in 300L..430L) {
                val dist = abs(days - 365L)
                if (dist < bestDist) {
                    bestDist = dist
                    best = b
                }
            }
        }
        if (quarters.isNotEmpty()) {
            for (i in quarters.indices) {
                val b = quarters[i]
                if (b.shareholdersEquity == null && b.totalDebt == null && b.cashAndEquivalents == null) continue
                val d = isoToEpochDayOrMin(b.periodEnd)
                if (d == Long.MIN_VALUE) continue
                val days = latestDay - d
                if (days in 300L..430L) {
                    val dist = abs(days - 365L)
                    if (dist < bestDist) {
                        bestDist = dist
                        best = b
                    }
                }
            }
        }
        return best
    }

    fun isValidAnnualDuration(p: RawPeriod): Boolean {
        val start = p.periodStart ?: return true
        val days = daysBetweenOrMin(start, p.periodEnd)
        return days in MIN_ANNUAL_DAYS..MAX_ANNUAL_DAYS
    }

    private fun isValidAnnualDuration(p: RawPeriod, endDay: Long): Boolean {
        val start = p.periodStart ?: return true
        if (endDay == Long.MIN_VALUE) return false
        val startDay = isoToEpochDayOrMin(start)
        if (startDay == Long.MIN_VALUE) return false
        return (endDay - startDay) in MIN_ANNUAL_DAYS..MAX_ANNUAL_DAYS
    }

    fun isValidQuarterDuration(p: RawPeriod): Boolean {
        val start = p.periodStart ?: return true
        val days = daysBetweenOrMin(start, p.periodEnd)
        return days in MIN_QUARTER_DAYS..MAX_QUARTER_DAYS
    }

    private fun isValidQuarterDuration(p: RawPeriod, endDay: Long): Boolean {
        val start = p.periodStart ?: return true
        if (endDay == Long.MIN_VALUE) return false
        val startDay = isoToEpochDayOrMin(start)
        if (startDay == Long.MIN_VALUE) return false
        return (endDay - startDay) in MIN_QUARTER_DAYS..MAX_QUARTER_DAYS
    }

    fun daysBetween(startIso: String, endIso: String): Long? {
        val diff = daysBetweenOrMin(startIso, endIso)
        return if (diff == Long.MIN_VALUE) null else diff
    }

    internal fun daysBetweenOrMin(startIso: String, endIso: String): Long {
        val s = isoToEpochDayOrMin(startIso)
        if (s == Long.MIN_VALUE) return Long.MIN_VALUE
        val e = isoToEpochDayOrMin(endIso)
        if (e == Long.MIN_VALUE) return Long.MIN_VALUE
        return e - s
    }

    /**
     * Zero-allocation Gregorian `YYYY-MM-DD` -> epoch day converter
     * (Howard Hinnant's civil-to-days algorithm; returns `Long.MIN_VALUE` if invalid).
     */
    internal fun isoToEpochDayOrMin(iso: String): Long {
        if (iso.length < 10 || iso[4] != '-' || iso[7] != '-') return Long.MIN_VALUE
        val y = parseDigits4OrNeg(iso, 0)
        if (y < 0) return Long.MIN_VALUE
        val m = parseDigits2OrNeg(iso, 5)
        if (m !in 1..12) return Long.MIN_VALUE
        val d = parseDigits2OrNeg(iso, 8)
        if (d !in 1..31) return Long.MIN_VALUE
        val yr = if (m <= 2) y - 1 else y
        val era = if (yr >= 0) yr / 400 else (yr - 399) / 400
        val yoe = yr - era * 400
        val doy = (153 * (m + if (m > 2) -3 else 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097L + doe - 719468L
    }

    fun isoToEpochDay(iso: String): Long? {
        val d = isoToEpochDayOrMin(iso)
        return if (d == Long.MIN_VALUE) null else d
    }

    fun parseYearFast(iso: String): Int? {
        val y = parseYearOrNeg(iso)
        return if (y < 0) null else y
    }

    internal fun parseYearOrNeg(iso: String): Int =
        if (iso.length >= 4) parseDigits4OrNeg(iso, 0) else -1

    private fun parseDigits4OrNeg(s: String, off: Int): Int {
        val d0 = s[off] - '0'
        val d1 = s[off + 1] - '0'
        val d2 = s[off + 2] - '0'
        val d3 = s[off + 3] - '0'
        if ((d0 or d1 or d2 or d3) < 0 || d0 > 9 || d1 > 9 || d2 > 9 || d3 > 9) return -1
        return d0 * 1000 + d1 * 100 + d2 * 10 + d3
    }

    private fun parseDigits2OrNeg(s: String, off: Int): Int {
        val d0 = s[off] - '0'
        val d1 = s[off + 1] - '0'
        if ((d0 or d1) < 0 || d0 > 9 || d1 > 9) return -1
        return d0 * 10 + d1
    }

    private val FY_LABELS = Array(41) { i -> "FY${2000 + i}" }

    private fun fyLabel(isoEnd: String): String {
        val y = parseYearOrNeg(isoEnd)
        if (y in 2000..2040) return FY_LABELS[y - 2000]
        return "FY${isoEnd.substring(0, minOf(4, isoEnd.length))}"
    }

    private fun quarterLabel(isoEnd: String): String {
        val m = if (isoEnd.length >= 7) parseDigits2OrNeg(isoEnd, 5) else -1
        if (m !in 1..12) return isoEnd
        val q = ((m - 1) / 3) + 1
        return "${isoEnd.substring(0, 4)}Q$q"
    }
}
