package com.lynchscreener.data.remote

import com.lynchscreener.data.local.dao.SyncHttpCacheDao
import com.lynchscreener.data.local.entity.FinancialPeriodEntity
import com.lynchscreener.data.local.entity.SyncHttpCacheEntity
import com.lynchscreener.data.remote.HttpConfig.CVM_DFP_BPP_CSV
import com.lynchscreener.data.remote.HttpConfig.CVM_DFP_DRE_CSV
import com.lynchscreener.data.remote.HttpConfig.CVM_DFP_YEARS
import com.lynchscreener.data.remote.HttpConfig.CVM_DFP_ZIP
import com.lynchscreener.data.remote.HttpConfig.CVM_FCA_TICKERS
import com.lynchscreener.data.remote.HttpConfig.CVM_FCA_TICKERS_CSV
import com.lynchscreener.data.remote.HttpConfig.CVM_ITR_DRE_CSV
import com.lynchscreener.data.remote.HttpConfig.CVM_ITR_YEARS
import com.lynchscreener.data.remote.HttpConfig.CVM_ITR_ZIP
import com.lynchscreener.data.remote.HttpConfig.CVM_USER_AGENT
import com.lynchscreener.data.remote.dto.CvmCompanyRaw
import com.lynchscreener.data.remote.dto.EarningsBasis
import com.lynchscreener.data.remote.parser.CvmStreamParser
import java.io.File
import java.time.LocalDate
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient

/**
 * Client for CVM open data (dados.cvm.gov.br).
 *
 * Two artifacts are used:
 *  1. FCA "valor mobiliário" — maps each B3 ticker to its company CNPJ.
 *  2. DFP — annual filings. From each package we read:
 *       - `DRE_con` (income statement) → net income per fiscal year
 *       - `BPP_con` (balance sheet)    → parent-company equity
 *
 * Both lines are located by DESCRIPTION, never by a fixed account code, because
 * the chart of accounts changes with the filing regime:
 *
 * | type        | net income | equity | non-controlling |
 * |-------------|------------|--------|-----------------|
 * | industrial  | `3.11`     | `2.03` | `2.03.09`       |
 * | bank (Itaú) | `3.09`     | `2.08` | `2.08.09`       |
 * | insurer     | `3.13`     | `2.03` | `2.03.09`       |
 *
 * Hard-coding `2.03` for a bank reads "Passivos Financeiros ao Custo Amortizado"
 * (a liability!) as equity, so the description match is mandatory.
 *
 * Files are ISO-8859-1 encoded, semicolon separated, values usually in thousands.
 */
class CvmClient(
    private val client: OkHttpClient,
    private val cacheDir: File,
) {

    /**
     * Zero-OOM streaming FCA ticker -> CNPJ/CD_CVM mapping directly from `ZipInputStream`
     * (includes both Ações and Units, excludes BDRs).
     */
    suspend fun streamFcaMapping(
        fcaYear: Int = LocalDate.now().year,
        cacheDao: SyncHttpCacheDao? = null,
    ): CvmStreamParser.FcaMapping {
        val candidates = listOf(fcaYear, fcaYear - 1).distinct()
        var lastError: Exception? = null
        for (year in candidates) {
            val url = CVM_FCA_TICKERS.format(year)
            try {
                val res = client.streamConditionalGet(
                    url = url,
                    headers = mapOf("User-Agent" to CVM_USER_AGENT),
                ) { stream, _ ->
                    CvmStreamParser.parseFcaZipStream(stream)
                }
                if (res is ConditionalStreamResult.Ok && res.value.byTicker.isNotEmpty()) {
                    cacheDao?.upsert(
                        SyncHttpCacheEntity(
                            url = url,
                            etag = res.etag,
                            lastModified = res.lastModified,
                            checkedAt = System.currentTimeMillis(),
                        ),
                    )
                    return res.value
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Falha ao baixar FCA da CVM em streaming")
    }

    /**
     * Zero-OOM streaming parser for a single CVM DFP or ITR ZIP archive (`ZipInputStream`
     * directly over the HTTP response body — never extracts the archive to disk).
     *
     * Returns `null` on HTTP 304 Not Modified when `ETag`/`If-Modified-Since` matches.
     */
    suspend fun streamStatementZip(
        year: Int,
        isItr: Boolean,
        targetsByCnpj: Map<String, CvmStreamParser.TargetIssuer>,
        cacheDao: SyncHttpCacheDao? = null,
    ): List<FinancialPeriodEntity>? {
        if (targetsByCnpj.isEmpty()) return emptyList()
        val url = if (isItr) CVM_ITR_ZIP.format(year) else CVM_DFP_ZIP.format(year)
        val cached = cacheDao?.get(url)
        val res = client.streamConditionalGet(
            url = url,
            headers = mapOf("User-Agent" to CVM_USER_AGENT),
            etag = cached?.etag,
            lastModified = cached?.lastModified,
        ) { stream, _ ->
            CvmStreamParser.parseStatementZipStream(
                inputStream = stream,
                targetsByCnpj = targetsByCnpj,
                isItr = isItr,
            )
        }
        return when (res) {
            is ConditionalStreamResult.NotModified -> {
                cacheDao?.upsert(
                    SyncHttpCacheEntity(
                        url = url,
                        etag = cached?.etag,
                        lastModified = cached?.lastModified,
                        checkedAt = System.currentTimeMillis(),
                    ),
                )
                null
            }
            is ConditionalStreamResult.Ok -> {
                cacheDao?.upsert(
                    SyncHttpCacheEntity(
                        url = url,
                        etag = res.etag ?: cached?.etag,
                        lastModified = res.lastModified ?: cached?.lastModified,
                        checkedAt = System.currentTimeMillis(),
                    ),
                )
                res.value
            }
        }
    }

    /**
     * Ticker (e.g. "PETR4") -> CNPJ. Only equity classes (ON/PN/UNT) are kept,
     * so debentures and BDRs registered in the same file are ignored.
     */
    suspend fun fetchTickerToCnpj(
        fcaYear: Int = LocalDate.now().year,
        onBytes: (Long, Long) -> Unit = { _, _ -> },
    ): Map<String, String> {
        val candidates = listOf(fcaYear, fcaYear - 1).distinct()
        var lastError: Exception? = null
        for (year in candidates) {
            try {
                return withZip(CVM_FCA_TICKERS.format(year), "fca_$year", onBytes) { zf ->
                    val entryName = CVM_FCA_TICKERS_CSV.format(year)
                    val entry = zf.getEntry(entryName) ?: return@withZip emptyMap()
                    zf.getInputStream(entry).reader(Charsets.ISO_8859_1).buffered().useLines { lines ->
                        val map = mutableMapOf<String, String>()
                        var idx: CsvIndex? = null
                        for (line in lines) {
                            if (idx == null) {
                                idx = CsvIndex.parse(line)
                                continue
                            }
                            if (line.isBlank()) continue
                            val cells = splitCsv(line)
                            if (cells.size < idx.size) continue
                            val assetType = cells.getOrNull(idx.assetType) ?: continue
                            val isEquityOrUnit = assetType.contains("Ações", ignoreCase = true) ||
                                assetType.contains("Unit", ignoreCase = true) ||
                                (assetType.contains("Certificado de Depósito", ignoreCase = true) &&
                                    !assetType.contains("BDR", ignoreCase = true))
                            if (!isEquityOrUnit) continue
                            val ticker = cells.getOrNull(idx.ticker)?.trim().orEmpty()
                            val cnpj = cells.getOrNull(idx.cnpj)?.trim().orEmpty()
                            if (ticker.isBlank() || cnpj.isBlank() || !CvmStreamParser.isDomesticB3EquityTicker(ticker)) continue
                            map[ticker.uppercase()] = cnpj
                        }
                        map
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Falha ao baixar FCA da CVM")
    }

    /**
     * Reads the requested DFP packages (defaults to all of [CVM_DFP_YEARS]) and
     * returns CNPJ -> [CvmCompanyRaw] with net income per fiscal year plus the
     * parent-company ("controladores") equity of the latest fiscal year.
     *
     * Packages are read newest-first and an already known fiscal year is never
     * overwritten, so the most recent restatement wins.
     */
    suspend fun fetchCompanyData(
        cnpjs: Set<String>,
        years: List<Int> = CVM_DFP_YEARS,
        itrYears: List<Int> = CVM_ITR_YEARS,
        onProgress: (String) -> Unit = {},
        onBytes: (Long, Long) -> Unit = { _, _ -> },
    ): Map<String, CvmCompanyRaw> {
        if (cnpjs.isEmpty()) return emptyMap()

        // cnpj -> fiscal year -> candidate rows
        val incomeRows = mutableMapOf<String, MutableMap<Int, MutableList<Row>>>()
        val equityRows = mutableMapOf<String, MutableMap<Int, MutableList<Row>>>()
        // cnpj -> period end date -> net-income rows of that period
        val periodRows = mutableMapOf<String, MutableMap<String, MutableList<PeriodRow>>>()

        for (year in years) {
            onProgress("DFP $year: baixando…")
            try {
                withZip(CVM_DFP_ZIP.format(year), "dfp_$year", onBytes) { zf ->
                    onProgress("DFP $year: processando DRE…")
                    collectRows(zf, CVM_DFP_DRE_CSV.format(year), cnpjs, incomeRows) { row ->
                        row.description in NET_INCOME_DESCRIPTIONS ||
                            row.description == CONTROLLERS_DESCRIPTION
                    }
                    onProgress("DFP $year: processando balanço…")
                    collectRows(zf, CVM_DFP_BPP_CSV.format(year), cnpjs, equityRows) { row ->
                        row.description in EQUITY_DESCRIPTIONS ||
                            row.description in CONTROLLERS_EQUITY_DESCRIPTIONS ||
                            row.description in NON_CONTROLLING_EQUITY_DESCRIPTIONS
                    }
                }
                onProgress("DFP $year: concluído")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onProgress("DFP $year: falhou (${e.message})")
            }
        }

        // Quarterly filings: the only way to reach the current trailing-twelve-month
        // window instead of "last closed fiscal year vs. the one before".
        for (year in itrYears) {
            onProgress("ITR $year: baixando…")
            try {
                withZip(CVM_ITR_ZIP.format(year), "itr_$year", onBytes) { zf ->
                    onProgress("ITR $year: processando DRE…")
                    collectPeriodRows(zf, CVM_ITR_DRE_CSV.format(year), cnpjs, periodRows) { row ->
                        row.description in NET_INCOME_DESCRIPTIONS ||
                            row.description == CONTROLLERS_DESCRIPTION
                    }
                }
                onProgress("ITR $year: concluído")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onProgress("ITR $year: falhou (${e.message})")
            }
        }

        val all = incomeRows.keys + equityRows.keys + periodRows.keys
        return all.associateWith { cnpj ->
            val income = resolveNetIncome(incomeRows[cnpj].orEmpty())
            val equity = resolveControllersEquity(equityRows[cnpj].orEmpty())
            CvmCompanyRaw(
                netIncomeByYear = income.byYear,
                basis = income.basis,
                equityControllers = equity?.value,
                latestYear = equity?.year ?: income.byYear.keys.maxOrNull(),
                quarterlyNetIncome = resolveQuarters(periodRows[cnpj].orEmpty()),
            )
        }
    }

    // ---------------------------------------------------------------------
    // Quarterly (ITR)
    // ---------------------------------------------------------------------

    /** One row of a filing, keeping the exercise period so quarters can be told apart. */
    internal data class PeriodRow(
        val code: String,
        val description: String,
        val value: Double,
        val start: String,
        val end: String,
    )

    private inline fun collectPeriodRows(
        zf: ZipFile,
        entryName: String,
        cnpjs: Set<String>,
        target: MutableMap<String, MutableMap<String, MutableList<PeriodRow>>>,
        filter: (PeriodRow) -> Boolean,
    ) {
        val entry = zf.getEntry(entryName) ?: return
        val lockedEnds = target.mapValues { it.value.keys.toSet() }
        zf.getInputStream(entry).reader(Charsets.ISO_8859_1).buffered().useLines { lines ->
            var idx: CsvIndex? = null
            for (line in lines) {
                if (idx == null) {
                    idx = CsvIndex.parse(line)
                    continue
                }
                if (line.isBlank()) continue
                val cells = splitCsv(line)
                if (cells.size < idx.size) continue

                val cnpj = cells.getOrNull(idx.cnpj)?.trim().orEmpty()
                if (cnpj !in cnpjs) continue

                val end = cells.getOrNull(idx.endDate)?.trim().orEmpty()
                if (end.isBlank()) continue
                if (lockedEnds[cnpj]?.contains(end) == true) continue
                val raw = cells.getOrNull(idx.value)?.trim()?.toDoubleOrNull() ?: continue
                val scale = scaleFactor(cells.getOrNull(idx.scale))

                val row = PeriodRow(
                    code = cells.getOrNull(idx.account)?.trim().orEmpty(),
                    description = cells.getOrNull(idx.description)
                        ?.trim()?.lowercase().orEmpty(),
                    value = raw * scale,
                    start = cells.getOrNull(idx.startDate)?.trim().orEmpty(),
                    end = end,
                )
                if (!filter(row)) continue

                target.getOrPut(cnpj) { mutableMapOf() }
                    .getOrPut(end) { mutableListOf() }
                    .add(row)
            }
        }
    }

    /**
     * Turns ITR filings into isolated quarterly figures keyed `YYYYQn`.
     *
     * A 2T/3T filing publishes the same account twice — the isolated three-month
     * period and the year-to-date total — so the period length decides which is
     * which, and a missing isolated row is obtained by subtracting the previous
     * YTD (all under the same account, so the subtraction is meaningful).
     */
    internal fun resolveQuarters(byEnd: Map<String, List<PeriodRow>>): Map<String, Double> {
        val isolated = LinkedHashMap<String, Double>()
        // start date (fiscal-year beginning) -> end date -> accumulated value
        val accumulatedByStart = HashMap<String, MutableMap<String, Double>>()

        for ((end, rows) in byEnd) {
            val bySpan = rows.groupBy { row ->
                val months = CvmPeriod.monthsBetween(row.start, row.end) ?: -1
                row.start to months
            }
            for ((spanKey, group) in bySpan) {
                val (start, months) = spanKey
                val value = resolvePeriodIncome(group) ?: continue
                when {
                    months in 2..4 -> {
                        isolated.putIfAbsent(end, value)
                        if (start.isNotBlank()) {
                            accumulatedByStart.getOrPut(start) { HashMap() }
                                .putIfAbsent(end, value)
                        }
                    }
                    months in 5..11 && start.isNotBlank() -> {
                        accumulatedByStart.getOrPut(start) { HashMap() }
                            .putIfAbsent(end, value)
                    }
                }
            }
        }

        // Fill gaps within each fiscal year (grouped by DT_INI_EXERC), so both
        // calendar-year companies and non-calendar filers (RAIZ4/SMTO3/CAML3)
        // subtract consecutive YTD snapshots from the SAME fiscal year.
        for ((_, endToAcc) in accumulatedByStart) {
            val sorted = endToAcc.entries.sortedBy { it.key }
            for (i in 1 until sorted.size) {
                val prev = sorted[i - 1]
                val curr = sorted[i]
                if (isolated.containsKey(curr.key)) continue
                val stepMonths = CvmPeriod.monthsBetween(prev.key, curr.key)?.minus(1)
                if (stepMonths != null && stepMonths in 2..4) {
                    isolated[curr.key] = curr.value - prev.value
                }
            }
        }

        val out = LinkedHashMap<String, Double>()
        for ((end, value) in isolated) {
            val key = quarterKey(end) ?: continue
            out.putIfAbsent(key, value)
        }
        return out
    }

    /** Net income of one period, preferring the parent-company slice. */
    private fun resolvePeriodIncome(rows: List<PeriodRow>): Double? {
        val bottom = rows.filter { it.description in NET_INCOME_DESCRIPTIONS }
            .minByOrNull { it.code.length }
        val controllers = rows.filter { it.description == CONTROLLERS_DESCRIPTION }
            .minByOrNull { it.code.length }
        val isChild = controllers != null && bottom != null &&
            controllers.code.substringBeforeLast('.') == bottom.code
        return when {
            isChild -> controllers.value
            bottom != null -> bottom.value
            else -> null
        }
    }

    internal fun quarterKey(end: String): String? = Companion.quarterKey(end)

    // ---------------------------------------------------------------------
    // CSV reading
    // ---------------------------------------------------------------------

    private data class Row(val code: String, val description: String, val value: Double)

    /**
     * Reads [entryName] from [zf], keeping only full-fiscal-year rows accepted by
     * [filter].
     *
     * The period guard is essential: a 3-month row must never be compared against
     * an annual market cap, which is how a P/L of 25.9 appeared for a company
     * whose real multiple was ~7.
     */
    private inline fun collectRows(
        zf: ZipFile,
        entryName: String,
        cnpjs: Set<String>,
        target: MutableMap<String, MutableMap<Int, MutableList<Row>>>,
        filter: (Row) -> Boolean,
    ) {
        val entry = zf.getEntry(entryName) ?: return
        val lockedYears = target.mapValues { it.value.keys.toSet() }
        zf.getInputStream(entry).reader(Charsets.ISO_8859_1).buffered().useLines { lines ->
            var idx: CsvIndex? = null
            for (line in lines) {
                if (idx == null) {
                    idx = CsvIndex.parse(line)
                    continue
                }
                if (line.isBlank()) continue
                val cells = splitCsv(line)
                if (cells.size < idx.size) continue

                val cnpj = cells.getOrNull(idx.cnpj)?.trim().orEmpty()
                if (cnpj !in cnpjs) continue

                val end = cells.getOrNull(idx.endDate)
                if (end.isNullOrBlank()) continue
                // The DRE declares DT_INI_EXERC (periods), the BPP is a snapshot
                // and only declares DT_FIM_EXERC, so the annual guard can only be
                // applied when a start date exists.
                if (idx.startDate >= 0 &&
                    !CvmPeriod.isAnnual(cells.getOrNull(idx.startDate), end)
                ) {
                    continue
                }
                val fy = CvmPeriod.fiscalYear(end) ?: continue
                if (lockedYears[cnpj]?.contains(fy) == true) continue

                val value = cells.getOrNull(idx.value)?.trim()?.toDoubleOrNull() ?: continue
                val scale = scaleFactor(cells.getOrNull(idx.scale))
                val row = Row(
                    code = cells.getOrNull(idx.account)?.trim().orEmpty(),
                    description = cells.getOrNull(idx.description)
                        ?.trim()?.lowercase().orEmpty(),
                    value = value * scale,
                )
                if (!filter(row)) continue

                target.getOrPut(cnpj) { mutableMapOf() }
                    .getOrPut(fy) { mutableListOf() }
                    .add(row)
            }
        }
    }

    // ---------------------------------------------------------------------
    // Resolution (account-code agnostic)
    // ---------------------------------------------------------------------

    private data class IncomeResolution(
        val byYear: Map<Int, Double>,
        val basis: EarningsBasis,
    )

    /**
     * Chooses the net income line per fiscal year, preferring the parent-company
     * slice (`Atribuído a Sócios da Empresa Controladora`).
     *
     * The controller line is only accepted when its parent is the consolidated
     * bottom line — otherwise it could belong to "Resultado Líquido das
     * Operações Continuadas", a different concept (BBSE3 case).
     */
    private fun resolveNetIncome(byYear: Map<Int, MutableList<Row>>): IncomeResolution {
        val result = mutableMapOf<Int, Double>()
        var controllersYears = 0

        for ((fy, rows) in byYear) {
            val bottom = rows.filter { it.description in NET_INCOME_DESCRIPTIONS }
                .minByOrNull { it.code.length }
            val controllers = rows.filter { it.description == CONTROLLERS_DESCRIPTION }
                .minByOrNull { it.code.length }

            val controllerIsChildOfBottom = controllers != null && bottom != null &&
                controllers.code.substringBeforeLast('.') == bottom.code

            val chosen = when {
                controllerIsChildOfBottom -> {
                    controllersYears++
                    controllers
                }
                bottom != null -> bottom
                else -> null
            } ?: continue
            result[fy] = chosen.value
        }

        return IncomeResolution(
            byYear = result.toSortedMap(),
            // The basis is decided by the years actually used.
            basis = if (result.isNotEmpty() && controllersYears * 2 >= result.size) {
                EarningsBasis.CONTROLLERS
            } else {
                EarningsBasis.CONSOLIDATED
            },
        )
    }

    private data class EquityResolution(val year: Int, val value: Double)

    /**
     * Parent-company equity of the most recent fiscal year.
     *
     * Prefers the explicit "atribuído ao controlador" line; otherwise subtracts
     * the non-controlling participation from the consolidated total; otherwise
     * uses the consolidated total as reported.
     */
    private fun resolveControllersEquity(byYear: Map<Int, MutableList<Row>>): EquityResolution? {
        val latestYear = byYear.keys.maxOrNull() ?: return null
        val rows = byYear[latestYear].orEmpty()
        val total = rows.filter { it.description in EQUITY_DESCRIPTIONS }
            .minByOrNull { it.code.length }
        val totalCode = total?.code

        fun isChildOf(row: Row): Boolean =
            totalCode == null || row.code.substringBeforeLast('.') == totalCode

        val attributable = rows.firstOrNull {
            it.description in CONTROLLERS_EQUITY_DESCRIPTIONS && isChildOf(it)
        }
        val nonControlling = rows.firstOrNull {
            it.description in NON_CONTROLLING_EQUITY_DESCRIPTIONS && isChildOf(it)
        }

        val value = when {
            attributable != null -> attributable.value
            total != null && nonControlling != null -> total.value - nonControlling.value
            else -> total?.value
        } ?: return null

        return EquityResolution(latestYear, value)
    }

    /**
     * Streams [url] into a temporary ZIP in [cacheDir], passes it to [block],
     * and deletes the file immediately afterwards so multi-year CVM imports
     * never accumulate 300+ MB on disk.
     */
    private suspend inline fun <R> withZip(
        url: String,
        name: String,
        noinline onBytes: (Long, Long) -> Unit = { _, _ -> },
        block: (ZipFile) -> R,
    ): R {
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val file = File(cacheDir, "$name.zip")
        try {
            client.downloadTo(url, file, mapOf("User-Agent" to CVM_USER_AGENT), onBytes)
            return ZipFile(file).use(block)
        } finally {
            file.delete()
        }
    }

    private fun scaleFactor(scale: String?): Double = when (scale?.trim()?.uppercase()) {
        "MIL" -> 1_000.0          // thousands
        "MILHÃO", "MILHAO" -> 1_000_000.0
        "BILHÃO", "BILHAO" -> 1_000_000_000.0
        else -> 1.0
    }

    /** Column positions resolved from the header (order-agnostic). */
    private data class CsvIndex(
        val cnpj: Int,
        val ticker: Int,
        val assetType: Int,
        val account: Int,
        val description: Int,
        val value: Int,
        val scale: Int,
        val startDate: Int,
        val endDate: Int,
        val size: Int,
    ) {
        companion object {
            fun parse(header: String): CsvIndex {
                val cols = splitCsv(header).mapIndexed { i, c -> c.trim() to i }.toMap()
                fun idx(vararg names: String): Int {
                    for (n in names) cols[n]?.let { return it }
                    return -1
                }
                return CsvIndex(
                    cnpj = idx("CNPJ_Companhia", "CNPJ_CIA"),
                    ticker = idx("Codigo_Negociacao"),
                    assetType = idx("Valor_Mobiliario"),
                    account = idx("CD_CONTA"),
                    description = idx("DS_CONTA"),
                    value = idx("VL_CONTA"),
                    scale = idx("ESCALA_MOEDA"),
                    startDate = idx("DT_INI_EXERC"),
                    endDate = idx("DT_FIM_EXERC"),
                    size = cols.keys.size,
                )
            }
        }
    }

    internal companion object {
        /** Maps any period end date (`YYYY-MM-dd`) to its calendar quarter `YYYYQn`. */
        fun quarterKey(end: String): String? {
            if (end.length < 7) return null
            val year = CvmPeriod.fiscalYear(end) ?: return null
            val month = end.substring(5, 7).toIntOrNull() ?: return null
            if (month !in 1..12) return null
            val quarter = (month - 1) / 3 + 1
            return "${year}Q$quarter"
        }
        /**
         * Consolidated bottom line of the income statement (DRE). The code
         * varies by filing regime, so we match the description.
         */
        val NET_INCOME_DESCRIPTIONS = setOf(
            "lucro/prejuízo consolidado do período",
            "lucro ou prejuízo líquido consolidado do período",
            "lucro/prejuízo do período",
            "lucro ou prejuízo líquido do período",
        )

        /** Parent-company slice of the bottom line (e.g. `3.11.01`, `3.09.01`). */
        const val CONTROLLERS_DESCRIPTION = "atribuído a sócios da empresa controladora"

        /** Consolidated equity (BPP): `2.03` for industrials, `2.08` for banks. */
        val EQUITY_DESCRIPTIONS = setOf(
            "patrimônio líquido consolidado",
            "patrimônio líquido",
        )

        /** Explicit parent-company equity, when the company reports it. */
        val CONTROLLERS_EQUITY_DESCRIPTIONS = setOf(
            "patrimônio líquido atribuído ao controlador",
            "patrimônio líquido atribuído aos controladores",
            "atribuído ao controlador",
        )

        /** Minority interest inside equity (`2.03.09` / `2.08.09`). */
        val NON_CONTROLLING_EQUITY_DESCRIPTIONS = setOf(
            "participação dos acionistas não controladores",
            "participação dos não controladores",
            "atribuído aos não controladores",
        )

        /** Minimal semicolon splitter honoring double-quoted fields. */
        fun splitCsv(line: String): List<String> {
            if (!line.contains('"')) return line.split(';')
            val out = ArrayList<String>(24)
            val sb = StringBuilder()
            var inQuotes = false
            var i = 0
            while (i < line.length) {
                val ch = line[i]
                when {
                    ch == '"' && inQuotes && i + 1 < line.length && line[i + 1] == '"' -> {
                        sb.append('"'); i++
                    }
                    ch == '"' -> inQuotes = !inQuotes
                    ch == ';' && !inQuotes -> {
                        out.add(sb.toString()); sb.setLength(0)
                    }
                    else -> sb.append(ch)
                }
                i++
            }
            out.add(sb.toString())
            return out
        }
    }
}
