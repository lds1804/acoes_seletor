package com.lynchscreener

import com.lynchscreener.data.local.entity.FinancialPeriodEntity
import com.lynchscreener.data.remote.parser.CvmStreamParser
import com.lynchscreener.data.remote.parser.SecEdgarStreamParser
import com.lynchscreener.domain.CrossSectionalScorer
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
import com.lynchscreener.domain.model.QualityFlag
import com.lynchscreener.domain.model.QualityStatus
import com.lynchscreener.domain.model.RawPeriod
import com.lynchscreener.domain.model.SplitEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    // ---------------------------------------------------------------------
    // Hostile Audit Round 3 — Post-76bcaca / Post-d35c29e Findings
    // ---------------------------------------------------------------------

    @Test
    fun audit3_01_cvmStreamParser_itrQ2Q3DecumulatedDfcMustNotBeOverwrittenByIsolatedDreNulls() {
        val dreCsv = """
            CNPJ_CIA;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;DT_RECEB;VERSAO;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-03-31;2024-05-02;1;MIL;3.01;Receita;8033304
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-03-31;2024-05-02;1;MIL;3.11;Lucro/Prejuízo Consolidado do Período;1327964
            84.429.695/0001-11;ÚLTIMO;2024-04-01;2024-06-30;2024-07-31;1;MIL;3.01;Receita;9274426
            84.429.695/0001-11;ÚLTIMO;2024-04-01;2024-06-30;2024-07-31;1;MIL;3.11;Lucro/Prejuízo Consolidado do Período;1441655
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-06-30;2024-07-31;1;MIL;3.01;Receita;17307730
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-06-30;2024-07-31;1;MIL;3.11;Lucro/Prejuízo Consolidado do Período;2769619
            84.429.695/0001-11;ÚLTIMO;2024-07-01;2024-09-30;2024-10-30;1;MIL;3.01;Receita;9856935
            84.429.695/0001-11;ÚLTIMO;2024-07-01;2024-09-30;2024-10-30;1;MIL;3.11;Lucro/Prejuízo Consolidado do Período;1578678
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-09-30;2024-10-30;1;MIL;3.01;Receita;27164665
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-09-30;2024-10-30;1;MIL;3.11;Lucro/Prejuízo Consolidado do Período;4348297
        """.trimIndent()
        val dfcCsv = """
            CNPJ_CIA;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;DT_RECEB;VERSAO;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-03-31;2024-05-02;1;MIL;6.01;Caixa Líquido Atividades Operacionais;1578370
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-03-31;2024-05-02;1;MIL;6.02.02;Aquisição de Imobilizado;-334447
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-06-30;2024-07-31;1;MIL;6.01;Caixa Líquido Atividades Operacionais;3078816
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-06-30;2024-07-31;1;MIL;6.02.02;Aquisição de Imobilizado;-707746
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-09-30;2024-10-30;1;MIL;6.01;Caixa Líquido Atividades Operacionais;4670283
            84.429.695/0001-11;ÚLTIMO;2024-01-01;2024-09-30;2024-10-30;1;MIL;6.02.01;Aquisição de Imobilizado;-1123803
        """.trimIndent()
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((k, v) in mapOf("itr_cia_aberta_DRE_con_2024.csv" to dreCsv, "itr_cia_aberta_DFC_MI_con_2024.csv" to dfcCsv)) {
                zos.putNextEntry(ZipEntry(k))
                zos.write(v.toByteArray(StandardCharsets.ISO_8859_1))
                zos.closeEntry()
            }
        }
        val targets = mapOf("84.429.695/0001-11" to CvmStreamParser.TargetIssuer(listOf("WEGE3"), AssetClass.NON_FINANCIAL))
        val parsed = CvmStreamParser.parseStatementZipStream(
            ByteArrayInputStream(baos.toByteArray()),
            targets,
            isItr = true,
        ).associateBy { it.periodEnd }

        val q2 = parsed["2024-06-30"]!!
        val q3 = parsed["2024-09-30"]!!
        assertNotNull("Q2 isolated DRE must NOT overwrite decumulated YTD DFC OCF with null!", q2.operatingCashFlow)
        assertNotNull("Q3 isolated DRE must NOT overwrite decumulated YTD DFC OCF with null!", q3.operatingCashFlow)
        assertEquals(1_500_446_000.0, q2.operatingCashFlow!!, 1.0)
        assertEquals(1_591_467_000.0, q3.operatingCashFlow!!, 1.0)
    }

    @Test
    fun audit3_02_cvmStreamParser_cbav3ThousandSharesMustNotBypassPerSharePlausibilityCheck() {
        // CBAV3 pattern: composicao_capital reports thousands (651,073), equity = R$3.78B,
        // rev = R$8.17B, and DRE 3.99.01.01 reports EPS per thousand shares (-277.0), making
        // epsAnchor / rawCapitalShares ~ 1.0 and bypassing eqPerShare > 500 check!
        val dreCsv = """
            CNPJ_CIA;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;DT_RECEB;VERSAO;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            61.409.892/0001-73;ÚLTIMO;2024-01-01;2024-12-31;2025-03-10;1;MIL;3.01;Receita;8173649
            61.409.892/0001-73;ÚLTIMO;2024-01-01;2024-12-31;2025-03-10;1;MIL;3.11;Lucro/Prejuízo Consolidado do Período;-180671
            61.409.892/0001-73;ÚLTIMO;2024-01-01;2024-12-31;2025-03-10;1;MIL;3.99.01.01;ON;-277.0
        """.trimIndent()
        val bppCsv = """
            CNPJ_CIA;ORDEM_EXERC;DT_FIM_EXERC;DT_RECEB;VERSAO;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            61.409.892/0001-73;ÚLTIMO;2024-12-31;2025-03-10;1;MIL;2.03;Patrimônio Líquido Consolidado;3784334
        """.trimIndent()
        val capCsv = "CNPJ_CIA;DT_REFER;QT_ACAO_TOTAL_CAP_INTEGRAL;QT_ACAO_TOTAL_TESOURARIA\n61.409.892/0001-73;2024-12-31;651073;0\n"
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((k, v) in mapOf(
                "dfp_cia_aberta_DRE_con_2024.csv" to dreCsv,
                "dfp_cia_aberta_BPP_con_2024.csv" to bppCsv,
                "dfp_cia_aberta_composicao_capital_2024.csv" to capCsv,
            )) {
                zos.putNextEntry(ZipEntry(k))
                zos.write(v.toByteArray(StandardCharsets.ISO_8859_1))
                zos.closeEntry()
            }
        }
        val targets = mapOf("61.409.892/0001-73" to CvmStreamParser.TargetIssuer(listOf("CBAV3"), AssetClass.CYCLICAL))
        val parsed = CvmStreamParser.parseStatementZipStream(ByteArrayInputStream(baos.toByteArray()), targets, isItr = false).single()
        assertTrue(
            "CBAV3 shares must normalize to ~651M (not 651k where equity/sh = BRL 5,812!): got ${parsed.periodEndShares}",
            (parsed.periodEndShares ?: 0.0) > 100_000_000.0,
        )
    }

    @Test
    fun audit3_03_secEdgarStreamParser_mustNotSubtractYtdDilutedSharesOrMixSplitVintages() {
        val json = """
            {
              "entityName": "SYNTH CORP",
              "facts": {
                "us-gaap": {
                  "Revenues": { "units": { "USD": [
                    {"start":"2022-02-01","end":"2023-01-29","val":26974000000,"form":"10-K","filed":"2023-02-24"},
                    {"start":"2024-01-01","end":"2024-03-31","val":1000000000,"form":"10-Q","filed":"2024-05-01"},
                    {"start":"2024-04-01","end":"2024-06-30","val":1100000000,"form":"10-Q","filed":"2024-08-01"}
                  ]}},
                  "NetIncomeLoss": { "units": { "USD": [
                    {"start":"2022-02-01","end":"2023-01-29","val":4368000000,"form":"10-K","filed":"2023-02-24"},
                    {"start":"2024-01-01","end":"2024-03-31","val":200000000,"form":"10-Q","filed":"2024-05-01"},
                    {"start":"2024-04-01","end":"2024-06-30","val":220000000,"form":"10-Q","filed":"2024-08-01"}
                  ]}},
                  "WeightedAverageNumberOfDilutedSharesOutstanding": { "units": { "shares": [
                    {"start":"2022-02-01","end":"2023-01-29","val":2507000000,"form":"10-K","filed":"2023-02-24"},
                    {"start":"2022-02-01","end":"2023-01-29","val":25070000000,"form":"10-K","filed":"2025-02-26"},
                    {"start":"2024-01-01","end":"2024-03-31","val":860000000,"form":"10-Q","filed":"2024-05-01"},
                    {"start":"2024-01-01","end":"2024-06-30","val":861000000,"form":"10-Q","filed":"2024-08-01"}
                  ]}}
                },
                "dei": {
                  "EntityCommonStockSharesOutstanding": { "units": { "shares": [
                    {"end":"2023-01-29","val":2466000000,"form":"10-K","filed":"2023-02-24"}
                  ]}}
                }
              }
            }
        """.trimIndent()
        val parsed = SecEdgarStreamParser.parseStream("NVDA_SYN", json.byteInputStream())
        val fy23 = parsed.periods.single { it.periodType == FinancialPeriodEntity.PeriodType.ANNUAL && it.periodEnd == "2023-01-29" }
        val q2 = parsed.periods.single { it.periodType == FinancialPeriodEntity.PeriodType.QUARTERLY && it.periodEnd == "2024-06-30" }

        val basisRatio = fy23.dilutedShares!! / fy23.periodEndShares!!
        assertTrue(
            "FY2023 must NOT mix pre-split EntityCommonStockSharesOutstanding (${fy23.periodEndShares}) with post-split 2025-filed dilutedShares (${fy23.dilutedShares})!",
            basisRatio < 1.35,
        )
        assertTrue(
            "Q2 WeightedAverageNumberOfDilutedSharesOutstanding must NOT subtract Q1 from 6M YTD (got ${q2.dilutedShares})!",
            (q2.dilutedShares ?: 0.0) > 500_000_000.0,
        )
    }

    @Test
    fun audit3_04_crossSectionalScorerAndQualityGate_reitRationalesAndEquityCheck() {
        val reitPeriods = (2020..2024).map { yr ->
            RawPeriod(
                periodEnd = "$yr-12-31",
                periodType = PeriodType.ANNUAL,
                periodStart = "$yr-01-01",
                filingDate = "${yr + 1}-02-20",
                revenue = 5_000_000_000.0,
                ebit = 1_500_000_000.0,
                netIncome = 900_000_000.0,
                shareholdersEquity = 10_000_000_000.0,
                periodEndShares = 500_000_000.0,
                dilutedShares = 500_000_000.0,
                dividendsPaid = 600_000_000.0,
            )
        }
        val reit = CompanyScoringInput(
            ticker = "SPG_SYN",
            market = Market.US,
            sector = "Real Estate",
            assetClass = AssetClass.REIT,
            periods = reitPeriods,
            snapshot = MarketSnapshot(price = 100.0, dividendYieldTtm = 0.05),
        )
        val eval = CrossSectionalScorer.evaluateUniverse(listOf(reit), asOfDate = "2025-04-30").single()
        val profRationale = eval.components.first { it.key == "profitability" }.rationale
        val qualRationale = eval.components.first { it.key == "quality" }.rationale

        assertFalse("REIT profitability rationale must reflect ROE, not '$profRationale'", profRationale.contains("ROIC"))
        assertFalse("REIT quality rationale must reflect Payout/Volatilidade, not '$qualRationale'", qualRationale.contains("FCF/Lucro"))

        val noEqPeriods = reitPeriods.map { it.copy(shareholdersEquity = null) }
        val noEqReit = reit.copy(ticker = "NOEQ_REIT", periods = noEqPeriods)
        val noEqGate = DataQualityGate.evaluate(noEqReit, FundamentalMetricsCalculator.compute(noEqReit, asOfDate = "2025-04-30"))
        assertTrue(
            "REIT missing equity (P/VP & ROE impossible) must emit MISSING_EQUITY (got ${noEqGate.flags})",
            QualityFlag.MISSING_EQUITY in noEqGate.flags,
        )
    }

    // ---------------------------------------------------------------------
    // Hostile Audit Round 4 - HEAD 0e9a7f4 (post e26cc6e..0e9a7f4)
    // NOTE: written without a local Gradle; reproduced on the same Kotlin bytecode via
    // backtest/engine-cli.jar in backtest/test_auditor_findings.py (audit4_06..08).
    // ---------------------------------------------------------------------

    private fun audit4Annual(
        y: Int,
        ni: Double,
        ocf: Double,
        ebit: Double = 100.0,
        debt: Double = 100.0,
        cash: Double = 10.0,
        equity: Double = 200.0,
    ) = RawPeriod(
        periodEnd = "$y-12-31",
        periodType = PeriodType.ANNUAL,
        periodStart = "$y-01-01",
        filingDate = "${y + 1}-03-15",
        revenue = 1000.0,
        ebit = ebit,
        netIncome = ni,
        operatingCashFlow = ocf,
        capex = -10.0,
        totalDebt = debt,
        cashAndEquivalents = cash,
        shareholdersEquity = equity,
        periodEndShares = 100.0,
        dilutedShares = 100.0,
    )

    private fun audit4Input(ticker: String, periods: List<RawPeriod>, ac: AssetClass) = CompanyScoringInput(
        ticker = ticker,
        market = Market.BR,
        sector = "x",
        assetClass = ac,
        periods = periods,
        snapshot = MarketSnapshot(price = 10.0, sharesOutstanding = 100.0),
    )

    @Test
    fun audit4_01_cvmStreamParser_interestOnLoansMustNotBeCountedAsDividendsPaid() {
        val csv = buildString {
            appendLine("CNPJ_CIA;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;DT_RECEB;VERSAO;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA")
            appendLine("11.111.111/0001-11;ÚLTIMO;2024-01-01;2024-12-31;2025-03-01;1;MIL;6.03.02;Pagamento de Juros sobre Empréstimos e Financiamentos;-500")
        }
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("dfp_cia_aberta_DFC_MI_con_2024.csv"))
            zos.write(csv.toByteArray(StandardCharsets.ISO_8859_1))
            zos.closeEntry()
        }
        val targets = mapOf("11.111.111/0001-11" to CvmStreamParser.TargetIssuer(listOf("TST3"), AssetClass.NON_FINANCIAL))
        val parsed = CvmStreamParser.parseStatementZipStream(ByteArrayInputStream(baos.toByteArray()), targets, isItr = false)
        val div = parsed.firstOrNull()?.dividendsPaid
        assertTrue("Interest on loans (juros sobre empréstimos) was parsed as dividendsPaid=$div", div == null || div == 0.0)
    }

    @Test
    fun audit4_02_cashConversion3y_mustNotBeMaskedByTinyNetIncomeYear() {
        val periods = listOf(
            audit4Annual(2022, ni = 1.0, ocf = 510.0),
            audit4Annual(2023, ni = 100.0, ocf = -190.0),
            audit4Annual(2024, ni = 100.0, ocf = -190.0),
        )
        val m = FundamentalMetricsCalculator.compute(audit4Input("CCMASK", periods, AssetClass.NON_FINANCIAL), asOfDate = "2025-04-30")
        assertTrue(
            "cashConversion3y=${m.cashConversion3y}: cash burned in 2 of 3 years but mean-of-ratios reports a huge conversion",
            m.cashConversion3y != null && m.cashConversion3y!! < 0.40,
        )
    }

    @Test
    fun audit4_03_capitalNegativeOverrideMustNotForceProfitability95OnFinancials() {
        val periods = (2022..2024).map { audit4Annual(it, ni = 5.0, ocf = 6.0, ebit = 100.0, debt = 100.0, cash = 1000.0, equity = 200.0) }
        val ev = CrossSectionalScorer.evaluateUniverse(
            listOf(audit4Input("FINCAP", periods, AssetClass.FINANCIAL)),
            asOfDate = "2025-04-30",
        ).single()
        assertNotEquals("FINANCIAL (ROE 2.5%) forced to profitabilityPercentile 95", 95.0, ev.profitabilityPercentile)
    }

    @Test
    fun audit4_04_oneMissingSbcQuarterMustNotSilentlyDropSbcFromAdjustedFcf() {
        fun q(end: String, start: String, sbc: Double?) = RawPeriod(
            periodEnd = end,
            periodType = PeriodType.QUARTERLY,
            periodStart = start,
            filingDate = "2025-02-01",
            revenue = 250.0,
            ebit = 25.0,
            netIncome = 25.0,
            operatingCashFlow = 100.0,
            capex = -10.0,
            stockBasedCompensation = sbc,
            totalDebt = 1.0,
            cashAndEquivalents = 1.0,
            shareholdersEquity = 100.0,
            periodEndShares = 100.0,
            dilutedShares = 100.0,
        )
        val periods = listOf(
            q("2024-03-31", "2024-01-01", 100.0),
            q("2024-06-30", "2024-04-01", 100.0),
            q("2024-09-30", "2024-07-01", null),
            q("2024-12-31", "2024-10-01", 100.0),
        )
        val m = FundamentalMetricsCalculator.compute(audit4Input("SBCQ", periods, AssetClass.NON_FINANCIAL), asOfDate = "2025-04-30")
        assertTrue(
            "AdjFCF (${m.adjFcf}) equals unadjusted FCF (${m.fcf}) because one SBC quarter is null",
            m.adjFcf == null || m.fcf == null || m.adjFcf!! < m.fcf!!,
        )
    }
}