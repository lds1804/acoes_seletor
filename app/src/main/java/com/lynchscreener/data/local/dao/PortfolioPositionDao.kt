package com.lynchscreener.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Upsert
import com.lynchscreener.data.local.entity.PortfolioPositionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PortfolioPositionDao {

    @Upsert
    suspend fun upsert(position: PortfolioPositionEntity): Long

    @Upsert
    suspend fun upsertAll(positions: List<PortfolioPositionEntity>)

    @Delete
    suspend fun delete(position: PortfolioPositionEntity)

    @Query("SELECT * FROM portfolio_positions WHERE id = :id")
    suspend fun getById(id: Long): PortfolioPositionEntity?

    @Query("SELECT * FROM portfolio_positions WHERE ticker = :ticker AND market = :market LIMIT 1")
    suspend fun getByTicker(ticker: String, market: String): PortfolioPositionEntity?

    @Query("SELECT * FROM portfolio_positions ORDER BY market, ticker")
    fun observeAll(): Flow<List<PortfolioPositionEntity>>

    @Query("DELETE FROM portfolio_positions WHERE id = :id")
    suspend fun deleteById(id: Long)
}
