package com.lynchscreener

import com.lynchscreener.domain.CrossSectionalScorer
import com.lynchscreener.domain.FundamentalMetricsCalculator
import com.lynchscreener.domain.LynchScoringEngine
import com.lynchscreener.domain.model.AssetClass
import com.lynchscreener.domain.model.CompanyScoringInput
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.MarketSnapshot
import com.lynchscreener.domain.model.PeriodType
import com.lynchscreener.domain.model.QualityFlag
import com.lynchscreener.domain.model.QualityStatus
import com.lynchscreener.domain.model.RawPeriod
import kotlin.math.abs
import kotlin.math.pow
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mathematical invariants, adversarial edge cases, and latency benchmark
 * for [DataQualityGate] + [LynchScoringEngine] v7.
 */
class ScoringInvariantsTest {

    private val engine = LynchScoringEngine()

    // -----------------------------------------------------------------
    // 1. Latency Benchmark: 1,000 assets in < 20 ms
    // -----------------------------------------------------------------

    @Test
    fun `benchmark evaluates 1000 assets through DataQualityGate and ScoringEngine under 20 ms`() {
        val universe = buildSyntheticUniverse(count = 1_000, seed = 42L)

        // Warm up JIT so we measure steady-state engine speed (not cold class loading)
        repeat(12) { engine.scoreUniverse(universe) }

        val runs = 15
        val timingsMs = DoubleArray(runs)
        var lastResultSize = 0
        for (i in 0 until runs) {
            val t0 = System.nanoTime()
            val out = engine.scoreUniverse(universe)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            timingsMs[i] = elapsedMs
            lastResultSize = out.size
        }
        timingsMs.sort()
        val medianMs = timingsMs[runs / 2]
        val minMs = timingsMs.first()
        println("BENCHMARK: 1000 assets evaluated in median=${"%.2f".format(medianMs)} ms (min=${"%.2f".format(minMs)} ms)")

        assertEquals(1_000, lastResultSize)
        assertTrue(
            "Motor demorou ${"%.2f".format(medianMs)} ms para 1.000 ativos (meta < 20 ms)",
            medianMs < 20.0,
        )
    }

    // -----------------------------------------------------------------
    // 2. Split Invariance & Scale Invariance
    // -----------------------------------------------------------------

    @Test
    fun `engine is strictly invariant to stock splits (price div k, shares mul k)`() {
        val base = buildSyntheticUniverse(count = 40, seed = 7L)
        val k = 4.0
        val split = base.mapIndexed { idx, c ->
            if (idx != 5) c
            else c.copy(
                snapshot = c.snapshot.copy(
                    price = c.snapshot.price?.div(k),
                    sharesOutstanding = c.snapshot.sharesOutstanding?.times(k),
                ),
                periods = c.periods.map { p ->
                    p.copy(
                        periodEndShares = p.periodEndShares?.times(k),
                        dilutedShares = p.dilutedShares?.times(k),
                    )
                },
            )
        }

        val rBase = engine.scoreUniverse(base)[5]
        val rSplit = engine.scoreUniverse(split)[5]

        assertEquals(rBase.score, rSplit.score)
        assertEquals(rBase.qualityStatus, rSplit.qualityStatus)
        assertEquals(rBase.metrics.pe!!, rSplit.metrics.pe!!, 1e-9)
        assertEquals(rBase.metrics.pb!!, rSplit.metrics.pb!!, 1e-9)
        assertEquals(rBase.metrics.evToEbit!!, rSplit.metrics.evToEbit!!, 1e-9)
        assertEquals(rBase.metrics.roic!!, rSplit.metrics.roic!!, 1e-9)
        assertEquals(rBase.metrics.robustGrowth!!, rSplit.metrics.robustGrowth!!, 1e-9)
        assertEquals(rBase.valuationPercentile!!, rSplit.valuationPercentile!!, 1e-9)
    }

    @Test
    fun `engine is strictly invariant to monetary unit scaling (MIL vs UNIDADE)`() {
        val base = buildSyntheticUniverse(count = 30, seed = 11L)
        val scale = 1_000.0
        val scaled = base.mapIndexed { idx, c ->
            if (idx != 3) c
            else c.copy(
                snapshot = c.snapshot.copy(price = c.snapshot.price?.times(scale)),
                periods = c.periods.map { p ->
                    p.copy(
                        revenue = p.revenue?.times(scale),
                        ebit = p.ebit?.times(scale),
                        netIncome = p.netIncome?.times(scale),
                        operatingCashFlow = p.operatingCashFlow?.times(scale),
                        capex = p.capex?.times(scale),
                        stockBasedCompensation = p.stockBasedCompensation?.times(scale),
                        totalDebt = p.totalDebt?.times(scale),
                        cashAndEquivalents = p.cashAndEquivalents?.times(scale),
                        shareholdersEquity = p.shareholdersEquity?.times(scale),
                        dividendsPaid = p.dividendsPaid?.times(scale),
                        taxExpense = p.taxExpense?.times(scale),
                        pretaxIncome = p.pretaxIncome?.times(scale),
                    )
                },
            )
        }

        val r1 = engine.scoreUniverse(base)[3]
        val r2 = engine.scoreUniverse(scaled)[3]
        assertEquals(r1.score, r2.score)
        assertEquals(r1.metrics.roic!!, r2.metrics.roic!!, 1e-9)
        assertEquals(r1.metrics.evToEbit!!, r2.metrics.evToEbit!!, 1e-9)
        assertEquals(r1.metrics.cashConversion3y!!, r2.metrics.cashConversion3y!!, 1e-9)
    }

    // -----------------------------------------------------------------
    // 3. Monotonicity, Market Isolation & Zero NaN/Infinity
    // -----------------------------------------------------------------

    @Test
    fun `improving ROIC and FCF keeping peers constant never reduces score`() {
        val base = buildSyntheticUniverse(count = 50, seed = 99L)
        val targetIdx = base.indexOfFirst { it.assetClass == AssetClass.NON_FINANCIAL && it.market == Market.BR }
        val rBefore = engine.scoreUniverse(base)[targetIdx]

        val improved = base.mapIndexed { idx, c ->
            if (idx != targetIdx) c
            else c.copy(
                periods = c.periods.map { p ->
                    // Shift operating margin up uniformly (+500 bps) so marginDeltaYoY stays
                    // mathematically identical while ROIC, EV/EBIT, FCF Yield & CashConv strictly improve.
                    val rev = p.revenue ?: 0.0
                    p.copy(
                        ebit = p.ebit?.plus(rev * 0.05),
                        operatingCashFlow = p.operatingCashFlow?.times(1.30),
                    )
                },
            )
        }
        val rAfter = engine.scoreUniverse(improved)[targetIdx]

        assertTrue(
            "Melhorar EBIT/ROIC e FCF nunca pode piorar score: antes=${rBefore.score}, depois=${rAfter.score}",
            rAfter.score >= rBefore.score,
        )
        assertTrue(rAfter.profitabilityPercentile!! >= rBefore.profitabilityPercentile!!)
        assertTrue(rAfter.qualityPercentile!! >= rBefore.qualityPercentile!!)
    }

    @Test
    fun `markets B3 and US are strictly isolated in cross-sectional percentiles`() {
        val b3 = buildSyntheticUniverse(count = 40, seed = 17L).filter { it.market == Market.BR }
        val b3OnlyScores = engine.scoreUniverse(b3).associate { it.ticker to it.score }

        val extremeUs = buildSyntheticUniverse(count = 60, seed = 23L)
            .filter { it.market == Market.US }
            .map { c ->
                c.copy(
                    periods = c.periods.map { p ->
                        p.copy(ebit = p.ebit?.times(10.0), operatingCashFlow = p.operatingCashFlow?.times(10.0))
                    },
                )
            }
        val combinedB3Scores = engine.scoreUniverse(b3 + extremeUs)
            .filter { it.market == Market.BR }
            .associate { it.ticker to it.score }

        assertEquals(b3OnlyScores, combinedB3Scores)
    }

    @Test
    fun `no NaN or Infinity ever leaks across 1000 assets and extreme outliers`() {
        val universe = buildSyntheticUniverse(count = 1_000, seed = 123L).toMutableList()
        // Inject extreme outliers to verify P2/P98 winsorization stability
        universe[0] = universe[0].copy(
            snapshot = universe[0].snapshot.copy(price = 0.0001),
            periods = universe[0].periods.map { it.copy(ebit = 1e12, operatingCashFlow = 1e12) },
        )
        val results = engine.scoreUniverse(universe)
        for (r in results) {
            assertTrue("${r.ticker} score fora de 0..100: ${r.score}", r.score in 0..100)
            listOf(
                r.valuationPercentile, r.profitabilityPercentile, r.growthPercentile,
                r.qualityPercentile, r.metrics.roic, r.metrics.evToEbit, r.metrics.fcfYield,
                r.metrics.pegy, r.metrics.robustGrowth, r.metrics.cashConversion3y,
            ).forEach { v ->
                if (v != null) assertTrue("${r.ticker} produziu NaN/Inf: $v", v.isFinite())
            }
        }
    }

    // -----------------------------------------------------------------
    // 4. Zero Silent Defaults & Capital-Negative Compounder & Stability
    // -----------------------------------------------------------------

    @Test
    fun `missing capex or totalDebt are NEVER silently replaced with 0`() {
        val base = buildSyntheticUniverse(count = 20, seed = 55L)
        val target = base.first { it.assetClass == AssetClass.NON_FINANCIAL }
        val noCapexOrDebt = target.copy(
            ticker = "MISSING_LINES",
            periods = target.periods.map { it.copy(capex = null, totalDebt = null) },
        )

        val eval = engine.scoreUniverse(base + noCapexOrDebt).first { it.ticker == "MISSING_LINES" }
        assertNull("CapEx ausente não pode fabricar FCF", eval.metrics.fcf)
        assertNull("CapEx ausente não pode fabricar AdjFCF", eval.metrics.adjFcf)
        assertNull("Dívida ausente não pode fabricar EV", eval.metrics.enterpriseValue)
        assertNull("Dívida ausente não pode fabricar ROIC", eval.metrics.roic)
        assertTrue(QualityFlag.MISSING_CASHFLOW_DATA in eval.qualityFlags)
        assertTrue(QualityFlag.MISSING_DEBT_DATA in eval.qualityFlags)
        assertTrue(eval.metricCoverage < 0.70)
    }

    @Test
    fun `capital-negative compounder with positive NOPAT scores percentile 95 without explosion`() {
        val peers = buildSyntheticUniverse(count = 30, seed = 77L).filter { it.market == Market.US }
        val capNeg = peers.first { it.assetClass == AssetClass.NON_FINANCIAL }.copy(
            ticker = "CAP_NEG",
            periods = peers.first { it.assetClass == AssetClass.NON_FINANCIAL }.periods.map { p ->
                // Negative equity + large cash => InvestedCapital < 0 while NOPAT > 0
                p.copy(totalDebt = 4_000.0, cashAndEquivalents = 5_500.0, shareholdersEquity = -500.0)
            },
        )
        val eval = engine.scoreUniverse(peers + capNeg).first { it.ticker == "CAP_NEG" }
        assertTrue(eval.metrics.isCapitalNegativeCompounder)
        assertNull("ROIC numérico não deve explodir", eval.metrics.roic)
        assertEquals(CrossSectionalScorer.CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE, eval.profitabilityPercentile!!, 1e-6)
        assertTrue(QualityFlag.NEGATIVE_OR_TINY_EQUITY in eval.qualityFlags)
        assertFalse("Compounder capital-negativo não deve ir para quarentena", eval.qualityStatus == QualityStatus.QUARANTINED)
    }

    @Test
    fun `negative equity with net loss NEVER produces a positive ROE`() {
        val m = FundamentalMetricsCalculator.compute(
            CompanyScoringInput(
                ticker = "DOUBLE_NEG",
                market = Market.BR,
                sector = "Comércio",
                assetClass = AssetClass.NON_FINANCIAL,
                periods = (2021..2024).map { y ->
                    RawPeriod(
                        periodEnd = "$y-12-31",
                        periodType = PeriodType.ANNUAL,
                        periodStart = "$y-01-01",
                        filingDate = "${y + 1}-03-15",
                        revenue = 1_000.0,
                        ebit = -100.0,
                        netIncome = -250.0,
                        operatingCashFlow = -50.0,
                        capex = -30.0,
                        totalDebt = 900.0,
                        cashAndEquivalents = 100.0,
                        shareholdersEquity = -200.0,
                        periodEndShares = 100.0,
                        dilutedShares = 100.0,
                        source = "CVM_DFP",
                    )
                },
                snapshot = MarketSnapshot(price = 2.0, sharesOutstanding = 100.0),
            ),
        )
        assertNull("(-prejuízo)/(-PL) jamais pode gerar ROE positivo!", m.roe)
    }

    @Test
    fun `rank stability under 3 pct input noise maintains Spearman rho above 0_95`() {
        val base = buildSyntheticUniverse(count = 120, seed = 314L).filter { it.market == Market.BR }
        val rng = Random(2025)
        val noisy = base.map { c ->
            val pFactor = 1.0 + rng.nextDouble(-0.03, 0.03)
            val eFactor = 1.0 + rng.nextDouble(-0.03, 0.03)
            c.copy(
                snapshot = c.snapshot.copy(price = c.snapshot.price?.times(pFactor)),
                periods = c.periods.map { p ->
                    p.copy(
                        ebit = p.ebit?.times(eFactor),
                        netIncome = p.netIncome?.times(eFactor),
                        operatingCashFlow = p.operatingCashFlow?.times(eFactor),
                    )
                },
            )
        }

        val s1 = engine.scoreUniverse(base).filter { it.qualityStatus != QualityStatus.QUARANTINED }
        val s2 = engine.scoreUniverse(noisy).filter { it.qualityStatus != QualityStatus.QUARANTINED }.associateBy { it.ticker }
        val paired = s1.mapNotNull { a -> s2[a.ticker]?.let { b -> a.score.toDouble() to b.score.toDouble() } }
        val rho = spearman(paired)
        println("STABILITY: Spearman rho under +/-3% noise = ${"%.4f".format(rho)} (n=${paired.size})")
        assertTrue("Spearman rho muito baixo sob ruído de 3%: $rho", rho >= 0.95)
    }

    @Test
    fun `singleton sector shrinks cleanly to AssetClass pool instead of noisy 50`() {
        val b3Peers = buildSyntheticUniverse(count = 40, seed = 88L)
            .filter { it.market == Market.BR && it.assetClass == AssetClass.NON_FINANCIAL }
        // Strong company alone in its own sector "Bebidas"
        val singletonStrong = b3Peers.first().copy(
            ticker = "SOLO_BEBIDAS",
            sector = "Bebidas",
            periods = b3Peers.first().periods.map { p ->
                p.copy(ebit = p.ebit!! * 4.0, netIncome = p.netIncome!! * 4.0, operatingCashFlow = p.operatingCashFlow!! * 4.0)
            },
        )
        val eval = engine.scoreUniverse(b3Peers + singletonStrong).first { it.ticker == "SOLO_BEBIDAS" }
        assertTrue(
            "Setor com 1 empresa não pode ficar preso em percentil 50: prof=${eval.profitabilityPercentile}",
            eval.profitabilityPercentile!! > 80.0,
        )
    }

    // -----------------------------------------------------------------
    // Synthetic universe generator & Spearman helper
    // -----------------------------------------------------------------

    private fun buildSyntheticUniverse(count: Int, seed: Long): List<CompanyScoringInput> {
        val rng = Random(seed)
        val brSectors = listOf("Construção Civil", "Software", "Comércio", "Máquinas", "Financeiro", "Mineração", "Energia Elétrica", "Bebidas")
        val usSectors = listOf("Information Technology", "Health Care", "Industrials", "Consumer Discretionary", "Financials", "Materials", "Energy")

        return List(count) { i ->
            val market = if (i % 2 == 0) Market.BR else Market.US
            val sectors = if (market == Market.BR) brSectors else usSectors
            val sector = sectors[i % sectors.size]
            val assetClass = when (sector) {
                "Financeiro", "Financials" -> AssetClass.FINANCIAL
                "Mineração", "Materials", "Energy" -> AssetClass.CYCLICAL
                else -> AssetClass.NON_FINANCIAL
            }

            // 5% deliberately incomplete to exercise quarantine path inside the benchmark
            if (i % 20 == 19) {
                return@List CompanyScoringInput(
                    ticker = "${market.code}_Q$i",
                    market = market,
                    sector = sector,
                    assetClass = assetClass,
                    periods = emptyList(),
                    snapshot = MarketSnapshot(price = null),
                )
            }

            val baseRev = rng.nextDouble(500.0, 50_000.0)
            val growthRate = rng.nextDouble(-0.04, 0.24)
            val opMargin = rng.nextDouble(0.08, 0.34)
            val debtRatio = rng.nextDouble(0.05, 0.65)
            val shares = rng.nextDouble(100.0, 2_000.0)
            val equityBase = baseRev * rng.nextDouble(0.35, 1.2)
            val capexPct = rng.nextDouble(0.03, 0.10)
            val convFactor = rng.nextDouble(0.65, 1.15)
            val sbcPct = if (market == Market.US) rng.nextDouble(0.005, 0.04) else 0.0

            val periods = (2020..2024).map { yr ->
                val t = yr - 2020
                val rev = baseRev * (1.0 + growthRate).pow(t)
                val ebit = rev * (opMargin + rng.nextDouble(-0.015, 0.015))
                val pretax = ebit * 0.92
                val tax = pretax * 0.24
                val ni = pretax - tax
                val capex = rev * capexPct
                val ocf = ni * convFactor + capex
                val eq = equityBase * (1.0 + growthRate * 0.6).pow(t)
                val debt = eq * debtRatio
                val cash = eq * rng.nextDouble(0.10, 0.45)
                val s = shares * (1.0 + rng.nextDouble(-0.01, 0.015)).pow(t)
                RawPeriod(
                    periodEnd = "$yr-12-31",
                    periodType = PeriodType.ANNUAL,
                    periodStart = "$yr-01-01",
                    filingDate = "${yr + 1}-02-28",
                    revenue = rev,
                    ebit = if (assetClass == AssetClass.FINANCIAL) null else ebit,
                    netIncome = ni,
                    operatingCashFlow = if (assetClass == AssetClass.FINANCIAL) null else ocf,
                    capex = if (assetClass == AssetClass.FINANCIAL) null else (if (market == Market.BR) -capex else capex),
                    stockBasedCompensation = if (assetClass == AssetClass.FINANCIAL) null else rev * sbcPct,
                    totalDebt = if (assetClass == AssetClass.FINANCIAL) null else debt,
                    cashAndEquivalents = if (assetClass == AssetClass.FINANCIAL) null else cash,
                    shareholdersEquity = eq,
                    periodEndShares = s,
                    dilutedShares = s,
                    dividendsPaid = ni * rng.nextDouble(0.10, 0.55),
                    taxExpense = if (market == Market.BR) -tax else tax,
                    pretaxIncome = pretax,
                    source = if (market == Market.BR) "CVM_DFP" else "SEC_10K",
                )
            }

            val lastNi = periods.last().netIncome!!
            val targetPe = rng.nextDouble(6.0, 28.0)
            val price = (lastNi * targetPe) / periods.last().periodEndShares!!

            CompanyScoringInput(
                ticker = "${market.code}_T$i",
                market = market,
                sector = sector,
                assetClass = assetClass,
                periods = periods,
                snapshot = MarketSnapshot(
                    price = price.coerceAtLeast(1.0),
                    sharesOutstanding = periods.last().periodEndShares,
                    dividendYieldTtm = rng.nextDouble(0.0, 0.08),
                ),
            )
        }
    }

    private fun spearman(pairs: List<Pair<Double, Double>>): Double {
        val n = pairs.size
        if (n < 3) return 1.0
        val rx = averageRanks(pairs.map { it.first })
        val ry = averageRanks(pairs.map { it.second })
        val mx = rx.average()
        val my = ry.average()
        var num = 0.0
        var dx2 = 0.0
        var dy2 = 0.0
        for (i in 0 until n) {
            val ax = rx[i] - mx
            val ay = ry[i] - my
            num += ax * ay
            dx2 += ax * ax
            dy2 += ay * ay
        }
        return if (dx2 > 0.0 && dy2 > 0.0) num / kotlin.math.sqrt(dx2 * dy2) else 1.0
    }

    private fun averageRanks(values: List<Double>): DoubleArray {
        val indexed = values.withIndex().sortedBy { it.value }
        val ranks = DoubleArray(values.size)
        var i = 0
        while (i < indexed.size) {
            var j = i
            while (j + 1 < indexed.size && abs(indexed[j + 1].value - indexed[i].value) < 1e-12) {
                j++
            }
            val avgRank = (i + j) / 2.0 + 1.0
            for (k in i..j) ranks[indexed[k].index] = avgRank
            i = j + 1
        }
        return ranks
    }
}
