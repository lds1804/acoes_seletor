package com.lynchscreener.ui.detail

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.lynchscreener.data.local.entity.PortfolioPositionEntity
import com.lynchscreener.data.repository.AssetRepository
import com.lynchscreener.data.repository.PortfolioRepository
import com.lynchscreener.domain.Ranking
import com.lynchscreener.domain.TickerDedup
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.RankedCompany
import com.lynchscreener.domain.model.ScoreComponent
import com.lynchscreener.domain.model.SectorStats
import com.lynchscreener.worker.SyncScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** One fiscal year of reported net income (CVM DFP or SEC 10-K). */
data class EarningsYear(val year: Int, val value: Double)

data class DetailUiState(
    val company: RankedCompany? = null,
    val overallRank: Int? = null,
    val sectorRank: Int? = null,
    val sectorStats: SectorStats? = null,
    val components: List<ScoreComponent> = emptyList(),
    /** Net income per fiscal year, oldest first. Empty when not yet ingested. */
    val earningsHistory: List<EarningsYear> = emptyList(),
    /** True when the company reported the annual series with no losses in the window. */
    val earningsConsistent: Boolean? = null,
    /** `CONTROLLERS` or `CONSOLIDATED` — basis of the reported net income. */
    val earningsBasis: String? = null,
    /** Live status of the single-ticker WorkManager refresh job. */
    val isRefreshing: Boolean = false,
    /** Existing portfolio position for this ticker, if saved by the user. */
    val portfolioPosition: PortfolioPositionEntity? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModel(
    private val repository: AssetRepository,
    private val portfolioRepository: PortfolioRepository,
    savedStateHandle: SavedStateHandle,
    private val app: Application,
) : ViewModel() {

    private val ticker: String = savedStateHandle.get<String>("ticker").orEmpty()
    private val json = Json { ignoreUnknownKeys = true }

    private val refreshingFlow = WorkManager.getInstance(app)
        .getWorkInfosByTagFlow(SyncScheduler.singleRefreshTag(ticker))
        .map { infos ->
            infos.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
        }

    private val positionFlow = portfolioRepository.observeAll()
        .map { list -> list.firstOrNull { it.ticker.equals(ticker, ignoreCase = true) } }

    private val baseDetailFlow = repository.observeCompany(ticker)
        .flatMapLatest { company ->
            if (company == null) flowOf(DetailUiState())
            else repository.observeRanked(Market.fromCode(company.market))
                .map { list -> buildDetail(company, list) }
        }
        .flowOn(Dispatchers.Default)

    val uiState: StateFlow<DetailUiState> = combine(
        baseDetailFlow,
        refreshingFlow,
        positionFlow,
    ) { base, refreshing, position ->
        base.copy(
            isRefreshing = refreshing,
            portfolioPosition = position,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetailUiState())

    private fun buildDetail(company: RankedCompany, list: List<RankedCompany>): DetailUiState {
        // Collapse duplicate share classes while keeping `company` as the representative
        // of its own root so `#rank` and sector medians match the Ranking screen.
        val root = TickerDedup.root(company.ticker)
        val deduped = TickerDedup.collapse(list).map {
            if (TickerDedup.root(it.ticker) == root) company else it
        }
        val item = Ranking.rank(deduped).firstOrNull { it.company.ticker == company.ticker }
        val sector = company.sector ?: Ranking.OUTROS
        val stats = Ranking.sectorStats(deduped)[sector]
        val components = runCatching {
            company.breakdownJson?.let { json.decodeFromString<List<ScoreComponent>>(it) }
        }.getOrNull() ?: emptyList()

        val earnings = runCatching {
            company.earningsHistoryJson
                ?.let { json.decodeFromString<Map<String, Double>>(it) }
                ?.mapNotNull { (year, value) -> year.toIntOrNull()?.let { EarningsYear(it, value) } }
                ?.sortedBy { it.year }
        }.getOrNull().orEmpty()

        return DetailUiState(
            company = company,
            overallRank = item?.overallRank,
            sectorRank = item?.sectorRank,
            sectorStats = stats,
            components = components,
            earningsHistory = earnings,
            earningsConsistent = company.earningsConsistent,
            earningsBasis = company.earningsBasis,
        )
    }

    fun refreshNow() {
        val company = uiState.value.company ?: return
        SyncScheduler.triggerSingle(app, company.ticker, Market.fromCode(company.market))
    }

    fun savePosition(
        quantity: Double,
        averagePrice: Double,
        targetWeightPct: Double?,
        exitPl: Double?,
        exitPvp: Double?,
        notes: String?,
    ) {
        val company = uiState.value.company ?: return
        val existingId = uiState.value.portfolioPosition?.id ?: 0L
        viewModelScope.launch(Dispatchers.IO) {
            portfolioRepository.save(
                id = existingId,
                ticker = company.ticker,
                market = Market.fromCode(company.market),
                quantity = quantity,
                averagePrice = averagePrice,
                targetWeight = targetWeightPct?.div(100.0),
                exitPlTrigger = exitPl,
                exitPvpTrigger = exitPvp,
                notes = notes,
            )
        }
    }
}
