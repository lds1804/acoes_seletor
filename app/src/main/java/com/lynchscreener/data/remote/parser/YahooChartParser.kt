package com.lynchscreener.data.remote.parser

import com.lynchscreener.data.remote.dto.QuotePrice
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Parses the Yahoo Finance chart JSON (`/v8/finance/chart/{symbol}`). */
object YahooChartParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(raw: String): QuotePrice? = runCatching {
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
        QuotePrice(
            price = price,
            currency = currency,
            timestampSec = time,
        )
    }.getOrNull()
}
