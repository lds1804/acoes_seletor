package com.lynchscreener

import com.lynchscreener.domain.TtmEarnings
import com.lynchscreener.domain.TtmEarnings.Quarter
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.RankedCompany
import com.lynchscreener.domain.model.RankingItem
import com.lynchscreener.ui.format.MarkdownExport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Copiar Todas" must fit a whole ranking in one message, so it drops the long
 * `Empresa` column and abbreviates sectors — while keeping every number.
 */
class MarkdownExportTest {

    @Test
    fun `compact table has no company column`() {
        val text = MarkdownExport.buildCompact(
            items = items(3),
            market = Market.BR,
            filterLabel = "Todos",
        )
        val header = text.lines().first { it.startsWith("| #") }

        assertFalse("a coluna Empresa não deve existir", header.contains("Empresa"))
        assertTrue(header.contains("| Ticker |"))
        assertTrue(header.contains("CAGR5"))
        assertTrue(header.contains("YoY"))
        assertTrue(header.contains("Tags"))
    }

    @Test
    fun `compact header reports every company`() {
        val text = MarkdownExport.buildCompact(items(7), Market.BR, "Todos")
        assertTrue(text.lines().first().contains("Brasil B3"))
        assertTrue(text.contains("Filtro: Todos"))
        assertTrue(text.contains("Todas (7 de 7)"))
    }

    @Test
    fun `compact body keeps one row per company`() {
        val text = MarkdownExport.buildCompact(items(5), Market.US, "Tech")
        val rows = text.lines().filter { line ->
            val firstCell = line.trim().removePrefix("|").substringBefore("|").trim()
            firstCell.toIntOrNull() != null
        }

        assertEquals(5, rows.size)
        assertTrue(text.contains("EUA S&P 500"))
    }

    @Test
    fun `compact row carries the same numbers as the full row`() {
        val item = item(1, "TOTS3", sector = "Programas e Serviços")
        val full = MarkdownExport.row(1, item)
        val compact = MarkdownExport.compactRow(1, item)

        // Price, score, P/L and ROE must be identical in both shapes.
        listOf("37,44", "58", "15,6", "18,0%").forEach { value ->
            assertTrue("$value ausente no formato completo", full.contains(value))
            assertTrue("$value ausente no formato compacto", compact.contains(value))
        }
        assertFalse(compact.contains("Totvs"))
    }

    @Test
    fun `long sectors are abbreviated`() {
        assertEquals("Automóveis", MarkdownExport.abbreviateSector("Automóveis e Motocicletas"))
        assertEquals("Software", MarkdownExport.abbreviateSector("Programas e Serviços"))
        assertEquals("—", MarkdownExport.abbreviateSector(null))
        // Unknown but long: truncated so the row stays readable.
        assertTrue(MarkdownExport.abbreviateSector("Setor Completamente Desconhecido").length <= 18)
    }

    @Test
    fun `top 30 output still has the company name`() {
        val text = MarkdownExport.build(items(40), Market.BR, "Todos", limit = 30)
        val header = text.lines().first { it.startsWith("| #") }

        assertTrue(header.contains("Empresa"))
        assertTrue(text.contains("Top 30 de 40"))
    }

    // -----------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------

    private fun items(count: Int): List<RankingItem> =
        (1..count).map { item(it, "TST$it") }

    private fun item(position: Int, ticker: String, sector: String = "Tecnologia"): RankingItem =
        RankingItem(
            company = RankedCompany(
                ticker = ticker,
                market = "BR",
                name = "Totvs SA",
                sector = sector,
                subsector = null,
                price = 37.44,
                marketCap = 22_000_000_000.0,
                pe = 15.6,
                pb = 5.12,
                roe = 0.18,
                roic = null,
                dividendYield = 0.02,
                cagr5y = 0.20,
                pegy = 0.7,
                netDebt = null,
                netCashToMarketCap = null,
                equity = null,
                netIncome12m = null,
                sharesOutstanding = null,
                dividendPerShare = null,
                liquidity = 0.0,
                lynchScore = 58,
                lynchCategory = "Fast Grower",
                breakdownJson = null,
                earningsCagr5y = 0.24,
                earningsConsistent = true,
                earningsHistoryJson = null,
                earningsBasis = null,
                earningsYoy = 0.12,
                alertFlags = null,
                priceUpdatedAt = 1_700_000_000_000L,
                fundamentalsUpdatedAt = null,
            ),
            overallRank = position,
            sectorRank = position,
        )
}

/**
 * A quarterly series that stopped reporting years ago cannot be presented as a
 * trailing twelve months: `latest.year` is the guard.
 */
class TtmStalenessTest {

    @Test
    fun `a series that stopped two years ago falls back to the fiscal years`() {
        val quarters = mutableListOf<Quarter>()
        for (year in 2022..2023) {
            for (quarter in 1..4) quarters += Quarter(year, quarter, 100.0)
        }
        val result = TtmEarnings.compute(
            quarters,
            annual = mapOf(2022 to 400.0, 2023 to 400.0, 2024 to 500.0),
            currentYear = 2026,
        )

        assertFalse(result.quarterly)
        assertEquals("FY2024", result.latestQuarter)
        assertEquals(500.0, result.ttmCurrent!!, 1e-9)
    }

    @Test
    fun `the previous fiscal year is still current enough`() {
        // Companies file their Q4 through the DFP of the following year, so a
        // window ending in the previous fiscal year must stay valid.
        val quarters = mutableListOf<Quarter>()
        for (year in 2024..2025) {
            for (quarter in 1..4) quarters += Quarter(year, quarter, 100.0)
        }
        val result = TtmEarnings.compute(quarters, annual = emptyMap(), currentYear = 2026)

        assertTrue(result.quarterly)
        assertEquals("2025Q4", result.latestQuarter)
        assertEquals(400.0, result.ttmCurrent!!, 1e-9)
    }
}
