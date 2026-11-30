package com.lynchscreener.ui.ranking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lynchscreener.data.repository.AssetRepository
import com.lynchscreener.domain.Ranking
import com.lynchscreener.domain.TickerDedup
import com.lynchscreener.domain.model.LynchCategory
import com.lynchscreener.domain.model.LynchFlag
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.RankingItem
import com.lynchscreener.domain.model.SectorStats
import com.lynchscreener.worker.SyncMonitor
import com.lynchscreener.worker.SyncStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

enum class ViewMode { GENERAL, BY_SECTOR }

enum class SortBy(val label: String) {
    SCORE("Score Lynch"),
    PEGY("Menor PEGY"),
    PE("Menor P/L"),
    PB("Menor P/VP"),
    ROE("Maior ROE"),
    DY("Maior DY"),
}

data class RankingFilters(
    val onlyNetCash: Boolean = false,
    val pegyBelowOne: Boolean = false,
    val hideNegativePe: Boolean = false,
    /** ON/PN/Unit of the same company collapse into one line. On by default. */
    val hideDuplicates: Boolean = true,
    /** Filter by a specific Peter Lynch category, or null for all. */
    val category: LynchCategory? = null,
    /** Hide Value Traps and broken/incomplete data series. */
    val hideTrapsAndBroken: Boolean = false,
) {
    val hasActiveFilters: Boolean
        get() = onlyNetCash || pegyBelowOne || hideNegativePe ||
            !hideDuplicates || category != null || hideTrapsAndBroken
}

data class RankingUiState(
    val market: Market = Market.BR,
    val viewMode: ViewMode = ViewMode.GENERAL,
    val query: String = "",
    val sortBy: SortBy = SortBy.SCORE,
    val filters: RankingFilters = RankingFilters(),
    val isLoading: Boolean = true,
    /** Number of companies in the selected market before search/filters. */
    val totalCount: Int = 0,
    val items: List<RankingItem> = emptyList(),
    val sectorStats: Map<String, SectorStats> = emptyMap(),
)

@OptIn(ExperimentalCoroutinesApi::class)
class RankingViewModel(
    private val repository: AssetRepository,
    private val syncMonitor: SyncMonitor,
) : ViewModel() {

    private val market = MutableStateFlow(Market.BR)
    private val viewMode = MutableStateFlow(ViewMode.GENERAL)
    private val query = MutableStateFlow("")
    private val sortBy = MutableStateFlow(SortBy.SCORE)
    private val filters = MutableStateFlow(RankingFilters())

    private val companies = market
        .flatMapLatest { repository.observeRanked(it) }
        .distinctUntilChanged()
        .conflate()

    /** Live background sync status (running / enqueued tasks). */
    val syncStatus: StateFlow<SyncStatus> =
        syncMonitor.status.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncStatus())

    private data class RankedBase(
        val totalCount: Int,
        val ranked: List<RankingItem>,
        val sectorStats: Map<String, SectorStats>,
    )

    /**
     * Deduplicates BEFORE computing overall/sector ranks and sector medians so
     * multi-class companies (ON/PN/Unit) never create rank gaps or double-count
     * in sector statistics. Kept separate from [query] so typing never re-runs
     * full-market aggregation.
     */
    private val rankedBase = combine(companies, filters) { comps, f ->
        val base = if (f.hideDuplicates) TickerDedup.collapse(comps) else comps
        RankedBase(
            totalCount = comps.size,
            ranked = Ranking.rank(base),
            sectorStats = Ranking.sectorStats(base),
        )
    }.flowOn(Dispatchers.Default)

    val uiState: StateFlow<RankingUiState> = combine(
        market,
        viewMode,
        query,
        sortBy,
        combine(filters, rankedBase) { f, base -> f to base },
    ) { m, vm, q, s, (f, base) ->
        var filtered = if (q.isBlank()) base.ranked else base.ranked.filter { item ->
            item.company.ticker.contains(q, ignoreCase = true) ||
                (item.company.name?.contains(q, ignoreCase = true) == true)
        }
        if (f.onlyNetCash) {
            filtered = filtered.filter { (it.company.netCashToMarketCap ?: 0.0) > 0.0 }
        }
        if (f.pegyBelowOne) {
            filtered = filtered.filter { val p = it.company.pegy; p != null && p > 0.0 && p < 1.0 }
        }
        if (f.hideNegativePe) {
            filtered = filtered.filter { val peVal = it.company.pe; peVal == null || peVal > 0.0 }
        }
        if (f.category != null) {
            filtered = filtered.filter { it.company.lynchCategory == f.category.label }
        }
        if (f.hideTrapsAndBroken) {
            filtered = filtered.filter { item ->
                item.company.lynchCategory != LynchCategory.VALUE_TRAP.label &&
                    LynchFlag.INCOMPLETE_DATA !in item.company.flags
            }
        }
        RankingUiState(
            market = m,
            viewMode = vm,
            query = q,
            sortBy = s,
            filters = f,
            isLoading = false,
            totalCount = base.totalCount,
            items = sortList(filtered, s),
            sectorStats = base.sectorStats,
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RankingUiState())

    fun setMarket(value: Market) {
        market.value = value
    }

    fun setViewMode(value: ViewMode) {
        viewMode.value = value
    }

    fun setQuery(value: String) {
        query.value = value
    }

    fun setSortBy(value: SortBy) {
        sortBy.value = value
    }

    fun setOnlyNetCash(value: Boolean) {
        filters.value = filters.value.copy(onlyNetCash = value)
    }

    fun setPegyBelowOne(value: Boolean) {
        filters.value = filters.value.copy(pegyBelowOne = value)
    }

    fun setHideNegativePe(value: Boolean) {
        filters.value = filters.value.copy(hideNegativePe = value)
    }

    fun setHideDuplicates(value: Boolean) {
        filters.value = filters.value.copy(hideDuplicates = value)
    }

    fun setCategory(value: LynchCategory?) {
        filters.value = filters.value.copy(category = value)
    }

    fun setHideTrapsAndBroken(value: Boolean) {
        filters.value = filters.value.copy(hideTrapsAndBroken = value)
    }

    fun clearFilters() {
        query.value = ""
        filters.value = RankingFilters()
    }

    companion object {
        /** Positive multiples first when sorting "cheapest" P/L, P/VP or PEGY. */
        internal fun sortList(list: List<RankingItem>, s: SortBy): List<RankingItem> = when (s) {
            SortBy.SCORE -> list.sortedBy { it.overallRank }
            SortBy.PEGY -> list.sortedBy { positiveOrLast(it.company.pegy) }
            SortBy.PE -> list.sortedBy { positiveOrLast(it.company.pe) }
            SortBy.PB -> list.sortedBy { positiveOrLast(it.company.pb) }
            SortBy.ROE -> list.sortedByDescending { it.company.roe ?: Double.NEGATIVE_INFINITY }
            SortBy.DY -> list.sortedByDescending { it.company.dividendYield ?: Double.NEGATIVE_INFINITY }
        }

        private fun positiveOrLast(value: Double?): Double =
            if (value != null && value > 0.0) value else Double.MAX_VALUE
    }
}
