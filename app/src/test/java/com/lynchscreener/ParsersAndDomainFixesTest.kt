package com.lynchscreener

import com.lynchscreener.data.local.entity.PortfolioPositionEntity
import com.lynchscreener.data.remote.CvmClient
import com.lynchscreener.data.remote.dto.CvmEarnings
import com.lynchscreener.data.remote.parser.FundamentusParser
import com.lynchscreener.data.remote.parser.StooqCsvParser
import com.lynchscreener.data.remote.parser.YahooChartParser
import com.lynchscreener.domain.TickerDedup
import com.lynchscreener.domain.model.RankedCompany
import com.lynchscreener.domain.model.RankingItem
import com.lynchscreener.ui.portfolio.PortfolioViewModel
import com.lynchscreener.ui.ranking.RankingViewModel
import com.lynchscreener.ui.ranking.SortBy
import java.io.File
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsersAndDomainFixesTest {

    @Test
    fun `yahoo parser handles JsonNull result and rejects non-positive prices`() {
        val errorPayload = """{"chart":{"result":null,"error":{"code":"Not Found"}}}"""
        assertNull(YahooChartParser.parse(errorPayload))

        val zeroPrice = """{"chart":{"result":[{"meta":{"regularMarketPrice":0.0,"currency":"BRL"}}]}}"""
        assertNull(YahooChartParser.parse(zeroPrice))

        val valid = """{"chart":{"result":[{"meta":{"regularMarketPrice":38.75,"currency":"BRL","regularMarketTime":1700000000}}]}}"""
        val quote = YahooChartParser.parse(valid)!!
        assertEquals(38.75, quote.price, 1e-9)
        assertEquals("BRL", quote.currency)
    }

    @Test
    fun `stooq parser rejects zero or negative close`() {
        val zeroCsv = "Symbol,Date,Time,Open,High,Low,Close,Volume\nAAPL.US,2026-11-28,22:00:00,0,0,0,0,0"
        assertNull(StooqCsvParser.parse(zeroCsv))

        val okCsv = "Symbol,Date,Time,Open,High,Low,Close,Volume\nAAPL.US,2026-11-28,22:00:00,220,225,219,224.50,1000"
        assertEquals(224.50, StooqCsvParser.parse(okCsv)!!.price, 1e-9)
    }

    @Test
    fun `fundamentus parser skips truncated rows without crashing and parses valid row`() {
        val cells = (0..21).map { i ->
            when (i) {
                0 -> "WEGE3"
                1 -> "52,40"
                2 -> "31,5"
                3 -> "9,2"
                5 -> "1,8%"
                16 -> "28,0%"
                17 -> "30,5%"
                18 -> "250.000.000"
                21 -> "22,0%"
                else -> "0"
            }
        }.joinToString("") { "<td>$it</td>" }

        val html = """
            <table id="resultado">
              <tr><td>TRUNC3</td><td>10,00</td><td>5,0</td><td>1,0</td><td>0</td><td>0</td><td>0</td><td>0</td><td>0</td><td>0</td><td>0</td></tr>
              <tr>$cells</tr>
            </table>
        """.trimIndent()

        val rows = FundamentusParser.parseResultTable(html)
        assertEquals(1, rows.size)
        assertEquals("WEGE3", rows.first().ticker)
        assertEquals(52.40, rows.first().price!!, 1e-9)
        assertEquals(0.305, rows.first().roe!!, 1e-9)
        assertEquals(0.22, rows.first().cagr5y!!, 1e-9)
    }

    @Test
    fun `cvm non-calendar fiscal year quarters resolve accurately for agro and retail filers`() {
        val client = CvmClient(OkHttpClient(), File(System.getProperty("java.io.tmpdir") ?: "."))

        // Camil-style (Feb/May/Aug/Nov) quarter keys are preserved instead of dropped.
        assertEquals("2025Q2", CvmClient.quarterKey("2025-05-31"))
        assertEquals("2025Q3", CvmClient.quarterKey("2025-08-31"))
        assertEquals("2025Q4", CvmClient.quarterKey("2025-11-30"))
        assertEquals("2026Q1", CvmClient.quarterKey("2026-02-28"))

        // São Martinho / Raízen style: fiscal year starts April 1st (2025-04-01).
        // Q1 isolated (Apr..Jun = 100), Q2 only YTD 6m (Apr..Sep = 260 => Q2 = 160),
        // Q3 only YTD 9m (Apr..Dec = 450 => Q3 = 190).
        val byEnd = mapOf(
            "2025-06-30" to listOf(
                CvmClient.PeriodRow("3.11", "lucro/prejuízo consolidado do período", 100.0, "2025-04-01", "2025-06-30"),
            ),
            "2025-09-30" to listOf(
                CvmClient.PeriodRow("3.11", "lucro/prejuízo consolidado do período", 260.0, "2025-04-01", "2025-09-30"),
            ),
            "2025-12-31" to listOf(
                CvmClient.PeriodRow("3.11", "lucro/prejuízo consolidado do período", 450.0, "2025-04-01", "2025-12-31"),
            ),
        )
        val resolved = client.resolveQuarters(byEnd)
        assertEquals(100.0, resolved["2025Q2"]!!, 1e-9)
        assertEquals(160.0, resolved["2025Q3"]!!, 1e-9)
        assertEquals(190.0, resolved["2025Q4"]!!, 1e-9)
    }

    @Test
    fun `cvm earnings uses real year span and recovers from oldest-year loss`() {
        // Missing 2022 & 2023: span is 2025 - 2020 = 5 years (NOT size - 1 = 3).
        val gapped = CvmEarnings.from(
            mapOf(2020 to 100.0, 2021 to 120.0, 2024 to 180.0, 2025 to 200.0),
            currentYear = 2026,
        )
        assertEquals(Math.pow(2.0, 1.0 / 5.0) - 1.0, gapped.cagr5y!!, 1e-6)

        // FY2020 pandemic loss (-50), followed by 2021..2025 recovery (100 -> 200 over 4 years).
        val postLoss = CvmEarnings.from(
            mapOf(
                2020 to -50.0,
                2021 to 100.0,
                2022 to 120.0,
                2023 to 150.0,
                2024 to 175.0,
                2025 to 200.0,
            ),
            currentYear = 2026,
        )
        assertEquals(Math.pow(2.0, 1.0 / 4.0) - 1.0, postLoss.cagr5y!!, 1e-6)
        assertFalse(postLoss.consistent!!)
    }

    @Test
    fun `ticker dedup collapses FOX FOXA and NWS NWSA`() {
        assertEquals(TickerDedup.root("FOX"), TickerDedup.root("FOXA"))
        assertEquals(TickerDedup.root("NWS"), TickerDedup.root("NWSA"))
        assertEquals(TickerDedup.root("BRK.A"), TickerDedup.root("BRK.B"))
    }

    @Test
    fun `sorting by lowest PE or PB puts negative multiples at the bottom`() {
        val loss = item("LOSS3", pe = -12.0, pb = -1.5)
        val cheap = item("CHEAP3", pe = 5.2, pb = 0.8)
        val pricey = item("EXP3", pe = 18.0, pb = 3.1)

        val byPe = RankingViewModel.sortList(listOf(loss, pricey, cheap), SortBy.PE)
        assertEquals(listOf("CHEAP3", "EXP3", "LOSS3"), byPe.map { it.company.ticker })

        val byPb = RankingViewModel.sortList(listOf(loss, pricey, cheap), SortBy.PB)
        assertEquals(listOf("CHEAP3", "EXP3", "LOSS3"), byPb.map { it.company.ticker })
    }

    @Test
    fun `portfolio exit alerts fire when PE PB or Value Trap thresholds trigger`() {
        val pos = PortfolioPositionEntity(
            id = 1,
            ticker = "PETR4",
            market = "BR",
            quantity = 100.0,
            averagePrice = 30.0,
            targetWeight = 0.20,
            exitPlTrigger = 10.0,
            exitPvpTrigger = 2.0,
            notes = null,
            updatedAt = 0L,
        )
        val stretched = item("PETR4", pe = 12.5, pb = 2.3, category = "Value Trap").company
        val alerts = PortfolioViewModel.computeExitAlerts(pos, stretched)
        assertEquals(3, alerts.size)

        val comfortable = item("PETR4", pe = 6.0, pb = 1.1, category = "Stalwart").company
        assertTrue(PortfolioViewModel.computeExitAlerts(pos, comfortable).isEmpty())
    }

    private fun item(
        ticker: String,
        pe: Double?,
        pb: Double?,
        category: String = "Stalwart",
    ) = RankingItem(
        company = RankedCompany(
            ticker = ticker,
            market = "BR",
            name = ticker,
            sector = "Industrial",
            subsector = null,
            price = 20.0,
            marketCap = 1e9,
            pe = pe,
            pb = pb,
            roe = 0.15,
            roic = null,
            dividendYield = 0.04,
            cagr5y = 0.10,
            pegy = 0.8,
            netDebt = null,
            netCashToMarketCap = null,
            equity = null,
            netIncome12m = null,
            sharesOutstanding = null,
            dividendPerShare = null,
            liquidity = 1e7,
            lynchScore = 70,
            lynchCategory = category,
            breakdownJson = null,
            earningsCagr5y = 0.10,
            earningsConsistent = true,
            earningsHistoryJson = null,
            earningsBasis = null,
            earningsYoy = 0.05,
            alertFlags = null,
            priceUpdatedAt = null,
            fundamentalsUpdatedAt = null,
        ),
        overallRank = 1,
        sectorRank = 1,
    )
}
