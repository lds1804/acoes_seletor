package com.lynchscreener.domain

import com.lynchscreener.domain.model.RankedCompany
import com.lynchscreener.domain.model.RankingItem
import com.lynchscreener.domain.model.SectorStats

/**
 * Pure ranking logic — no Android dependencies, unit-testable.
 *
 * Quarantined companies are always placed at the bottom of the list and excluded
 * from sector median aggregates so corrupted filings never distort peer stats.
 */
object Ranking {

    fun rank(companies: List<RankedCompany>): List<RankingItem> {
        val comparator = compareBy<RankedCompany> { it.isQuarantined }
            .thenByDescending { it.lynchScore }
            .thenBy { it.ticker }

        val ordered = companies.sortedWith(comparator)

        val sectorRankByTicker = ordered
            .groupBy { it.sector ?: OUTROS }
            .flatMap { (_, sectorList) ->
                val sorted = sectorList.sortedWith(comparator)
                sorted.mapIndexed { index, company -> company.ticker to (index + 1) }
            }
            .toMap()

        return ordered.mapIndexed { index, company ->
            RankingItem(
                company = company,
                overallRank = index + 1,
                sectorRank = sectorRankByTicker[company.ticker] ?: 1,
            )
        }
    }

    /** Sector -> aggregate stats, excluding quarantined issuers from peer medians. */
    fun sectorStats(companies: List<RankedCompany>): Map<String, SectorStats> =
        companies.groupBy { it.sector ?: OUTROS }
            .mapValues { (sector, list) ->
                val valid = list.filterNot { it.isQuarantined }
                val pe = valid.mapNotNull { it.pe }.filter { it > 0.0 }
                val pb = valid.mapNotNull { it.pb }.filter { it > 0.0 }
                val roe = valid.mapNotNull { it.roe }
                SectorStats(
                    sector = sector,
                    count = list.size,
                    avgPe = pe.meanOrNull(),
                    avgPb = pb.meanOrNull(),
                    avgRoe = roe.meanOrNull(),
                    medianPe = pe.medianOrNull(),
                    medianPb = pb.medianOrNull(),
                    medianRoe = roe.medianOrNull(),
                )
            }

    const val OUTROS = "Outros"

    private fun List<Double>.meanOrNull(): Double? =
        if (isEmpty()) null else sum() / size

    private fun List<Double>.medianOrNull(): Double? {
        if (isEmpty()) return null
        val sorted = sorted()
        val mid = size / 2
        return if (size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
    }
}
