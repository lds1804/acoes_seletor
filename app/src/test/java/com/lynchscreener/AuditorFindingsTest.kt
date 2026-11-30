package com.lynchscreener

import com.lynchscreener.data.remote.parser.CvmStreamParser
import com.lynchscreener.domain.DataQualityGate
import com.lynchscreener.domain.FundamentalMetricsCalculator
import com.lynchscreener.domain.LynchScoringEngine
import com.lynchscreener.domain.TtmReconstructor
import com.lynchscreener.domain.model.AssetClass
import com.lynchscreener.domain.model.AssetClassClassifier
import com.lynchscreener.domain.model.CompanyScoringInput
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.MarketSnapshot
import com.lynchscreener.domain.model.PeriodType
import com.lynchscreener.domain.model.QualityStatus
import com.lynchscreener.domain.model.RawPeriod
import com.lynchscreener.domain.model.SplitEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.pow

/**
 * Independent Hostile Auditor reproduction suite (Kotlin / Android JVM unit tests).
 *
 * Each test asserts the CORRECT accounting / engineering invariant and FAILS against
 * the current production implementation.
 */
class AuditorFindingsTest {

    @Test
    fun finding01_computeRobustGrowth_mustNotMixRawNetIncomeWithEpsWhenEarlySharesAreNull() {
        val periods = (2018..2024).mapIndexed { idx, yr ->
            val ni = 100_000_000.0 * 1.15.pow(idx)
            val sh = if (yr >= 2020) 50_000_000.0 else null
            RawPeriod(
                periodEnd = "$yr-12-31",
                periodType = PeriodType.ANNUAL,
                periodStart = "$yr-01-01",
                filingDate = "${yr + 1}-03-15",
                revenue = ni * 5.0,
                ebit = ni * 1.4,
                netIncome = ni,
                periodEndShares = sh,
                dilutedShares = sh,
            )
        }
        val g = FundamentalMetricsCalculator.computeRobustGrowth(periods, emptyList(), 7)
        assertNotNull(g)
        assertTrue(
            "Expected robustGrowth ~ +0.15, got $g (mixed raw NI and EPS in log regression!)",
            g!! in 0.10..0.20,
        )
    }

    @Test
    fun finding02_dataQualityGate_mustQuarantine1000xMismatchBetweenPeriodEndAndDilutedShares() {
        val periods = (2020..2024).map { yr ->
            RawPeriod(
                periodEnd = "$yr-12-31",
                periodType = PeriodType.ANNUAL,
                periodStart = "$yr-01-01",
                filingDate = "${yr + 1}-02-25",
                revenue = 3_000_000_000.0,
                ebit = 825_000_000.0,
                netIncome = 640_000_000.0,
                operatingCashFlow = 760_000_000.0,
                capex = 140_000_000.0,
                totalDebt = 1_626_000_000.0,
                cashAndEquivalents = 325_000_000.0,
                shareholdersEquity = 1_828_000_000.0,
                periodEndShares = if (yr == 2024) 59_388.0 else 59_500_000.0,
                dilutedShares = 59_552_000.0,
            )
        }
        val input = CompanyScoringInput(
            ticker = "WAT",
            market = Market.US,
            sector = "Health Care",
            assetClass = AssetClass.NON_FINANCIAL,
            periods = periods,
            snapshot = MarketSnapshot(price = 347.73),
        )
        val metrics = FundamentalMetricsCalculator.compute(input, asOfDate = "2025-04-30")
        val gate = DataQualityGate.evaluate(input, metrics)
        assertEquals(
            "1000x mismatch between periodEndShares (59,388) and dilutedShares (59.55M) must quarantine",
            QualityStatus.QUARANTINED,
            gate.status,
        )
    }

    @Test
    fun finding03_ttmReconstructor_mustNotDoubleAdjustSplitOnPostSplitFiling() {
        // WMT FY2024 ended 2024-01-31, 3:1 split on 2024-02-26, 10-K filed 2024-03-15 (already post-split!)
        val periods = listOf(
            RawPeriod("2022-01-31", PeriodType.ANNUAL, "2021-02-01", "2022-03-18", revenue = 5.7e11, ebit = 2.6e10, netIncome = 1.37e10, dilutedShares = 2.805e9),
            RawPeriod("2023-01-31", PeriodType.ANNUAL, "2022-02-01", "2023-03-17", revenue = 6.1e11, ebit = 2.0e10, netIncome = 1.17e10, dilutedShares = 2.734e9),
            RawPeriod("2024-01-31", PeriodType.ANNUAL, "2023-02-01", "2024-03-15", revenue = 6.4e11, ebit = 2.7e10, netIncome = 1.55e10, dilutedShares = 8.108e9),
            RawPeriod("2025-01-31", PeriodType.ANNUAL, "2024-02-01", "2025-03-14", revenue = 6.7e11, ebit = 2.9e10, netIncome = 1.94e10, dilutedShares = 8.081e9),
        )
        val input = CompanyScoringInput(
            ticker = "WMT",
            market = Market.US,
            sector = "Consumer Staples",
            assetClass = AssetClass.NON_FINANCIAL,
            periods = periods,
            snapshot = MarketSnapshot(price = 97.25, splits = listOf(SplitEvent("2024-02-26", 3.0))),
        )
        val metrics = FundamentalMetricsCalculator.compute(input, asOfDate = "2025-04-30")
        val gate = DataQualityGate.evaluate(input, metrics)
        assertNotEquals(
            "WMT must NOT be falsely quarantined due to double-applying split to post-split 10-K",
            QualityStatus.QUARANTINED,
            gate.status,
        )
    }

    @Test
    fun finding04_dataQualityGate_mustQuarantine2to1ReverseSplitAndRecentQuarterlySplit() {
        val revPeriods = (2021..2024).map { yr ->
            val sh = if (yr == 2024) 100_000_000.0 else 200_000_000.0
            RawPeriod("$yr-12-31", PeriodType.ANNUAL, "$yr-01-01", "${yr + 1}-03-01", revenue = 1e9, ebit = 2e8, netIncome = 1.5e8, periodEndShares = sh, dilutedShares = sh)
        }
        val revInput = CompanyScoringInput("REV", Market.US, "Tech", assetClass = AssetClass.NON_FINANCIAL, periods = revPeriods, snapshot = MarketSnapshot(price = 20.0))
        val revGate = DataQualityGate.evaluate(revInput, FundamentalMetricsCalculator.compute(revInput))
        assertEquals("2:1 reverse split (200M->100M) must trigger QUARANTINED", QualityStatus.QUARANTINED, revGate.status)

        val qPeriods = (2021..2024).map { yr ->
            RawPeriod("$yr-12-31", PeriodType.ANNUAL, "$yr-01-01", "${yr + 1}-03-01", revenue = 1e9, ebit = 2e8, netIncome = 1.5e8, periodEndShares = 100e6, dilutedShares = 100e6)
        } + RawPeriod("2025-03-31", PeriodType.QUARTERLY, "2025-01-01", "2025-04-20", revenue = 2.5e8, ebit = 5e7, netIncome = 3.75e7, periodEndShares = 1_000e6, dilutedShares = 1_000e6)
        val qInput = CompanyScoringInput("QSPL", Market.US, "Tech", assetClass = AssetClass.NON_FINANCIAL, periods = qPeriods, snapshot = MarketSnapshot(price = 2.0))
        val qGate = DataQualityGate.evaluate(qInput, FundamentalMetricsCalculator.compute(qInput))
        assertEquals("10:1 unadjusted split in latest quarter must trigger QUARANTINED", QualityStatus.QUARANTINED, qGate.status)
    }

    @Test
    fun finding05_cvmStreamParser_mustNotDoubleCountParentAndChildCapexLines() {
        val csv = buildString {
            appendLine("CNPJ_CIA;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;DT_RECEB;VERSAO;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA")
            appendLine("00.000.000/0001-00;ÚLTIMO;2024-01-01;2024-12-31;2025-03-15;1;MIL;6.01;Caixa Líquido Atividades Operacionais;500000")
            appendLine("00.000.000/0001-00;ÚLTIMO;2024-01-01;2024-12-31;2025-03-15;1;MIL;6.02.01;Aquisição de Imobilizado e Intangível;-100000")
            appendLine("00.000.000/0001-00;ÚLTIMO;2024-01-01;2024-12-31;2025-03-15;1;MIL;6.02.01.01;Aquisição de Imobilizado;-70000")
            appendLine("00.000.000/0001-00;ÚLTIMO;2024-01-01;2024-12-31;2025-03-15;1;MIL;6.02.01.02;Aquisição de Intangível;-30000")
        }
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("dfp_cia_aberta_DFC_MI_con_2024.csv"))
            zos.write(csv.toByteArray(StandardCharsets.ISO_8859_1))
            zos.closeEntry()
        }
        val targets = mapOf("00.000.000/0001-00" to CvmStreamParser.TargetIssuer(listOf("TEST3"), AssetClass.NON_FINANCIAL))
        val parsed = CvmStreamParser.parseStatementZipStream(ByteArrayInputStream(baos.toByteArray()), targets, isItr = false)
        assertEquals(1, parsed.size)
        assertEquals(
            "Parent 6.02.01 (-100M) + children (-70M, -30M) must NOT be double-counted to -200M",
            -100_000_000.0,
            parsed[0].capex ?: 0.0,
            1.0,
        )
    }

    @Test
    fun finding06_ttmReconstructor_priorTtmMustNotOverlap9MonthsWithCurrentTtm() {
        // 1 annual (FY2024) + 5 quarters (2024Q1..2025Q1) -> currentTtm = 2024Q2..2025Q1.
        // Without 8 quarters, priorTtm must be null, NOT FY2024 (which overlaps 9 months!).
        val annual = RawPeriod("2024-12-31", PeriodType.ANNUAL, "2024-01-01", "2025-02-15", revenue = 400.0, ebit = 80.0, netIncome = 60.0)
        val qs = listOf(
            RawPeriod("2024-03-31", PeriodType.QUARTERLY, "2024-01-01", "2024-05-01", revenue = 100.0, ebit = 20.0, netIncome = 15.0),
            RawPeriod("2024-06-30", PeriodType.QUARTERLY, "2024-04-01", "2024-08-01", revenue = 100.0, ebit = 20.0, netIncome = 15.0),
            RawPeriod("2024-09-30", PeriodType.QUARTERLY, "2024-07-01", "2024-11-01", revenue = 100.0, ebit = 20.0, netIncome = 15.0),
            RawPeriod("2024-12-31", PeriodType.QUARTERLY, "2024-10-01", "2025-02-15", revenue = 100.0, ebit = 20.0, netIncome = 15.0),
            RawPeriod("2025-03-31", PeriodType.QUARTERLY, "2025-01-01", "2025-05-01", revenue = 120.0, ebit = 24.0, netIncome = 18.0),
        )
        val series = TtmReconstructor.reconstruct(listOf(annual) + qs)
        val cur = series.currentTtm!!
        val prior = series.priorTtm
        if (prior != null) {
            val gapDays = TtmReconstructor.daysBetween(prior.periodEnd, cur.periodEnd)!!
            assertTrue(
                "priorTtm (${prior.periodEnd}) overlaps 9 months with currentTtm (${cur.periodEnd}); gap=$gapDays days (expected ~365d)",
                gapDays >= 330L,
            )
        }
    }

    @Test
    fun finding07_cvmStreamParser_mustExtractDividendsPaidForFinancialIssuers() {
        val csv = buildString {
            appendLine("CNPJ_CIA;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;DT_RECEB;VERSAO;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA")
            appendLine("60.701.190/0001-04;ÚLTIMO;2024-01-01;2024-12-31;2025-03-01;1;MIL;6.03.05;Dividendos e JCP pagos;-20000000")
        }
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("dfp_cia_aberta_DFC_MI_con_2024.csv"))
            zos.write(csv.toByteArray(StandardCharsets.ISO_8859_1))
            zos.closeEntry()
        }
        val targets = mapOf("60.701.190/0001-04" to CvmStreamParser.TargetIssuer(listOf("ITUB4"), AssetClass.FINANCIAL))
        val parsed = CvmStreamParser.parseStatementZipStream(ByteArrayInputStream(baos.toByteArray()), targets, isItr = false)
        assertTrue(
            "CvmStreamParser skipped DFC completely for FINANCIAL issuers, leaving dividendsPaid=null (breaking payoutCoherence!)",
            parsed.isNotEmpty() && parsed[0].dividendsPaid != null && parsed[0].dividendsPaid!! > 0.0,
        )
    }

    @Test
    fun finding08_engine_1000AssetsBenchmark_mustCompleteUnder20ms() {
        val engine = LynchScoringEngine()
        val inputs = (0 until 1000).map { i ->
            val mkt = if (i % 2 == 0) Market.US else Market.BR
            val ac = AssetClass.entries[i % 3]
            val periods = (2018..2025).map { y ->
                val rev = 1e9 * 1.08.pow(y - 2018)
                RawPeriod(
                    periodEnd = "$y-12-31",
                    periodType = PeriodType.ANNUAL,
                    periodStart = "$y-01-01",
                    filingDate = "${y + 1}-03-15",
                    revenue = rev,
                    ebit = rev * 0.22,
                    netIncome = rev * 0.15,
                    operatingCashFlow = rev * 0.20,
                    capex = -rev * 0.04,
                    stockBasedCompensation = rev * 0.01,
                    totalDebt = rev * 0.4,
                    cashAndEquivalents = rev * 0.25,
                    shareholdersEquity = rev * 0.8,
                    periodEndShares = 1e8,
                    dilutedShares = 1e8,
                    dividendsPaid = rev * 0.03,
                    taxExpense = rev * 0.05,
                    pretaxIncome = rev * 0.20,
                )
            }
            CompanyScoringInput("T$i", mkt, "Tech", assetClass = ac, periods = periods, snapshot = MarketSnapshot(price = 25.0, sharesOutstanding = 1e8))
        }
        // Warmup
        repeat(3) { engine.scoreUniverse(inputs, asOfDate = "2026-04-30") }
        val times = (0 until 5).map {
            val t0 = System.nanoTime()
            engine.scoreUniverse(inputs, asOfDate = "2026-04-30")
            (System.nanoTime() - t0) / 1_000_000.0
        }.sorted()
        val medianMs = times[2]
        assertTrue("Expected 1,000-asset median < 20 ms, got $medianMs ms ($times)", medianMs < 20.0)
    }

    // ---------------------------------------------------------------------
    // Hostile Audit Round 2 — Independent Verification Findings
    // ---------------------------------------------------------------------

    @Test
    fun audit2_01_cvmStreamParser_zeroControllersLineMustNotOverwriteRealConsolidatedNetIncome() {
        val csv = buildString {
            appendLine("CNPJ_CIA;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;DT_RECEB;VERSAO;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA")
            appendLine("43.776.517/0001-80;ÚLTIMO;2024-01-01;2024-12-31;2025-03-20;1;MIL;3.01;Receita de Venda de Bens e/ou Serviços;36145477")
            appendLine("43.776.517/0001-80;ÚLTIMO;2024-01-01;2024-12-31;2025-03-20;1;MIL;3.05;Resultado Antes do Resultado Financeiro e dos Tributos;15510460")
            appendLine("43.776.517/0001-80;ÚLTIMO;2024-01-01;2024-12-31;2025-03-20;1;MIL;3.11;Lucro/Prejuízo Consolidado do Período;9579563")
            appendLine("43.776.517/0001-80;ÚLTIMO;2024-01-01;2024-12-31;2025-03-20;1;MIL;3.11.01;Atribuído a Sócios da Empresa Controladora;0")
        }
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("dfp_cia_aberta_DRE_con_2024.csv"))
            zos.write(csv.toByteArray(StandardCharsets.ISO_8859_1))
            zos.closeEntry()
        }
        val targets = mapOf("43.776.517/0001-80" to CvmStreamParser.TargetIssuer(listOf("SBSP3"), AssetClass.NON_FINANCIAL))
        val parsed = CvmStreamParser.parseStatementZipStream(ByteArrayInputStream(baos.toByteArray()), targets, isItr = false)
        assertEquals(1, parsed.size)
        assertEquals(
            "Zero placeholder in 3.11.01 must NOT overwrite real 3.11 consolidated net income (9.58B) with 0.0",
            9_579_563_000.0,
            parsed[0].netIncome ?: 0.0,
            1.0,
        )
    }

    @Test
    fun audit2_02_dataQualityGate_ancientPreWindowShareJumpMustNotQuarantineClean5YearSeries() {
        // ITUB4 pattern: 2019 EPS glitch (9.78M) followed by 5 clean annuals (2020-2024: ~9.76B)
        val periods = listOf(
            RawPeriod("2018-12-31", PeriodType.ANNUAL, "2018-01-01", "2019-02-19", revenue = 1e11, netIncome = 2.5e10, shareholdersEquity = 1.3e11, periodEndShares = 9.76e9, dilutedShares = 9.76e9),
            RawPeriod("2019-12-31", PeriodType.ANNUAL, "2019-01-01", "2020-02-10", revenue = 1.1e11, netIncome = 2.7e10, shareholdersEquity = 1.4e11, periodEndShares = 9.78e6, dilutedShares = 9.78e6),
            RawPeriod("2020-12-31", PeriodType.ANNUAL, "2020-01-01", "2021-02-25", revenue = 1.1e11, netIncome = 1.9e10, shareholdersEquity = 1.5e11, periodEndShares = 9.76e9, dilutedShares = 9.76e9),
            RawPeriod("2021-12-31", PeriodType.ANNUAL, "2021-01-01", "2022-02-10", revenue = 1.2e11, netIncome = 2.6e10, shareholdersEquity = 1.6e11, periodEndShares = 9.78e9, dilutedShares = 9.78e9),
            RawPeriod("2022-12-31", PeriodType.ANNUAL, "2022-01-01", "2023-02-07", revenue = 1.3e11, netIncome = 3.0e10, shareholdersEquity = 1.7e11, periodEndShares = 9.80e9, dilutedShares = 9.80e9),
            RawPeriod("2023-12-31", PeriodType.ANNUAL, "2023-01-01", "2024-02-05", revenue = 1.4e11, netIncome = 3.5e10, shareholdersEquity = 1.8e11, periodEndShares = 9.80e9, dilutedShares = 9.80e9),
            RawPeriod("2024-12-31", PeriodType.ANNUAL, "2024-01-01", "2025-02-05", revenue = 1.5e11, netIncome = 4.1e10, shareholdersEquity = 1.9e11, periodEndShares = 9.75e9, dilutedShares = 9.75e9),
        )
        val input = CompanyScoringInput(
            ticker = "ITUB4",
            market = Market.BR,
            sector = "Bancos",
            assetClass = AssetClass.FINANCIAL,
            periods = periods,
            snapshot = MarketSnapshot(price = 35.0),
        )
        val gate = DataQualityGate.evaluate(input, FundamentalMetricsCalculator.compute(input, asOfDate = "2025-04-30"))
        assertNotEquals(
            "An ancient 2019 share-count glitch must NOT permanently quarantine 5 clean consecutive annuals (2020-2024)",
            QualityStatus.QUARANTINED,
            gate.status,
        )
    }

    @Test
    fun audit2_03_assetClassClassifier_reitsMustNotBeScoredAsOrdinaryNonFinancials() {
        val ac = AssetClassClassifier.classify(sector = "Real Estate", industry = "REITs")
        assertNotEquals(
            "REITs must not be classified as ordinary NON_FINANCIAL (where EV/EBIT and ROIC distort valuation)",
            AssetClass.NON_FINANCIAL,
            ac,
        )
    }

    @Test
    fun audit2_04_cvmStreamParser_itrQuarterlyRevenueMustNotBreak1000xShareNormalization() {
        // Issuer reports shares in thousands (100_000 -> 100M real shares), annual revenue = 200M (R$ 2/sh -> 2000/ksh),
        // quarterly revenue = 50M (R$ 0.50/sh -> 500/ksh < 1000 threshold!), equity = 40M (400/ksh < 500 threshold!).
        // DFP multiplies by 1000 -> 100M shares; ITR does NOT -> 100k shares (1000x mismatch!).
        val dfpDre = """
            CNPJ_CIA;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;DT_RECEB;VERSAO;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            12.345.678/0001-99;ÚLTIMO;2024-01-01;2024-12-31;2025-03-01;1;MIL;3.01;Receita;200000
            12.345.678/0001-99;ÚLTIMO;2024-01-01;2024-12-31;2025-03-01;1;MIL;3.11;Lucro/Prejuízo Consolidado do Período;20000
        """.trimIndent()
        val itrDre = """
            CNPJ_CIA;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;DT_RECEB;VERSAO;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            12.345.678/0001-99;ÚLTIMO;2025-01-01;2025-03-31;2025-05-01;1;MIL;3.01;Receita;50000
            12.345.678/0001-99;ÚLTIMO;2025-01-01;2025-03-31;2025-05-01;1;MIL;3.11;Lucro/Prejuízo Consolidado do Período;5000
        """.trimIndent()
        val capDfp = "CNPJ_CIA;DT_REFER;QT_ACAO_TOTAL_CAP_INTEGRAL;QT_ACAO_TOTAL_TESOURARIA\n12.345.678/0001-99;2024-12-31;100000;0\n"
        val capItr = "CNPJ_CIA;DT_REFER;QT_ACAO_TOTAL_CAP_INTEGRAL;QT_ACAO_TOTAL_TESOURARIA\n12.345.678/0001-99;2025-03-31;100000;0\n"

        fun makeZip(entries: Map<String, String>): ByteArray {
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { zos ->
                for ((k, v) in entries) {
                    zos.putNextEntry(ZipEntry(k))
                    zos.write(v.toByteArray(StandardCharsets.ISO_8859_1))
                    zos.closeEntry()
                }
            }
            return out.toByteArray()
        }

        val targets = mapOf("12.345.678/0001-99" to CvmStreamParser.TargetIssuer(listOf("DEMO3"), AssetClass.NON_FINANCIAL))
        val dfp = CvmStreamParser.parseStatementZipStream(
            ByteArrayInputStream(makeZip(mapOf("dfp_cia_aberta_DRE_con_2024.csv" to dfpDre, "dfp_cia_aberta_composicao_capital_2024.csv" to capDfp))),
            targets,
            isItr = false,
        ).single()
        val itr = CvmStreamParser.parseStatementZipStream(
            ByteArrayInputStream(makeZip(mapOf("itr_cia_aberta_DRE_con_2025.csv" to itrDre, "itr_cia_aberta_composicao_capital_2025.csv" to capItr))),
            targets,
            isItr = true,
        ).single()

        assertEquals(
            "DFP (${dfp.periodEndShares}) and ITR (${itr.periodEndShares}) must normalize composicao_capital consistently (not 1000x apart!)",
            dfp.periodEndShares!!,
            itr.periodEndShares!!,
            1.0,
        )
    }
}
