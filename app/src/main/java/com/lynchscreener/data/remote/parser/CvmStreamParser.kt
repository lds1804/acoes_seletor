package com.lynchscreener.data.remote.parser

import com.lynchscreener.data.local.entity.FinancialPeriodEntity
import com.lynchscreener.domain.TtmReconstructor
import com.lynchscreener.domain.model.AssetClass
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlinx.serialization.Serializable

/**
 * Zero-OOM streaming parser for CVM Dados Abertos ZIP archives (FCA, DFP, ITR).
 *
 * Reads directly from [ZipInputStream] + [BufferedReader] line by line without
 * extracting archives to disk or loading CSV files into memory.
 *
 * Key accounting safeguards:
 *  - Filters `ORDEM_EXERC == "ÚLTIMO"` and normalizes `ESCALA_MOEDA` (`MIL` × 1000 vs `UNIDADE` × 1).
 *  - Prioritizes consolidated (`con`) statements with automatic fallback to individual (`ind`).
 *  - Handles `DFC_MI` (indirect method) and `DFC_MD` (direct method) plus `composicao_capital`
 *    (official share count ex-treasury).
 *  - Separates `FINANCIAL` (banks COSIF/CPC & insurers SUSEP) from `NON_FINANCIAL`/`CYCLICAL`.
 *  - Normalizes CVM DRE `3.08` IR/CSLL sign so positive = tax expense, negative = tax benefit.
 *  - Maps both `"Ações"` AND `"Units"` / `"Certificado de Depósito de Ações"` in FCA while
 *    excluding BDRs (`32/33/34/35/39`).
 *  - ZERO silent `0.0` defaults: unreported lines remain `null`.
 */
object CvmStreamParser {

    data class FcaIssuer(
        val ticker: String,
        val cnpj: String,
        val cvmCode: String?,
    )

    data class TargetIssuer(
        val tickers: List<String>,
        val assetClass: AssetClass,
    )

    data class FcaMapping(
        val byTicker: Map<String, FcaIssuer>,
        /** 4-letter root fallback (e.g. `BPAC` -> CNPJ) for Units whose FCA only lists ON/PN. */
        val byRoot: Map<String, FcaIssuer>,
    ) {
        fun resolve(ticker: String): FcaIssuer? {
            val clean = ticker.trim().uppercase()
            byTicker[clean]?.let { return it }
            if (clean.length >= 5) {
                val root = clean.substring(0, 4)
                byRoot[root]?.let { return it.copy(ticker = clean) }
            }
            return null
        }
    }

    /** True for B3 domestic equities and Units (`3`, `4`, `5`, `6`, `11`); false for BDRs (`32`..`39`). */
    fun isDomesticB3EquityTicker(ticker: String): Boolean {
        val t = ticker.trim().uppercase()
        if (t.length !in 5..6) return false
        for (i in 0 until 4) {
            if (t[i] !in 'A'..'Z') return false
        }
        val suffix = t.substring(4)
        return suffix == "3" || suffix == "4" || suffix == "5" || suffix == "6" || suffix == "11"
    }

    // -----------------------------------------------------------------
    // 1. FCA ZIP streaming parser (Ticker -> CNPJ + CD_CVM, including Units!)
    // -----------------------------------------------------------------

    fun parseFcaZipStream(inputStream: InputStream): FcaMapping {
        val byTicker = HashMap<String, FcaIssuer>(512)
        val byRoot = HashMap<String, FcaIssuer>(512)

        ZipInputStream(inputStream).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name.lowercase()
                if (!entry.isDirectory && name.contains("valor_mobiliario") && name.endsWith(".csv")) {
                    val reader = BufferedReader(InputStreamReader(zis, StandardCharsets.ISO_8859_1), 16 * 1024)
                    val headerLine = reader.readLine()
                    if (headerLine != null) {
                        val cols = parseHeader(headerLine)
                        val iCnpj = cols["cnpj_companhia"] ?: cols["cnpj_cia"] ?: -1
                        val iCvm = cols["cd_cvm"] ?: -1
                        val iTicker = cols["codigo_negociacao"] ?: -1
                        val iType = cols["valor_mobiliario"] ?: -1

                        if (iCnpj >= 0 && iTicker >= 0 && iType >= 0) {
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isBlank()) continue
                                val cells = splitSemicolon(line)
                                val assetType = cells.getOrNull(iType)?.trim().orEmpty()
                                val isEquityOrUnit = assetType.contains("Ações", ignoreCase = true) ||
                                    assetType.contains("Acoes", ignoreCase = true) ||
                                    assetType.contains("Unit", ignoreCase = true) ||
                                    (assetType.contains("Certificado de Depósito", ignoreCase = true) &&
                                        !assetType.contains("BDR", ignoreCase = true) &&
                                        !assetType.contains("Estrangeir", ignoreCase = true))
                                if (!isEquityOrUnit) continue

                                val ticker = cells.getOrNull(iTicker)?.trim()?.uppercase().orEmpty()
                                val cnpj = cells.getOrNull(iCnpj)?.trim().orEmpty()
                                if (cnpj.isBlank() || !isDomesticB3EquityTicker(ticker)) continue
                                val cvmCode = if (iCvm >= 0) cells.getOrNull(iCvm)?.trim()?.takeIf { it.isNotBlank() } else null

                                val issuer = FcaIssuer(ticker = ticker, cnpj = cnpj, cvmCode = cvmCode)
                                byTicker[ticker] = issuer
                                byRoot.putIfAbsent(ticker.substring(0, 4), issuer)
                            }
                        }
                    }
                }
                zis.closeEntry()
            }
        }
        return FcaMapping(byTicker = byTicker, byRoot = byRoot)
    }

    // -----------------------------------------------------------------
    // 2. DFP / ITR ZIP streaming parser (DRE + BPA + BPP + DFC_MI/MD + composicao_capital)
    // -----------------------------------------------------------------

    private enum class StatementKind { HEADER, DRE, BPA, BPP, DFC, CAPITAL }

    private val HEADER_CSV_REGEX = Regex("(?:^|.*/)?(?:dfp|itr)_cia_aberta_\\d{4}\\.csv$")

    /**
     * Lightweight YTD snapshot carried across consecutive annual ITR ZIPs so non-December
     * fiscal years (e.g. FY Jul–Jun or Apr–Mar) de-cumulate cleanly across calendar-year boundaries.
     */
    @Serializable
    data class YtdCarryoverEntry(
        val cnpj: String,
        val basis: String,
        val periodStart: String,
        val periodEnd: String,
        val filingDate: String,
        val filingVersion: String?,
        val revenue: Double?,
        val ebit: Double?,
        val pretaxIncome: Double?,
        val taxExpense: Double?,
        val netIncome: Double?,
        val operatingCashFlow: Double?,
        val capex: Double?,
        val dividends: Double?,
    )

    private data class PeriodKey(
        val cnpj: String,
        val periodEnd: String,
        val periodStart: String?,
        val basis: String, // "CON" or "IND"
    )

    private class PeriodAccumulator(
        val cnpj: String,
        val periodEnd: String,
        val periodStart: String?,
        val basis: String,
    ) {
        var filingDate: String = ""
        var filingVersion: String? = null
        var revenue: Double? = null
        var ebit: Double? = null
        var pretaxIncome: Double? = null
        var taxExpense: Double? = null

        // Net income resolution (controllers child preferred over consolidated bottom line)
        var bottomNetIncome: Double? = null
        var bottomNetIncomeCode: String? = null
        var controllersNetIncome: Double? = null
        var controllersNetIncomeCode: String? = null

        // Balance sheet (BPA / BPP)
        var cash10101: Double? = null
        var cash10102: Double? = null
        var debtSt20104: Double? = null
        var debtLt20201: Double? = null
        var totalEquity203: Double? = null
        var minorityEquity20309: Double? = null
        var controllersEquityDirect: Double? = null

        // Cash flow (DFC_MI / DFC_MD) — keyed by CD_CONTA to prevent parent+child double counting
        var operatingCashFlow: Double? = null
        val capexByCode = HashMap<String, Double>(4)
        val dividendsByCode = HashMap<String, Double>(4)
        // Per-share EPS from DRE 3.99 (unscaled R$/share) for pre-2020 share-count fallback
        var dreEps: Double? = null
        var dreEpsPriority: Int = Int.MAX_VALUE

        fun recordEps(code: String, rawPerShare: Double) {
            if (rawPerShare == 0.0 || !rawPerShare.isFinite()) return
            val pri = when (code) {
                "3.99.02.01" -> 1
                "3.99.01.01" -> 2
                else -> if (code.startsWith("3.99.02.")) 3 else if (code.startsWith("3.99.01.")) 4 else 9
            }
            if (pri < dreEpsPriority) {
                dreEps = rawPerShare
                dreEpsPriority = pri
            }
        }

        fun resolvedCapex(): Double? = sumTopLevelAccounts(capexByCode)

        fun resolvedDividends(): Double? = sumTopLevelAccounts(dividendsByCode)

        fun updateFilingMeta(date: String, version: String?) {
            if (date.isNotBlank() && date >= filingDate) {
                filingDate = date
                if (!version.isNullOrBlank()) filingVersion = version
            }
        }

        fun resolvedNetIncome(): Double? {
            val ctrl = controllersNetIncome
            val ctrlCode = controllersNetIncomeCode
            val bot = bottomNetIncome
            val botCode = bottomNetIncomeCode
            val isChild = ctrl != null && ctrlCode != null && botCode != null &&
                ctrlCode.substringBeforeLast('.') == botCode
            return when {
                isChild && (ctrl != 0.0 || bot == 0.0) -> ctrl
                ctrl != null && bot == null -> ctrl
                else -> bot
            }
        }

        fun resolvedEquity(): Double? = when {
            controllersEquityDirect != null -> controllersEquityDirect
            totalEquity203 != null && minorityEquity20309 != null -> totalEquity203!! - minorityEquity20309!!
            else -> totalEquity203
        }

        fun resolvedCash(): Double? = when {
            cash10101 != null || cash10102 != null -> (cash10101 ?: 0.0) + (cash10102 ?: 0.0)
            else -> null
        }

        fun resolvedDebt(): Double? = when {
            debtSt20104 != null || debtLt20201 != null -> (debtSt20104 ?: 0.0) + (debtLt20201 ?: 0.0)
            else -> null
        }
    }

    /**
     * Streams a CVM DFP or ITR ZIP archive directly from [inputStream] and extracts
     * normalized [FinancialPeriodEntity] records for every matched issuer in [targetsByCnpj].
     *
     * @param isItr true for ITR (quarterly) archives; false for DFP (annual) archives.
     */
    fun parseStatementZipStream(
        inputStream: InputStream,
        targetsByCnpj: Map<String, TargetIssuer>,
        isItr: Boolean,
        ytdCarryover: MutableMap<String, YtdCarryoverEntry>? = null,
    ): List<FinancialPeriodEntity> {
        if (targetsByCnpj.isEmpty()) return emptyList()

        // Flow statements (DRE & DFC) are keyed by (cnpj, end, start, basis) so ITR YTD can be de-cumulated
        val flowAcc = HashMap<PeriodKey, PeriodAccumulator>(targetsByCnpj.size * 3)
        // Balance-sheet snapshots (BPA & BPP) have no start date -> keyed by (cnpj, end, null, basis)
        val balanceAcc = HashMap<PeriodKey, PeriodAccumulator>(targetsByCnpj.size * 2)
        // Share counts from composicao_capital: (cnpj, periodEnd) -> ex-treasury shares
        val capitalShares = HashMap<Pair<String, String>, Double>(targetsByCnpj.size * 2)
        // Real filing metadata (DT_RECEB, VERSAO) from root header CSV (dfp_cia_aberta_YYYY.csv / itr_cia_aberta_YYYY.csv)
        val filingMeta = HashMap<Pair<String, String>, Pair<String, String?>>(targetsByCnpj.size * 2)

        ZipInputStream(inputStream).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory && entry.name.endsWith(".csv", ignoreCase = true)) {
                    val lower = entry.name.lowercase()
                    val kind = detectStatementKind(lower)
                    if (kind != null) {
                        val basis = if (lower.contains("_ind_")) "IND" else "CON"
                        val reader = BufferedReader(InputStreamReader(zis, StandardCharsets.ISO_8859_1), 16 * 1024)
                        when (kind) {
                            StatementKind.HEADER -> parseHeaderMetaCsv(reader, targetsByCnpj, filingMeta)
                            StatementKind.CAPITAL -> parseCapitalCsv(reader, targetsByCnpj, capitalShares)
                            else -> parseAccountCsv(
                                reader = reader,
                                kind = kind,
                                basis = basis,
                                isItr = isItr,
                                targetsByCnpj = targetsByCnpj,
                                flowAcc = flowAcc,
                                balanceAcc = balanceAcc,
                            )
                        }
                    }
                }
                zis.closeEntry()
            }
        }

        return if (isItr) {
            assembleItrQuarters(targetsByCnpj, flowAcc, balanceAcc, capitalShares, filingMeta, ytdCarryover)
        } else {
            assembleDfpAnnuals(targetsByCnpj, flowAcc, balanceAcc, capitalShares, filingMeta)
        }
    }

    private fun detectStatementKind(lowerName: String): StatementKind? = when {
        HEADER_CSV_REGEX.matches(lowerName) -> StatementKind.HEADER
        lowerName.contains("_dre_con_") || lowerName.contains("_dre_ind_") -> StatementKind.DRE
        lowerName.contains("_bpa_con_") || lowerName.contains("_bpa_ind_") -> StatementKind.BPA
        lowerName.contains("_bpp_con_") || lowerName.contains("_bpp_ind_") -> StatementKind.BPP
        lowerName.contains("_dfc_mi_con_") || lowerName.contains("_dfc_mi_ind_") ||
            lowerName.contains("_dfc_md_con_") || lowerName.contains("_dfc_md_ind_") -> StatementKind.DFC
        lowerName.contains("composicao_capital") -> StatementKind.CAPITAL
        else -> null
    }

    private fun parseHeaderMetaCsv(
        reader: BufferedReader,
        targetsByCnpj: Map<String, TargetIssuer>,
        outMeta: HashMap<Pair<String, String>, Pair<String, String?>>,
    ) {
        val header = reader.readLine() ?: return
        val cols = parseHeader(header)
        val iCnpj = cols["cnpj_cia"] ?: return
        val iRef = cols["dt_refer"] ?: return
        val iReceb = cols["dt_receb"] ?: return
        val iVer = cols["versao"] ?: -1

        while (true) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            val cells = splitSemicolon(line)
            val cnpj = cells.getOrNull(iCnpj)?.trim().orEmpty()
            if (cnpj !in targetsByCnpj) continue
            val ref = cells.getOrNull(iRef)?.trim()?.takeIf { it.length >= 10 }?.substring(0, 10) ?: continue
            val receb = cells.getOrNull(iReceb)?.trim()?.takeIf { it.length >= 10 }?.substring(0, 10) ?: continue
            val ver = if (iVer >= 0) cells.getOrNull(iVer)?.trim()?.takeIf { it.isNotBlank() } else null
            val key = cnpj to ref
            val prev = outMeta[key]
            if (prev == null || receb >= prev.first) {
                outMeta[key] = receb to (ver ?: prev?.second)
            }
        }
    }

    private fun parseCapitalCsv(
        reader: BufferedReader,
        targetsByCnpj: Map<String, TargetIssuer>,
        outShares: HashMap<Pair<String, String>, Double>,
    ) {
        val header = reader.readLine() ?: return
        val cols = parseHeader(header)
        val iCnpj = cols["cnpj_cia"] ?: return
        val iRef = cols["dt_refer"] ?: return
        val iTotal = cols["qt_acao_total_cap_integr"] ?: cols["qt_acao_total_cap_integral"] ?: -1
        val iOrd = cols["qt_acao_ordin_cap_integr"] ?: cols["qt_acao_ordinaria_cap_integral"] ?: -1
        val iPref = cols["qt_acao_pref_cap_integr"] ?: cols["qt_acao_pref_cap_integral"] ?: -1
        val iTreasTotal = cols["qt_acao_total_tesouro"] ?: cols["qt_acao_total_tesouraria"] ?: -1
        val iTreasOrd = cols["qt_acao_ordin_tesouro"] ?: cols["qt_acao_ordinaria_tesouraria"] ?: -1
        val iTreasPref = cols["qt_acao_pref_tesouro"] ?: cols["qt_acao_pref_tesouraria"] ?: -1

        while (true) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            val cells = splitSemicolon(line)
            val cnpj = cells.getOrNull(iCnpj)?.trim().orEmpty()
            if (cnpj !in targetsByCnpj) continue
            val ref = cells.getOrNull(iRef)?.trim()?.takeIf { it.length >= 10 }?.substring(0, 10) ?: continue

            val totalCap = cells.getOrNull(iTotal)?.trim()?.toDoubleOrNull()
                ?: run {
                    val o = cells.getOrNull(iOrd)?.trim()?.toDoubleOrNull()
                    val p = cells.getOrNull(iPref)?.trim()?.toDoubleOrNull()
                    if (o != null || p != null) (o ?: 0.0) + (p ?: 0.0) else null
                } ?: continue

            val treasury = cells.getOrNull(iTreasTotal)?.trim()?.toDoubleOrNull()
                ?: run {
                    val to = cells.getOrNull(iTreasOrd)?.trim()?.toDoubleOrNull()
                    val tp = cells.getOrNull(iTreasPref)?.trim()?.toDoubleOrNull()
                    if (to != null || tp != null) (to ?: 0.0) + (tp ?: 0.0) else 0.0
                }

            val exTreasury = totalCap - treasury
            if (exTreasury > 0.0 && exTreasury.isFinite()) {
                outShares[cnpj to ref] = exTreasury
            }
        }
    }

    private fun parseAccountCsv(
        reader: BufferedReader,
        kind: StatementKind,
        basis: String,
        isItr: Boolean,
        targetsByCnpj: Map<String, TargetIssuer>,
        flowAcc: HashMap<PeriodKey, PeriodAccumulator>,
        balanceAcc: HashMap<PeriodKey, PeriodAccumulator>,
    ) {
        val header = reader.readLine() ?: return
        val cols = parseHeader(header)
        val iCnpj = cols["cnpj_cia"] ?: return
        val iOrdem = cols["ordem_exerc"] ?: -1
        val iEnd = cols["dt_fim_exerc"] ?: cols["dt_refer"] ?: return
        val iStart = cols["dt_ini_exerc"] ?: -1
        val iFiling = cols["dt_receb"] ?: cols["dt_refer"] ?: -1
        val iVer = cols["versao"] ?: -1
        val iScale = cols["escala_moeda"] ?: -1
        val iCode = cols["cd_conta"] ?: return
        val iDesc = cols["ds_conta"] ?: return
        val iVal = cols["vl_conta"] ?: return

        while (true) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            val cells = splitSemicolon(line)
            val cnpj = cells.getOrNull(iCnpj)?.trim().orEmpty()
            val target = targetsByCnpj[cnpj] ?: continue

            if (iOrdem >= 0) {
                val ordem = cells.getOrNull(iOrdem)?.trim().orEmpty()
                if (!ordem.equals("ÚLTIMO", ignoreCase = true) && !ordem.equals("ULTIMO", ignoreCase = true)) {
                    continue
                }
            }

            val end = cells.getOrNull(iEnd)?.trim()?.takeIf { it.length >= 10 }?.substring(0, 10) ?: continue
            val start = if (iStart >= 0) cells.getOrNull(iStart)?.trim()?.takeIf { it.length >= 10 }?.substring(0, 10) else null
            val rawVal = cells.getOrNull(iVal)?.trim()?.toDoubleOrNull() ?: continue
            if (!rawVal.isFinite()) continue
            val scale = scaleFactor(if (iScale >= 0) cells.getOrNull(iScale) else null)
            val value = rawVal * scale
            val code = cells.getOrNull(iCode)?.trim().orEmpty()
            val desc = cells.getOrNull(iDesc)?.trim()?.lowercase().orEmpty()
            val filing = if (iFiling >= 0) cells.getOrNull(iFiling)?.trim()?.takeIf { it.length >= 10 }?.substring(0, 10).orEmpty() else ""
            val version = if (iVer >= 0) cells.getOrNull(iVer)?.trim() else null

            // Enforce annual duration on DFP flow statements (DRE/DFC)
            if (!isItr && (kind == StatementKind.DRE || kind == StatementKind.DFC) && start != null) {
                val days = TtmReconstructor.daysBetween(start, end) ?: continue
                if (days !in 330L..385L) continue
            }

            val isFlow = kind == StatementKind.DRE || kind == StatementKind.DFC
            val key = PeriodKey(cnpj, end, if (isFlow) start else null, basis)
            val map = if (isFlow) flowAcc else balanceAcc
            val acc = map.getOrPut(key) { PeriodAccumulator(cnpj, end, key.periodStart, basis) }
            acc.updateFilingMeta(filing.ifBlank { end }, version)

            val isFinancial = target.assetClass == AssetClass.FINANCIAL

            when (kind) {
                StatementKind.DRE -> applyDreLine(acc, code, desc, value, rawVal, isFinancial)
                StatementKind.BPA -> if (!isFinancial) applyBpaLine(acc, code, value)
                StatementKind.BPP -> applyBppLine(acc, code, desc, value, isFinancial)
                StatementKind.DFC -> applyDfcLine(acc, code, desc, value, isFinancial)
                StatementKind.CAPITAL, StatementKind.HEADER -> Unit
            }
        }
    }

    private fun applyDreLine(
        acc: PeriodAccumulator,
        code: String,
        desc: String,
        value: Double,
        rawUnscaledVal: Double,
        isFinancial: Boolean,
    ) {
        if (code.startsWith("3.99.")) {
            acc.recordEps(code, rawUnscaledVal)
            return
        }
        if (isFinancial) {
            // Banks (COSIF/CPC) and Insurers (SUSEP) use different account numbering (e.g. 3.09 or 3.13)
            if (code == "3.01" && acc.revenue == null) acc.revenue = value
            if (desc.contains("resultado antes dos tributos") || desc.contains("antes do imposto")) {
                acc.pretaxIncome = value
            }
            if (desc.contains("imposto de renda e contribuição social") || desc.contains("ir e csll")) {
                acc.taxExpense = -value
            }
        } else {
            when (code) {
                "3.01" -> acc.revenue = value
                "3.05" -> acc.ebit = value
                "3.07" -> acc.pretaxIncome = value
                // CVM DRE 3.08 reports tax expense as negative -> negate so positive = expense
                "3.08" -> acc.taxExpense = -value
            }
        }

        // Net income matched by description + hierarchy so 3.11 / 3.09 / 3.13 all resolve cleanly
        if (desc in NET_INCOME_DESCRIPTIONS) {
            if (acc.bottomNetIncomeCode == null || code.length <= acc.bottomNetIncomeCode!!.length) {
                acc.bottomNetIncome = value
                acc.bottomNetIncomeCode = code
            }
        } else if (desc == CONTROLLERS_DESCRIPTION) {
            if (acc.controllersNetIncomeCode == null || code.length <= acc.controllersNetIncomeCode!!.length) {
                acc.controllersNetIncome = value
                acc.controllersNetIncomeCode = code
            }
        }
    }

    private fun applyBpaLine(acc: PeriodAccumulator, code: String, value: Double) {
        when (code) {
            "1.01.01" -> acc.cash10101 = value
            "1.01.02" -> acc.cash10102 = value
        }
    }

    private fun applyBppLine(
        acc: PeriodAccumulator,
        code: String,
        desc: String,
        value: Double,
        isFinancial: Boolean,
    ) {
        if (!isFinancial) {
            when (code) {
                "2.01.04" -> acc.debtSt20104 = value
                "2.02.01" -> acc.debtLt20201 = value
                "2.03" -> acc.totalEquity203 = value
                "2.03.09" -> acc.minorityEquity20309 = value
            }
        }
        // Code-agnostic equity fallback for both financials (2.07/2.03) and industrials
        when {
            desc in EQUITY_DESCRIPTIONS -> acc.totalEquity203 = value
            desc in NON_CONTROLLING_EQUITY_DESCRIPTIONS -> acc.minorityEquity20309 = value
            desc in CONTROLLERS_EQUITY_DESCRIPTIONS -> acc.controllersEquityDirect = value
        }
    }

    private fun applyDfcLine(
        acc: PeriodAccumulator,
        code: String,
        desc: String,
        value: Double,
        isFinancial: Boolean,
    ) {
        if (!isFinancial) {
            if (code == "6.01") {
                acc.operatingCashFlow = value
                return
            }
            if (code.startsWith("6.02.") && isCapexDescription(desc, value)) {
                acc.capexByCode[code] = value
                return
            }
        }
        if (code.startsWith("6.03.") && isDividendDescription(desc)) {
            acc.dividendsByCode[code] = value
        }
    }

    /**
     * Sums matched DFC account lines while deduplicating parent + child hierarchies
     * (e.g. keeps `6.02.01` and ignores its children `6.02.01.01`, `6.02.01.02`).
     */
    private fun sumTopLevelAccounts(byCode: Map<String, Double>): Double? {
        if (byCode.isEmpty()) return null
        val keys = byCode.keys
        var sum = 0.0
        for ((code, v) in byCode) {
            var hasAncestor = false
            for (other in keys) {
                if (other.length < code.length && code.startsWith(other) && code[other.length] == '.') {
                    hasAncestor = true
                    break
                }
            }
            if (!hasAncestor) sum += v
        }
        return sum
    }

    /**
     * Normalizes CVM `composicao_capital` shares (some issuers report in thousands without
     * `ESCALA_MOEDA`) and falls back to audited DRE 3.99 EPS when `composicao_capital` is absent.
     */
    private fun normalizeCvmShares(
        rawCapitalShares: Double?,
        revenue: Double?,
        equity: Double?,
        netIncome: Double?,
        dreEps: Double?,
        isItr: Boolean = false,
    ): Double? {
        val epsAnchor = if (netIncome != null && dreEps != null && dreEps != 0.0 && (netIncome * dreEps) > 0.0) {
            abs(netIncome / dreEps).takeIf { it.isFinite() && it > 0.0 }
        } else {
            null
        }
        val annRev = if (revenue != null && revenue > 0.0) (if (isItr) revenue * 4.0 else revenue) else 0.0
        if (rawCapitalShares != null && rawCapitalShares > 0.0) {
            val eqPerShare = if (equity != null && equity > 0.0) equity / rawCapitalShares else 0.0
            val revPerShare = if (annRev > 0.0) annRev / rawCapitalShares else 0.0
            val implausiblePerShare = eqPerShare > 500.0 || revPerShare > 1000.0
            // If audited DRE 3.99 EPS anchor exists, use it to detect exact 1000x scale,
            // EXCEPT when per-share equity/revenue are already implausibly huge (where 3.99
            // itself was reported per 1,000 shares, e.g. CBAV3).
            if (epsAnchor != null) {
                val ratio = epsAnchor / rawCapitalShares
                if (ratio in 500.0..2000.0) return rawCapitalShares * 1000.0
                if (ratio in 0.5..2.0 && !implausiblePerShare) return rawCapitalShares
            }
            return if (implausiblePerShare) {
                rawCapitalShares * 1000.0
            } else {
                rawCapitalShares
            }
        }
        if (epsAnchor != null) {
            val eqPerShare = if (equity != null && equity > 0.0) equity / epsAnchor else 0.0
            val revPerShare = if (annRev > 0.0) annRev / epsAnchor else 0.0
            if (eqPerShare > 500.0 || revPerShare > 1000.0) {
                return epsAnchor * 1000.0
            }
        }
        return epsAnchor
    }

    private fun isCapexDescription(desc: String, value: Double = -1.0): Boolean {
        if (desc.contains("venda") || desc.contains("alienação") || desc.contains("alienacao") ||
            desc.contains("recebimento") || desc.contains("resgate") || desc.contains("baixa")
        ) {
            return false
        }
        val isFixedOrIntangible = desc.contains("imobilizado") || desc.contains("intangível") ||
            desc.contains("intangivel") || desc.contains("ativo fixo") || desc.contains("propriedade") ||
            desc.contains("direito de uso") || desc.contains("capex")
        if (!isFixedOrIntangible) return false
        val isAcquisition = desc.contains("aquisiç") || desc.contains("aquisic") ||
            desc.contains("compra") || desc.contains("adiç") || desc.contains("adic") ||
            desc.contains("investiment") || desc.contains("capex") ||
            desc.contains("aplicaç") || desc.contains("aplicac") ||
            desc.contains("pagamento") || desc.contains("desembolso")
        if (isAcquisition) return true
        // Bare lines like WEGE3's "Imobilizado" / "Intangível" with negative cash outflow
        return value < 0.0 && desc.trim() in BARE_CAPEX_DESCRIPTIONS
    }

    private val BARE_CAPEX_DESCRIPTIONS = setOf(
        "imobilizado",
        "intangível",
        "intangivel",
        "ativo imobilizado",
        "ativo intangível",
        "ativo intangivel",
        "imobilizado e intangível",
        "imobilizado e intangivel",
    )

    private fun isDividendDescription(desc: String): Boolean {
        if (desc.contains("recebido") ||
            desc.contains("empréstimo") || desc.contains("emprestimo") ||
            desc.contains("financiamento") || desc.contains("arrendamento") ||
            desc.contains("debênture") || desc.contains("debenture") ||
            desc.contains("mútuo") || desc.contains("mutuo") ||
            desc.contains("leasing") ||
            desc.contains("não controlador") || desc.contains("nao controlador") ||
            desc.contains("não-controlador") || desc.contains("nao-controlador") ||
            desc.contains("minoritár") || desc.contains("minoritar") || desc.contains("minórit")
        ) {
            return false
        }
        return desc.contains("dividendo") ||
            desc.contains("jcp") ||
            desc.contains("juros sobre capital") ||
            desc.contains("juros sobre o capital") ||
            desc.contains("juros s/ capital") ||
            desc.contains("juros s/ o capital") ||
            desc.contains("juros sobre patrimônio") ||
            desc.contains("juros sobre patrimonio")
    }

    // -----------------------------------------------------------------
    // Assembly: DFP Annuals & ITR De-cumulated Quarters (CON preferred, IND fallback)
    // -----------------------------------------------------------------

    private fun assembleDfpAnnuals(
        targetsByCnpj: Map<String, TargetIssuer>,
        flowAcc: Map<PeriodKey, PeriodAccumulator>,
        balanceAcc: Map<PeriodKey, PeriodAccumulator>,
        capitalShares: Map<Pair<String, String>, Double>,
        filingMeta: Map<Pair<String, String>, Pair<String, String?>>,
    ): List<FinancialPeriodEntity> {
        val chosenFlow = pickBestBasis(flowAcc.values)
        val chosenBal = pickBestBasis(balanceAcc.values)
        val allCnpjEnds = HashSet<Pair<String, String>>()
        allCnpjEnds.addAll(chosenFlow.keys)
        allCnpjEnds.addAll(chosenBal.keys)

        val out = ArrayList<FinancialPeriodEntity>(allCnpjEnds.size)
        for (ce in allCnpjEnds) {
            val (cnpj, end) = ce
            val target = targetsByCnpj[cnpj] ?: continue
            val f = chosenFlow[ce]
            val b = chosenBal[ce]
            val ni = f?.resolvedNetIncome()
            val eq = b?.resolvedEquity()
            val shares = normalizeCvmShares(
                rawCapitalShares = capitalShares[ce],
                revenue = f?.revenue,
                equity = eq,
                netIncome = ni,
                dreEps = f?.dreEps,
            )
            val basis = f?.basis ?: b?.basis ?: "CON"
            val meta = filingMeta[ce]
            val filing = meta?.first ?: maxOf(f?.filingDate.orEmpty(), b?.filingDate.orEmpty()).ifBlank { end }
            val version = meta?.second ?: f?.filingVersion ?: b?.filingVersion
            val capexVal = f?.resolvedCapex()
            val divVal = f?.resolvedDividends()?.let { abs(it) }

            for (ticker in target.tickers) {
                out.add(
                    FinancialPeriodEntity(
                        ticker = ticker,
                        periodEnd = end,
                        periodType = FinancialPeriodEntity.PeriodType.ANNUAL,
                        periodStart = f?.periodStart,
                        filingDate = filing,
                        filingVersion = version,
                        accountingBasis = basis,
                        revenue = f?.revenue,
                        ebit = f?.ebit,
                        netIncome = ni,
                        operatingCashFlow = f?.operatingCashFlow,
                        capex = capexVal,
                        stockBasedCompensation = null,
                        totalDebt = b?.resolvedDebt(),
                        cashAndEquivalents = b?.resolvedCash(),
                        shareholdersEquity = eq,
                        minorityInterest = b?.minorityEquity20309,
                        periodEndShares = shares,
                        dilutedShares = shares,
                        dividendsPaid = divVal,
                        taxExpense = f?.taxExpense,
                        pretaxIncome = f?.pretaxIncome,
                        source = FinancialPeriodEntity.Source.CVM_DFP,
                    ),
                )
            }
        }
        return out
    }

    private fun assembleItrQuarters(
        targetsByCnpj: Map<String, TargetIssuer>,
        flowAcc: Map<PeriodKey, PeriodAccumulator>,
        balanceAcc: Map<PeriodKey, PeriodAccumulator>,
        capitalShares: Map<Pair<String, String>, Double>,
        filingMeta: Map<Pair<String, String>, Pair<String, String?>>,
        ytdCarryover: MutableMap<String, YtdCarryoverEntry>?,
    ): List<FinancialPeriodEntity> {
        val chosenBal = pickBestBasis(balanceAcc.values)
        val byCnpj = flowAcc.values.groupBy { it.cnpj }
        val out = ArrayList<FinancialPeriodEntity>(byCnpj.size * 3)

        for ((cnpj, rows) in byCnpj) {
            val target = targetsByCnpj[cnpj] ?: continue
            // Prefer CON if present for this CNPJ, otherwise IND
            val hasCon = rows.any { it.basis == "CON" }
            val basis = if (hasCon) "CON" else "IND"
            val filtered = rows.filter { it.basis == basis }

            // Separate isolated ~90d quarters from YTD snapshots grouped by periodStart (DT_INI_EXERC)
            val isolatedByEnd = HashMap<String, PeriodAccumulator>()
            val ytdByStart = HashMap<String, MutableMap<String, PeriodAccumulator>>()

            for (r in filtered) {
                val start = r.periodStart ?: continue
                val days = TtmReconstructor.daysBetween(start, r.periodEnd) ?: continue
                when {
                    days in 68L..112L -> {
                        isolatedByEnd[r.periodEnd] = r
                        ytdByStart.getOrPut(start) { HashMap() }[r.periodEnd] = r
                    }
                    days in 140L..305L -> {
                        ytdByStart.getOrPut(start) { HashMap() }[r.periodEnd] = r
                    }
                }
            }

            // Seed prior-calendar-year YTD snapshots for non-December fiscal years (cross-year de-cumulation)
            val seededEnds = HashSet<String>()
            if (ytdCarryover != null && ytdCarryover.isNotEmpty()) {
                for (entry in ytdCarryover.values) {
                    if (entry.cnpj != cnpj || entry.basis != basis) continue
                    val bucket = ytdByStart[entry.periodStart] ?: continue
                    if (entry.periodEnd !in bucket) {
                        val seeded = PeriodAccumulator(cnpj, entry.periodEnd, entry.periodStart, basis).apply {
                            updateFilingMeta(entry.filingDate, entry.filingVersion)
                            revenue = entry.revenue
                            ebit = entry.ebit
                            pretaxIncome = entry.pretaxIncome
                            taxExpense = entry.taxExpense
                            bottomNetIncome = entry.netIncome
                            bottomNetIncomeCode = "3.11"
                            operatingCashFlow = entry.operatingCashFlow
                            if (entry.capex != null) capexByCode["6.02.carry"] = entry.capex
                            if (entry.dividends != null) dividendsByCode["6.03.carry"] = entry.dividends
                        }
                        bucket[entry.periodEnd] = seeded
                        seededEnds.add(entry.periodEnd)
                    }
                }
            }

            // Persist non-December fiscal-year YTD snapshots for the next calendar year's ITR ZIP
            if (ytdCarryover != null) {
                for ((start, endToAcc) in ytdByStart) {
                    if (start.endsWith("-01-01")) continue
                    for ((end, acc) in endToAcc) {
                        if (end in seededEnds) continue
                        val key = "$cnpj|$basis|$start|$end"
                        ytdCarryover[key] = YtdCarryoverEntry(
                            cnpj = cnpj,
                            basis = basis,
                            periodStart = start,
                            periodEnd = end,
                            filingDate = acc.filingDate,
                            filingVersion = acc.filingVersion,
                            revenue = acc.revenue,
                            ebit = acc.ebit,
                            pretaxIncome = acc.pretaxIncome,
                            taxExpense = acc.taxExpense,
                            netIncome = acc.resolvedNetIncome(),
                            operatingCashFlow = acc.operatingCashFlow,
                            capex = acc.resolvedCapex(),
                            dividends = acc.resolvedDividends(),
                        )
                    }
                }
            }

            // De-cumulate YTD snapshots (especially DFC which CVM ITR always reports YTD!)
            val decumulatedDfc = HashMap<String, Triple<Double?, Double?, Double?>>() // end -> (ocf, capex, div)
            val decumulatedDre = HashMap<String, PeriodAccumulator>()

            fun mergeDfc(end: String, ocf: Double?, capex: Double?, div: Double?) {
                if (ocf == null && capex == null && div == null) return
                val prev = decumulatedDfc[end]
                decumulatedDfc[end] = Triple(
                    ocf ?: prev?.first,
                    capex ?: prev?.second,
                    div ?: prev?.third,
                )
            }

            for ((_, endToAcc) in ytdByStart) {
                val sorted = endToAcc.values.sortedBy { it.periodEnd }
                for (i in sorted.indices) {
                    val curr = sorted[i]
                    if (curr.periodEnd in seededEnds) continue
                    val prev = if (i > 0) sorted[i - 1] else null
                    val currDays = curr.periodStart?.let { TtmReconstructor.daysBetween(it, curr.periodEnd) } ?: continue
                    if (currDays in 68L..112L) {
                        // Q1: YTD IS isolated Q1 — ONLY record DFC if this row actually carries DFC lines
                        // (isolated Q2/Q3 DRE rows have ocf=capex=div=null and must NEVER overwrite YTD DFC!)
                        mergeDfc(
                            curr.periodEnd,
                            curr.operatingCashFlow,
                            curr.resolvedCapex(),
                            curr.resolvedDividends()?.let { abs(it) },
                        )
                    } else if (prev != null) {
                        val step = TtmReconstructor.daysBetween(prev.periodEnd, curr.periodEnd) ?: continue
                        if (step !in 68L..112L) continue
                        val ocf = if (curr.operatingCashFlow != null && prev.operatingCashFlow != null) {
                            curr.operatingCashFlow!! - prev.operatingCashFlow!!
                        } else null
                        val currCapex = curr.resolvedCapex()
                        val prevCapex = prev.resolvedCapex()
                        val capex = if (currCapex != null && prevCapex != null) currCapex - prevCapex else null
                        val currDiv = curr.resolvedDividends()
                        val prevDiv = prev.resolvedDividends()
                        val div = if (currDiv != null && prevDiv != null) abs(currDiv - prevDiv) else null
                        mergeDfc(curr.periodEnd, ocf, capex, div)

                        if (!isolatedByEnd.containsKey(curr.periodEnd)) {
                            val synth = PeriodAccumulator(cnpj, curr.periodEnd, prev.periodEnd, basis).apply {
                                updateFilingMeta(curr.filingDate, curr.filingVersion)
                                revenue = sub(curr.revenue, prev.revenue)
                                ebit = sub(curr.ebit, prev.ebit)
                                pretaxIncome = sub(curr.pretaxIncome, prev.pretaxIncome)
                                taxExpense = sub(curr.taxExpense, prev.taxExpense)
                                bottomNetIncome = sub(curr.resolvedNetIncome(), prev.resolvedNetIncome())
                                bottomNetIncomeCode = "3.11"
                            }
                            decumulatedDre[curr.periodEnd] = synth
                        }
                    }
                }
            }

            val allEnds = HashSet<String>().apply {
                addAll(isolatedByEnd.keys)
                addAll(decumulatedDre.keys)
            }

            for (end in allEnds) {
                val f = isolatedByEnd[end] ?: decumulatedDre[end] ?: continue
                val b = chosenBal[cnpj to end]
                val dfc = decumulatedDfc[end]
                val ni = f.resolvedNetIncome()
                val eq = b?.resolvedEquity()
                val shares = normalizeCvmShares(
                    rawCapitalShares = capitalShares[cnpj to end],
                    revenue = f.revenue,
                    equity = eq,
                    netIncome = ni,
                    dreEps = f.dreEps,
                    isItr = true,
                )
                val meta = filingMeta[cnpj to end]
                val filing = meta?.first ?: maxOf(f.filingDate, b?.filingDate.orEmpty()).ifBlank { end }
                val version = meta?.second ?: f.filingVersion ?: b?.filingVersion
                val capexVal = dfc?.second ?: f.resolvedCapex()
                val divVal = dfc?.third ?: f.resolvedDividends()?.let { abs(it) }

                for (ticker in target.tickers) {
                    out.add(
                        FinancialPeriodEntity(
                            ticker = ticker,
                            periodEnd = end,
                            periodType = FinancialPeriodEntity.PeriodType.QUARTERLY,
                            periodStart = f.periodStart,
                            filingDate = filing,
                            filingVersion = version,
                            accountingBasis = basis,
                            revenue = f.revenue,
                            ebit = f.ebit,
                            netIncome = ni,
                            operatingCashFlow = dfc?.first ?: f.operatingCashFlow,
                            capex = capexVal,
                            stockBasedCompensation = null,
                            totalDebt = b?.resolvedDebt(),
                            cashAndEquivalents = b?.resolvedCash(),
                            shareholdersEquity = eq,
                            minorityInterest = b?.minorityEquity20309,
                            periodEndShares = shares,
                            dilutedShares = shares,
                            dividendsPaid = divVal,
                            taxExpense = f.taxExpense,
                            pretaxIncome = f.pretaxIncome,
                            source = FinancialPeriodEntity.Source.CVM_ITR,
                        ),
                    )
                }
            }
        }
        return out
    }

    /** Picks CON over IND per `(cnpj, periodEnd)`; falls back to IND when CON is absent. */
    private fun pickBestBasis(items: Collection<PeriodAccumulator>): Map<Pair<String, String>, PeriodAccumulator> {
        val out = HashMap<Pair<String, String>, PeriodAccumulator>(items.size)
        for (item in items) {
            val k = item.cnpj to item.periodEnd
            val prev = out[k]
            if (prev == null || (prev.basis != "CON" && item.basis == "CON")) {
                out[k] = item
            }
        }
        return out
    }

    private fun sub(a: Double?, b: Double?): Double? = if (a != null && b != null) a - b else null

    private fun parseHeader(headerLine: String): Map<String, Int> {
        val cells = splitSemicolon(headerLine)
        val map = HashMap<String, Int>(cells.size)
        for (i in cells.indices) {
            map[cells[i].trim().removePrefix("\uFEFF").lowercase()] = i
        }
        return map
    }

    private fun splitSemicolon(line: String): List<String> = line.split(';')

    private fun scaleFactor(scale: String?): Double = when (scale?.trim()?.uppercase()) {
        "MIL" -> 1_000.0
        "MILHAO", "MILHÃO", "MILHOES", "MILHÕES" -> 1_000_000.0
        else -> 1.0
    }

    private val NET_INCOME_DESCRIPTIONS = setOf(
        "lucro/prejuízo consolidado do período",
        "lucro/prejuizo consolidado do periodo",
        "lucro/prejuízo do período",
        "lucro/prejuizo do periodo",
        "lucro ou prejuízo líquido consolidado do período",
        "lucro ou prejuizo liquido consolidado do periodo",
        "lucro ou prejuízo líquido do período",
        "lucro ou prejuizo liquido do periodo",
        "lucro líquido do período",
        "lucro liquido do periodo",
    )

    private const val CONTROLLERS_DESCRIPTION = "atribuído a sócios da empresa controladora"

    private val EQUITY_DESCRIPTIONS = setOf(
        "patrimônio líquido consolidado",
        "patrimonio liquido consolidado",
        "patrimônio líquido",
        "patrimonio liquido",
    )

    private val CONTROLLERS_EQUITY_DESCRIPTIONS = setOf(
        "patrimônio líquido atribuído aos sócios da controladora",
        "patrimonio liquido atribuido aos socios da controladora",
        "patrimônio líquido atribuível aos acionistas controladores",
        "patrimonio liquido atribuivel aos acionistas controladores",
    )

    private val NON_CONTROLLING_EQUITY_DESCRIPTIONS = setOf(
        "participação dos acionistas não controladores",
        "participacao dos acionistas nao controladores",
        "participações de acionistas não controladores",
        "participacoes de acionistas nao controladores",
    )
}
