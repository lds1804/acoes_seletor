package com.lynchscreener

import com.lynchscreener.domain.DataQualityGate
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
import com.lynchscreener.domain.model.SplitEvent
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Golden Dataset validation suite built from real-world accounting structures
 * (CVM DFP/ITR for B3 and SEC 10-K/10-Q for S&P 500, values in BRL/USD millions).
 *
 * Covers 13 challenging cases:
 *  - B3: ITUB4 (bank), PSSA3 (insurer), WEGE3 (industrial compounder with CVM negative
 *    CapEx/tax signs), PETR4 (cyclical peak vs normalized EBIT), TOTS3 (software),
 *    MGLU3 (loss in series / restructuring).
 *  - US: MSFT (June-30 non-calendar FY + Q1-Q3 + 10-K Q4 synthesis), NVDA (Jan-26
 *    non-calendar FY + 10:1 split), TPR (levered thin-equity high ROE vs mediocre ROIC),
 *    CF (cyclical fertilizer peak), LULU (high 5y CAGR with recent margin/rev deceleration),
 *    JPM (financial), META_BROKEN (corrupted filing -> QUARANTINED).
 */
class GoldenDatasetEngineTest {

    private lateinit var engine: LynchScoringEngine

    @Before
    fun setUp() {
        engine = LynchScoringEngine()
    }

    // -----------------------------------------------------------------
    // 1. Exact reconstructed metric tolerances (< 2% vs independent hand math)
    // -----------------------------------------------------------------

    @Test
    fun `WEGE3 CVM negative CapEx and tax signs reconstruct ROIC, EV_EBIT, AdjFCF, CashConv and robustGrowth within 2 pct`() {
        val wege = fixtureWege3()
        val m = FundamentalMetricsCalculator.compute(wege)

        // MarketCap = 48.0 * 4196.0 = 201,408M
        assertRelEquals("MarketCap", 201_408.0, m.marketCap!!, 0.02)

        // EV = 201,408 + 3,400 + 300 (minority) - 6,800 = 198,308M
        assertRelEquals("EV", 198_308.0, m.enterpriseValue!!, 0.02)

        // EV/EBIT = 198,308 / 8,300 = 23.8925
        assertRelEquals("EV/EBIT", 23.8925, m.evToEbit!!, 0.02)

        // FCF = OCF (6,900) - abs(CapEx = -1,700) = 5,200 (negative CVM CapEx MUST NOT be added!)
        assertRelEquals("FCF", 5_200.0, m.fcf!!, 0.02)
        assertRelEquals("AdjFCF", 5_200.0, m.adjFcf!!, 0.02)

        // CashConversion TTM = 5,200 / 6,040 = 0.8609
        assertRelEquals("CashConversion TTM", 0.8609, m.cashConversion!!, 0.02)

        // EffectiveTaxRate: CVM 3.08 is -1,810 on pretax 7,850 (NI=6,040 => 7850 - 1810 = 6040)
        // Must detect negative tax expense = 23.06%, NOT clamp to 15%!
        assertRelEquals("EffectiveTaxRate", 1_810.0 / 7_850.0, m.effectiveTaxRate, 0.02)

        // NOPAT = 8,300 * (1 - 1810/7850) = 6,386.24
        // IC_2024 = 3400 + 19500 + 300 - 6800 = 16,400
        // IC_2023 = 3100 + 16800 + 260 - 6100 = 14,060
        // AvgIC = (16,400 + 14,060) / 2 = 15,230 -> ROIC = 6386.24 / 15230 = 41.93%
        val expectedNopat = 8_300.0 * (1.0 - 1_810.0 / 7_850.0)
        val expectedRoic = expectedNopat / 15_230.0
        assertRelEquals("ROIC", expectedRoic, m.roic!!, 0.02)

        // Robust growth on 5-year EPS (2020..2024: ~0.56 -> 1.44, ~25-27%/yr log-linear)
        assertNotNull(m.robustGrowth)
        assertTrue("WEGE3 robustGrowth=${m.robustGrowth}", m.robustGrowth!! in 0.22..0.30)
    }

    @Test
    fun `MSFT non-calendar FY June 30 synthesizes Q4 and reconstructs TTM, ROIC and AdjFCF after SBC within 2 pct`() {
        val msft = fixtureMsft()
        val m = FundamentalMetricsCalculator.compute(msft)

        // TTM should be Q4 FY24 (synthesized from FY24 - Q1..Q3 FY24) + Q1..Q3 FY25 = ending 2025-03-31
        assertEquals("2025Q1", m.ttmLabel)
        // TTM Revenue = Q4_FY24 (64,700) + Q1_FY25 (65,600) + Q2_FY25 (69,600) + Q3_FY25 (70,100) = 270,000
        assertRelEquals("MSFT TTM Revenue", 270_000.0, m.ttmRevenue!!, 0.02)
        // TTM EBIT = 27,900 + 30,600 + 31,700 + 32,000 = 122,200
        assertRelEquals("MSFT TTM EBIT", 122_200.0, m.ttmEbit!!, 0.02)
        // TTM OCF = 126,000, CapEx = 52,000 (positive SEC sign), SBC = 11,600 -> AdjFCF = 126,000 - 52,000 - 11,600 = 62,400
        assertRelEquals("MSFT FCF", 74_000.0, m.fcf!!, 0.02)
        assertRelEquals("MSFT AdjFCF", 62_400.0, m.adjFcf!!, 0.02)
        // Tax rate SEC positive: 20,800 / 118,000 = 17.63%
        assertRelEquals("MSFT TaxRate", 20_800.0 / 118_000.0, m.effectiveTaxRate, 0.02)
        // Net buybacks => negative shareDilution3y
        assertTrue("MSFT deve mostrar recompra líquida: ${m.shareDilution3y}", m.shareDilution3y!! < 0.0)
    }

    @Test
    fun `PETR4 and CF cyclical peak margins produce NormalizedEBIT materially below peak EBIT`() {
        val petr = fixturePetr4()
        val mPetr = FundamentalMetricsCalculator.compute(petr)
        // Median 6y operating margin = 0.34, while peak 2024 margin = 0.48 on rev 500,000
        // Peak EBIT = 240,000; NormalizedEBIT = 500,000 * 0.34 = 170,000
        assertRelEquals("PETR4 NormalizedEBIT", 170_000.0, mPetr.normalizedEbit!!, 0.02)
        assertTrue(
            "EV/NormalizedEBIT (${mPetr.evToNormalizedEbit}) deve ser > EV/EBIT de pico (${mPetr.evToEbit})",
            mPetr.evToNormalizedEbit!! > mPetr.evToEbit!! * 1.30,
        )

        val cf = fixtureCfPeakCyclical()
        val mCf = FundamentalMetricsCalculator.compute(cf)
        assertTrue(
            "CF EV/NormalizedEBIT (${mCf.evToNormalizedEbit}) deve ser bem maior que EV/EBIT de pico (${mCf.evToEbit})",
            mCf.evToNormalizedEbit!! > mCf.evToEbit!! * 1.50,
        )
    }

    // -----------------------------------------------------------------
    // 2. Full Golden Universe Ranking & Anti-Distortion Assertions
    // -----------------------------------------------------------------

    @Test
    fun `golden dataset universe quarantines broken filings and ranks compounders above levered ROE traps and peak cyclicals`() {
        val universe = listOf(
            // B3
            fixtureItub4(),
            fixturePssa3(),
            fixtureWege3(),
            fixturePetr4(),
            fixtureTots3(),
            fixtureMglu3(),
            // US
            fixtureMsft(),
            fixtureNvdaSplitAdjusted(),
            fixtureTprLeveredHighRoe(),
            fixtureCfPeakCyclical(),
            fixtureLuluDecelerating(),
            fixtureJpm(),
            fixtureMetaBroken(),
        )

        val results = engine.scoreUniverse(universe).associateBy { it.ticker }

        // 1. Corrupted case MUST be QUARANTINED and score 0
        val meta = results.getValue("META_BROKEN")
        assertEquals(QualityStatus.QUARANTINED, meta.qualityStatus)
        assertEquals(0, meta.score)
        assertTrue(QualityFlag.MISSING_REVENUE in meta.qualityFlags || QualityFlag.MISSING_SHARES in meta.qualityFlags)

        // 2. Split-adjusted NVDA (10:1 split recorded) MUST NOT be quarantined!
        val nvda = results.getValue("NVDA")
        assertFalse("NVDA com split registrado não pode ir para quarentena: ${nvda.qualityFlags}", nvda.qualityStatus == QualityStatus.QUARANTINED)
        assertFalse(QualityFlag.UNADJUSTED_SHARE_JUMP in nvda.qualityFlags)

        // 3. Levered thin-equity high-ROE company (TPR: ROE ~90%, ROIC ~12%) MUST NOT beat MSFT
        val msft = results.getValue("MSFT")
        val tpr = results.getValue("TPR")
        assertTrue("TPR deve disparar alerta de PL esmagado ou ter ROIC muito menor que MSFT", tpr.metrics.roe!! > msft.metrics.roe!!)
        assertTrue(
            "MSFT (score=${msft.score}, ROIC=${msft.metrics.roic}) deve vencer TPR (score=${tpr.score}, ROIC=${tpr.metrics.roic})",
            msft.score > tpr.score,
        )
        assertTrue(
            "MSFT profitability (${msft.profitabilityPercentile}) > TPR (${tpr.profitabilityPercentile})",
            msft.profitabilityPercentile!! > tpr.profitabilityPercentile!!,
        )

        // 4. Decelerating company (LULU: high 5y CAGR, negative YoY + >200bps margin drop) raises DECELERATING_MOMENTUM
        val lulu = results.getValue("LULU")
        assertTrue(QualityFlag.DECELERATING_MOMENTUM in lulu.qualityFlags)
        assertEquals(QualityStatus.WARNING, lulu.qualityStatus)

        // 5. B3 compounders (WEGE3 / TOTS3) beat loss-making restructuring MGLU3 decisively
        val wege = results.getValue("WEGE3")
        val tots = results.getValue("TOTS3")
        val mglu = results.getValue("MGLU3")
        assertTrue(QualityFlag.LOSS_IN_SERIES in mglu.qualityFlags)
        assertTrue("WEGE3 (${wege.score}) deve superar MGLU3 (${mglu.score})", wege.score > mglu.score)
        assertTrue("TOTS3 (${tots.score}) deve superar MGLU3 (${mglu.score})", tots.score > mglu.score)

        // 6. B3 financials (ITUB4, PSSA3) are evaluated cleanly without MISSING_DEBT_DATA / MISSING_CASHFLOW_DATA warnings
        val itub = results.getValue("ITUB4")
        val pssa = results.getValue("PSSA3")
        assertEquals(QualityStatus.VALID, itub.qualityStatus)
        assertEquals(QualityStatus.VALID, pssa.qualityStatus)

        // 7. Every scored company's integer pillar breakdown sums cleanly to its score
        for (eval in results.values) {
            if (eval.qualityStatus == QualityStatus.QUARANTINED) continue
            val sum = eval.components.sumOf { it.points.roundToInt() }
            assertEquals("${eval.ticker}: soma dos 4 pilares deve fechar com score", eval.score, sum)
        }
    }

    @Test
    fun `unadjusted 10-for-1 split without SplitEvent triggers immediate UNADJUSTED_SHARE_JUMP quarantine`() {
        val nvdaUnadjusted = fixtureNvdaSplitAdjusted().let {
            it.copy(snapshot = it.snapshot.copy(splits = emptyList()))
        }
        val eval = engine.scoreUniverse(listOf(nvdaUnadjusted, fixtureMsft())).first { it.ticker == "NVDA" }
        assertEquals(QualityStatus.QUARANTINED, eval.qualityStatus)
        assertTrue(QualityFlag.UNADJUSTED_SHARE_JUMP in eval.qualityFlags)
        assertEquals(0, eval.score)
    }

    @Test
    fun `accounting identity mismatch above 15 pct triggers IDENTITY_MISMATCH quarantine`() {
        val corrupted = fixtureWege3().let {
            // Market cap is 201,408M, but reported P/L disagrees with P/VP / ROE by > 40%
            it.copy(snapshot = it.snapshot.copy(reportedPe = 12.0, reportedPb = 10.0, reportedRoe = 0.30))
        }
        val eval = engine.scoreUniverse(listOf(corrupted, fixtureTots3())).first { it.ticker == "WEGE3" }
        assertEquals(QualityStatus.QUARANTINED, eval.qualityStatus)
        assertTrue(QualityFlag.IDENTITY_MISMATCH in eval.qualityFlags)
    }

    @Test
    fun `point-in-time asOfDate excludes future filings to prevent look-ahead bias`() {
        val wege = fixtureWege3()
        val asOf2023 = FundamentalMetricsCalculator.compute(wege, asOfDate = "2024-03-31")
        // FY2024 was filed on 2025-02-26, so as of 2024-03-31 only FY2020..FY2023 are visible
        assertEquals("FY2023", asOf2023.ttmLabel)
        assertEquals(4, asOf2023.validAnnualCount)
    }

    // -----------------------------------------------------------------
    // Helpers & Real-Structure Fixtures (BRL / USD millions)
    // -----------------------------------------------------------------

    private fun assertRelEquals(label: String, expected: Double, actual: Double, tol: Double) {
        val rel = abs(actual - expected) / abs(expected).coerceAtLeast(1e-9)
        assertTrue("$label: esperado=$expected, obtido=$actual (desvio=${rel * 100}%)", rel <= tol)
    }

    private fun annual(
        year: Int,
        monthDay: String = "12-31",
        startMonthDay: String = "01-01",
        startYearOffset: Int = 0,
        filingMonthDay: String = "02-26",
        revenue: Double?,
        ebit: Double?,
        netIncome: Double?,
        ocf: Double?,
        capex: Double?,
        sbc: Double? = null,
        debt: Double?,
        cash: Double?,
        equity: Double?,
        minority: Double? = null,
        shares: Double,
        dividends: Double? = null,
        tax: Double? = null,
        pretax: Double? = null,
        source: String = "CVM_DFP",
    ) = RawPeriod(
        periodEnd = "$year-$monthDay",
        periodType = PeriodType.ANNUAL,
        periodStart = "${year + startYearOffset}-$startMonthDay",
        filingDate = if (monthDay < "11-01") "$year-$filingMonthDay" else "${year + 1}-$filingMonthDay",
        revenue = revenue,
        ebit = ebit,
        netIncome = netIncome,
        operatingCashFlow = ocf,
        capex = capex,
        stockBasedCompensation = sbc,
        totalDebt = debt,
        cashAndEquivalents = cash,
        shareholdersEquity = equity,
        minorityInterest = minority,
        periodEndShares = shares,
        dilutedShares = shares,
        dividendsPaid = dividends,
        taxExpense = tax,
        pretaxIncome = pretax,
        source = source,
    )

    private fun fixtureWege3() = CompanyScoringInput(
        ticker = "WEGE3",
        market = Market.BR,
        sector = "Máquinas",
        assetClass = AssetClass.NON_FINANCIAL,
        currency = "BRL",
        periods = listOf(
            annual(2020, revenue = 17_470.0, ebit = 3_150.0, netIncome = 2_340.0, ocf = 2_850.0, capex = -560.0, debt = 2_200.0, cash = 4_900.0, equity = 11_700.0, minority = 180.0, shares = 4_196.0, dividends = -850.0, tax = -640.0, pretax = 2_980.0),
            annual(2021, revenue = 23_563.0, ebit = 4_350.0, netIncome = 3_586.0, ocf = 3_600.0, capex = -820.0, debt = 2_500.0, cash = 5_100.0, equity = 13_400.0, minority = 210.0, shares = 4_196.0, dividends = -1_320.0, tax = -820.0, pretax = 4_406.0),
            annual(2022, revenue = 29_904.0, ebit = 5_520.0, netIncome = 4_208.0, ocf = 4_420.0, capex = -1_160.0, debt = 2_800.0, cash = 5_500.0, equity = 14_800.0, minority = 230.0, shares = 4_196.0, dividends = -1_950.0, tax = -1_100.0, pretax = 5_308.0),
            annual(2023, revenue = 32_504.0, ebit = 6_840.0, netIncome = 5_732.0, ocf = 6_150.0, capex = -1_520.0, debt = 3_100.0, cash = 6_100.0, equity = 16_800.0, minority = 260.0, shares = 4_196.0, dividends = -2_420.0, tax = -1_390.0, pretax = 7_122.0),
            annual(2024, revenue = 37_980.0, ebit = 8_300.0, netIncome = 6_040.0, ocf = 6_900.0, capex = -1_700.0, debt = 3_400.0, cash = 6_800.0, equity = 19_500.0, minority = 300.0, shares = 4_196.0, dividends = -2_980.0, tax = -1_810.0, pretax = 7_850.0),
        ),
        snapshot = MarketSnapshot(price = 48.0, sharesOutstanding = 4_196.0, dividendYieldTtm = 0.015),
    )

    private fun fixtureTots3() = CompanyScoringInput(
        ticker = "TOTS3",
        market = Market.BR,
        sector = "Software",
        assetClass = AssetClass.NON_FINANCIAL,
        currency = "BRL",
        periods = listOf(
            annual(2020, revenue = 2_598.0, ebit = 445.0, netIncome = 296.0, ocf = 530.0, capex = -110.0, debt = 1_100.0, cash = 1_450.0, equity = 2_550.0, shares = 578.0, dividends = -120.0, tax = -110.0, pretax = 406.0),
            annual(2021, revenue = 3_212.0, ebit = 590.0, netIncome = 382.0, ocf = 640.0, capex = -140.0, debt = 1_300.0, cash = 2_600.0, equity = 4_200.0, shares = 605.0, dividends = -150.0, tax = -145.0, pretax = 527.0),
            annual(2022, revenue = 4_040.0, ebit = 780.0, netIncome = 515.0, ocf = 810.0, capex = -175.0, debt = 1_450.0, cash = 2_250.0, equity = 4_550.0, shares = 608.0, dividends = -210.0, tax = -195.0, pretax = 710.0),
            annual(2023, revenue = 4_720.0, ebit = 940.0, netIncome = 665.0, ocf = 1_010.0, capex = -210.0, debt = 1_550.0, cash = 2_450.0, equity = 4_920.0, shares = 602.0, dividends = -270.0, tax = -220.0, pretax = 885.0),
            annual(2024, revenue = 5_460.0, ebit = 1_190.0, netIncome = 845.0, ocf = 1_260.0, capex = -240.0, debt = 1_600.0, cash = 2_700.0, equity = 5_350.0, shares = 596.0, dividends = -330.0, tax = -275.0, pretax = 1_120.0),
        ),
        snapshot = MarketSnapshot(price = 32.0, sharesOutstanding = 596.0, dividendYieldTtm = 0.017),
    )

    private fun fixturePetr4() = CompanyScoringInput(
        ticker = "PETR4",
        market = Market.BR,
        sector = "Petróleo, Gás e Biocombustíveis",
        assetClass = AssetClass.CYCLICAL,
        currency = "BRL",
        periods = listOf(
            // 6 years: margins = 0.24, 0.30, 0.32, 0.36, 0.42, 0.48 -> median = (0.32 + 0.36)/2 = 0.34
            annual(2019, revenue = 302_000.0, ebit = 72_480.0, netIncome = 40_100.0, ocf = 102_000.0, capex = -42_000.0, debt = 350_000.0, cash = 33_000.0, equity = 299_000.0, shares = 13_044.0, dividends = -10_000.0, tax = -16_000.0, pretax = 56_100.0),
            annual(2020, revenue = 272_000.0, ebit = 81_600.0, netIncome = 7_100.0, ocf = 148_000.0, capex = -38_000.0, debt = 390_000.0, cash = 64_000.0, equity = 311_000.0, shares = 13_044.0, dividends = -10_300.0, tax = -3_500.0, pretax = 10_600.0),
            annual(2021, revenue = 452_000.0, ebit = 144_640.0, netIncome = 106_600.0, ocf = 203_000.0, capex = -47_000.0, debt = 325_000.0, cash = 62_000.0, equity = 387_000.0, shares = 13_044.0, dividends = -101_000.0, tax = -40_000.0, pretax = 146_600.0),
            annual(2022, revenue = 641_000.0, ebit = 230_760.0, netIncome = 188_300.0, ocf = 253_000.0, capex = -50_000.0, debt = 280_000.0, cash = 55_000.0, equity = 364_000.0, shares = 13_044.0, dividends = -215_000.0, tax = -72_000.0, pretax = 260_300.0),
            annual(2023, revenue = 512_000.0, ebit = 215_040.0, netIncome = 124_600.0, ocf = 215_000.0, capex = -63_000.0, debt = 303_000.0, cash = 86_000.0, equity = 381_000.0, shares = 12_950.0, dividends = -72_000.0, tax = -48_000.0, pretax = 172_600.0),
            annual(2024, revenue = 500_000.0, ebit = 240_000.0, netIncome = 140_000.0, ocf = 210_000.0, capex = -75_000.0, debt = 315_000.0, cash = 75_000.0, equity = 395_000.0, shares = 12_890.0, dividends = -95_000.0, tax = -52_000.0, pretax = 192_000.0),
        ),
        snapshot = MarketSnapshot(price = 38.0, sharesOutstanding = 12_890.0, dividendYieldTtm = 0.14),
    )

    private fun fixtureItub4() = CompanyScoringInput(
        ticker = "ITUB4",
        market = Market.BR,
        sector = "Financeiro",
        industry = "Bancos",
        assetClass = AssetClass.FINANCIAL,
        currency = "BRL",
        periods = listOf(
            annual(2020, revenue = 118_000.0, ebit = null, netIncome = 18_900.0, ocf = null, capex = null, debt = null, cash = null, equity = 136_000.0, shares = 9_780.0, dividends = -5_800.0),
            annual(2021, revenue = 126_000.0, ebit = null, netIncome = 24_900.0, ocf = null, capex = null, debt = null, cash = null, equity = 144_000.0, shares = 9_780.0, dividends = -7_900.0),
            annual(2022, revenue = 142_000.0, ebit = null, netIncome = 30_800.0, ocf = null, capex = null, debt = null, cash = null, equity = 160_000.0, shares = 9_780.0, dividends = -10_400.0),
            annual(2023, revenue = 156_000.0, ebit = null, netIncome = 35_600.0, ocf = null, capex = null, debt = null, cash = null, equity = 179_000.0, shares = 9_780.0, dividends = -17_800.0),
            annual(2024, revenue = 168_000.0, ebit = null, netIncome = 41_400.0, ocf = null, capex = null, debt = null, cash = null, equity = 195_000.0, shares = 9_780.0, dividends = -21_000.0),
        ),
        snapshot = MarketSnapshot(price = 34.0, sharesOutstanding = 9_780.0, dividendYieldTtm = 0.068),
    )

    private fun fixturePssa3() = CompanyScoringInput(
        ticker = "PSSA3",
        market = Market.BR,
        sector = "Previdência e Seguros",
        industry = "Seguradoras",
        assetClass = AssetClass.FINANCIAL,
        currency = "BRL",
        periods = listOf(
            annual(2020, revenue = 19_200.0, ebit = null, netIncome = 1_680.0, ocf = null, capex = null, debt = null, cash = null, equity = 8_700.0, shares = 646.0, dividends = -780.0),
            annual(2021, revenue = 21_600.0, ebit = null, netIncome = 1_540.0, ocf = null, capex = null, debt = null, cash = null, equity = 9_500.0, shares = 646.0, dividends = -720.0),
            annual(2022, revenue = 27_400.0, ebit = null, netIncome = 1_140.0, ocf = null, capex = null, debt = null, cash = null, equity = 10_200.0, shares = 646.0, dividends = -560.0),
            annual(2023, revenue = 31_700.0, ebit = null, netIncome = 2_270.0, ocf = null, capex = null, debt = null, cash = null, equity = 11_600.0, shares = 646.0, dividends = -1_080.0),
            annual(2024, revenue = 36_800.0, ebit = null, netIncome = 2_690.0, ocf = null, capex = null, debt = null, cash = null, equity = 12_900.0, shares = 646.0, dividends = -1_290.0),
        ),
        snapshot = MarketSnapshot(price = 39.0, sharesOutstanding = 646.0, dividendYieldTtm = 0.055),
    )

    private fun fixtureMglu3() = CompanyScoringInput(
        ticker = "MGLU3",
        market = Market.BR,
        sector = "Comércio",
        assetClass = AssetClass.NON_FINANCIAL,
        currency = "BRL",
        periods = listOf(
            annual(2020, revenue = 29_177.0, ebit = 920.0, netIncome = 392.0, ocf = 1_200.0, capex = -600.0, debt = 2_900.0, cash = 2_500.0, equity = 7_300.0, shares = 650.0, dividends = -100.0, tax = -110.0, pretax = 502.0),
            annual(2021, revenue = 35_278.0, ebit = 850.0, netIncome = 104.0, ocf = -1_800.0, capex = -980.0, debt = 6_800.0, cash = 3_900.0, equity = 10_800.0, shares = 675.0, dividends = 0.0, tax = -40.0, pretax = 144.0),
            annual(2022, revenue = 37_308.0, ebit = 1_120.0, netIncome = -499.0, ocf = 420.0, capex = -910.0, debt = 7_200.0, cash = 2_700.0, equity = 10_300.0, shares = 675.0, dividends = 0.0, tax = 120.0, pretax = -619.0),
            annual(2023, revenue = 36_770.0, ebit = 1_190.0, netIncome = -979.0, ocf = 650.0, capex = -720.0, debt = 7_400.0, cash = 3_200.0, equity = 9_600.0, shares = 738.0, dividends = 0.0, tax = 190.0, pretax = -1_169.0),
            annual(2024, revenue = 36_100.0, ebit = 1_450.0, netIncome = 120.0, ocf = 690.0, capex = -640.0, debt = 6_500.0, cash = 3_100.0, equity = 10_900.0, shares = 738.0, dividends = 0.0, tax = -35.0, pretax = 155.0),
        ),
        snapshot = MarketSnapshot(price = 9.5, sharesOutstanding = 738.0, dividendYieldTtm = 0.0),
    )

    private fun fixtureMsft() = CompanyScoringInput(
        ticker = "MSFT",
        market = Market.US,
        sector = "Information Technology",
        assetClass = AssetClass.NON_FINANCIAL,
        currency = "USD",
        periods = listOf(
            // Non-calendar FY ending June 30
            annual(2020, monthDay = "06-30", startMonthDay = "07-01", startYearOffset = -1, filingMonthDay = "07-30", revenue = 143_015.0, ebit = 52_959.0, netIncome = 44_281.0, ocf = 60_675.0, capex = 15_441.0, sbc = 5_289.0, debt = 63_327.0, cash = 136_527.0, equity = 118_304.0, shares = 7_683.0, dividends = 15_137.0, tax = 8_755.0, pretax = 53_036.0, source = "SEC_10K"),
            annual(2021, monthDay = "06-30", startMonthDay = "07-01", startYearOffset = -1, filingMonthDay = "07-29", revenue = 168_088.0, ebit = 69_916.0, netIncome = 61_271.0, ocf = 76_740.0, capex = 20_622.0, sbc = 6_118.0, debt = 58_146.0, cash = 130_334.0, equity = 141_988.0, shares = 7_608.0, dividends = 16_521.0, tax = 9_831.0, pretax = 71_102.0, source = "SEC_10K"),
            annual(2022, monthDay = "06-30", startMonthDay = "07-01", startYearOffset = -1, filingMonthDay = "07-28", revenue = 198_270.0, ebit = 83_383.0, netIncome = 72_738.0, ocf = 89_035.0, capex = 23_886.0, sbc = 7_502.0, debt = 49_781.0, cash = 104_757.0, equity = 166_542.0, shares = 7_540.0, dividends = 18_135.0, tax = 10_978.0, pretax = 83_716.0, source = "SEC_10K"),
            annual(2023, monthDay = "06-30", startMonthDay = "07-01", startYearOffset = -1, filingMonthDay = "07-27", revenue = 211_915.0, ebit = 88_523.0, netIncome = 72_361.0, ocf = 87_582.0, capex = 28_107.0, sbc = 9_611.0, debt = 47_237.0, cash = 111_262.0, equity = 206_223.0, shares = 7_472.0, dividends = 19_800.0, tax = 16_950.0, pretax = 89_311.0, source = "SEC_10K"),
            annual(2024, monthDay = "06-30", startMonthDay = "07-01", startYearOffset = -1, filingMonthDay = "07-30", revenue = 245_100.0, ebit = 109_400.0, netIncome = 88_100.0, ocf = 118_500.0, capex = 44_500.0, sbc = 10_700.0, debt = 44_900.0, cash = 75_500.0, equity = 268_500.0, shares = 7_435.0, dividends = 21_800.0, tax = 19_600.0, pretax = 107_700.0, source = "SEC_10K"),
            // Q1..Q3 FY24 (Q4 FY24 will be synthesized automatically as FY24 - (Q1+Q2+Q3)!)
            RawPeriod("2023-09-30", PeriodType.QUARTERLY, "2023-07-01", "2023-10-25", revenue = 56_500.0, ebit = 26_900.0, netIncome = 22_300.0, operatingCashFlow = 30_600.0, capex = 9_900.0, stockBasedCompensation = 2_500.0, dilutedShares = 7_462.0, dividendsPaid = 5_050.0, taxExpense = 4_800.0, pretaxIncome = 27_100.0, source = "SEC_10Q"),
            RawPeriod("2023-12-31", PeriodType.QUARTERLY, "2023-10-01", "2024-01-30", revenue = 62_000.0, ebit = 27_000.0, netIncome = 21_900.0, operatingCashFlow = 18_900.0, capex = 9_700.0, stockBasedCompensation = 2_800.0, dilutedShares = 7_450.0, dividendsPaid = 5_570.0, taxExpense = 4_700.0, pretaxIncome = 26_600.0, source = "SEC_10Q"),
            RawPeriod("2024-03-31", PeriodType.QUARTERLY, "2024-01-01", "2024-04-25", revenue = 61_900.0, ebit = 27_600.0, netIncome = 21_900.0, operatingCashFlow = 31_900.0, capex = 11_000.0, stockBasedCompensation = 2_600.0, dilutedShares = 7_440.0, dividendsPaid = 5_580.0, taxExpense = 4_900.0, pretaxIncome = 26_800.0, source = "SEC_10Q"),
            // Q1..Q3 FY25
            RawPeriod("2024-09-30", PeriodType.QUARTERLY, "2024-07-01", "2024-10-30", revenue = 65_600.0, ebit = 30_600.0, netIncome = 24_700.0, operatingCashFlow = 34_200.0, capex = 14_900.0, stockBasedCompensation = 2_800.0, dilutedShares = 7_430.0, dividendsPaid = 5_580.0, taxExpense = 5_200.0, pretaxIncome = 29_900.0, source = "SEC_10Q"),
            RawPeriod("2024-12-31", PeriodType.QUARTERLY, "2024-10-01", "2025-01-29", revenue = 69_600.0, ebit = 31_700.0, netIncome = 24_100.0, operatingCashFlow = 22_300.0, capex = 15_800.0, stockBasedCompensation = 3_000.0, dilutedShares = 7_425.0, dividendsPaid = 6_170.0, taxExpense = 5_100.0, pretaxIncome = 29_200.0, source = "SEC_10Q"),
            RawPeriod("2025-03-31", PeriodType.QUARTERLY, "2025-01-01", "2025-04-30", revenue = 70_100.0, ebit = 32_000.0, netIncome = 25_800.0, operatingCashFlow = 32_400.0, capex = 7_400.0, stockBasedCompensation = 3_000.0, totalDebt = 43_000.0, cashAndEquivalents = 79_600.0, shareholdersEquity = 321_900.0, periodEndShares = 7_420.0, dilutedShares = 7_420.0, dividendsPaid = 6_170.0, taxExpense = 5_300.0, pretaxIncome = 31_700.0, source = "SEC_10Q"),
        ),
        snapshot = MarketSnapshot(price = 415.0, sharesOutstanding = 7_420.0, dividendYieldTtm = 0.008),
    )

    private fun fixtureNvdaSplitAdjusted() = CompanyScoringInput(
        ticker = "NVDA",
        market = Market.US,
        sector = "Information Technology",
        assetClass = AssetClass.NON_FINANCIAL,
        currency = "USD",
        periods = listOf(
            // Non-calendar FY ending late January; pre-split shares (10x smaller before 2024-06-10)
            annual(2022, monthDay = "01-30", startMonthDay = "02-01", startYearOffset = -1, filingMonthDay = "03-18", revenue = 26_914.0, ebit = 10_041.0, netIncome = 9_752.0, ocf = 9_108.0, capex = 976.0, sbc = 2_004.0, debt = 10_946.0, cash = 21_208.0, equity = 26_612.0, shares = 2_535.0, dividends = 399.0, tax = 189.0, pretax = 9_941.0, source = "SEC_10K"),
            annual(2023, monthDay = "01-29", startMonthDay = "01-31", startYearOffset = -1, filingMonthDay = "02-24", revenue = 26_974.0, ebit = 4_224.0, netIncome = 4_368.0, ocf = 5_641.0, capex = 1_833.0, sbc = 2_709.0, debt = 10_953.0, cash = 13_296.0, equity = 22_101.0, shares = 2_507.0, dividends = 398.0, tax = -187.0, pretax = 4_181.0, source = "SEC_10K"),
            annual(2024, monthDay = "01-28", startMonthDay = "01-30", startYearOffset = -1, filingMonthDay = "02-21", revenue = 60_922.0, ebit = 32_972.0, netIncome = 29_760.0, ocf = 28_090.0, capex = 1_069.0, sbc = 3_549.0, debt = 9_709.0, cash = 25_984.0, equity = 42_978.0, shares = 2_494.0, dividends = 395.0, tax = 4_058.0, pretax = 33_818.0, source = "SEC_10K"),
            // Post 10:1 split (June 10, 2024): shares ~24,804M
            annual(2025, monthDay = "01-26", startMonthDay = "01-29", startYearOffset = -1, filingMonthDay = "02-26", revenue = 130_497.0, ebit = 81_453.0, netIncome = 72_880.0, ocf = 64_089.0, capex = 3_236.0, sbc = 4_737.0, debt = 8_463.0, cash = 43_210.0, equity = 79_327.0, shares = 24_804.0, dividends = 834.0, tax = 11_146.0, pretax = 84_026.0, source = "SEC_10K"),
        ),
        snapshot = MarketSnapshot(
            price = 125.0,
            sharesOutstanding = 24_804.0,
            dividendYieldTtm = 0.0003,
            splits = listOf(SplitEvent(date = "2024-06-10", factor = 10.0)),
        ),
    )

    private fun fixtureTprLeveredHighRoe() = CompanyScoringInput(
        ticker = "TPR",
        market = Market.US,
        sector = "Consumer Discretionary",
        assetClass = AssetClass.NON_FINANCIAL,
        currency = "USD",
        periods = listOf(
            // Thin equity via buybacks + high debt => ROE ~90%, but real ROIC only ~11% and weak growth
            annual(2020, revenue = 4_961.0, ebit = 680.0, netIncome = 510.0, ocf = 790.0, capex = 210.0, sbc = 80.0, debt = 2_800.0, cash = 1_400.0, equity = 2_400.0, shares = 278.0, dividends = 280.0, tax = 110.0, pretax = 620.0, source = "SEC_10K"),
            annual(2021, revenue = 5_746.0, ebit = 980.0, netIncome = 834.0, ocf = 1_120.0, capex = 115.0, sbc = 90.0, debt = 2_900.0, cash = 2_000.0, equity = 3_250.0, shares = 283.0, dividends = 290.0, tax = 150.0, pretax = 984.0, source = "SEC_10K"),
            annual(2022, revenue = 6_685.0, ebit = 1_175.0, netIncome = 856.0, ocf = 853.0, capex = 160.0, sbc = 85.0, debt = 3_100.0, cash = 950.0, equity = 2_290.0, shares = 266.0, dividends = 265.0, tax = 200.0, pretax = 1_056.0, source = "SEC_10K"),
            annual(2023, revenue = 6_661.0, ebit = 1_170.0, netIncome = 936.0, ocf = 975.0, capex = 190.0, sbc = 82.0, debt = 7_500.0, cash = 740.0, equity = 1_900.0, shares = 240.0, dividends = 285.0, tax = 210.0, pretax = 1_146.0, source = "SEC_10K"),
            annual(2024, revenue = 6_671.0, ebit = 1_120.0, netIncome = 816.0, ocf = 1_020.0, capex = 220.0, sbc = 85.0, debt = 7_800.0, cash = 600.0, equity = 900.0, shares = 232.0, dividends = 320.0, tax = 195.0, pretax = 1_011.0, source = "SEC_10K"),
        ),
        snapshot = MarketSnapshot(price = 46.0, sharesOutstanding = 232.0, dividendYieldTtm = 0.030),
    )

    private fun fixtureCfPeakCyclical() = CompanyScoringInput(
        ticker = "CF",
        market = Market.US,
        sector = "Materials",
        assetClass = AssetClass.CYCLICAL,
        currency = "USD",
        periods = listOf(
            // Normal margins ~18-24%, single-year peak margin 46%
            annual(2019, revenue = 4_590.0, ebit = 964.0, netIncome = 493.0, ocf = 1_505.0, capex = 404.0, sbc = 35.0, debt = 3_960.0, cash = 287.0, equity = 3_010.0, shares = 220.0, dividends = 265.0, tax = 150.0, pretax = 643.0, source = "SEC_10K"),
            annual(2020, revenue = 4_124.0, ebit = 742.0, netIncome = 317.0, ocf = 1_231.0, capex = 309.0, sbc = 32.0, debt = 3_965.0, cash = 683.0, equity = 2_900.0, shares = 215.0, dividends = 258.0, tax = 95.0, pretax = 412.0, source = "SEC_10K"),
            annual(2021, revenue = 6_538.0, ebit = 1_569.0, netIncome = 917.0, ocf = 2_873.0, capex = 514.0, sbc = 38.0, debt = 3_465.0, cash = 1_628.0, equity = 3_320.0, shares = 214.0, dividends = 260.0, tax = 310.0, pretax = 1_227.0, source = "SEC_10K"),
            annual(2022, revenue = 11_186.0, ebit = 5_145.0, netIncome = 3_346.0, ocf = 3_855.0, capex = 453.0, sbc = 42.0, debt = 2_965.0, cash = 2_323.0, equity = 5_210.0, shares = 204.0, dividends = 310.0, tax = 1_100.0, pretax = 4_446.0, source = "SEC_10K"),
        ),
        snapshot = MarketSnapshot(price = 85.0, sharesOutstanding = 204.0, dividendYieldTtm = 0.018),
    )

    private fun fixtureLuluDecelerating() = CompanyScoringInput(
        ticker = "LULU",
        market = Market.US,
        sector = "Consumer Discretionary",
        assetClass = AssetClass.NON_FINANCIAL,
        currency = "USD",
        periods = listOf(
            annual(2020, revenue = 4_402.0, ebit = 820.0, netIncome = 589.0, ocf = 803.0, capex = 229.0, sbc = 50.0, debt = 760.0, cash = 1_150.0, equity = 2_559.0, shares = 131.0, dividends = 0.0, tax = 220.0, pretax = 809.0, source = "SEC_10K"),
            annual(2021, revenue = 6_257.0, ebit = 1_333.0, netIncome = 975.0, ocf = 1_389.0, capex = 395.0, sbc = 68.0, debt = 820.0, cash = 1_260.0, equity = 2_740.0, shares = 130.0, dividends = 0.0, tax = 355.0, pretax = 1_330.0, source = "SEC_10K"),
            annual(2022, revenue = 8_111.0, ebit = 1_328.0, netIncome = 855.0, ocf = 966.0, capex = 639.0, sbc = 78.0, debt = 990.0, cash = 1_155.0, equity = 3_149.0, shares = 128.0, dividends = 0.0, tax = 460.0, pretax = 1_315.0, source = "SEC_10K"),
            annual(2023, revenue = 9_619.0, ebit = 2_133.0, netIncome = 1_550.0, ocf = 2_296.0, capex = 652.0, sbc = 89.0, debt = 1_250.0, cash = 2_244.0, equity = 4_232.0, shares = 127.0, dividends = 0.0, tax = 610.0, pretax = 2_160.0, source = "SEC_10K"),
            // Deceleration: rev -4%, margin drops from 22.2% to 18.5% (-370 bps!)
            annual(2024, revenue = 9_234.0, ebit = 1_708.0, netIncome = 1_260.0, ocf = 1_650.0, capex = 680.0, sbc = 96.0, debt = 1_320.0, cash = 1_900.0, equity = 4_510.0, shares = 125.0, dividends = 0.0, tax = 460.0, pretax = 1_720.0, source = "SEC_10K"),
        ),
        snapshot = MarketSnapshot(price = 280.0, sharesOutstanding = 125.0, dividendYieldTtm = 0.0),
    )

    private fun fixtureJpm() = CompanyScoringInput(
        ticker = "JPM",
        market = Market.US,
        sector = "Financials",
        industry = "Banks",
        assetClass = AssetClass.FINANCIAL,
        currency = "USD",
        periods = listOf(
            annual(2020, revenue = 119_543.0, ebit = null, netIncome = 29_131.0, ocf = null, capex = null, debt = null, cash = null, equity = 279_354.0, shares = 3_082.0, dividends = 11_100.0, source = "SEC_10K"),
            annual(2021, revenue = 121_649.0, ebit = null, netIncome = 48_334.0, ocf = null, capex = null, debt = null, cash = null, equity = 294_127.0, shares = 3_021.0, dividends = 11_700.0, source = "SEC_10K"),
            annual(2022, revenue = 128_695.0, ebit = null, netIncome = 37_676.0, ocf = null, capex = null, debt = null, cash = null, equity = 292_332.0, shares = 2_965.0, dividends = 11_900.0, source = "SEC_10K"),
            annual(2023, revenue = 158_104.0, ebit = null, netIncome = 49_552.0, ocf = null, capex = null, debt = null, cash = null, equity = 327_878.0, shares = 2_938.0, dividends = 12_300.0, source = "SEC_10K"),
            annual(2024, revenue = 177_556.0, ebit = null, netIncome = 58_471.0, ocf = null, capex = null, debt = null, cash = null, equity = 344_758.0, shares = 2_886.0, dividends = 14_100.0, source = "SEC_10K"),
        ),
        snapshot = MarketSnapshot(price = 240.0, sharesOutstanding = 2_886.0, dividendYieldTtm = 0.021),
    )

    private fun fixtureMetaBroken() = CompanyScoringInput(
        ticker = "META_BROKEN",
        market = Market.US,
        sector = "Communication Services",
        assetClass = AssetClass.NON_FINANCIAL,
        currency = "USD",
        periods = listOf(
            // Missing revenue & only 2 annual years => must be QUARANTINED
            annual(2023, revenue = null, ebit = 46_751.0, netIncome = 39_098.0, ocf = 71_116.0, capex = 27_266.0, sbc = 14_027.0, debt = 37_234.0, cash = 65_403.0, equity = 153_168.0, shares = 2_629.0, source = "SEC_10K"),
            annual(2024, revenue = null, ebit = 69_380.0, netIncome = 62_360.0, ocf = 91_328.0, capex = 37_256.0, sbc = 16_690.0, debt = 49_060.0, cash = 77_815.0, equity = 182_637.0, shares = 2_590.0, source = "SEC_10K"),
        ),
        snapshot = MarketSnapshot(price = 590.0, sharesOutstanding = null),
    )
}
