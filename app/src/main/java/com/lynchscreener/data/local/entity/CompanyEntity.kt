package com.lynchscreener.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.lynchscreener.domain.model.AssetClass

/**
 * Master catalog of tracked issuers across B3 and S&P 500.
 *
 * Raw accounting periods live in [FinancialPeriodEntity], daily prices/splits in
 * [MarketSnapshotEntity], and locally computed screener outputs in [ScreenerResultEntity].
 */
@Entity(
    tableName = "companies",
    indices = [
        Index(value = ["market"]),
        Index(value = ["syncStatus"]),
        Index(value = ["cnpj"]),
        Index(value = ["cik"]),
    ],
)
data class CompanyEntity(
    @PrimaryKey val ticker: String,
    /** `"B3"` or `"US"`. */
    val market: String,
    val name: String? = null,
    /** 10-digit SEC Central Index Key (US issuers). */
    val cik: String? = null,
    /** CVM issuer code (`CD_CVM`, B3 issuers). */
    val cvmCode: String? = null,
    /** Brazilian CNPJ formatted as published by CVM (`XX.XXX.XXX/XXXX-XX`). */
    val cnpj: String? = null,
    val sector: String? = null,
    val industry: String? = null,
    /** One of [AssetClass.name]: `NON_FINANCIAL`, `FINANCIAL`, `CYCLICAL`. */
    val assetClass: String = AssetClass.NON_FINANCIAL.name,
    /** Reporting currency (`BRL` or `USD`). */
    val currency: String = "BRL",
    /** Average daily traded volume in local currency (used for B3 liquidity filter). */
    val liquidity: Double? = null,
    val lastFundamentalsSyncAt: Long? = null,
    val lastPriceSyncAt: Long? = null,
    val syncStatus: String = SyncStatus.PENDING,
    val lastError: String? = null,
) {
    object SyncStatus {
        const val PENDING = "PENDING"
        const val SYNCING = "SYNCING"
        const val SYNCED = "SYNCED"
        const val ERROR = "ERROR"
    }
}
