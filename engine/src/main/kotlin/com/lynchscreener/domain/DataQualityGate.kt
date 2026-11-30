package com.lynchscreener.domain

import com.lynchscreener.domain.model.AssetClass
import com.lynchscreener.domain.model.CompanyScoringInput
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.QualityFlag
import com.lynchscreener.domain.model.QualityStatus
import kotlin.math.abs

/**
 * Pure integrity barrier executed BEFORE any scoring or cross-sectional ranking.
 *
 * Guarantees that corrupted filings, unadjusted splits, missing core fields, or
 * accounting-identity mismatches are quarantined out of percentile distributions
 * instead of silently entering the Top 20.
 */
object DataQualityGate {

    const val MIN_VALID_ANNUAL_YEARS = 3
    const val MAX_IDENTITY_DEVIATION = 0.15
    const val MAX_UNADJUSTED_SHARE_JUMP = 0.50
    const val LOW_CASH_CONVERSION_THRESHOLD = 0.60
    const val TINY_EQUITY_PB_THRESHOLD = 25.0
    const val MARGIN_DROP_WARNING_THRESHOLD = -0.02 // -200 bps YoY

    data class GateResult(
        val status: QualityStatus,
        val flags: List<QualityFlag>,
    ) {
        val isQuarantined: Boolean get() = status == QualityStatus.QUARANTINED
    }

    fun evaluate(
        input: CompanyScoringInput,
        metrics: FundamentalMetricsCalculator.ComputedMetrics,
    ): GateResult {
        val flags = ArrayList<QualityFlag>(6)

        // -----------------------------------------------------------------
        // 1. Immediate Quarantine Rules
        // -----------------------------------------------------------------
        if (metrics.price == null || metrics.price <= 0.0) {
            flags.add(QualityFlag.MISSING_PRICE)
        }
        if (metrics.effectiveShares == null || metrics.effectiveShares <= 0.0) {
            flags.add(QualityFlag.MISSING_SHARES)
        }
        if (input.assetClass != AssetClass.FINANCIAL && (metrics.ttmRevenue == null || metrics.ttmRevenue <= 0.0)) {
            flags.add(QualityFlag.MISSING_REVENUE)
        }
        if (metrics.ttmNetIncome == null) {
            flags.add(QualityFlag.MISSING_NET_INCOME)
        }
        if (input.assetClass == AssetClass.FINANCIAL && metrics.latestEquity == null) {
            flags.add(QualityFlag.MISSING_EQUITY)
        }
        if (metrics.validAnnualCount < MIN_VALID_ANNUAL_YEARS) {
            flags.add(QualityFlag.INSUFFICIENT_HISTORY)
        }

        // Accounting identity check: |P/L - (P/VP / ROE)| / P/L > 15%
        if (hasAccountingIdentityMismatch(input, metrics)) {
            flags.add(QualityFlag.IDENTITY_MISMATCH)
        }

        // Unadjusted split/reverse-split detector: symmetric >= 1.50x ratio (catches 2:1 reverse split!)
        // OR >= 35% mismatch between periodEndShares and dilutedShares (catches 1000x XBRL scale bugs).
        val maxJump = metrics.maxConsecutiveShareJump
        if ((maxJump != null && maxJump >= MAX_UNADJUSTED_SHARE_JUMP) || metrics.hasShareBasisMismatch) {
            flags.add(QualityFlag.UNADJUSTED_SHARE_JUMP)
        }

        // -----------------------------------------------------------------
        // 2. Quality Warnings (scored with full visibility)
        // -----------------------------------------------------------------
        if (input.assetClass != AssetClass.FINANCIAL) {
            val cc = metrics.cashConversion3y
            if (cc != null && cc < LOW_CASH_CONVERSION_THRESHOLD) {
                flags.add(QualityFlag.LOW_CASH_CONVERSION)
            }
            if (metrics.ttmOcf == null || metrics.ttmCapex == null) {
                flags.add(QualityFlag.MISSING_CASHFLOW_DATA)
            }
            if (metrics.latestDebt == null || metrics.latestCash == null) {
                flags.add(QualityFlag.MISSING_DEBT_DATA)
            }
        }

        val eq = metrics.latestEquity
        if (eq != null && (eq <= 0.0 || (metrics.pb != null && metrics.pb > TINY_EQUITY_PB_THRESHOLD))) {
            flags.add(QualityFlag.NEGATIVE_OR_TINY_EQUITY)
        }

        if ((metrics.revenueYoY != null && metrics.revenueYoY < 0.0) ||
            (metrics.marginDeltaYoY != null && metrics.marginDeltaYoY < MARGIN_DROP_WARNING_THRESHOLD)
        ) {
            flags.add(QualityFlag.DECELERATING_MOMENTUM)
        }

        if (metrics.lossYearsInLast5 > 0) {
            flags.add(QualityFlag.LOSS_IN_SERIES)
        }

        if (metrics.ttmNetIncome != null && metrics.ttmNetIncome <= 0.0) {
            flags.add(QualityFlag.NEGATIVE_TTM_EARNINGS)
        }

        val status = when {
            flags.any { it.quarantines } -> QualityStatus.QUARANTINED
            flags.isNotEmpty() -> QualityStatus.WARNING
            else -> QualityStatus.VALID
        }
        return GateResult(status = status, flags = flags)
    }

    private fun hasAccountingIdentityMismatch(
        input: CompanyScoringInput,
        m: FundamentalMetricsCalculator.ComputedMetrics,
    ): Boolean {
        // Check 1: computed P/L vs P/VP / ROE
        val pe = m.pe
        val pb = m.pb
        val roe = m.roe
        if (pe != null && pe > 0.0 && pb != null && pb > 0.0 && roe != null && roe > 0.0) {
            val impliedPe = pb / roe
            if (abs(pe - impliedPe) / pe > MAX_IDENTITY_DEVIATION) return true
        }

        // Check 2: externally supplied snapshot multiples (e.g., mismatched price/share basis)
        val snap = input.snapshot
        val rPe = snap.reportedPe
        val rPb = snap.reportedPb
        val rRoe = snap.reportedRoe
        if (rPe != null && rPe > 0.0 && rPb != null && rPb > 0.0 && rRoe != null && rRoe > 0.0) {
            val implied = rPb / rRoe
            if (abs(rPe - implied) / rPe > MAX_IDENTITY_DEVIATION) return true
        }

        // Check 3: explicit marketCap vs price * periodEndShares / unitDivisor divergence (>15%)
        val snapMc = snap.marketCap
        val price = m.price
        val shares = m.effectiveShares
        if (snapMc != null && snapMc > 0.0 && price != null && price > 0.0 && shares != null && shares > 0.0) {
            val div = if (input.market == Market.BR) Units.shareCountDivisor(input.ticker) else 1
            val derivedMc = price * shares / div
            if (abs(snapMc - derivedMc) / snapMc > MAX_IDENTITY_DEVIATION) return true
        }

        return false
    }
}
