package com.lynchscreener.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lynchscreener.data.local.entity.ScreenerResultEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ScreenerResultDao {

    @Upsert
    suspend fun upsert(result: ScreenerResultEntity)

    @Upsert
    suspend fun upsertAll(results: List<ScreenerResultEntity>)

    @Query("SELECT * FROM screener_results WHERE ticker = :ticker")
    suspend fun getByTicker(ticker: String): ScreenerResultEntity?

    @Query("SELECT * FROM screener_results WHERE ticker = :ticker")
    fun observeByTicker(ticker: String): Flow<ScreenerResultEntity?>

    @Query(
        """
        SELECT sr.* FROM screener_results sr
        INNER JOIN companies c ON sr.ticker = c.ticker
        WHERE c.market = :market
        ORDER BY CASE WHEN sr.qualityStatus = 'QUARANTINED' THEN 1 ELSE 0 END ASC,
                 sr.score DESC, sr.ticker ASC
        """
    )
    fun observeForMarket(market: String): Flow<List<ScreenerResultEntity>>

    @Query("DELETE FROM screener_results WHERE ticker = :ticker")
    suspend fun deleteByTicker(ticker: String)
}
