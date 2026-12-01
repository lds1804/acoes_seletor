package com.lynchscreener

import com.lynchscreener.data.local.entity.FinancialPeriodEntity
import com.lynchscreener.data.remote.parser.CvmStreamParser
import com.lynchscreener.data.remote.parser.CvmStreamParser.TargetIssuer
import com.lynchscreener.domain.model.AssetClass
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Streaming ZIP tests for [CvmStreamParser]:
 *  - FCA mapping of Ações + Units (`11`) + 4-letter root fallback + BDR exclusion (`AURA33`)
 *  - DFP scale (`MIL` vs `UNIDADE`), `ORDEM_EXERC == "ÚLTIMO"`, `CON` with `IND` fallback,
 *    DFC_MI/DFC_MD CapEx & Dividends, `composicao_capital`, CVM negative tax sign normalization,
 *    and `FINANCIAL` (banks/insurers) debt/cash isolation
 *  - ITR YTD de-cumulation across non-calendar fiscal years
 */
class CvmStreamParserTest {

    @Test
    fun `FCA streaming maps Acoes and Units with root fallback and excludes BDRs`() {
        val fcaCsv = """
            CNPJ_Companhia;CD_CVM;Valor_Mobiliario;Codigo_Negociacao
            30.306.294/0001-45;022616;Units;BPAC11
            07.859.971/0001-30;020257;Certificado de Depósito de Ações;TAEE11
            90.400.888/0001-42;020532;Ações Ordinárias;SANB3
            84.429.695/0001-11;005410;Ações Ordinárias;WEGE3
            00.000.000/0001-99;099999;BDR Patrocinado Nível III;AURA33
        """.trimIndent()

        val zip = zipOf("fca_cia_aberta_valor_mobiliario_2025.csv" to fcaCsv)
        val mapping = CvmStreamParser.parseFcaZipStream(ByteArrayInputStream(zip))

        assertEquals("30.306.294/0001-45", mapping.resolve("BPAC11")?.cnpj)
        assertEquals("07.859.971/0001-30", mapping.resolve("TAEE11")?.cnpj)
        // SANB11 resolves via 4-letter root fallback to SANB3's CNPJ!
        assertEquals("90.400.888/0001-42", mapping.resolve("SANB11")?.cnpj)
        assertEquals("84.429.695/0001-11", mapping.resolve("WEGE3")?.cnpj)
        // BDRs MUST be excluded!
        assertNull(mapping.resolve("AURA33"))
        assertFalse(CvmStreamParser.isDomesticB3EquityTicker("AURA33"))
        assertTrue(CvmStreamParser.isDomesticB3EquityTicker("BPAC11"))
    }

    @Test
    fun `DFP ZipInputStream parses MIL vs UNIDADE, CON over IND, DFC, composicao_capital and normalizes CVM 3_08 tax sign`() {
        val wegeCnpj = "84.429.695/0001-11"
        val indOnlyCnpj = "11.111.111/0001-11"
        val bankCnpj = "60.872.504/0001-23"

        val dreCon = """
            CNPJ_CIA;DT_REFER;VERSAO;DT_RECEB;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $wegeCnpj;2024-12-31;1;2025-02-26;PENÚLTIMO;2023-01-01;2023-12-31;MIL;3.01;Receita de Venda de Bens e/ou Serviços;32504000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.01;Receita de Venda de Bens e/ou Serviços;37980000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.05;Resultado Antes do Resultado Financeiro e dos Tributos;8300000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.07;Resultado Antes dos Tributos sobre o Lucro;7850000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.08;Imposto de Renda e Contribuição Social sobre o Lucro;-1810000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.11;Lucro/Prejuízo Consolidado do Período;6190000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.11.01;Atribuído a Sócios da Empresa Controladora;6040000
            $bankCnpj;2024-12-31;1;2025-02-10;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.01;Receitas da Intermediação Financeira;168000000
            $bankCnpj;2024-12-31;1;2025-02-10;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.09;Lucro/Prejuízo Consolidado do Período;42000000
            $bankCnpj;2024-12-31;1;2025-02-10;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.09.01;Atribuído a Sócios da Empresa Controladora;41400000
        """.trimIndent()

        // Individual-only issuer in UNIDADE scale (no MIL multiplier!)
        val dreInd = """
            CNPJ_CIA;DT_REFER;VERSAO;DT_RECEB;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.01;Receita;999
            $indOnlyCnpj;2024-12-31;1;2025-03-01;ÚLTIMO;2024-01-01;2024-12-31;UNIDADE;3.01;Receita;500000000
            $indOnlyCnpj;2024-12-31;1;2025-03-01;ÚLTIMO;2024-01-01;2024-12-31;UNIDADE;3.11;Lucro/Prejuízo do Período;80000000
        """.trimIndent()

        val bpaCon = """
            CNPJ_CIA;DT_REFER;VERSAO;DT_RECEB;ORDEM_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-12-31;MIL;1.01.01;Caixa e Equivalentes de Caixa;4800000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-12-31;MIL;1.01.02;Aplicações Financeiras;2000000
            $bankCnpj;2024-12-31;1;2025-02-10;ÚLTIMO;2024-12-31;MIL;1.01.01;Caixa;999999999
        """.trimIndent()

        val bppCon = """
            CNPJ_CIA;DT_REFER;VERSAO;DT_RECEB;ORDEM_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-12-31;MIL;2.01.04;Empréstimos e Financiamentos;1200000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-12-31;MIL;2.02.01;Empréstimos e Financiamentos;2200000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-12-31;MIL;2.03;Patrimônio Líquido Consolidado;19800000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-12-31;MIL;2.03.09;Participação dos Acionistas Não Controladores;300000
            $bankCnpj;2024-12-31;1;2025-02-10;ÚLTIMO;2024-12-31;MIL;2.01.04;Passivo Bancario;500000000
            $bankCnpj;2024-12-31;1;2025-02-10;ÚLTIMO;2024-12-31;MIL;2.07;Patrimônio Líquido Consolidado;200000000
            $bankCnpj;2024-12-31;1;2025-02-10;ÚLTIMO;2024-12-31;MIL;2.07.09;Participação dos Acionistas Não Controladores;5000000
        """.trimIndent()

        val dfcMiCon = """
            CNPJ_CIA;DT_REFER;VERSAO;DT_RECEB;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-01-01;2024-12-31;MIL;6.01;Caixa Líquido Atividades Operacionais;6900000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-01-01;2024-12-31;MIL;6.02.01;Aquisição de Imobilizado;-1500000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-01-01;2024-12-31;MIL;6.02.02;Aquisição de Intangível;-200000
            $wegeCnpj;2024-12-31;1;2025-02-26;ÚLTIMO;2024-01-01;2024-12-31;MIL;6.03.05;Dividendos e Juros sobre Capital Próprio Pagos;-2980000
        """.trimIndent()

        val capitalCsv = """
            CNPJ_CIA;DT_REFER;QT_ACAO_TOTAL_CAP_INTEGRAL;QT_ACAO_TOTAL_TESOURARIA
            $wegeCnpj;2024-12-31;4197317998;1317998
        """.trimIndent()

        val zip = zipOf(
            "dfp_cia_aberta_DRE_con_2024.csv" to dreCon,
            "dfp_cia_aberta_DRE_ind_2024.csv" to dreInd,
            "dfp_cia_aberta_BPA_con_2024.csv" to bpaCon,
            "dfp_cia_aberta_BPP_con_2024.csv" to bppCon,
            "dfp_cia_aberta_DFC_MI_con_2024.csv" to dfcMiCon,
            "dfp_cia_aberta_composicao_capital_2024.csv" to capitalCsv,
        )

        val targets = mapOf(
            wegeCnpj to TargetIssuer(listOf("WEGE3"), AssetClass.NON_FINANCIAL),
            indOnlyCnpj to TargetIssuer(listOf("INDX3"), AssetClass.NON_FINANCIAL),
            bankCnpj to TargetIssuer(listOf("ITUB4"), AssetClass.FINANCIAL),
        )

        val periods = CvmStreamParser.parseStatementZipStream(ByteArrayInputStream(zip), targets, isItr = false)
            .associateBy { it.ticker }

        // WEGE3: CON wins over IND, MIL × 1000, PENÚLTIMO ignored, controllers equity = 19.8B - 0.3B = 19.5B
        val wege = periods.getValue("WEGE3")
        assertEquals("CON", wege.accountingBasis)
        assertEquals(37_980_000_000.0, wege.revenue!!, 1.0)
        assertEquals(8_300_000_000.0, wege.ebit!!, 1.0)
        assertEquals(6_040_000_000.0, wege.netIncome!!, 1.0)
        // CVM DRE 3.08 (-1.81B) MUST be negated to +1.81B (positive = tax expense)
        assertEquals(1_810_000_000.0, wege.taxExpense!!, 1.0)
        assertEquals(6_800_000_000.0, wege.cashAndEquivalents!!, 1.0)
        assertEquals(3_400_000_000.0, wege.totalDebt!!, 1.0)
        assertEquals(19_500_000_000.0, wege.shareholdersEquity!!, 1.0)
        assertEquals(300_000_000.0, wege.minorityInterest!!, 1.0)
        assertEquals(6_900_000_000.0, wege.operatingCashFlow!!, 1.0)
        assertEquals(-1_700_000_000.0, wege.capex!!, 1.0)
        assertEquals(2_980_000_000.0, wege.dividendsPaid!!, 1.0)
        assertEquals(4_196_000_000.0, wege.periodEndShares!!, 1.0)

        // INDX3: falls back cleanly to IND and UNIDADE (×1)
        val ind = periods.getValue("INDX3")
        assertEquals("IND", ind.accountingBasis)
        assertEquals(500_000_000.0, ind.revenue!!, 1.0)
        assertEquals(80_000_000.0, ind.netIncome!!, 1.0)
        assertNull("Sem DFC -> OCF deve ser null, nunca 0", ind.operatingCashFlow)

        // ITUB4 (FINANCIAL): bank 3.09.01 resolved, equity 200B - 5B = 195B, corporate debt/cash MUST stay null!
        val itub = periods.getValue("ITUB4")
        assertEquals(41_400_000_000.0, itub.netIncome!!, 1.0)
        assertEquals(195_000_000_000.0, itub.shareholdersEquity!!, 1.0)
        assertNull("Banco não deve mapear passivo operacional como dívida corporativa", itub.totalDebt)
        assertNull("Banco não deve mapear caixa operacional como caixa livre corporativo", itub.cashAndEquivalents)
    }

    @Test
    fun `ITR streaming decumulates YTD DFC and DRE for non-calendar fiscal year`() {
        val raizCnpj = "33.453.598/0001-23"
        // Non-calendar crop year starting 2024-04-01: Q1 ends 2024-06-30, Q2 ends 2024-09-30 (YTD 6M)
        val dreCon = """
            CNPJ_CIA;DT_REFER;VERSAO;DT_RECEB;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $raizCnpj;2024-06-30;1;2024-08-14;ÚLTIMO;2024-04-01;2024-06-30;MIL;3.01;Receita;50000
            $raizCnpj;2024-06-30;1;2024-08-14;ÚLTIMO;2024-04-01;2024-06-30;MIL;3.11;Lucro/Prejuízo Consolidado do Período;1000
            $raizCnpj;2024-09-30;1;2024-11-14;ÚLTIMO;2024-04-01;2024-09-30;MIL;3.01;Receita;112000
            $raizCnpj;2024-09-30;1;2024-11-14;ÚLTIMO;2024-04-01;2024-09-30;MIL;3.11;Lucro/Prejuízo Consolidado do Período;2400
        """.trimIndent()
        val dfcCon = """
            CNPJ_CIA;DT_REFER;VERSAO;DT_RECEB;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $raizCnpj;2024-06-30;1;2024-08-14;ÚLTIMO;2024-04-01;2024-06-30;MIL;6.01;FCO;3000
            $raizCnpj;2024-06-30;1;2024-08-14;ÚLTIMO;2024-04-01;2024-06-30;MIL;6.02.01;Aquisição de Imobilizado;-1200
            $raizCnpj;2024-09-30;1;2024-11-14;ÚLTIMO;2024-04-01;2024-09-30;MIL;6.01;FCO;7500
            $raizCnpj;2024-09-30;1;2024-11-14;ÚLTIMO;2024-04-01;2024-09-30;MIL;6.02.01;Aquisição de Imobilizado;-2700
        """.trimIndent()

        val zip = zipOf(
            "itr_cia_aberta_DRE_con_2024.csv" to dreCon,
            "itr_cia_aberta_DFC_MI_con_2024.csv" to dfcCon,
        )
        val targets = mapOf(raizCnpj to TargetIssuer(listOf("RAIZ4"), AssetClass.CYCLICAL))
        val quarters = CvmStreamParser.parseStatementZipStream(ByteArrayInputStream(zip), targets, isItr = true)
            .associateBy { it.periodEnd }

        val q2 = quarters["2024-09-30"]
        assertNotNull(q2)
        assertEquals(FinancialPeriodEntity.PeriodType.QUARTERLY, q2!!.periodType)
        // Q2 isolated = 6M - Q1: Rev = 112M - 50M = 62M; NI = 2.4M - 1.0M = 1.4M; OCF = 7.5M - 3.0M = 4.5M; CapEx = -2.7M - (-1.2M) = -1.5M
        assertEquals(62_000_000.0, q2.revenue!!, 1.0)
        assertEquals(1_400_000.0, q2.netIncome!!, 1.0)
        assertEquals(4_500_000.0, q2.operatingCashFlow!!, 1.0)
        assertEquals(-1_500_000.0, q2.capex!!, 1.0)
    }

    @Test
    fun `DFP header CSV populates real DT_RECEB filingDate instead of periodEnd`() {
        val cnpj = "84.429.695/0001-11"
        val headerCsv = """
            CNPJ_CIA;DT_REFER;VERSAO;DENOM_CIA;CD_CVM;CATEG_DOC;ID_DOC;DT_RECEB;LINK_DOC
            $cnpj;2024-12-31;1;WEG S.A.;005410;DFP;12345;2025-02-26;https://example.com
        """.trimIndent()
        val dreCon = """
            CNPJ_CIA;DT_REFER;VERSAO;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $cnpj;2024-12-31;1;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.01;Receita;38000000
            $cnpj;2024-12-31;1;ÚLTIMO;2024-01-01;2024-12-31;MIL;3.11;Lucro/Prejuízo Consolidado do Período;6000000
        """.trimIndent()
        val zip = zipOf(
            "dfp_cia_aberta_2024.csv" to headerCsv,
            "dfp_cia_aberta_DRE_con_2024.csv" to dreCon,
        )
        val targets = mapOf(cnpj to TargetIssuer(listOf("WEGE3"), AssetClass.NON_FINANCIAL))
        val parsed = CvmStreamParser.parseStatementZipStream(ByteArrayInputStream(zip), targets, isItr = false)
        assertEquals(1, parsed.size)
        assertEquals("2025-02-26", parsed.single().filingDate)
        assertEquals("1", parsed.single().filingVersion)
    }

    @Test
    fun `ITR cross-year carryover decumulates non-December FY across annual ZIPs`() {
        val cnpj = "00.000.000/0001-99"
        // Fiscal year Jul 1 2024 -> Jun 30 2025:
        // Q2 (6M YTD ending 2024-12-31) lives in itr_2024.zip; Q3 (9M YTD ending 2025-03-31) lives in itr_2025.zip.
        val dre2024 = """
            CNPJ_CIA;DT_REFER;VERSAO;DT_RECEB;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $cnpj;2024-12-31;1;2025-02-12;ÚLTIMO;2024-07-01;2024-12-31;MIL;3.01;Receita;200000
            $cnpj;2024-12-31;1;2025-02-12;ÚLTIMO;2024-07-01;2024-12-31;MIL;3.11;Lucro/Prejuízo Consolidado do Período;20000
        """.trimIndent()
        val dfc2024 = """
            CNPJ_CIA;DT_REFER;VERSAO;DT_RECEB;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $cnpj;2024-12-31;1;2025-02-12;ÚLTIMO;2024-07-01;2024-12-31;MIL;6.01;FCO;30000
            $cnpj;2024-12-31;1;2025-02-12;ÚLTIMO;2024-07-01;2024-12-31;MIL;6.02.01;Aquisição de Imobilizado;-5000
        """.trimIndent()
        val dre2025 = """
            CNPJ_CIA;DT_REFER;VERSAO;DT_RECEB;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $cnpj;2025-03-31;1;2025-05-14;ÚLTIMO;2024-07-01;2025-03-31;MIL;3.01;Receita;330000
            $cnpj;2025-03-31;1;2025-05-14;ÚLTIMO;2024-07-01;2025-03-31;MIL;3.11;Lucro/Prejuízo Consolidado do Período;35000
        """.trimIndent()
        val dfc2025 = """
            CNPJ_CIA;DT_REFER;VERSAO;DT_RECEB;ORDEM_EXERC;DT_INI_EXERC;DT_FIM_EXERC;ESCALA_MOEDA;CD_CONTA;DS_CONTA;VL_CONTA
            $cnpj;2025-03-31;1;2025-05-14;ÚLTIMO;2024-07-01;2025-03-31;MIL;6.01;FCO;48000
            $cnpj;2025-03-31;1;2025-05-14;ÚLTIMO;2024-07-01;2025-03-31;MIL;6.02.01;Aquisição de Imobilizado;-8000
        """.trimIndent()

        val targets = mapOf(cnpj to TargetIssuer(listOf("AGRO3"), AssetClass.CYCLICAL))
        val carryover = HashMap<String, CvmStreamParser.YtdCarryoverEntry>()
        CvmStreamParser.parseStatementZipStream(
            ByteArrayInputStream(zipOf("itr_cia_aberta_DRE_con_2024.csv" to dre2024, "itr_cia_aberta_DFC_MI_con_2024.csv" to dfc2024)),
            targets,
            isItr = true,
            ytdCarryover = carryover,
        )
        val q2025 = CvmStreamParser.parseStatementZipStream(
            ByteArrayInputStream(zipOf("itr_cia_aberta_DRE_con_2025.csv" to dre2025, "itr_cia_aberta_DFC_MI_con_2025.csv" to dfc2025)),
            targets,
            isItr = true,
            ytdCarryover = carryover,
        ).associateBy { it.periodEnd }

        val q3 = q2025["2025-03-31"]
        assertNotNull("Q3 2025-03-31 deve ser decumulado usando carryover 6M de 2024-12-31", q3)
        assertEquals(130_000_000.0, q3!!.revenue!!, 1.0)
        assertEquals(15_000_000.0, q3.netIncome!!, 1.0)
        assertEquals(18_000_000.0, q3.operatingCashFlow!!, 1.0)
        assertEquals(-3_000_000.0, q3.capex!!, 1.0)
    }

    private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(StandardCharsets.ISO_8859_1))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
