package com.lynchscreener.domain.model

/**
 * Flat projection returned by Room for the ranking, detail, and portfolio screens.
 * Blends raw-engine `screener_results` (when ingested) with legacy `fundamentals`
 * so upgrades never show a blank screen while the first streaming sync runs.
 */
data class RankedCompany(
    val ticker: String,
    val market: String,
    val name: String?,
    val sector: String?,
    val subsector: String?,
    val price: Double?,
    val marketCap: Double?,
    val pe: Double?,
    val pb: Double?,
    val roe: Double?,
    val roic: Double?,
    val dividendYield: Double?,
    val cagr5y: Double?,
    val pegy: Double?,
    val netDebt: Double?,
    val netCashToMarketCap: Double?,
    val equity: Double?,
    val netIncome12m: Double?,
    val sharesOutstanding: Double?,
    val dividendPerShare: Double?,
    val liquidity: Double?,
    val lynchScore: Int,
    val lynchCategory: String,
    val breakdownJson: String?,
    /** CAGR of net income (or robust log-EPS growth when v7 engine is active). */
    val earningsCagr5y: Double?,
    /** True when every year in the window was profitable. */
    val earningsConsistent: Boolean?,
    /** JSON object `{"2020":1234.5,...}` with net income per fiscal year. */
    val earningsHistoryJson: String?,
    /** `CONTROLLERS` or `CONSOLIDATED`. */
    val earningsBasis: String?,
    /** Variation of net income vs the previous 12 months (fraction). */
    val earningsYoy: Double?,
    /** Sum of the last four quarters (or of the last fiscal year). */
    val ttmNetIncome: Double? = null,
    /** Same sum, four quarters earlier. */
    val ttmPrevious: Double? = null,
    /** `2026Q3` when quarterly, `FY2025` when the annual series was used. */
    val ttmQuarter: String? = null,
    /** Comma-separated [LynchFlag] codes, or null when clean. */
    val alertFlags: String?,
    val priceUpdatedAt: Long?,
    val fundamentalsUpdatedAt: Long?,
    // --- Phase 1–4 Quant-Fundamental fields ---
    val qualityStatus: String? = null,
    val qualityFlags: String? = null,
    val evToEbit: Double? = null,
    val fcfYield: Double? = null,
    val cashConversion: Double? = null,
    val robustGrowth: Double? = null,
    val valuationPercentile: Double? = null,
    val profitabilityPercentile: Double? = null,
    val growthPercentile: Double? = null,
    val qualityPercentile: Double? = null,
) {
    /** Decoded legacy alert flags for the UI. */
    val flags: List<LynchFlag> get() = LynchFlag.fromCodes(alertFlags)

    /** Decoded DataQualityGate status (`VALID`, `WARNING`, `QUARANTINED`). */
    val parsedQualityStatus: QualityStatus get() = QualityStatus.fromName(qualityStatus)

    /** Decoded DataQualityGate flags. */
    val parsedQualityFlags: List<QualityFlag> get() = QualityFlag.fromCodes(qualityFlags)

    val isQuarantined: Boolean get() = parsedQualityStatus == QualityStatus.QUARANTINED
}
