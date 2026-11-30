package com.lynchscreener.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * Raw accounting facts for a single reporting period (5–10 years annual + recent quarters).
 *
 * ZERO silent defaults: any line not reported by the issuer remains `null` so the
 * [com.lynchscreener.domain.DataQualityGate] and metric calculator can handle gaps explicitly
 * without fabricating `0.0` debt or `0.0` CapEx.
 *
 * Sign conventions (enforced by parsers):
 * - [capex]: stored as reported or positive; calculator uses `abs(capex)` in `FCF = OCF - abs(capex)`.
 * - [taxExpense]: positive = tax expense, negative = tax credit/benefit.
 * - [dividendsPaid]: positive = cash outflow to shareholders (calculator uses `abs`).
 */
@Entity(
    tableName = "financial_periods",
    primaryKeys = ["ticker", "periodEnd", "periodType"],
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["ticker"],
            childColumns = ["ticker"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["ticker", "periodType", "periodEnd"]),
        Index(value = ["ticker", "filingDate"]),
    ],
)
data class FinancialPeriodEntity(
    val ticker: String,
    /** ISO period end date `YYYY-MM-DD` (supports non-calendar fiscal years like NVDA/AAPL/RAIZ4). */
    val periodEnd: String,
    /** `"ANNUAL"` or `"QUARTERLY"`. */
    val periodType: String,
    /** ISO period start date `YYYY-MM-DD` for exact day-duration verification. */
    val periodStart: String? = null,
    /** Real publication date (`YYYY-MM-DD`) — prevents look-ahead bias and resolves restatements. */
    val filingDate: String,
    /** SEC accession number (`accn`) or CVM filing version (`VERSAO`). */
    val filingVersion: String? = null,
    /** `"CON"` (consolidated) or `"IND"` (individual fallback). */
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
    /** Non-controlling interest on balance sheet (included in EV when EBIT is consolidated). */
    val minorityInterest: Double? = null,
    /** Basic/common shares at balance-sheet cutoff (used for MarketCap and P/VP). */
    val periodEndShares: Double? = null,
    /** Weighted-average diluted shares for the period (used for EPS and dilution rate). */
    val dilutedShares: Double? = null,
    val dividendsPaid: Double? = null,
    val taxExpense: Double? = null,
    val pretaxIncome: Double? = null,
    /** One of [Source]: `CVM_DFP`, `CVM_ITR`, `SEC_10K`, `SEC_10Q`. */
    val source: String,
) {
    object PeriodType {
        const val ANNUAL = "ANNUAL"
        const val QUARTERLY = "QUARTERLY"
    }

    object Source {
        const val CVM_DFP = "CVM_DFP"
        const val CVM_ITR = "CVM_ITR"
        const val SEC_10K = "SEC_10K"
        const val SEC_10Q = "SEC_10Q"
    }
}
