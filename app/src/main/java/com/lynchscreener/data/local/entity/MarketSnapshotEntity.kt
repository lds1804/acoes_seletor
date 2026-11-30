package com.lynchscreener.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/**
 * Daily market snapshot: spot price, split events, share count, and trailing dividend yield.
 *
 * Updated independently by Worker B without touching raw accounting filings.
 */
@Entity(
    tableName = "market_snapshots",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["ticker"],
            childColumns = ["ticker"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class MarketSnapshotEntity(
    @PrimaryKey val ticker: String,
    val price: Double? = null,
    /**
     * Compact JSON carrying split history (`[{"date":"2024-06-10","factor":10.0}]`)
     * so historical share counts and EPS can be normalized cleanly.
     */
    val adjustedPriceHistoryJson: String? = null,
    val sharesOutstanding: Double? = null,
    val marketCap: Double? = null,
    val dividendYieldTtm: Double? = null,
    val lastSplitFactor: Double? = null,
    val lastSplitDate: String? = null,
    val updatedAt: Long? = null,
)
