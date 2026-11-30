package com.lynchscreener.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lynchscreener.data.local.entity.MarketSnapshotEntity

@Dao
interface MarketSnapshotDao {

    @Upsert
    suspend fun upsert(snapshot: MarketSnapshotEntity)

    @Upsert
    suspend fun upsertAll(snapshots: List<MarketSnapshotEntity>)

    @Query("SELECT * FROM market_snapshots WHERE ticker = :ticker")
    suspend fun getByTicker(ticker: String): MarketSnapshotEntity?

    @Query(
        """
        SELECT ms.* FROM market_snapshots ms
        INNER JOIN companies c ON ms.ticker = c.ticker
        WHERE c.market = :market
        """
    )
    suspend fun getForMarket(market: String): List<MarketSnapshotEntity>
}
