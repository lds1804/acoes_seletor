package com.lynchscreener.data.remote.parser

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.lynchscreener.data.local.entity.FinancialPeriodEntity
import com.lynchscreener.domain.TtmReconstructor
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.StandardCharsets
import kotlin.math.abs

/**
 * Zero-OOM streaming parser for SEC EDGAR `companyfacts/CIK{cik10}.json`.
 *
 * Uses Gson's pull-based [JsonReader] over an [InputStream] / [Reader]:
 *  - NEVER loads the 10–15 MB JSON payload into a `String` or DOM tree.
 *  - Only inspects `facts -> us-gaap` and `facts -> dei` for the closed set of
 *    [WANTED_TAGS]; skips every other tag immediately via `reader.skipValue()`.
 *  - Prevents debt double-counting (`LongTermDebt` vs `LongTermDebtNoncurrent` +
 *    `LongTermDebtCurrent` vs `DebtCurrent`).
 *  - Deduplicates by `(periodEnd, periodType)` keeping the newest `filingDate`
 *    (restatements always win).
 *  - Validates exact day durations (`330..385d` for 10-K/20-F, `68..112d` for 10-Q)
 *    and de-cumulates YTD 10-Q cash-flow tags (`6M - Q1`, `9M - 6M`) by fiscal-year start.
 *  - ZERO silent `0.0` defaults: missing tags remain `null`.
 */
object SecEdgarStreamParser {

    private const val MIN_ANNUAL_DAYS = 330L
    private const val MAX_ANNUAL_DAYS = 385L
    private const val MIN_QUARTER_DAYS = 68L
    private const val MAX_QUARTER_DAYS = 112L
    private const val MAX_ANNUAL_PERIODS = 10
    private const val MAX_QUARTER_PERIODS = 16

    // Ordered fallback chains per accounting concept
    private val REVENUE_TAGS = listOf(
        "RevenueFromContractWithCustomerExcludingAssessedTax",
        "RevenueFromContractWithCustomerIncludingAssessedTax",
        "Revenues",
        "SalesRevenueNet",
        "RegulatedAndUnregulatedOperatingRevenue",
        "OperatingLeaseLeaseIncome",
        "LeaseIncome",
        "RealEstateRevenueNet",
        "InterestAndDividendIncomeOperating",
        "InterestIncomeExpenseNet",
    )
    private val EBIT_TAGS = listOf("OperatingIncomeLoss")
    private val INTEREST_EXPENSE_TAGS = listOf(
        "InterestExpense",
        "InterestExpenseOperating",
        "InterestExpenseDebt",
        "InterestAndDebtExpense",
    )
    private val GROSS_PROFIT_TAGS = listOf("GrossProfit")
    private val OPEX_TAGS = listOf("OperatingExpenses")
    private val NET_INCOME_TAGS = listOf(
        "NetIncomeLoss",
        "NetIncomeLossAvailableToCommonStockholdersBasic",
        "ProfitLoss",
    )
    private val OCF_TAGS = listOf("NetCashProvidedByUsedInOperatingActivities")
    private val CAPEX_TAGS = listOf(
        "PaymentsToAcquirePropertyPlantAndEquipment",
        "PaymentsToAcquireProductiveAssets",
    )
    private val SBC_TAGS = listOf(
        "ShareBasedCompensation",
        "AllocatedShareBasedCompensationExpense",
    )
    private val EQUITY_TAGS = listOf(
        "StockholdersEquity",
        "StockholdersEquityIncludingPortionAttributableToNoncontrollingInterest",
    )
    private val MINORITY_TAGS = listOf("MinorityInterest")
    private val CASH_TAGS = listOf(
        "CashCashEquivalentsAndShortTermInvestments",
        "CashAndCashEquivalentsAtCarryingValue",
    )
    private val DEBT_NONCURRENT_TAGS = listOf(
        "LongTermDebtNoncurrent",
        "LongTermDebtAndCapitalLeaseObligations",
    )
    private val DEBT_TOTAL_LT_TAGS = listOf(
        "LongTermDebt",
        "LongTermDebtAndCapitalLeaseObligationsIncludingCurrentMaturities",
        "DebtAndCapitalLeaseObligations",
        "DebtInstrumentCarryingAmount",
        "SeniorNotes",
        "NotesPayable",
        "UnsecuredLongTermDebt",
        "UnsecuredDebt",
    )
    private val DEBT_CURRENT_TOTAL_TAGS = listOf("DebtCurrent")
    private val DEBT_LT_CURRENT_TAGS = listOf(
        "LongTermDebtCurrent",
        "LongTermDebtAndCapitalLeaseObligationsCurrent",
    )
    private val DEBT_SHORT_TERM_TAGS = listOf("ShortTermBorrowings", "CommercialPaper")

    private val DILUTED_SHARES_TAGS = listOf("WeightedAverageNumberOfDilutedSharesOutstanding")
    private val PERIOD_END_SHARES_TAGS = listOf(
        "EntityCommonStockSharesOutstanding",
        "CommonStockSharesOutstanding",
    )
    private val DIVIDENDS_PAID_TAGS = listOf(
        "PaymentsOfDividendsCommonStock",
        "PaymentsOfDividends",
    )
    private val TAX_TAGS = listOf("IncomeTaxExpenseBenefit")
    private val PRETAX_TAGS = listOf(
        "IncomeLossFromContinuingOperationsBeforeIncomeTaxesExtraordinaryItemsNoncontrollingInterest",
        "IncomeLossFromContinuingOperationsBeforeIncomeTaxesMinorityInterestAndIncomeLossFromEquityMethodInvestments",
    )

    private val WANTED_TAGS: Set<String> = buildSet {
        addAll(REVENUE_TAGS)
        addAll(EBIT_TAGS)
        addAll(INTEREST_EXPENSE_TAGS)
        addAll(GROSS_PROFIT_TAGS)
        addAll(OPEX_TAGS)
        addAll(NET_INCOME_TAGS)
        addAll(OCF_TAGS)
        addAll(CAPEX_TAGS)
        addAll(SBC_TAGS)
        addAll(EQUITY_TAGS)
        addAll(MINORITY_TAGS)
        addAll(CASH_TAGS)
        addAll(DEBT_NONCURRENT_TAGS)
        addAll(DEBT_TOTAL_LT_TAGS)
        addAll(DEBT_CURRENT_TOTAL_TAGS)
        addAll(DEBT_LT_CURRENT_TAGS)
        addAll(DEBT_SHORT_TERM_TAGS)
        addAll(DILUTED_SHARES_TAGS)
        addAll(PERIOD_END_SHARES_TAGS)
        addAll(DIVIDENDS_PAID_TAGS)
        addAll(TAX_TAGS)
        addAll(PRETAX_TAGS)
    }

    private val SHARE_TAGS: Set<String> = (DILUTED_SHARES_TAGS + PERIOD_END_SHARES_TAGS).toSet()
    private val ANNUAL_FORMS = setOf("10-K", "10-K/A", "20-F", "20-F/A")
    private val QUARTER_FORMS = setOf("10-Q", "10-Q/A")

    data class ParsedSecCompany(
        val entityName: String?,
        val periods: List<FinancialPeriodEntity>,
    )

    private data class FactPoint(
        val start: String?,
        val end: String,
        val filed: String,
        val form: String,
        val accn: String?,
        val value: Double,
    )

    fun parseStream(
        ticker: String,
        inputStream: InputStream,
        minEndYear: Int = 2015,
    ): ParsedSecCompany = parseReader(
        ticker = ticker,
        reader = BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8), 16 * 1024),
        minEndYear = minEndYear,
    )

    fun parseReader(
        ticker: String,
        reader: Reader,
        minEndYear: Int = 2015,
    ): ParsedSecCompany {
        var entityName: String? = null
        // tag -> filtered compact list of FactPoints (only WANTED_TAGS retained in RAM!)
        val tagFacts = HashMap<String, MutableList<FactPoint>>(WANTED_TAGS.size)

        JsonReader(reader).use { jr ->
            jr.isLenient = true
            if (jr.peek() != JsonToken.BEGIN_OBJECT) return ParsedSecCompany(null, emptyList())
            jr.beginObject()
            while (jr.hasNext()) {
                when (jr.nextName()) {
                    "entityName" -> entityName = nextStringOrNull(jr)
                    "facts" -> readFactsObject(jr, tagFacts, minEndYear)
                    else -> jr.skipValue()
                }
            }
            jr.endObject()
        }

        val periods = assemblePeriods(ticker, tagFacts)
        return ParsedSecCompany(entityName = entityName, periods = periods)
    }

    private fun readFactsObject(
        jr: JsonReader,
        tagFacts: HashMap<String, MutableList<FactPoint>>,
        minEndYear: Int,
    ) {
        if (jr.peek() != JsonToken.BEGIN_OBJECT) {
            jr.skipValue()
            return
        }
        jr.beginObject()
        while (jr.hasNext()) {
            val ns = jr.nextName()
            if (ns == "us-gaap" || ns == "dei") {
                readNamespaceObject(jr, tagFacts, minEndYear)
            } else {
                jr.skipValue()
            }
        }
        jr.endObject()
    }

    private fun readNamespaceObject(
        jr: JsonReader,
        tagFacts: HashMap<String, MutableList<FactPoint>>,
        minEndYear: Int,
    ) {
        if (jr.peek() != JsonToken.BEGIN_OBJECT) {
            jr.skipValue()
            return
        }
        jr.beginObject()
        while (jr.hasNext()) {
            val tag = jr.nextName()
            if (tag !in WANTED_TAGS) {
                jr.skipValue()
                continue
            }
            val expectedUnit = if (tag in SHARE_TAGS) "shares" else "USD"
            readTagObject(jr, tag, expectedUnit, tagFacts, minEndYear)
        }
        jr.endObject()
    }

    private fun readTagObject(
        jr: JsonReader,
        tag: String,
        expectedUnit: String,
        tagFacts: HashMap<String, MutableList<FactPoint>>,
        minEndYear: Int,
    ) {
        if (jr.peek() != JsonToken.BEGIN_OBJECT) {
            jr.skipValue()
            return
        }
        jr.beginObject()
        while (jr.hasNext()) {
            if (jr.nextName() == "units") {
                readUnitsObject(jr, tag, expectedUnit, tagFacts, minEndYear)
            } else {
                jr.skipValue()
            }
        }
        jr.endObject()
    }

    private fun readUnitsObject(
        jr: JsonReader,
        tag: String,
        expectedUnit: String,
        tagFacts: HashMap<String, MutableList<FactPoint>>,
        minEndYear: Int,
    ) {
        if (jr.peek() != JsonToken.BEGIN_OBJECT) {
            jr.skipValue()
            return
        }
        jr.beginObject()
        while (jr.hasNext()) {
            val unitKey = jr.nextName()
            if (!unitKey.equals(expectedUnit, ignoreCase = true)) {
                jr.skipValue()
                continue
            }
            if (jr.peek() != JsonToken.BEGIN_ARRAY) {
                jr.skipValue()
                continue
            }
            val list = tagFacts.getOrPut(tag) { ArrayList(32) }
            jr.beginArray()
            while (jr.hasNext()) {
                readFactObject(jr, list, minEndYear)
            }
            jr.endArray()
        }
        jr.endObject()
    }

    private fun readFactObject(
        jr: JsonReader,
        out: MutableList<FactPoint>,
        minEndYear: Int,
    ) {
        if (jr.peek() != JsonToken.BEGIN_OBJECT) {
            jr.skipValue()
            return
        }
        var start: String? = null
        var end: String? = null
        var filed: String? = null
        var form: String? = null
        var accn: String? = null
        var value = Double.NaN

        jr.beginObject()
        while (jr.hasNext()) {
            when (jr.nextName()) {
                "start" -> start = nextStringOrNull(jr)
                "end" -> end = nextStringOrNull(jr)
                "filed" -> filed = nextStringOrNull(jr)
                "form" -> form = nextStringOrNull(jr)
                "accn" -> accn = nextStringOrNull(jr)
                "val" -> value = nextDoubleOrNaN(jr)
                else -> jr.skipValue()
            }
        }
        jr.endObject()

        val cleanEnd = end?.takeIf { it.length >= 10 } ?: return
        val endYear = TtmReconstructor.parseYearFast(cleanEnd) ?: return
        if (endYear < minEndYear) return
        val cleanForm = form.orEmpty()
        if (cleanForm !in ANNUAL_FORMS && cleanForm !in QUARTER_FORMS) return
        if (value.isNaN() || !value.isFinite()) return

        out.add(
            FactPoint(
                start = start?.takeIf { it.length >= 10 },
                end = cleanEnd.substring(0, 10),
                filed = filed?.takeIf { it.length >= 10 }?.substring(0, 10).orEmpty(),
                form = cleanForm,
                accn = accn,
                value = value,
            ),
        )
    }

    private fun nextStringOrNull(jr: JsonReader): String? =
        if (jr.peek() == JsonToken.NULL) {
            jr.nextNull()
            null
        } else {
            jr.nextString()
        }

    private fun nextDoubleOrNaN(jr: JsonReader): Double = when (jr.peek()) {
        JsonToken.NULL -> {
            jr.nextNull()
            Double.NaN
        }
        JsonToken.NUMBER -> jr.nextDouble()
        JsonToken.STRING -> jr.nextString().toDoubleOrNull() ?: Double.NaN
        else -> {
            jr.skipValue()
            Double.NaN
        }
    }

    // -----------------------------------------------------------------
    // Assembly: Fallback chains + YTD de-cumulation + Zero double-counting debt
    // -----------------------------------------------------------------

    private fun assemblePeriods(
        ticker: String,
        tagFacts: Map<String, List<FactPoint>>,
    ): List<FinancialPeriodEntity> {
        val annualEnds = collectDistinctEnds(tagFacts, isAnnual = true)
            .sorted()
            .takeLast(MAX_ANNUAL_PERIODS)
        val quarterEnds = collectDistinctEnds(tagFacts, isAnnual = false)
            .sorted()
            .takeLast(MAX_QUARTER_PERIODS)

        val result = ArrayList<FinancialPeriodEntity>(annualEnds.size + quarterEnds.size)

        // Pre-resolve annual series per concept (ordered fallback chain, newest filingDate wins)
        val annRev = resolveFlowSeries(tagFacts, REVENUE_TAGS, isAnnual = true)
        val annEbit = resolveFlowSeries(tagFacts, EBIT_TAGS, isAnnual = true)
        val annInt = resolveFlowSeries(tagFacts, INTEREST_EXPENSE_TAGS, isAnnual = true)
        val annGp = resolveFlowSeries(tagFacts, GROSS_PROFIT_TAGS, isAnnual = true)
        val annOpex = resolveFlowSeries(tagFacts, OPEX_TAGS, isAnnual = true)
        val annNi = resolveFlowSeries(tagFacts, NET_INCOME_TAGS, isAnnual = true)
        val annOcf = resolveFlowSeries(tagFacts, OCF_TAGS, isAnnual = true)
        val annCapex = resolveFlowSeries(tagFacts, CAPEX_TAGS, isAnnual = true)
        val annSbc = resolveFlowSeries(tagFacts, SBC_TAGS, isAnnual = true)
        val annDiv = resolveFlowSeries(tagFacts, DIVIDENDS_PAID_TAGS, isAnnual = true)
        val annTax = resolveFlowSeries(tagFacts, TAX_TAGS, isAnnual = true)
        val annPretax = resolveFlowSeries(tagFacts, PRETAX_TAGS, isAnnual = true)
        val annEq = resolveInstantSeries(tagFacts, EQUITY_TAGS, isAnnual = true)
        val annMin = resolveInstantSeries(tagFacts, MINORITY_TAGS, isAnnual = true)
        val annCash = resolveInstantSeries(tagFacts, CASH_TAGS, isAnnual = true)
        val annDebt = resolveTotalDebtSeries(tagFacts, isAnnual = true)
        val annShares = resolveAlignedShareSeries(tagFacts, annualEnds, isAnnual = true, annRev, annEq)

        for (end in annualEnds) {
            val anchor = annNi[end] ?: annRev[end] ?: annEq[end] ?: continue
            val sharePair = annShares[end]
            val useShareVintageDate = shouldUseShareVintageDate(anchor, sharePair)
            val resolvedFilingDate = if (useShareVintageDate) sharePair!!.filed else anchor.filed.ifBlank { end }
            val resolvedVersion = if (useShareVintageDate) (sharePair!!.accn ?: anchor.accn) else anchor.accn
            result.add(
                FinancialPeriodEntity(
                    ticker = ticker,
                    periodEnd = end,
                    periodType = FinancialPeriodEntity.PeriodType.ANNUAL,
                    periodStart = anchor.start,
                    filingDate = resolvedFilingDate,
                    filingVersion = resolvedVersion,
                    accountingBasis = "CON",
                    revenue = annRev[end]?.value,
                    ebit = deriveEbit(annEbit[end]?.value, annPretax[end]?.value, annInt[end]?.value, annGp[end]?.value, annOpex[end]?.value),
                    netIncome = annNi[end]?.value,
                    operatingCashFlow = annOcf[end]?.value,
                    capex = annCapex[end]?.value,
                    stockBasedCompensation = annSbc[end]?.value,
                    totalDebt = annDebt[end],
                    cashAndEquivalents = annCash[end]?.value,
                    shareholdersEquity = annEq[end]?.value,
                    minorityInterest = annMin[end]?.value,
                    periodEndShares = sharePair?.periodEndShares,
                    dilutedShares = sharePair?.dilutedShares,
                    dividendsPaid = annDiv[end]?.value,
                    taxExpense = annTax[end]?.value,
                    pretaxIncome = annPretax[end]?.value,
                    source = FinancialPeriodEntity.Source.SEC_10K,
                ),
            )
        }

        // Quarterly series: income lines prefer isolated ~90d, cash-flow lines also de-cumulate YTD
        // Diluted weighted-average shares are NEVER YTD-subtracted (6M/9M averages are already period rates).
        val qRev = resolveQuarterFlowSeries(tagFacts, REVENUE_TAGS)
        val qEbit = resolveQuarterFlowSeries(tagFacts, EBIT_TAGS)
        val qInt = resolveQuarterFlowSeries(tagFacts, INTEREST_EXPENSE_TAGS)
        val qGp = resolveQuarterFlowSeries(tagFacts, GROSS_PROFIT_TAGS)
        val qOpex = resolveQuarterFlowSeries(tagFacts, OPEX_TAGS)
        val qNi = resolveQuarterFlowSeries(tagFacts, NET_INCOME_TAGS)
        val qOcf = resolveQuarterFlowSeries(tagFacts, OCF_TAGS)
        val qCapex = resolveQuarterFlowSeries(tagFacts, CAPEX_TAGS)
        val qSbc = resolveQuarterFlowSeries(tagFacts, SBC_TAGS)
        val qDiv = resolveQuarterFlowSeries(tagFacts, DIVIDENDS_PAID_TAGS)
        val qTax = resolveQuarterFlowSeries(tagFacts, TAX_TAGS)
        val qPretax = resolveQuarterFlowSeries(tagFacts, PRETAX_TAGS)
        val qEq = resolveInstantSeries(tagFacts, EQUITY_TAGS, isAnnual = false)
        val qMin = resolveInstantSeries(tagFacts, MINORITY_TAGS, isAnnual = false)
        val qCash = resolveInstantSeries(tagFacts, CASH_TAGS, isAnnual = false)
        val qDebt = resolveTotalDebtSeries(tagFacts, isAnnual = false)
        val qShares = resolveAlignedShareSeries(tagFacts, quarterEnds, isAnnual = false, qRev, qEq)

        for (end in quarterEnds) {
            val anchor = qNi[end] ?: qRev[end] ?: continue
            val sharePair = qShares[end]
            val useShareVintageDate = shouldUseShareVintageDate(anchor, sharePair)
            val resolvedFilingDate = if (useShareVintageDate) sharePair!!.filed else anchor.filed.ifBlank { end }
            val resolvedVersion = if (useShareVintageDate) (sharePair!!.accn ?: anchor.accn) else anchor.accn
            result.add(
                FinancialPeriodEntity(
                    ticker = ticker,
                    periodEnd = end,
                    periodType = FinancialPeriodEntity.PeriodType.QUARTERLY,
                    periodStart = anchor.start,
                    filingDate = resolvedFilingDate,
                    filingVersion = resolvedVersion,
                    accountingBasis = "CON",
                    revenue = qRev[end]?.value,
                    ebit = deriveEbit(qEbit[end]?.value, qPretax[end]?.value, qInt[end]?.value, qGp[end]?.value, qOpex[end]?.value),
                    netIncome = qNi[end]?.value,
                    operatingCashFlow = qOcf[end]?.value,
                    capex = qCapex[end]?.value,
                    stockBasedCompensation = qSbc[end]?.value,
                    totalDebt = qDebt[end],
                    cashAndEquivalents = qCash[end]?.value,
                    shareholdersEquity = qEq[end]?.value,
                    minorityInterest = qMin[end]?.value,
                    periodEndShares = sharePair?.periodEndShares,
                    dilutedShares = sharePair?.dilutedShares,
                    dividendsPaid = qDiv[end]?.value,
                    taxExpense = qTax[end]?.value,
                    pretaxIncome = qPretax[end]?.value,
                    source = FinancialPeriodEntity.Source.SEC_10Q,
                ),
            )
        }

        return result
    }

    /**
     * Derives EBIT with clean accounting fallbacks when SEC filers omit `OperatingIncomeLoss`:
     *  1. Reported `OperatingIncomeLoss`
     *  2. `PretaxIncome + abs(InterestExpense)`
     *  3. `GrossProfit - OperatingExpenses`
     *  4. `PretaxIncome` (when neither OperatingIncomeLoss nor InterestExpense is reported)
     */
    private fun deriveEbit(
        reportedEbit: Double?,
        pretaxIncome: Double?,
        interestExpense: Double?,
        grossProfit: Double?,
        opex: Double?,
    ): Double? {
        if (reportedEbit != null) return reportedEbit
        if (pretaxIncome != null && interestExpense != null) return pretaxIncome + abs(interestExpense)
        if (grossProfit != null && opex != null) return grossProfit - abs(opex)
        return null
    }

    private fun collectDistinctEnds(
        tagFacts: Map<String, List<FactPoint>>,
        isAnnual: Boolean,
    ): Set<String> {
        val ends = HashSet<String>()
        val anchorTags = NET_INCOME_TAGS + REVENUE_TAGS + EQUITY_TAGS
        for (tag in anchorTags) {
            val facts = tagFacts[tag] ?: continue
            for (f in facts) {
                if (isAnnual) {
                    if (f.form !in ANNUAL_FORMS) continue
                    val start = f.start
                    if (start != null) {
                        val days = TtmReconstructor.daysBetween(start, f.end) ?: continue
                        if (days !in MIN_ANNUAL_DAYS..MAX_ANNUAL_DAYS) continue
                    }
                    ends.add(f.end)
                } else {
                    if (f.form !in QUARTER_FORMS) continue
                    val start = f.start ?: continue
                    val days = TtmReconstructor.daysBetween(start, f.end) ?: continue
                    if (days in MIN_QUARTER_DAYS..MAX_QUARTER_DAYS) {
                        ends.add(f.end)
                    }
                }
            }
        }
        return ends
    }

    /** Resolves annual duration facts across an ordered fallback chain (earlier tag wins per periodEnd; newest filed wins per tag). */
    private fun resolveFlowSeries(
        tagFacts: Map<String, List<FactPoint>>,
        tags: List<String>,
        isAnnual: Boolean,
    ): Map<String, FactPoint> {
        val merged = HashMap<String, FactPoint>()
        for (tag in tags) {
            val facts = tagFacts[tag] ?: continue
            val perTag = HashMap<String, FactPoint>()
            for (f in facts) {
                if (isAnnual && f.form !in ANNUAL_FORMS) continue
                if (!isAnnual && f.form !in QUARTER_FORMS) continue
                val start = f.start ?: continue
                val days = TtmReconstructor.daysBetween(start, f.end) ?: continue
                val ok = if (isAnnual) days in MIN_ANNUAL_DAYS..MAX_ANNUAL_DAYS else days in MIN_QUARTER_DAYS..MAX_QUARTER_DAYS
                if (!ok) continue
                val prev = perTag[f.end]
                if (prev == null || f.filed >= prev.filed) perTag[f.end] = f
            }
            for ((end, fp) in perTag) {
                merged.putIfAbsent(end, fp)
            }
        }
        return merged
    }

    /**
     * Resolves isolated quarterly flow facts (~90d) AND automatically de-cumulates
     * YTD 10-Q facts (6M - Q1, 9M - 6M grouped by fiscal-year `start` date), which
     * SEC filers use for Operating Cash Flow, CapEx, SBC, and Dividends Paid.
     */
    private fun resolveQuarterFlowSeries(
        tagFacts: Map<String, List<FactPoint>>,
        tags: List<String>,
    ): Map<String, FactPoint> {
        val merged = HashMap<String, FactPoint>()
        for (tag in tags) {
            val facts = tagFacts[tag] ?: continue
            val isolated = HashMap<String, FactPoint>()
            // startDate -> endDate -> newest YTD FactPoint
            val ytdByStart = HashMap<String, HashMap<String, FactPoint>>()

            for (f in facts) {
                if (f.form !in QUARTER_FORMS) continue
                val start = f.start ?: continue
                val days = TtmReconstructor.daysBetween(start, f.end) ?: continue
                when {
                    days in MIN_QUARTER_DAYS..MAX_QUARTER_DAYS -> {
                        val prev = isolated[f.end]
                        if (prev == null || f.filed >= prev.filed) isolated[f.end] = f
                        val byEnd = ytdByStart.getOrPut(start) { HashMap() }
                        val prevAcc = byEnd[f.end]
                        if (prevAcc == null || f.filed >= prevAcc.filed) byEnd[f.end] = f
                    }
                    days in 140L..305L -> {
                        val byEnd = ytdByStart.getOrPut(start) { HashMap() }
                        val prevAcc = byEnd[f.end]
                        if (prevAcc == null || f.filed >= prevAcc.filed) byEnd[f.end] = f
                    }
                }
            }

            // De-cumulate consecutive YTD snapshots within the same fiscal year (`start`)
            for ((_, endMap) in ytdByStart) {
                if (endMap.size < 2) continue
                val sorted = endMap.values.sortedBy { it.end }
                for (i in 1 until sorted.size) {
                    val prev = sorted[i - 1]
                    val curr = sorted[i]
                    if (isolated.containsKey(curr.end)) continue
                    val step = TtmReconstructor.daysBetween(prev.end, curr.end) ?: continue
                    if (step in MIN_QUARTER_DAYS..MAX_QUARTER_DAYS) {
                        isolated[curr.end] = curr.copy(
                            start = prev.end,
                            value = curr.value - prev.value,
                        )
                    }
                }
            }

            for ((end, fp) in isolated) {
                merged.putIfAbsent(end, fp)
            }
        }
        return merged
    }

    /** Resolves balance-sheet instant facts (`start == null`) across ordered fallback tags. */
    private fun resolveInstantSeries(
        tagFacts: Map<String, List<FactPoint>>,
        tags: List<String>,
        isAnnual: Boolean,
    ): Map<String, FactPoint> {
        val merged = HashMap<String, FactPoint>()
        for (tag in tags) {
            val facts = tagFacts[tag] ?: continue
            val perTag = HashMap<String, FactPoint>()
            for (f in facts) {
                if (isAnnual && f.form !in ANNUAL_FORMS) continue
                if (!isAnnual && f.form !in QUARTER_FORMS) continue
                val prev = perTag[f.end]
                if (prev == null || f.filed >= prev.filed) perTag[f.end] = f
            }
            for ((end, fp) in perTag) {
                merged.putIfAbsent(end, fp)
            }
        }
        return merged
    }

    private data class AlignedSharePair(
        val periodEndShares: Double?,
        val dilutedShares: Double?,
        val filed: String,
        val accn: String?,
    )

    private class ShareVintageSlot(val vintageKey: String) {
        var commonFact: FactPoint? = null
        var entityFact: FactPoint? = null
        var entityDist: Long = Long.MAX_VALUE
        var dilFact: FactPoint? = null
        var dilIsIso: Boolean = false
        var dilDays: Long = Long.MAX_VALUE
    }

    private fun vintageKeyOf(f: FactPoint): String =
        f.accn?.takeIf { it.isNotBlank() } ?: f.filed

    private fun shouldUseShareVintageDate(
        anchor: FactPoint,
        sharePair: AlignedSharePair?,
    ): Boolean {
        if (sharePair == null) return false
        if (anchor.form.endsWith("/A")) return false
        if (anchor.filed.isBlank() || sharePair.filed.isBlank()) return false
        val gap = TtmReconstructor.daysBetween(sharePair.filed, anchor.filed) ?: return false
        return gap > 120L
    }

    /**
     * Resolves `periodEndShares` and `dilutedShares` aligned by the SAME filing vintage
     * (`accn` or `filed`), normalizing 10^3/10^6 XBRL unit scale mistakes against
     * `dei:EntityCommonStockSharesOutstanding` (which also resolves cover-page counts
     * within -15..+75d of periodEnd and avoids treasury-share `Issued` inflation).
     * Never performs YTD subtraction on quarterly diluted average shares.
     */
    private fun resolveAlignedShareSeries(
        tagFacts: Map<String, List<FactPoint>>,
        ends: List<String>,
        isAnnual: Boolean,
        revByEnd: Map<String, FactPoint>,
        eqByEnd: Map<String, FactPoint>,
    ): Map<String, AlignedSharePair> {
        if (ends.isEmpty()) return emptyMap()
        val allowedForms = if (isAnnual) ANNUAL_FORMS else QUARTER_FORMS
        val endSet = ends.toHashSet()

        // Compute ticker-wide median of EntityCommonStockSharesOutstanding as fallback scale reference
        val allEntityRaw = tagFacts["EntityCommonStockSharesOutstanding"].orEmpty()
        val entityPositives = DoubleArray(allEntityRaw.size)
        var entCount = 0
        for (f in allEntityRaw) {
            if (f.value > 0.0 && f.value.isFinite()) {
                entityPositives[entCount++] = f.value
            }
        }
        val tickerEntityMedian: Double? = if (entCount > 0) {
            entityPositives.sort(0, entCount)
            if (entCount % 2 == 1) entityPositives[entCount / 2]
            else 0.5 * (entityPositives[entCount / 2 - 1] + entityPositives[entCount / 2])
        } else null

        // Collect all filing vintages associated with each periodEnd
        val slotsByEnd = HashMap<String, HashMap<String, ShareVintageSlot>>(ends.size * 2)
        val anchorShareTags = NET_INCOME_TAGS + REVENUE_TAGS + EQUITY_TAGS + PERIOD_END_SHARES_TAGS + DILUTED_SHARES_TAGS
        val vintagesByEnd = HashMap<String, HashSet<String>>(ends.size * 2)
        for (tag in anchorShareTags) {
            val facts = tagFacts[tag] ?: continue
            for (f in facts) {
                if (f.form !in allowedForms || f.end !in endSet) continue
                vintagesByEnd.getOrPut(f.end) { HashSet() }.add(vintageKeyOf(f))
            }
        }

        // 1. CommonStockSharesOutstanding (exact periodEnd)
        for (f in tagFacts["CommonStockSharesOutstanding"].orEmpty()) {
            if (f.form !in allowedForms || f.end !in endSet || f.value <= 0.0) continue
            val slot = slotsByEnd.getOrPut(f.end) { HashMap() }
                .getOrPut(vintageKeyOf(f)) { ShareVintageSlot(vintageKeyOf(f)) }
            val prev = slot.commonFact
            if (prev == null || f.filed >= prev.filed) slot.commonFact = f
        }

        // 2. WeightedAverageNumberOfDilutedSharesOutstanding (duration matched; NO YTD subtraction)
        for (tag in DILUTED_SHARES_TAGS) {
            for (f in tagFacts[tag].orEmpty()) {
                if (f.form !in allowedForms || f.end !in endSet || f.value <= 0.0) continue
                val start = f.start ?: continue
                val days = TtmReconstructor.daysBetween(start, f.end) ?: continue
                val isIso: Boolean
                if (isAnnual) {
                    if (days !in MIN_ANNUAL_DAYS..MAX_ANNUAL_DAYS) continue
                    isIso = true
                } else {
                    when {
                        days in MIN_QUARTER_DAYS..MAX_QUARTER_DAYS -> isIso = true
                        days in 140L..305L -> isIso = false
                        else -> continue
                    }
                }
                val vk = vintageKeyOf(f)
                val slot = slotsByEnd.getOrPut(f.end) { HashMap() }
                    .getOrPut(vk) { ShareVintageSlot(vk) }
                val prev = slot.dilFact
                val better = when {
                    prev == null -> true
                    isIso && !slot.dilIsIso -> true
                    !isIso && slot.dilIsIso -> false
                    isIso == slot.dilIsIso && !isIso && days < slot.dilDays -> true
                    isIso == slot.dilIsIso && days == slot.dilDays && f.filed >= prev.filed -> true
                    else -> false
                }
                if (better) {
                    slot.dilFact = f
                    slot.dilIsIso = isIso
                    slot.dilDays = days
                }
            }
        }

        // 3. EntityCommonStockSharesOutstanding (cover-page within -15..+75d in same filing vintage, or exact end)
        val endListByVintage = HashMap<String, MutableList<String>>()
        for ((e, vks) in vintagesByEnd) {
            for (vk in vks) {
                endListByVintage.getOrPut(vk) { ArrayList(2) }.add(e)
            }
        }
        for (f in allEntityRaw) {
            if (f.form !in allowedForms || f.value <= 0.0) continue
            val vk = vintageKeyOf(f)
            val candidateEnds = endListByVintage[vk]
            if (candidateEnds != null) {
                for (e in candidateEnds) {
                    val d = TtmReconstructor.daysBetween(e, f.end) ?: continue
                    if (d !in -15L..75L) continue
                    val dist = abs(d)
                    val slot = slotsByEnd.getOrPut(e) { HashMap() }
                        .getOrPut(vk) { ShareVintageSlot(vk) }
                    val prev = slot.entityFact
                    if (prev == null || dist < slot.entityDist || (dist == slot.entityDist && f.filed >= prev.filed)) {
                        slot.entityFact = f
                        slot.entityDist = dist
                    }
                }
            } else if (f.end in endSet) {
                val slot = slotsByEnd.getOrPut(f.end) { HashMap() }
                    .getOrPut(vk) { ShareVintageSlot(vk) }
                val prev = slot.entityFact
                if (prev == null || 0L < slot.entityDist || (slot.entityDist == 0L && f.filed >= prev.filed)) {
                    slot.entityFact = f
                    slot.entityDist = 0L
                }
            }
        }

        // 4. Score and select best aligned vintage per periodEnd
        val out = HashMap<String, AlignedSharePair>(ends.size * 2)
        for (end in ends) {
            val slotMap = slotsByEnd[end] ?: continue
            val revVal = revByEnd[end]?.value
            val eqVal = eqByEnd[end]?.value

            var bestPair: AlignedSharePair? = null
            var bestTier = -1
            for (slot in slotMap.values) {
                val entRaw = slot.entityFact?.value
                val ref0 = entRaw ?: tickerEntityMedian
                var comm = slot.commonFact?.value?.let {
                    normalizeSecShareValue(it, entRaw, ref0, revVal, eqVal, isAnnual)
                }
                var dil = slot.dilFact?.value?.let {
                    normalizeSecShareValue(it, entRaw, ref0 ?: comm, revVal, eqVal, isAnnual)
                }
                if (comm != null && entRaw == null && dil != null) {
                    comm = normalizeSecShareValue(slot.commonFact!!.value, null, dil, revVal, eqVal, isAnnual)
                }
                val pe: Double? = when {
                    comm != null && entRaw != null -> {
                        val divRatio = maxOf(comm / entRaw, entRaw / comm)
                        val entityMatchesDil = dil != null &&
                            abs(dil / entRaw - 1.0) < abs(dil / comm - 1.0)
                        if (divRatio > 1.18 && entityMatchesDil) entRaw else comm
                    }
                    comm != null -> comm
                    entRaw != null && slot.entityDist > 0L && dil != null && maxOf(entRaw / dil, dil / entRaw) > 10.0 -> null
                    else -> entRaw
                }
                if (pe == null && dil == null) continue

                val tier = when {
                    pe != null && dil != null && maxOf(pe / dil, dil / pe) < 1.35 -> 3
                    pe != null && dil != null -> 2
                    else -> 1
                }
                var filed = ""
                var accn: String? = null
                val factsInSlot = arrayOf(slot.commonFact, slot.entityFact, slot.dilFact)
                for (fp in factsInSlot) {
                    if (fp != null && fp.filed >= filed) {
                        filed = fp.filed
                        accn = fp.accn ?: accn
                    }
                }
                if (bestPair == null || tier > bestTier || (tier == bestTier && filed >= bestPair.filed)) {
                    bestTier = tier
                    bestPair = AlignedSharePair(
                        periodEndShares = pe,
                        dilutedShares = dil,
                        filed = filed,
                        accn = accn,
                    )
                }
            }
            if (bestPair != null) {
                out[end] = bestPair
            }
        }
        return out
    }

    private fun normalizeSecShareValue(
        rawVal: Double,
        sameVintageEntity: Double?,
        fallbackRef: Double?,
        revVal: Double?,
        eqVal: Double?,
        isAnnual: Boolean,
    ): Double {
        if (rawVal <= 0.0 || !rawVal.isFinite()) return rawVal
        if (sameVintageEntity != null && sameVintageEntity > 0.0) {
            val downRatio = sameVintageEntity / rawVal
            if (downRatio in 500_000.0..2_000_000.0) return rawVal * 1_000_000.0
            if (downRatio in 500.0..2_000.0) return rawVal * 1_000.0
            val upRatio = rawVal / sameVintageEntity
            if (upRatio in 500_000.0..2_000_000.0) return rawVal / 1_000_000.0
            if (upRatio in 500.0..2_000.0) return rawVal / 1_000.0
            return rawVal
        }
        val annRev = if (revVal != null && revVal > 0.0) (if (isAnnual) revVal else revVal * 4.0) else 0.0
        val absEq = if (eqVal != null) abs(eqVal) else 0.0
        val implausiblySmallDenom = (annRev / rawVal > 50_000.0) || (absEq / rawVal > 50_000.0)
        if (implausiblySmallDenom) {
            if (fallbackRef != null && fallbackRef > 0.0) {
                val r = fallbackRef / rawVal
                if (r in 500_000.0..2_000_000.0) return rawVal * 1_000_000.0
                if (r in 500.0..2_000.0) return rawVal * 1_000.0
            }
            if (rawVal < 25_000.0) return rawVal * 1_000_000.0
            if (rawVal < 5_000_000.0) return rawVal * 1_000.0
        }
        if (fallbackRef != null && fallbackRef > 0.0) {
            val up = rawVal / fallbackRef
            if (up in 500_000.0..2_000_000.0) return rawVal / 1_000_000.0
            if (up in 500.0..2_000.0 && rawVal > 1_000_000_000.0) return rawVal / 1_000.0
        }
        return rawVal
    }

    /**
     * Combines short-term and long-term debt WITHOUT double counting:
     *  1. If `LongTermDebtNoncurrent` exists -> add `DebtCurrent` (preferred) OR
     *     (`LongTermDebtCurrent` + `ShortTermBorrowings`). Never also add `LongTermDebt`!
     *  2. Else if `LongTermDebt` (which already includes current portion of LT debt!) exists ->
     *     add ONLY `ShortTermBorrowings` (never `LongTermDebtCurrent` or `DebtCurrent`!).
     *  3. Else if only current debt exists (`DebtCurrent` or `ShortTermBorrowings`/`LongTermDebtCurrent`) -> use it.
     *  4. If NO debt tag exists for a period -> stays `null` (never fabricated as 0.0).
     */
    private fun resolveTotalDebtSeries(
        tagFacts: Map<String, List<FactPoint>>,
        isAnnual: Boolean,
    ): Map<String, Double> {
        val nonCurrent = resolveInstantSeries(tagFacts, DEBT_NONCURRENT_TAGS, isAnnual)
        val totalLt = resolveInstantSeries(tagFacts, DEBT_TOTAL_LT_TAGS, isAnnual)
        val debtCurrent = resolveInstantSeries(tagFacts, DEBT_CURRENT_TOTAL_TAGS, isAnnual)
        val ltCurrent = resolveInstantSeries(tagFacts, DEBT_LT_CURRENT_TAGS, isAnnual)
        val stBorrow = resolveInstantSeries(tagFacts, DEBT_SHORT_TERM_TAGS, isAnnual)

        val allEnds = HashSet<String>()
        allEnds.addAll(nonCurrent.keys)
        allEnds.addAll(totalLt.keys)
        allEnds.addAll(debtCurrent.keys)
        allEnds.addAll(ltCurrent.keys)
        allEnds.addAll(stBorrow.keys)

        val out = HashMap<String, Double>(allEnds.size)
        for (end in allEnds) {
            val nc = nonCurrent[end]?.value
            val tlt = totalLt[end]?.value
            val dc = debtCurrent[end]?.value
            val ltc = ltCurrent[end]?.value
            val stb = stBorrow[end]?.value

            val total: Double? = when {
                nc != null -> {
                    val currentLeg = dc ?: ((ltc ?: 0.0) + (stb ?: 0.0))
                    nc + currentLeg
                }
                tlt != null -> {
                    // LongTermDebt already includes current portion of long-term debt;
                    // only pure short-term borrowings (commercial paper / lines) may be added.
                    tlt + (stb ?: 0.0)
                }
                dc != null -> dc
                ltc != null || stb != null -> (ltc ?: 0.0) + (stb ?: 0.0)
                else -> null
            }
            if (total != null && total.isFinite()) {
                out[end] = total
            }
        }
        return out
    }
}
