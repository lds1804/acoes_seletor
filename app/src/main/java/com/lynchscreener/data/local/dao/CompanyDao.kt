package com.lynchscreener.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.lynchscreener.data.local.entity.CompanyEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CompanyDao {

    @Upsert
    suspend fun upsert(company: CompanyEntity)

    @Upsert
    suspend fun upsertAll(companies: List<CompanyEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreAll(companies: List<CompanyEntity>)

    @Query("SELECT * FROM companies WHERE ticker = :ticker")
    suspend fun getByTicker(ticker: String): CompanyEntity?

    @Query("SELECT * FROM companies WHERE market = :market ORDER BY ticker ASC")
    suspend fun getByMarket(market: String): List<CompanyEntity>

    @Query("SELECT * FROM companies ORDER BY ticker ASC")
    suspend fun getAll(): List<CompanyEntity>

    @Query(
        """
        SELECT * FROM companies
        WHERE market = :market
          AND (lastFundamentalsSyncAt IS NULL OR lastFundamentalsSyncAt < :cutoff)
          AND syncStatus != 'SYNCING'
        ORDER BY lastFundamentalsSyncAt IS NULL DESC, lastFundamentalsSyncAt ASC
        LIMIT :limit
        """
    )
    suspend fun nextFundamentalsBatch(market: String, cutoff: Long, limit: Int): List<CompanyEntity>

    @Query(
        """
        SELECT * FROM companies
        WHERE market = :market
          AND syncStatus != 'SYNCING'
        ORDER BY lastPriceSyncAt IS NULL DESC, lastPriceSyncAt ASC
        LIMIT :limit
        """
    )
    suspend fun nextPriceBatch(market: String, limit: Int): List<CompanyEntity>

    @Query("UPDATE companies SET syncStatus = :status WHERE ticker = :ticker")
    suspend fun setSyncStatus(ticker: String, status: String)

    @Query("UPDATE companies SET syncStatus = 'PENDING' WHERE syncStatus = 'SYNCING'")
    suspend fun resetStuckSyncing(): Int

    @Query("UPDATE companies SET syncStatus = 'PENDING' WHERE ticker = :ticker AND syncStatus = 'SYNCING'")
    suspend fun resetIfSyncing(ticker: String)

    @Query("UPDATE companies SET lastError = :error, syncStatus = 'ERROR' WHERE ticker = :ticker")
    suspend fun markError(ticker: String, error: String)

    @Query("UPDATE companies SET lastFundamentalsSyncAt = :now, syncStatus = 'SYNCED', lastError = NULL WHERE ticker = :ticker")
    suspend fun markFundamentalsSynced(ticker: String, now: Long)

    @Query("UPDATE companies SET lastPriceSyncAt = :now, syncStatus = 'SYNCED', lastError = NULL WHERE ticker = :ticker")
    suspend fun markPriceSynced(ticker: String, now: Long)

    @Query("UPDATE companies SET cnpj = :cnpj, cvmCode = COALESCE(:cvmCode, cvmCode) WHERE ticker = :ticker")
    suspend fun updateCvmIds(ticker: String, cnpj: String, cvmCode: String?)

    @Query("SELECT COUNT(*) FROM companies WHERE market = :market")
    suspend fun countByMarket(market: String): Int

    @Query("SELECT COUNT(*) FROM companies WHERE market = :market AND lastFundamentalsSyncAt IS NOT NULL")
    suspend fun countWithFundamentals(market: String): Int

    @Query("SELECT COUNT(*) FROM companies WHERE market = :market AND lastPriceSyncAt IS NOT NULL")
    suspend fun countWithPrice(market: String): Int

    @Query("SELECT * FROM companies WHERE syncStatus = 'ERROR' ORDER BY ticker ASC LIMIT 50")
    fun observeErrors(): Flow<List<CompanyEntity>>

    @Query("DELETE FROM companies WHERE ticker IN (:tickers)")
    suspend fun deleteByTickers(tickers: List<String>)
}
