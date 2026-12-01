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

    private val VALID_RESULT = GateResult(status = QualityStatus.VALID, flags = emptyList())

    private fun appendFlag(list: ArrayList<QualityFlag>?, flag: QualityFlag): ArrayList<QualityFlag> {
        val target = list ?: ArrayList(4)
        target.add(flag)
        return target
    }

    fun evaluate(
        input: CompanyScoringInput,
        metrics: FundamentalMetricsCalculator.ComputedMetrics,
    ): GateResult {
        var flags: ArrayList<QualityFlag>? = null

        // -----------------------------------------------------------------
        // 1. Immediate Quarantine Rules
        // -----------------------------------------------------------------
        if (metrics._price.isNaN() || metrics._price <= 0.0) {
            flags = appendFlag(flags, QualityFlag.MISSING_PRICE)
        }
        if (metrics._effectiveShares.isNaN() || metrics._effectiveShares <= 0.0) {
            flags = appendFlag(flags, QualityFlag.MISSING_SHARES)
        }
        if (input.assetClass != AssetClass.FINANCIAL && (metrics._ttmRevenue.isNaN() || metrics._ttmRevenue <= 0.0)) {
            flags = appendFlag(flags, QualityFlag.MISSING_REVENUE)
        }
        if (metrics._ttmNetIncome.isNaN()) {
            flags = appendFlag(flags, QualityFlag.MISSING_NET_INCOME)
        }
        if ((input.assetClass == AssetClass.FINANCIAL || input.assetClass == AssetClass.REIT) && metrics._latestEquity.isNaN()) {
            flags = appendFlag(flags, QualityFlag.MISSING_EQUITY)
        }
        if (metrics.validAnnualCount < MIN_VALID_ANNUAL_YEARS) {
            flags = appendFlag(flags, QualityFlag.INSUFFICIENT_HISTORY)
        }

        // Accounting identity check: |P/L - (P/VP / ROE)| / P/L > 15%
        if (hasAccountingIdentityMismatch(input, metrics)) {
            flags = appendFlag(flags, QualityFlag.IDENTITY_MISMATCH)
        }

        // Unadjusted split/reverse-split detector: symmetric >= 1.50x ratio (catches 2:1 reverse split!)
        // OR >= 35% mismatch between periodEndShares and dilutedShares (catches 1000x XBRL scale bugs).
        val maxJump = metrics._maxConsecutiveShareJump
        if ((!maxJump.isNaN() && maxJump >= MAX_UNADJUSTED_SHARE_JUMP) || metrics.hasShareBasisMismatch) {
            flags = appendFlag(flags, QualityFlag.UNADJUSTED_SHARE_JUMP)
        }

        // -----------------------------------------------------------------
        // 2. Quality Warnings (scored with full visibility)
        // -----------------------------------------------------------------
        if (input.assetClass != AssetClass.FINANCIAL && input.assetClass != AssetClass.REIT) {
            val cc = metrics._cashConversion3y
            if (!cc.isNaN() && cc < LOW_CASH_CONVERSION_THRESHOLD) {
                flags = appendFlag(flags, QualityFlag.LOW_CASH_CONVERSION)
            }
            if (metrics._ttmOcf.isNaN() || metrics._ttmCapex.isNaN()) {
                flags = appendFlag(flags, QualityFlag.MISSING_CASHFLOW_DATA)
            }
            if (metrics._latestDebt.isNaN() || metrics._latestCash.isNaN()) {
                flags = appendFlag(flags, QualityFlag.MISSING_DEBT_DATA)
            }
        }

        val eq = metrics._latestEquity
        if (!eq.isNaN() && (eq <= 0.0 || (!metrics._pb.isNaN() && metrics._pb > TINY_EQUITY_PB_THRESHOLD))) {
            flags = appendFlag(flags, QualityFlag.NEGATIVE_OR_TINY_EQUITY)
        }

        if ((!metrics._revenueYoY.isNaN() && metrics._revenueYoY < 0.0) ||
            (!metrics._marginDeltaYoY.isNaN() && metrics._marginDeltaYoY < MARGIN_DROP_WARNING_THRESHOLD)
        ) {
            flags = appendFlag(flags, QualityFlag.DECELERATING_MOMENTUM)
        }

        if (metrics.lossYearsInLast5 > 0) {
            flags = appendFlag(flags, QualityFlag.LOSS_IN_SERIES)
        }

        if (!metrics._ttmNetIncome.isNaN() && metrics._ttmNetIncome <= 0.0) {
            flags = appendFlag(flags, QualityFlag.NEGATIVE_TTM_EARNINGS)
        }

        val finalFlags = flags ?: return VALID_RESULT
        var hasQuarantine = false
        for (i in 0 until finalFlags.size) {
            if (finalFlags[i].quarantines) {
                hasQuarantine = true
                break
            }
        }
        val status = if (hasQuarantine) QualityStatus.QUARANTINED else QualityStatus.WARNING
        return GateResult(status = status, flags = finalFlags)
    }

    private fun hasAccountingIdentityMismatch(
        input: CompanyScoringInput,
        m: FundamentalMetricsCalculator.ComputedMetrics,
    ): Boolean {
        // Check 1: externally supplied snapshot multiples (e.g., mismatched price/share basis)
        val snap = input.snapshot
        val rPe = snap.reportedPe
        val rPb = snap.reportedPb
        val rRoe = snap.reportedRoe
        if (rPe != null && rPe > 0.0 && rPb != null && rPb > 0.0 && rRoe != null && rRoe > 0.0) {
            val implied = rPb / rRoe
            if (abs(rPe - implied) / rPe > MAX_IDENTITY_DEVIATION) return true
        }

        // Check 2: explicit marketCap vs price * periodEndShares / unitDivisor divergence (>15%)
        val snapMc = snap.marketCap
        val price = m._price
        val shares = m._effectiveShares
        if (snapMc != null && snapMc > 0.0 && !price.isNaN() && price > 0.0 && !shares.isNaN() && shares > 0.0) {
            val div = if (input.market == Market.BR) Units.shareCountDivisor(input.ticker) else 1
            val derivedMc = price * shares / div
            if (abs(snapMc - derivedMc) / snapMc > MAX_IDENTITY_DEVIATION) return true
        }

        return false
    }
}
