package com.lynchscreener.domain

import com.lynchscreener.domain.model.PeriodType
import com.lynchscreener.domain.model.RawPeriod
import com.lynchscreener.domain.model.SplitEvent
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Chronological, calendar-agnostic TTM (trailing twelve months) reconstructor
 * and split-factor normalizer.
 *
 * Works natively for non-calendar fiscal years (e.g. NVDA Jan 28, WMT Jan 31,
 * AAPL Sep 28, MSFT Jun 30, RAIZ4 Mar 31) by keying strictly on ISO `periodEnd`
 * dates and real day durations instead of calendar years.
 *
 * ZERO silent defaults: if any quarter in a 4-quarter window lacks a flow field,
 * that field is never treated as 0.0.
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
        /** Valid full-year annual periods sorted oldest → newest, filtered by `asOfDate`. */
        val annuals: List<RawPeriod>,
        /** Valid isolated quarterly periods sorted oldest → newest, filtered by `asOfDate`. */
        val quarters: List<RawPeriod>,
        /** Most recent 12-month flow window (rolling 4Q when newer than latest annual, else latest annual). */
        val currentTtm: TtmWindow?,
        /** Prior 12-month flow window (for YoY revenue, margin delta, and earnings momentum). */
        val priorTtm: TtmWindow?,
        /** Most recent balance-sheet snapshot (across annual + quarterly). */
        val latestBalance: RawPeriod?,
        /** Balance-sheet snapshot ~1 year earlier (used for average Invested Capital). */
        val priorYearBalance: RawPeriod?,
        /** Annual periods with share counts normalized to current post-split basis. */
        val splitAdjustedAnnualShares: List<Pair<String, Double>>,
        /** Latest period-end share count normalized to current post-split basis. */
        val latestPeriodEndShares: Double?,
        /** Latest diluted share count normalized to current post-split basis. */
        val latestDilutedShares: Double?,
    )

    /**
     * Cumulative split multiplier to translate a historical share count reported at
     * [periodEnd] onto today's post-split basis.
     *
     * Any split whose effective date is strictly AFTER [periodEnd] multiplies the
     * historical share count by `split.factor`.
     */
    fun cumulativeSplitFactor(periodEnd: String, splits: List<SplitEvent>): Double {
        if (splits.isEmpty()) return 1.0
        var factor = 1.0
        for (split in splits) {
            if (split.factor > 0.0 && split.factor.isFinite() && split.date > periodEnd) {
                factor *= split.factor
            }
        }
        return factor
    }

    /**
     * Reconstructs chronologically aligned annual, quarterly, and TTM windows.
     *
     * @param asOfDate optional point-in-time cutoff (`YYYY-MM-DD`). When provided,
     *   only periods with `filingDate <= asOfDate` are visible (zero look-ahead bias).
     */
    fun reconstruct(
        rawPeriods: List<RawPeriod>,
        splits: List<SplitEvent> = emptyList(),
        asOfDate: String? = null,
    ): ReconstructedSeries {
        val visible = if (asOfDate.isNullOrBlank()) {
            rawPeriods
        } else {
            rawPeriods.filter { it.filingDate.isNotBlank() && it.filingDate <= asOfDate }
        }

        // Deduplicate by (periodEnd, periodType) keeping the newest filingDate (restatements win).
        val deduped = LinkedHashMap<Pair<String, PeriodType>, RawPeriod>(visible.size)
        for (p in visible) {
            val key = p.periodEnd to p.periodType
            val prev = deduped[key]
            if (prev == null || p.filingDate >= prev.filingDate) {
                deduped[key] = p
            }
        }

        val annuals = deduped.values
            .filter { it.periodType == PeriodType.ANNUAL && isValidAnnualDuration(it) }
            .sortedBy { it.periodEnd }

        val rawQuarters = deduped.values
            .filter { it.periodType == PeriodType.QUARTERLY && isValidQuarterDuration(it) }
            .sortedBy { it.periodEnd }

        // Synthesize missing Q4s (SEC 10-K and CVM DFP omit standalone Q4 filings):
        // Q4 = FY - (Q1 + Q2 + Q3) matched by real fiscal-year date window so
        // non-calendar filers (NVDA, WMT, AAPL, RAIZ4) work identically to Dec-31 filers.
        val quarters = synthesizeMissingQ4s(annuals, rawQuarters)

        val latestAnnual = annuals.lastOrNull()
        val latest4Q = extractContiguous4Q(quarters, quarters.size)
        val useQuarterlyCurrent = latest4Q != null &&
            (latestAnnual == null || latest4Q.last().periodEnd > latestAnnual.periodEnd)

        val currentTtm: TtmWindow?
        val priorTtm: TtmWindow?

        if (useQuarterlyCurrent && latest4Q != null) {
            currentTtm = sumQuarters(latest4Q, splits, fallbackAnnual = latestAnnual)
            val prior4Q = extractContiguous4Q(quarters, quarters.size - 4)
            priorTtm = when {
                prior4Q != null -> sumQuarters(prior4Q, splits, fallbackAnnual = null)
                latestAnnual != null -> annualToWindow(latestAnnual, splits)
                else -> null
            }
        } else if (latestAnnual != null) {
            currentTtm = annualToWindow(latestAnnual, splits)
            priorTtm = annuals.getOrNull(annuals.size - 2)?.let { annualToWindow(it, splits) }
        } else {
            currentTtm = null
            priorTtm = null
        }

        val allWithBalance = deduped.values
            .filter { it.shareholdersEquity != null || it.totalDebt != null || it.cashAndEquivalents != null }
            .sortedBy { it.periodEnd }
        val latestBalance = allWithBalance.lastOrNull()
        val priorYearBalance = findBalanceOneYearPrior(allWithBalance, latestBalance)

        val splitAdjustedAnnualShares = annuals.mapNotNull { p ->
            val rawShares = p.dilutedShares ?: p.periodEndShares
            if (rawShares != null && rawShares > 0.0) {
                p.periodEnd to (rawShares * cumulativeSplitFactor(p.periodEnd, splits))
            } else {
                null
            }
        }

        val latestSharePeriod = deduped.values
            .filter { it.periodEndShares != null && it.periodEndShares > 0.0 }
            .maxByOrNull { it.periodEnd }
        val latestPeriodEndShares = latestSharePeriod?.let {
            it.periodEndShares!! * cumulativeSplitFactor(it.periodEnd, splits)
        }

        val latestDilutedPeriod = deduped.values
            .filter { it.dilutedShares != null && it.dilutedShares > 0.0 }
            .maxByOrNull { it.periodEnd }
        val latestDilutedShares = latestDilutedPeriod?.let {
            it.dilutedShares!! * cumulativeSplitFactor(it.periodEnd, splits)
        }

        return ReconstructedSeries(
            annuals = annuals,
            quarters = quarters,
            currentTtm = currentTtm,
            priorTtm = priorTtm,
            latestBalance = latestBalance,
            priorYearBalance = priorYearBalance,
            splitAdjustedAnnualShares = splitAdjustedAnnualShares,
            latestPeriodEndShares = latestPeriodEndShares,
            latestDilutedShares = latestDilutedShares,
        )
    }

    private fun synthesizeMissingQ4s(
        annuals: List<RawPeriod>,
        quarters: List<RawPeriod>,
    ): List<RawPeriod> {
        if (annuals.isEmpty() || quarters.size < 3) return quarters
        val existingEnds = quarters.mapTo(HashSet(quarters.size)) { it.periodEnd }
        val augmented = ArrayList<RawPeriod>(quarters.size + annuals.size)
        augmented.addAll(quarters)

        for (fy in annuals) {
            // Already have a standalone Q4 ending within 10 days of FY end? Skip.
            val hasQ4 = existingEnds.any { end ->
                val d = daysBetween(end, fy.periodEnd)
                d != null && kotlin.math.abs(d) <= 10L
            }
            if (hasQ4) continue

            // Find the 3 preceding quarters belonging to this fiscal year:
            // periodEnd strictly before fy.periodEnd and within ~300 days before fy.periodEnd
            // (and >= fy.periodStart when known).
            val fyStart = fy.periodStart
            val inFy = quarters.filter { q ->
                val daysBeforeEnd = daysBetween(q.periodEnd, fy.periodEnd) ?: return@filter false
                daysBeforeEnd in 70L..305L && (fyStart == null || q.periodEnd > fyStart)
            }
            if (inFy.size != 3) continue
            val g1 = daysBetween(inFy[0].periodEnd, inFy[1].periodEnd) ?: continue
            val g2 = daysBetween(inFy[1].periodEnd, inFy[2].periodEnd) ?: continue
            val g3 = daysBetween(inFy[2].periodEnd, fy.periodEnd) ?: continue
            if (g1 !in MIN_QUARTER_STEP_DAYS..MAX_QUARTER_STEP_DAYS ||
                g2 !in MIN_QUARTER_STEP_DAYS..MAX_QUARTER_STEP_DAYS ||
                g3 !in MIN_QUARTER_STEP_DAYS..MAX_QUARTER_STEP_DAYS
            ) {
                continue
            }

            fun diffStrict(sel: (RawPeriod) -> Double?): Double? {
                val a = sel(fy) ?: return null
                val v1 = sel(inFy[0]) ?: return null
                val v2 = sel(inFy[1]) ?: return null
                val v3 = sel(inFy[2]) ?: return null
                return a - (v1 + v2 + v3)
            }

            val q4Start = try {
                LocalDate.parse(inFy[2].periodEnd.take(10)).plusDays(1).toString()
            } catch (_: Exception) {
                null
            }

            augmented.add(
                RawPeriod(
                    periodEnd = fy.periodEnd,
                    periodType = PeriodType.QUARTERLY,
                    periodStart = q4Start,
                    filingDate = fy.filingDate,
                    filingVersion = fy.filingVersion,
                    accountingBasis = fy.accountingBasis,
                    revenue = diffStrict { it.revenue },
                    ebit = diffStrict { it.ebit },
                    netIncome = diffStrict { it.netIncome },
                    operatingCashFlow = diffStrict { it.operatingCashFlow },
                    capex = diffStrict { it.capex },
                    stockBasedCompensation = diffStrict { it.stockBasedCompensation },
                    totalDebt = fy.totalDebt,
                    cashAndEquivalents = fy.cashAndEquivalents,
                    shareholdersEquity = fy.shareholdersEquity,
                    minorityInterest = fy.minorityInterest,
                    periodEndShares = fy.periodEndShares,
                    dilutedShares = fy.dilutedShares,
                    dividendsPaid = diffStrict { it.dividendsPaid },
                    taxExpense = diffStrict { it.taxExpense },
                    pretaxIncome = diffStrict { it.pretaxIncome },
                    source = fy.source,
                ),
            )
            existingEnds.add(fy.periodEnd)
        }

        augmented.sortBy { it.periodEnd }
        return augmented
    }

    private fun extractContiguous4Q(quarters: List<RawPeriod>, endExclusive: Int): List<RawPeriod>? {
        if (endExclusive < 4 || endExclusive > quarters.size) return null
        val slice = quarters.subList(endExclusive - 4, endExclusive)
        for (i in 1 until slice.size) {
            val gap = daysBetween(slice[i - 1].periodEnd, slice[i].periodEnd) ?: return null
            if (gap !in MIN_QUARTER_STEP_DAYS..MAX_QUARTER_STEP_DAYS) return null
        }
        return slice
    }

    private fun sumQuarters(
        qs: List<RawPeriod>,
        splits: List<SplitEvent>,
        fallbackAnnual: RawPeriod?,
    ): TtmWindow {
        val end = qs.last().periodEnd
        val canFallback = fallbackAnnual != null &&
            (daysBetween(fallbackAnnual.periodEnd, end) ?: Long.MAX_VALUE) in 0L..400L

        fun sumStrict(selector: (RawPeriod) -> Double?, allowAnnualFallback: Boolean = false): Double? {
            var acc = 0.0
            for (q in qs) {
                val v = selector(q) ?: return if (allowAnnualFallback && canFallback) selector(fallbackAnnual!!) else null
                acc += v
            }
            return acc
        }

        // Split-adjusted average diluted shares across the 4 quarters
        val adjShares = qs.mapNotNull { q ->
            q.dilutedShares?.takeIf { it > 0.0 }?.times(cumulativeSplitFactor(q.periodEnd, splits))
        }
        val avgDiluted = if (adjShares.isNotEmpty()) adjShares.average() else null

        return TtmWindow(
            periodEnd = end,
            label = quarterLabel(end),
            isQuarterly = true,
            revenue = sumStrict({ it.revenue }),
            ebit = sumStrict({ it.ebit }),
            netIncome = sumStrict({ it.netIncome }),
            operatingCashFlow = sumStrict({ it.operatingCashFlow }, allowAnnualFallback = true),
            capex = sumStrict({ it.capex }, allowAnnualFallback = true),
            stockBasedCompensation = sumStrict({ it.stockBasedCompensation }, allowAnnualFallback = true),
            dividendsPaid = sumStrict({ it.dividendsPaid }, allowAnnualFallback = true),
            taxExpense = sumStrict({ it.taxExpense }, allowAnnualFallback = true),
            pretaxIncome = sumStrict({ it.pretaxIncome }, allowAnnualFallback = true),
            dilutedShares = avgDiluted,
        )
    }

    private fun annualToWindow(p: RawPeriod, splits: List<SplitEvent>): TtmWindow {
        val adjDiluted = p.dilutedShares?.takeIf { it > 0.0 }
            ?.times(cumulativeSplitFactor(p.periodEnd, splits))
        return TtmWindow(
            periodEnd = p.periodEnd,
            label = "FY${p.periodEnd.take(4)}",
            isQuarterly = false,
            revenue = p.revenue,
            ebit = p.ebit,
            netIncome = p.netIncome,
            operatingCashFlow = p.operatingCashFlow,
            capex = p.capex,
            stockBasedCompensation = p.stockBasedCompensation,
            dividendsPaid = p.dividendsPaid,
            taxExpense = p.taxExpense,
            pretaxIncome = p.pretaxIncome,
            dilutedShares = adjDiluted,
        )
    }

    private fun findBalanceOneYearPrior(
        balances: List<RawPeriod>,
        latest: RawPeriod?,
    ): RawPeriod? {
        if (latest == null || balances.size < 2) return null
        var best: RawPeriod? = null
        var bestDist = Long.MAX_VALUE
        for (b in balances) {
            if (b.periodEnd >= latest.periodEnd) continue
            val days = daysBetween(b.periodEnd, latest.periodEnd) ?: continue
            if (days in 300L..430L) {
                val dist = kotlin.math.abs(days - 365L)
                if (dist < bestDist) {
                    bestDist = dist
                    best = b
                }
            }
        }
        return best
    }

    fun isValidAnnualDuration(p: RawPeriod): Boolean {
        val start = p.periodStart ?: return true
        val days = daysBetween(start, p.periodEnd) ?: return false
        return days in MIN_ANNUAL_DAYS..MAX_ANNUAL_DAYS
    }

    fun isValidQuarterDuration(p: RawPeriod): Boolean {
        val start = p.periodStart ?: return true
        val days = daysBetween(start, p.periodEnd) ?: return false
        return days in MIN_QUARTER_DAYS..MAX_QUARTER_DAYS
    }

    fun daysBetween(startIso: String, endIso: String): Long? {
        val s = isoToEpochDay(startIso) ?: return null
        val e = isoToEpochDay(endIso) ?: return null
        return e - s
    }

    /**
     * Zero-allocation Gregorian `YYYY-MM-DD` -> epoch day converter
     * (Howard Hinnant's civil-to-days algorithm; ~30x faster than `LocalDate.parse`).
     */
    internal fun isoToEpochDay(iso: String): Long? {
        if (iso.length < 10 || iso[4] != '-' || iso[7] != '-') return null
        val y = parseDigits4(iso, 0) ?: return null
        val m = parseDigits2(iso, 5) ?: return null
        val d = parseDigits2(iso, 8) ?: return null
        if (m !in 1..12 || d !in 1..31) return null
        val yr = if (m <= 2) y - 1 else y
        val era = if (yr >= 0) yr / 400 else (yr - 399) / 400
        val yoe = yr - era * 400
        val doy = (153 * (m + if (m > 2) -3 else 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097L + doe - 719468L
    }

    private fun parseDigits4(s: String, off: Int): Int? {
        val d0 = s[off] - '0'
        val d1 = s[off + 1] - '0'
        val d2 = s[off + 2] - '0'
        val d3 = s[off + 3] - '0'
        if ((d0 or d1 or d2 or d3) < 0 || d0 > 9 || d1 > 9 || d2 > 9 || d3 > 9) return null
        return d0 * 1000 + d1 * 100 + d2 * 10 + d3
    }

    private fun parseDigits2(s: String, off: Int): Int? {
        val d0 = s[off] - '0'
        val d1 = s[off + 1] - '0'
        if ((d0 or d1) < 0 || d0 > 9 || d1 > 9) return null
        return d0 * 10 + d1
    }

    private fun quarterLabel(isoEnd: String): String {
        val year = isoEnd.take(4)
        val month = isoEnd.drop(5).take(2).toIntOrNull() ?: return isoEnd
        val q = ((month - 1) / 3) + 1
        return "${year}Q$q"
    }
}
