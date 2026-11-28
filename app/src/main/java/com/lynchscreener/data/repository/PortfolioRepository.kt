package com.lynchscreener.data.repository

import com.lynchscreener.data.local.dao.PortfolioPositionDao
import com.lynchscreener.data.local.entity.PortfolioPositionEntity
import com.lynchscreener.domain.model.Market
import kotlinx.coroutines.flow.Flow

/**
 * Persistence facade for the user's portfolio positions and exit triggers.
 */
class PortfolioRepository(
    private val dao: PortfolioPositionDao,
) {

    fun observeAll(): Flow<List<PortfolioPositionEntity>> = dao.observeAll()

    suspend fun save(
        id: Long = 0,
        ticker: String,
        market: Market,
        quantity: Double,
        averagePrice: Double,
        targetWeight: Double?,
        exitPlTrigger: Double?,
        exitPvpTrigger: Double?,
        notes: String?,
    ): Long {
        val cleanTicker = ticker.trim().uppercase()
        val existing = if (id == 0L) dao.getByTicker(cleanTicker, market.code) else dao.getById(id)
        val entity = PortfolioPositionEntity(
            id = existing?.id ?: id,
            ticker = cleanTicker,
            market = market.code,
            quantity = quantity,
            averagePrice = averagePrice,
            targetWeight = targetWeight,
            exitPlTrigger = exitPlTrigger,
            exitPvpTrigger = exitPvpTrigger,
            notes = notes?.trim()?.takeIf { it.isNotEmpty() },
            updatedAt = System.currentTimeMillis(),
        )
        return dao.upsert(entity)
    }

    suspend fun deleteById(id: Long) {
        dao.deleteById(id)
    }
}
