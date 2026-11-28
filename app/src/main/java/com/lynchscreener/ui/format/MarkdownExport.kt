package com.lynchscreener.ui.format

import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.RankingItem
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Builds the compact Markdown table used by "Copiar Top N".
 *
 * Two shapes are produced:
 *
 *  - [build] — the full table, with the company name, used for the Top 30/50.
 *  - [buildCompact] — every company in the current filter, without the long
 *    `Empresa` column and with abbreviated sectors, so the whole ranking fits in
 *    a single analysis message instead of being truncated.
 *
 * Pure and dependency-free (only java.text), so it is unit-tested without an
 * Android runtime and can be reused by any export surface later.
 */
object MarkdownExport {

    /** Clipboard payload size limit is far above this, but keep the list sane. */
    const val DEFAULT_LIMIT = 30
    const val LARGE_LIMIT = 50

    private val locale = Locale("pt", "BR")

    /** 1.234,5 — used for ROE, DY, CAGR and YoY (already multiplied by 100). */
    private val oneDecimalTl = ThreadLocal.withInitial {
        DecimalFormat("#,##0.0", DecimalFormatSymbols(locale))
    }

    /** 43,03 — used for the price. */
    private val twoDecimalsTl = ThreadLocal.withInitial {
        DecimalFormat("#,##0.00", DecimalFormatSymbols(locale))
    }

    private val isoDate: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    private fun fmt1(value: Double): String = oneDecimalTl.get()!!.format(value)
    private fun fmt2(value: Double): String = twoDecimalsTl.get()!!.format(value)

    private const val COLUMNS =
        "| # | Ticker | Empresa | Setor | Categoria | Preço | Nota | PEGY | P/L | P/VP | " +
            "ROE | DY | CAGR 5a | YoY TTM | Tags/Alertas |"

    /** Nine numeric columns are right-aligned; the rest are text. */
    private const val SEPARATOR =
        "|---|---|---|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---|"

    /**
     * Compact header: `Empresa` is gone (the ticker identifies the company) and the
     * long labels are shortened, which saves ~30% of the payload per row.
     */
    private const val COMPACT_COLUMNS =
        "| # | Ticker | Setor | Cat. | Preço | Nota | PEGY | P/L | P/VP | ROE | DY | " +
            "CAGR5 | YoY | Tags |"

    private const val COMPACT_SEPARATOR =
        "|---|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|"

    /** Long B3/GICS sector names that eat the row width without adding meaning. */
    private val SHORT_SECTORS = mapOf(
        "automóveis e motocicletas" to "Automóveis",
        "automoveis e motocicletas" to "Automóveis",
        "máquinas e equipamentos" to "Máquinas",
        "maquinas e equipamentos" to "Máquinas",
        "serviços médico-hospitalares" to "Saúde",
        "servicos medico-hospitalares" to "Saúde",
        "programas e serviços" to "Software",
        "programas e servicos" to "Software",
        "comércio e distribuição" to "Comércio",
        "comercio e distribuicao" to "Comércio",
        "exploração de imóveis" to "Imóveis",
        "exploracao de imoveis" to "Imóveis",
        "materiais básicos" to "Materiais",
        "materiais basicos" to "Materiais",
        "bens industriais" to "Bens ind.",
        "consumo cíclico" to "Cons. cícl.",
        "consumo ciclico" to "Cons. cícl.",
        "consumo não cíclico" to "Cons. básico",
        "consumo nao ciclico" to "Cons. básico",
        "tecnologia da informação" to "Tecnologia",
        "tecnologia da informacao" to "Tecnologia",
        "comunicações" to "Comunicações",
        "comunicacoes" to "Comunicações",
        "saúde" to "Saúde",
        "saneamento e água" to "Saneamento",
        "intermediários financeiros" to "Financeiro",
        "intermediarios financeiros" to "Financeiro",
    )

    /**
     * @param items already filtrados e ordenados como aparecem na tela.
     * @param filterLabel "Todos" ou o setor selecionado.
     */
    fun build(
        items: List<RankingItem>,
        market: Market,
        filterLabel: String,
        limit: Int = DEFAULT_LIMIT,
    ): String {
        val shown = items.take(limit)
        return buildString {
            appendLine(header(items, market, filterLabel, "Top ${shown.size} de ${items.size}"))
            appendLine(COLUMNS)
            appendLine(SEPARATOR)
            shown.forEachIndexed { index, item -> appendLine(row(index + 1, item)) }
        }
    }

    /**
     * Every company of the current view, in the compact shape.
     *
     * The 15-column table with the company name is unreadable and too large past
     * ~40 rows; this one keeps only what is needed to compare businesses.
     */
    fun buildCompact(
        items: List<RankingItem>,
        market: Market,
        filterLabel: String,
    ): String {
        val total = items.size
        return buildString {
            appendLine(header(items, market, filterLabel, "Todas ($total de $total)"))
            appendLine(COMPACT_COLUMNS)
            appendLine(COMPACT_SEPARATOR)
            items.forEachIndexed { index, item -> appendLine(compactRow(index + 1, item)) }
        }
    }

    /** `# Lynch Screener — Brasil B3 | Filtro: Todos` + the sync line. */
    private fun header(
        items: List<RankingItem>,
        market: Market,
        filterLabel: String,
        shownLabel: String,
    ): String {
        val marketLabel = if (market == Market.BR) "Brasil B3" else "EUA S&P 500"
        val syncedAt = items
            .flatMap { listOfNotNull(it.company.priceUpdatedAt, it.company.fundamentalsUpdatedAt) }
            .maxOrNull()
        val date = Instant.ofEpochMilli(syncedAt ?: System.currentTimeMillis())
            .atZone(ZoneId.systemDefault())
            .format(isoDate)
        return "# Lynch Screener — $marketLabel | Filtro: $filterLabel\n" +
            "Data sync: $date | Exibindo $shownLabel\n"
    }

    /** One table row. Kept public so tests can assert it cell by cell. */
    fun row(position: Int, item: RankingItem): String {
        val c = item.company
        return listOf(
            position.toString(),
            cell(c.ticker),
            cell(c.name ?: c.ticker),
            cell(c.sector ?: "—"),
            cell(c.lynchCategory),
            c.price?.let { fmt2(it) } ?: "—",
            c.lynchScore.toString(),
            c.pegy?.let { fmt1(it) } ?: "—",
            c.pe?.let { fmt1(it) } ?: "—",
            c.pb?.let { fmt1(it) } ?: "—",
            percent(c.roe),
            percent(c.dividendYield),
            percent(c.earningsCagr5y ?: c.cagr5y),
            signedPercent(c.earningsYoy),
            cell(c.flags.joinToString(", ") { it.label }.ifBlank { "—" }),
        ).joinToString(separator = " | ", prefix = "| ", postfix = " |")
    }

    /**
     * One compact row: same numbers as [row], without the company name and with
     * the sector abbreviated.
     */
    fun compactRow(position: Int, item: RankingItem): String {
        val c = item.company
        return listOf(
            position.toString(),
            cell(c.ticker),
            cell(abbreviateSector(c.sector)),
            cell(c.lynchCategory),
            c.price?.let { fmt2(it) } ?: "—",
            c.lynchScore.toString(),
            c.pegy?.let { fmt1(it) } ?: "—",
            c.pe?.let { fmt1(it) } ?: "—",
            c.pb?.let { fmt1(it) } ?: "—",
            percent(c.roe),
            percent(c.dividendYield),
            percent(c.earningsCagr5y ?: c.cagr5y),
            signedPercent(c.earningsYoy),
            cell(c.flags.joinToString(", ") { it.label }.ifBlank { "—" }),
        ).joinToString(separator = " | ", prefix = "| ", postfix = " |")
    }

    /** Long sector label -> short label, so the compact row stays one line. */
    fun abbreviateSector(sector: String?): String {
        val value = sector?.trim().orEmpty()
        if (value.isEmpty()) return "—"
        SHORT_SECTORS[value.lowercase()]?.let { return it }
        return if (value.length > 18) value.take(17).trimEnd() + "…" else value
    }

    private fun percent(fraction: Double?): String =
        fraction?.let { "${fmt1(it * 100)}%" } ?: "—"

    /** Momentum reads better with an explicit sign. */
    private fun signedPercent(fraction: Double?): String {
        if (fraction == null) return "—"
        val value = fraction * 100
        val sign = if (value > 0) "+" else ""
        return "$sign${fmt1(value)}%"
    }

    /** A pipe inside a cell would break the table. */
    private fun cell(value: String): String = value.replace("|", "/").trim()
}
