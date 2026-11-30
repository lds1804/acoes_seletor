package com.lynchscreener.data.remote.parser

import com.lynchscreener.data.remote.dto.QuotePrice
import com.lynchscreener.domain.model.SplitEvent
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Parses Yahoo Finance chart JSON (`/v8/finance/chart/{symbol}`), supporting
 * both spot quotes and corporate events (`?range=10y&interval=1mo&events=div,split`).
 */
object YahooChartParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class ParsedChartSnapshot(
        val price: Double,
        val currency: String?,
        val timestampSec: Long?,
        val splits: List<SplitEvent>,
        val dividendYieldTtm: Double?,
    )

    fun parse(raw: String): QuotePrice? {
        val snap = parseSnapshot(raw) ?: return null
        return QuotePrice(
            price = snap.price,
            currency = snap.currency,
            timestampSec = snap.timestampSec,
        )
    }

    fun parseSnapshot(raw: String, nowEpochSec: Long = Instant.now().epochSecond): ParsedChartSnapshot? =
        runCatching {
            val root = json.parseToJsonElement(raw) as? JsonObject ?: return null
            val chart = root["chart"] as? JsonObject ?: return null
            val results = chart["result"] as? JsonArray ?: return null
            val first = results.firstOrNull() as? JsonObject ?: return null
            val meta = first["meta"] as? JsonObject ?: return null
            val priceElem = meta["regularMarketPrice"]
            if (priceElem == null || priceElem is JsonNull) return null
            val price = priceElem.jsonPrimitive.doubleOrNull ?: return null
            if (price <= 0.0 || !price.isFinite()) return null
            val currency = meta["currency"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull
            val time = meta["regularMarketTime"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.longOrNull

            val events = first["events"] as? JsonObject
            val splits = parseSplits(events?.get("splits") as? JsonObject)
            val dyTtm = parseTrailingDividendYield(
                dividends = events?.get("dividends") as? JsonObject,
                price = price,
                refEpochSec = time ?: nowEpochSec,
            )

            ParsedChartSnapshot(
                price = price,
                currency = currency,
                timestampSec = time,
                splits = splits,
                dividendYieldTtm = dyTtm,
            )
        }.getOrNull()

    private fun parseSplits(splitsObj: JsonObject?): List<SplitEvent> {
        if (splitsObj == null) return emptyList()
        val out = ArrayList<SplitEvent>(splitsObj.size)
        for ((_, value) in splitsObj) {
            val obj = value as? JsonObject ?: continue
            val epoch = obj["date"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.longOrNull ?: continue
            val num = obj["numerator"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.doubleOrNull ?: continue
            val den = obj["denominator"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.doubleOrNull ?: continue
            if (num <= 0.0 || den <= 0.0) continue
            val factor = num / den
            if (!factor.isFinite() || factor <= 0.0) continue
            val dateIso = Instant.ofEpochSecond(epoch).atZone(ZoneOffset.UTC).toLocalDate().toString()
            out.add(SplitEvent(date = dateIso, factor = factor))
        }
        out.sortBy { it.date }
        return out
    }

    private fun parseTrailingDividendYield(
        dividends: JsonObject?,
        price: Double,
        refEpochSec: Long,
    ): Double? {
        if (dividends == null || dividends.isEmpty() || price <= 0.0) return null
        val cutoff = refEpochSec - 366L * 86_400L
        var sum = 0.0
        var count = 0
        for ((_, value) in dividends) {
            val obj = value as? JsonObject ?: continue
            val epoch = obj["date"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.longOrNull ?: continue
            if (epoch < cutoff || epoch > refEpochSec + 86_400L) continue
            val amount = obj["amount"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.doubleOrNull ?: continue
            if (amount > 0.0 && amount.isFinite()) {
                sum += amount
                count++
            }
        }
        return if (count > 0) sum / price else null
    }
}
