package com.lynchscreener.ui.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lynchscreener.data.local.entity.PortfolioPositionEntity
import com.lynchscreener.data.repository.AssetRepository
import com.lynchscreener.data.repository.PortfolioRepository
import com.lynchscreener.domain.model.LynchCategory
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.RankedCompany
import com.lynchscreener.ui.format.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PortfolioItem(
    val position: PortfolioPositionEntity,
    val company: RankedCompany?,
    val currentPrice: Double,
    val investedValue: Double,
    val currentValue: Double,
    val pnlValue: Double,
    val pnlFraction: Double,
    val actualWeight: Double,
    val weightDelta: Double?,
    val exitAlerts: List<String>,
)

data class PortfolioSummary(
    val positionCount: Int = 0,
    val totalInvested: Double = 0.0,
    val totalValue: Double = 0.0,
    val totalPnl: Double = 0.0,
    val totalPnlFraction: Double = 0.0,
    val targetWeightSum: Double = 0.0,
    val alertCount: Int = 0,
)

data class PortfolioUiState(
    val market: Market = Market.BR,
    val summary: PortfolioSummary = PortfolioSummary(),
    val items: List<PortfolioItem> = emptyList(),
    val availableCompanies: List<RankedCompany> = emptyList(),
)

class PortfolioViewModel(
    repository: AssetRepository,
    private val portfolioRepository: PortfolioRepository,
) : ViewModel() {

    private val market = MutableStateFlow(Market.BR)

    val uiState: StateFlow<PortfolioUiState> = combine(
        market,
        portfolioRepository.observeAll(),
        repository.observeAllRanked(),
    ) { selectedMarket, allPositions, allCompanies ->
        val marketCompanies = allCompanies.filter { it.market == selectedMarket.code }
        val byTicker = marketCompanies.associateBy { it.ticker.uppercase() }
        val positions = allPositions.filter { it.market == selectedMarket.code }

        val rawItems = positions.map { pos ->
            val company = byTicker[pos.ticker.uppercase()]
            val currentPrice = company?.price?.takeIf { it > 0.0 } ?: pos.averagePrice
            val invested = pos.quantity * pos.averagePrice
            val current = pos.quantity * currentPrice
            Triple(pos, company, currentPrice to (invested to current))
        }

        val totalInvested = rawItems.sumOf { it.third.second.first }
        val totalValue = rawItems.sumOf { it.third.second.second }
        val totalPnl = totalValue - totalInvested
        val totalPnlFraction = if (totalInvested > 0.0) totalPnl / totalInvested else 0.0
        val targetSum = positions.sumOf { it.targetWeight ?: 0.0 }

        val builtItems = rawItems.map { (pos, company, values) ->
            val (currentPrice, invAndCurr) = values
            val (invested, current) = invAndCurr
            val pnl = current - invested
            val pnlPct = if (invested > 0.0) pnl / invested else 0.0
            val weight = if (totalValue > 0.0) current / totalValue else 0.0
            val delta = pos.targetWeight?.let { weight - it }
            val alerts = computeExitAlerts(pos, company)

            PortfolioItem(
                position = pos,
                company = company,
                currentPrice = currentPrice,
                investedValue = invested,
                currentValue = current,
                pnlValue = pnl,
                pnlFraction = pnlPct,
                actualWeight = weight,
                weightDelta = delta,
                exitAlerts = alerts,
            )
        }.sortedWith(
            compareByDescending<PortfolioItem> { it.exitAlerts.isNotEmpty() }
                .thenByDescending { it.currentValue },
        )

        PortfolioUiState(
            market = selectedMarket,
            summary = PortfolioSummary(
                positionCount = builtItems.size,
                totalInvested = totalInvested,
                totalValue = totalValue,
                totalPnl = totalPnl,
                totalPnlFraction = totalPnlFraction,
                targetWeightSum = targetSum,
                alertCount = builtItems.count { it.exitAlerts.isNotEmpty() },
            ),
            items = builtItems,
            availableCompanies = marketCompanies,
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PortfolioUiState())

    fun setMarket(value: Market) {
        market.value = value
    }

    fun savePosition(
        id: Long,
        ticker: String,
        posMarket: Market,
        quantity: Double,
        averagePrice: Double,
        targetWeightPct: Double?,
        exitPl: Double?,
        exitPvp: Double?,
        notes: String?,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            portfolioRepository.save(
                id = id,
                ticker = ticker,
                market = posMarket,
                quantity = quantity,
                averagePrice = averagePrice,
                targetWeight = targetWeightPct?.div(100.0),
                exitPlTrigger = exitPl,
                exitPvpTrigger = exitPvp,
                notes = notes,
            )
        }
    }

    fun deletePosition(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            portfolioRepository.deleteById(id)
        }
    }

    companion object {
        internal fun computeExitAlerts(
            pos: PortfolioPositionEntity,
            company: RankedCompany?,
        ): List<String> {
            if (company == null) return emptyList()
            val alerts = mutableListOf<String>()
            val peTrigger = pos.exitPlTrigger
            val compPe = company.pe
            if (peTrigger != null && compPe != null && compPe > peTrigger) {
                alerts += "P/L ${Formatters.ratio(compPe)} acima do gatilho (${Formatters.ratio(peTrigger)})"
            }
            val pbTrigger = pos.exitPvpTrigger
            val compPb = company.pb
            if (pbTrigger != null && compPb != null && compPb > pbTrigger) {
                alerts += "P/VP ${Formatters.ratio(compPb)} acima do gatilho (${Formatters.ratio(pbTrigger)})"
            }
            if (company.lynchCategory == LynchCategory.VALUE_TRAP.label) {
                alerts += "Rebaixada para Value Trap pelo motor Lynch"
            }
            return alerts
        }
    }
}
