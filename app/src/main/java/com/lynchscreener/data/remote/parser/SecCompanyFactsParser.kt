package com.lynchscreener.data.remote.parser

import com.lynchscreener.data.remote.CvmPeriod
import com.lynchscreener.data.remote.dto.SecFundamentals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Parses the SEC XBRL company-facts JSON defensively using [JsonObject]
 * traversal instead of strict DTOs, so missing/renamed tags never throw.
 *
 * Key safeguards:
 *  - Evaluates ALL candidate tags and picks the freshest filing instead of
 *    freezing on a deprecated tag from years ago.
 *  - Filters units (`USD`, `shares`, `USD/shares`) so multi-currency filers do
 *    not mix figures.
 *  - Enforces annual duration (~12m) on 10-K series so comparative Q4 rows
 *    inside a 10-K never overwrite full-year earnings.
 *  - Computes annual/trailing dividends instead of mistaking a single 10-Q
 *    quarter for the full year.
 */
object SecCompanyFactsParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val NET_INCOME = listOf(
        "NetIncomeLoss",
        "NetIncomeLossAvailableToCommonStockholdersBasic",
        "ProfitLoss",
    )
    private val EQUITY = listOf(
        "StockholdersEquity",
        "StockholdersEquityIncludingPortionAttributableToNoncontrollingInterest",
    )
    private val CASH = listOf(
        "CashAndCashEquivalentsAtCarryingValue",
        "CashCashEquivalentsAndShortTermInvestments",
    )
    private val DEBT_LT = listOf(
        "LongTermDebtNoncurrent",
        "LongTermDebt",
        "LongTermDebtAndCapitalLeaseObligations",
    )
    private val DEBT_ST = listOf(
        "DebtCurrent",
        "LongTermDebtCurrent",
        "ShortTermBorrowings",
    )
    private val SHARES = listOf(
        "EntityCommonStockSharesOutstanding",
        "CommonStockSharesOutstanding",
        "WeightedAverageNumberOfDilutedSharesOutstanding",
    )
    private val DIVIDEND_PER_SHARE = listOf(
        "CommonStockDividendsPerShareDeclared",
        "CommonStockDividendsPerShareCashPaid",
    )
    private val DIVIDENDS_TOTAL = listOf(
        "PaymentsOfDividendsCommonStock",
        "PaymentsOfDividends",
    )

    private data class FactEntry(
        val start: String?,
        val end: String,
        val filed: String,
        val form: String,
        val value: Double,
    )

    fun parse(raw: String): SecFundamentals {
        val root = json.parseToJsonElement(raw).jsonObject
        val entityName = root["entityName"]?.primitiveString()

        val facts = root["facts"]?.asObjectOrNull() ?: return empty(entityName)
        val usGaap = facts["us-gaap"]?.asObjectOrNull() ?: JsonObject(emptyMap())
        val dei = facts["dei"]?.asObjectOrNull() ?: JsonObject(emptyMap())

        val netIncomeByYear = annualValuesByYear(usGaap, NET_INCOME, "USD")
        val netIncomeHistory = netIncomeByYear.values.toList()
        val quarterlyNetIncome = quarterlyValues(usGaap, NET_INCOME, "USD")
        val equity = latestInstantOrPeriod(usGaap, EQUITY, "USD")
        val cash = latestInstantOrPeriod(usGaap, CASH, "USD")

        val ltEntry = latestEntry(usGaap, DEBT_LT, "USD")
        val stEntry = latestEntry(usGaap, DEBT_ST, "USD")
        // Ignore a short/long debt leg that stopped being reported >2 years
        // before the other leg.
        val newestDebtYear = maxOf(
            CvmPeriod.fiscalYear(ltEntry?.end) ?: 0,
            CvmPeriod.fiscalYear(stEntry?.end) ?: 0,
        )
        val lt = ltEntry?.takeIf { (CvmPeriod.fiscalYear(it.end) ?: 0) >= newestDebtYear - 1 }?.value
        val st = stEntry?.takeIf { (CvmPeriod.fiscalYear(it.end) ?: 0) >= newestDebtYear - 1 }?.value
        val totalDebt = when {
            lt != null && st != null -> lt + st
            lt != null -> lt
            st != null -> st
            else -> null
        }

        val shares = latestEntry(dei, SHARES, "shares")?.value
            ?: latestEntry(usGaap, SHARES, "shares")?.value
        val dividend = resolveAnnualDividendPerShare(usGaap, shares)

        return SecFundamentals(
            entityName = entityName,
            netIncomeHistory = netIncomeHistory,
            equity = equity,
            cash = cash,
            totalDebt = totalDebt,
            sharesOutstanding = shares,
            dividendPerShare = dividend,
            netIncomeByYear = netIncomeByYear,
            quarterlyNetIncome = quarterlyNetIncome,
        )
    }

    private fun empty(entityName: String?) =
        SecFundamentals(entityName, emptyList(), null, null, null, null, null)

    private fun collectEntries(
        namespace: JsonObject,
        names: List<String>,
        preferredUnit: String,
    ): List<FactEntry> {
        val out = mutableListOf<FactEntry>()
        for (name in names) {
            val metric = namespace[name]?.asObjectOrNull() ?: continue
            val units = metric["units"]?.asObjectOrNull() ?: continue
            val unitArray = units[preferredUnit]
                ?: units.entries.firstOrNull { it.key.equals(preferredUnit, ignoreCase = true) }?.value
                ?: if (units.size == 1) units.values.first() else null
            if (unitArray == null || unitArray is JsonNull) continue

            for (elem in unitArray.jsonArray) {
                val obj = elem.asObjectOrNull() ?: continue
                val end = obj["end"]?.primitiveString()?.takeIf { it.isNotBlank() } ?: continue
                val value = obj["val"]?.primitiveString()?.toDoubleOrNull() ?: continue
                if (!value.isFinite()) continue
                out += FactEntry(
                    start = obj["start"]?.primitiveString(),
                    end = end,
                    filed = obj["filed"]?.primitiveString().orEmpty(),
                    form = obj["form"]?.primitiveString().orEmpty(),
                    value = value,
                )
            }
        }
        return out
    }

    /** Picks the freshest entry across all candidate tags (newest `end`, then `filed`). */
    private fun latestEntry(
        namespace: JsonObject,
        names: List<String>,
        preferredUnit: String,
    ): FactEntry? = collectEntries(namespace, names, preferredUnit)
        .maxWithOrNull(compareBy<FactEntry> { it.end }.thenBy { it.filed })

    private fun latestInstantOrPeriod(
        namespace: JsonObject,
        names: List<String>,
        preferredUnit: String,
    ): Double? = latestEntry(namespace, names, preferredUnit)?.value

    /**
     * Annual (10-K / 10-K/A) values covering a full ~12-month fiscal year,
     * keyed by the period's fiscal year (oldest first, max 6 years).
     */
    private fun annualValuesByYear(
        gaap: JsonObject,
        names: List<String>,
        preferredUnit: String,
    ): Map<Int, Double> {
        // Iterate tag-by-tag so we prefer the primary tag unless it has no recent 10-K.
        val candidatesByTag = names.mapNotNull { tag ->
            val entries = collectEntries(gaap, listOf(tag), preferredUnit)
                .filter { it.form == "10-K" || it.form == "10-K/A" || it.form == "20-F" }
                .filter { it.start != null && CvmPeriod.isAnnual(it.start, it.end) }
            entries.takeIf { it.isNotEmpty() }
        }
        if (candidatesByTag.isEmpty()) return emptyMap()

        // Choose the tag whose latest annual period is newest (ties go to earlier tag in list).
        val chosen = candidatesByTag.maxByOrNull { list -> list.maxOf { it.end } } ?: return emptyMap()

        val byYear = HashMap<Int, FactEntry>()
        for (entry in chosen) {
            val fy = CvmPeriod.fiscalYear(entry.end) ?: continue
            val prev = byYear[fy]
            if (prev == null ||
                entry.filed > prev.filed ||
                (entry.filed == prev.filed && entry.end >= prev.end)
            ) {
                byYear[fy] = entry
            }
        }

        return byYear.entries
            .sortedBy { it.key }
            .takeLast(6)
            .associate { it.key to it.value.value }
    }

    /** Isolated 3-month quarters ("YYYYQn") for rolling TTM & YoY. */
    private fun quarterlyValues(
        gaap: JsonObject,
        names: List<String>,
        preferredUnit: String,
    ): Map<String, Double> {
        val entries = collectEntries(gaap, names, preferredUnit)
            .filter { it.start != null && (CvmPeriod.monthsBetween(it.start, it.end) ?: 0) in 2..4 }
        if (entries.isEmpty()) return emptyMap()

        val byQuarter = HashMap<String, FactEntry>()
        for (entry in entries) {
            val key = quarterKey(entry.end) ?: continue
            val prev = byQuarter[key]
            if (prev == null || entry.filed >= prev.filed) {
                byQuarter[key] = entry
            }
        }
        return byQuarter.mapValues { it.value.value }
    }

    /**
     * Annual dividend per share:
     *  1. Sum of the trailing 4 isolated quarterly DPS declarations (most up-to-date);
     *  2. Latest full-year (10-K, ~12m) DPS declaration;
     *  3. Latest full-year cash dividends paid divided by shares outstanding.
     */
    private fun resolveAnnualDividendPerShare(gaap: JsonObject, shares: Double?): Double? {
        val dpsEntries = collectEntries(gaap, DIVIDEND_PER_SHARE, "USD/shares")
        if (dpsEntries.isNotEmpty()) {
            val latestEndYear = dpsEntries.maxOfOrNull { CvmPeriod.fiscalYear(it.end) ?: 0 } ?: 0

            // 1. Sum of 4 most recent distinct quarterly declarations if recent.
            val quarterly = dpsEntries
                .filter { it.start != null && (CvmPeriod.monthsBetween(it.start, it.end) ?: 0) in 1..4 }
                .groupBy { quarterKey(it.end) }
                .filterKeys { it != null }
                .mapValues { (_, list) -> list.maxBy { it.filed } }
                .entries
                .sortedByDescending { it.value.end }
                .take(4)
            if (quarterly.size == 4) {
                val newestQYear = CvmPeriod.fiscalYear(quarterly.first().value.end) ?: 0
                if (newestQYear >= latestEndYear - 1) {
                    val sum = quarterly.sumOf { it.value.value }
                    if (sum > 0.0) return sum
                }
            }

            // 2. Full-year 10-K DPS row.
            val annualDps = dpsEntries
                .filter { it.start != null && CvmPeriod.isAnnual(it.start, it.end) }
                .maxWithOrNull(compareBy<FactEntry> { it.end }.thenBy { it.filed })
            if (annualDps != null && annualDps.value > 0.0) {
                val fy = CvmPeriod.fiscalYear(annualDps.end) ?: 0
                if (fy >= latestEndYear - 1) return annualDps.value
            }
        }

        // 3. Fallback: total cash dividends paid (annual 10-K) / shares.
        if (shares != null && shares > 0.0) {
            val totalPaid = annualValuesByYear(gaap, DIVIDENDS_TOTAL, "USD")
                .maxByOrNull { it.key }?.value
            if (totalPaid != null && totalPaid > 0.0) {
                return totalPaid / shares
            }
        }
        return null
    }

    private fun quarterKey(end: String): String? {
        if (end.length < 7) return null
        val year = end.substring(0, 4).toIntOrNull() ?: return null
        val month = end.substring(5, 7).toIntOrNull() ?: return null
        if (month !in 1..12) return null
        val q = (month - 1) / 3 + 1
        return "${year}Q$q"
    }

    private fun kotlinx.serialization.json.JsonElement.asObjectOrNull(): JsonObject? =
        if (this is JsonObject) this else null

    private fun kotlinx.serialization.json.JsonElement.primitiveString(): String? =
        if (this is JsonNull) null else runCatching { jsonPrimitive.contentOrNull }.getOrNull()
}
