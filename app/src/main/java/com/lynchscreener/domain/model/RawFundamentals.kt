package com.lynchscreener.domain.model

import com.lynchscreener.data.local.entity.FinancialPeriodEntity
import com.lynchscreener.data.local.entity.MarketSnapshotEntity

/** Stock split / reverse-split event (`factor > 1.0` = forward split, `< 1.0` = reverse split). */
data class SplitEvent(
    val date: String,
    val factor: Double,
)

enum class PeriodType {
    ANNUAL,
    QUARTERLY;

    companion object {
        fun fromCode(raw: String): PeriodType =
            if (raw.equals("QUARTERLY", ignoreCase = true)) QUARTERLY else ANNUAL
    }
}

/**
 * Pure domain representation of one accounting period (no Room/Android dependencies).
 * Null means genuinely absent from filings — never silently replaced with 0.0.
 */
data class RawPeriod(
    val periodEnd: String,
    val periodType: PeriodType,
    val periodStart: String? = null,
    val filingDate: String,
    val filingVersion: String? = null,
    val accountingBasis: String = "CON",
    val revenue: Double? = null,
    val ebit: Double? = null,
    val netIncome: Double? = null,
    val operatingCashFlow: Double? = null,
    val capex: Double? = null,
    val stockBasedCompensation: Double? = null,
    val totalDebt: Double? = null,
    val cashAndEquivalents: Double? = null,
    val shareholdersEquity: Double? = null,
    val minorityInterest: Double? = null,
    val periodEndShares: Double? = null,
    val dilutedShares: Double? = null,
    val dividendsPaid: Double? = null,
    val taxExpense: Double? = null,
    val pretaxIncome: Double? = null,
    val source: String = "UNKNOWN",
) {
    companion object {
        fun fromEntity(e: FinancialPeriodEntity): RawPeriod = RawPeriod(
            periodEnd = e.periodEnd,
            periodType = PeriodType.fromCode(e.periodType),
            periodStart = e.periodStart,
            filingDate = e.filingDate,
            filingVersion = e.filingVersion,
            accountingBasis = e.accountingBasis,
            revenue = e.revenue,
            ebit = e.ebit,
            netIncome = e.netIncome,
            operatingCashFlow = e.operatingCashFlow,
            capex = e.capex,
            stockBasedCompensation = e.stockBasedCompensation,
            totalDebt = e.totalDebt,
            cashAndEquivalents = e.cashAndEquivalents,
            shareholdersEquity = e.shareholdersEquity,
            minorityInterest = e.minorityInterest,
            periodEndShares = e.periodEndShares,
            dilutedShares = e.dilutedShares,
            dividendsPaid = e.dividendsPaid,
            taxExpense = e.taxExpense,
            pretaxIncome = e.pretaxIncome,
            source = e.source,
        )
    }
}

/** Pure domain snapshot of current price, share count, and corporate split events. */
data class MarketSnapshot(
    val price: Double? = null,
    val sharesOutstanding: Double? = null,
    val marketCap: Double? = null,
    val dividendYieldTtm: Double? = null,
    val splits: List<SplitEvent> = emptyList(),
    /** Optional externally reported multiples for cross-checking accounting identity. */
    val reportedPe: Double? = null,
    val reportedPb: Double? = null,
    val reportedRoe: Double? = null,
) {
    companion object {
        fun fromEntity(e: MarketSnapshotEntity?, splits: List<SplitEvent> = emptyList()): MarketSnapshot {
            if (e == null) return MarketSnapshot(splits = splits)
            val combinedSplits = if (splits.isNotEmpty()) {
                splits
            } else if (e.lastSplitDate != null && e.lastSplitFactor != null && e.lastSplitFactor > 0.0) {
                listOf(SplitEvent(e.lastSplitDate, e.lastSplitFactor))
            } else {
                emptyList()
            }
            return MarketSnapshot(
                price = e.price,
                sharesOutstanding = e.sharesOutstanding,
                marketCap = e.marketCap,
                dividendYieldTtm = e.dividendYieldTtm,
                splits = combinedSplits,
            )
        }
    }
}

/** Complete raw input for one company entering [com.lynchscreener.domain.DataQualityGate] and the engine. */
data class CompanyScoringInput(
    val ticker: String,
    val market: Market,
    val sector: String? = null,
    val industry: String? = null,
    val assetClass: AssetClass = AssetClassClassifier.classify(sector, industry),
    val currency: String = if (market == Market.US) "USD" else "BRL",
    val periods: List<RawPeriod> = emptyList(),
    val snapshot: MarketSnapshot = MarketSnapshot(),
)
