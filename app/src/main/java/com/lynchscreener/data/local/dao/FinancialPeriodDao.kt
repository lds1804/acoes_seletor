package com.lynchscreener.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lynchscreener.data.local.entity.FinancialPeriodEntity

@Dao
interface FinancialPeriodDao {

    @Upsert
    suspend fun upsertAll(periods: List<FinancialPeriodEntity>)

    @Query(
        """
        SELECT * FROM financial_periods
        WHERE ticker = :ticker
        ORDER BY periodEnd ASC
        """
    )
    suspend fun getForTicker(ticker: String): List<FinancialPeriodEntity>

    @Query(
        """
        SELECT fp.* FROM financial_periods fp
        INNER JOIN companies c ON fp.ticker = c.ticker
        WHERE c.market = :market
        ORDER BY fp.ticker ASC, fp.periodEnd ASC
        """
    )
    suspend fun getForMarket(market: String): List<FinancialPeriodEntity>

    @Query("SELECT COUNT(*) FROM financial_periods WHERE ticker = :ticker")
    suspend fun countForTicker(ticker: String): Int

    @Query("DELETE FROM financial_periods WHERE ticker = :ticker")
    suspend fun deleteForTicker(ticker: String)
}
