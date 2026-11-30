package com.lynchscreener.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Locally derived screener output from [com.lynchscreener.domain.DataQualityGate] and
 * [com.lynchscreener.domain.LynchScoringEngine]. Recomputed deterministically offline
 * in < 20 ms for 1,000 assets whenever prices or filings update.
 */
@Entity(
    tableName = "screener_results",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["ticker"],
            childColumns = ["ticker"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["qualityStatus", "score"]),
    ],
)
data class ScreenerResultEntity(
    @PrimaryKey val ticker: String,
    val score: Int,
    val category: String,
    /** `"VALID"`, `"WARNING"`, or `"QUARANTINED"`. */
    val qualityStatus: String,
    /** Comma-separated [com.lynchscreener.domain.model.QualityFlag] codes. */
    val qualityFlags: String? = null,
    val valuationPercentile: Double? = null,
    val profitabilityPercentile: Double? = null,
    val growthPercentile: Double? = null,
    val qualityPercentile: Double? = null,
    /** Share of expected pillar metrics actually available (0.0..1.0). */
    val metricCoverage: Double = 0.0,
    val pe: Double? = null,
    val pb: Double? = null,
    val evToEbit: Double? = null,
    val fcfYield: Double? = null,
    val roic: Double? = null,
    val roe: Double? = null,
    val cashConversion: Double? = null,
    val robustGrowth: Double? = null,
    val pegy: Double? = null,
    val revenueYoY: Double? = null,
    val marginDeltaYoY: Double? = null,
    val netDebtToEbit: Double? = null,
    val netCashToMarketCap: Double? = null,
    val shareDilution3y: Double? = null,
    val normalizedEbit: Double? = null,
    val ttmQuarter: String? = null,
    val ttmNetIncome: Double? = null,
    val ttmPreviousNetIncome: Double? = null,
    val earningsYoy: Double? = null,
    val earningsHistoryJson: String? = null,
    val breakdownJson: String? = null,
    val computedAt: Long = 0L,
)
