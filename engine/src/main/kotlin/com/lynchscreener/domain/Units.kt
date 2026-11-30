package com.lynchscreener.domain

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Share multiplier of the B3 "Units" (tickers ending in `11`).
 *
 * A Unit is a bundled security: `BPAC11` is ONE certificate that carries 1 ON
 * share + 2 PN shares of the bank, `SAPR11` carries 1 ON + 4 PN, and so on.
 *
 * Why this matters: the CVM/Fundamentus share count (`Nro. Ações`, and every
 * equity line in the balance sheet) is expressed in INDIVIDUAL shares, while the
 * quoted price belongs to the UNIT. Multiplying one by the other inflates the
 * market cap by the multiplier, so `BPAC11` used to show 3x its real P/L and
 * P/VP — enough to push a 12x bank to a score of 21.
 *
 * The correct arithmetic is either of:
 *
 *     marketCap = unitPrice * (totalShares / multiplier)
 *     marketCap = unitPrice * numberOfUnits
 *
 * which is the same as saying `LPA_unit = LPA_share * multiplier` and
 * `VPA_unit = VPA_share * multiplier`. P/VP, P/L, PEGY and market cap all come
 * from the corrected market cap; ROE is a ratio of two company-level figures and
 * is therefore untouched.
 *
 * Only tickers listed here are adjusted. A ticker ending in `11` that is not on
 * the map (the universe also contains a few real-estate funds and legacy
 * securities) keeps its price as-is — guessing would be worse than doing nothing.
 * [detectMultiplier] exists to surface an unmapped Unit in the sync log instead of
 * silently distorting it.
 */
object Units {

    /**
     * Official composition of every B3 Unit still trading, plus a few that were
     * delisted but may still be present in an older database.
     */
    private val MULTIPLIER: Map<String, Int> = mapOf(
        // 1 ON + 1 PN
        "SANB11" to 2,
        "RNEW11" to 2,

        // 1 ON + 2 PN
        "BPAC11" to 3,
        "TAEE11" to 3,
        "ALUP11" to 3,
        "IGTI11" to 3,
        "BRBI11" to 3,
        "PPLA11" to 3,
        "SULA11" to 3, // delisted (acquired by Rede D'Or in 2022)

        // 1 ON + 4 PN
        "SAPR11" to 5,
        "KLBN11" to 5,
        "ENGI11" to 5,
        "CPLE11" to 5, // legacy Copel unit, converted into ON shares in 2023
    )

    /** True for the B3 Unit convention (fifth character is `1`, e.g. `VALE11`). */
    fun isUnitTicker(ticker: String): Boolean {
        val clean = ticker.trim().uppercase()
        return clean.length == 6 && clean.endsWith("11")
    }

    /** Known multiplier, or `null` when the ticker is not a mapped Unit. */
    fun knownMultiplier(ticker: String): Int? = MULTIPLIER[ticker.trim().uppercase()]

    /**
     * Divisor to apply to the individual share count before multiplying by the
     * quoted price. Returns 1 for ordinary shares, unmapped tickers and `null`.
     */
    fun shareCountDivisor(ticker: String): Int = knownMultiplier(ticker) ?: 1

    /**
     * Market cap of the whole company from the quoted price.
     *
     * @param price quoted price of the security (unit price for a Unit).
     * @param totalShares individual shares outstanding (CVM/Fundamentus count).
     */
    fun marketCap(ticker: String, price: Double?, totalShares: Double?): Double? {
        if (price == null || price <= 0.0) return null
        if (totalShares == null || totalShares <= 0.0) return null
        return price * totalShares / shareCountDivisor(ticker)
    }

    /**
     * Number of individual shares implied by a market cap and a quoted price.
     *
     * Inverse of [marketCap], so a company that only publishes the market cap can
     * still fill `sharesOutstanding` without introducing the multiplier error.
     */
    fun sharesFromMarketCap(ticker: String, marketCap: Double?, price: Double?): Double? {
        if (marketCap == null || marketCap <= 0.0) return null
        if (price == null || price <= 0.0) return null
        return marketCap / price * shareCountDivisor(ticker)
    }

    /**
     * Normalizes a share count reported by a third party to INDIVIDUAL shares.
     *
     * Sources disagree: some publish the number of certificates (the count that
     * goes with the quoted price), others the number of shares. The published
     * market cap settles it — if `price × reportedShares` already equals the
     * market cap, the count is per certificate and must be multiplied.
     *
     * The database uses one convention only (individual shares), so [marketCap]
     * can always divide by the multiplier without guessing twice.
     */
    fun individualShares(
        ticker: String,
        price: Double?,
        publishedMarketCap: Double?,
        reportedShares: Double?,
    ): Double? {
        val multiplier = knownMultiplier(ticker) ?: return reportedShares
        if (price == null || price <= 0.0) return reportedShares
        if (reportedShares == null || reportedShares <= 0.0) return reportedShares
        if (publishedMarketCap == null || publishedMarketCap <= 0.0) return reportedShares

        val naive = price * reportedShares
        val perCertificate = publishedMarketCap / price
        return if (abs(naive / publishedMarketCap - 1.0) <
            abs(naive / publishedMarketCap - multiplier.toDouble())
        ) {
            perCertificate * multiplier
        } else {
            reportedShares
        }
    }

    /**
     * Sniffs a 2x/3x/5x discrepancy against a market cap published by the price
     * API. Used only for diagnostics: it lets the sync log name an unmapped Unit
     * (`XYZ11`) instead of leaving it silently 3x too expensive.
     *
     * @return the factor found, or `null` when the two agree (within 20%).
     */
    fun detectMultiplier(
        ticker: String,
        price: Double?,
        totalShares: Double?,
        referenceMarketCap: Double?,
    ): Int? {
        if (knownMultiplier(ticker) != null) return null
        if (price == null || price <= 0.0) return null
        if (totalShares == null || totalShares <= 0.0) return null
        if (referenceMarketCap == null || referenceMarketCap <= 0.0) return null
        val naive = price * totalShares
        val ratio = naive / referenceMarketCap
        if (abs(ratio - 1.0) <= 0.20) return null
        val rounded = ratio.roundToInt()
        return rounded.takeIf { it in setOf(2, 3, 4, 5) }
    }
}
