package com.lynchscreener.ui.format

import com.lynchscreener.domain.model.Market
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Thread-safe, locale-aware (pt-BR) number/currency/date formatting for the UI. */
object Formatters {

    private val locale = Locale("pt", "BR")
    private val moneyTl = ThreadLocal.withInitial {
        DecimalFormat("#,##0.00", DecimalFormatSymbols(locale))
    }
    private val ratioTl = ThreadLocal.withInitial {
        DecimalFormat("#,##0.0", DecimalFormatSymbols(locale))
    }
    private val dateFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", locale)

    fun currencySymbol(market: Market): String = if (market == Market.BR) "R$" else "US$"

    fun price(value: Double?, market: Market): String =
        if (value == null) "—" else "${currencySymbol(market)} ${moneyTl.get()!!.format(value)}"

    fun priceSymbol(value: Double?, symbol: String): String =
        if (value == null) "—" else "$symbol ${moneyTl.get()!!.format(value)}"

    /** Compact: R$ 2,5 bi / US$ 1,3 tri / R$ 850 mi / R$ 120 mil. */
    fun compact(value: Double?, market: Market): String {
        if (value == null) return "—"
        val abs = kotlin.math.abs(value)
        val (divisor, suffix) = when {
            abs >= 1_000_000_000_000.0 -> 1_000_000_000_000.0 to " tri"
            abs >= 1_000_000_000.0 -> 1_000_000_000.0 to " bi"
            abs >= 1_000_000.0 -> 1_000_000.0 to " mi"
            abs >= 1_000.0 -> 1_000.0 to " mil"
            else -> 1.0 to ""
        }
        return "${currencySymbol(market)} ${ratioTl.get()!!.format(value / divisor)}$suffix"
    }

    fun percent(fraction: Double?): String =
        if (fraction == null) "—" else "${ratioTl.get()!!.format(fraction * 100)}%"

    fun signedPercent(fraction: Double?): String {
        if (fraction == null) return "—"
        val pct = fraction * 100
        val sign = if (pct > 0) "+" else ""
        return "$sign${ratioTl.get()!!.format(pct)}%"
    }

    fun ratio(value: Double?): String = if (value == null) "—" else ratioTl.get()!!.format(value)

    fun date(epochMs: Long?): String =
        if (epochMs == null) "—"
        else Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(dateFormatter)

    /** Relative time: "agora", "há 4 min", "há 2 h", "há 3 dias". */
    fun relative(epochMs: Long?): String {
        if (epochMs == null) return "—"
        val diff = System.currentTimeMillis() - epochMs
        if (diff < 0) return "agora"
        val minutes = TimeUnit.MILLISECONDS.toMinutes(diff)
        return when {
            minutes < 1 -> "agora"
            minutes < 60 -> "há $minutes min"
            else -> {
                val hours = TimeUnit.MILLISECONDS.toHours(diff)
                if (hours < 24) "há $hours h"
                else {
                    val days = TimeUnit.MILLISECONDS.toDays(diff)
                    "há $days dia${if (days > 1) "s" else ""}"
                }
            }
        }
    }
}
