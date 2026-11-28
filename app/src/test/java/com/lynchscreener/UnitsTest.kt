package com.lynchscreener

import com.lynchscreener.domain.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Unit certificate bundles several shares, so the quoted price and the CVM
 * share count are not on the same scale. Getting this wrong multiplied the P/L
 * and P/VP of EVERY B3 Unit by its composition (BPAC11 was 3x too expensive).
 */
class UnitsTest {

    @Test
    fun `known units are mapped`() {
        assertEquals(2, Units.knownMultiplier("SANB11"))
        assertEquals(2, Units.knownMultiplier("RNEW11"))
        assertEquals(3, Units.knownMultiplier("BPAC11"))
        assertEquals(3, Units.knownMultiplier("TAEE11"))
        assertEquals(3, Units.knownMultiplier("ALUP11"))
        assertEquals(3, Units.knownMultiplier("IGTI11"))
        assertEquals(3, Units.knownMultiplier("BRBI11"))
        assertEquals(3, Units.knownMultiplier("PPLA11"))
        assertEquals(5, Units.knownMultiplier("SAPR11"))
        assertEquals(5, Units.knownMultiplier("KLBN11"))
        assertEquals(5, Units.knownMultiplier("ENGI11"))
    }

    @Test
    fun `ordinary shares are never adjusted`() {
        assertNull(Units.knownMultiplier("PETR4"))
        assertEquals(1, Units.shareCountDivisor("PETR4"))
        // A fund ending in 11 is not a corporate Unit: unlisted => no adjustment.
        assertEquals(1, Units.shareCountDivisor("HGLG11"))
    }

    @Test
    fun `bpac11 market cap divides by three`() {
        // 60.27 per certificate, 3.05bn individual shares => the company is worth
        // what the units are worth, not three times that.
        val shares = 3_050_000_000.0
        val cap = Units.marketCap("BPAC11", 60.27, shares)!!

        assertEquals(60.27 * shares / 3.0, cap, 1e-6)
        // The naive (buggy) product is exactly 3x the corrected cap.
        assertEquals(3.0, (60.27 * shares) / cap, 1e-9)
    }

    @Test
    fun `sanb11 market cap divides by two`() {
        val shares = 1_000_000_000.0
        val cap = Units.marketCap("SANB11", 25.0, shares)!!
        assertEquals(25.0 * shares / 2.0, cap, 1e-6)
    }

    @Test
    fun `sapr11 market cap divides by five`() {
        val shares = 500_000_000.0
        val cap = Units.marketCap("SAPR11", 20.0, shares)!!
        assertEquals(20.0 * shares / 5.0, cap, 1e-6)
    }

    @Test
    fun `shares derived from the market cap keep the multiplier`() {
        val cap = 50_000_000_000.0
        val shares = Units.sharesFromMarketCap("BPAC11", cap, 60.0)!!
        // marketCap -> shares -> marketCap must be the identity.
        assertEquals(cap, Units.marketCap("BPAC11", 60.0, shares)!!, 1e-3)
    }

    @Test
    fun `missing inputs yield null instead of zero`() {
        assertNull(Units.marketCap("PETR4", null, 100.0))
        assertNull(Units.marketCap("PETR4", 10.0, null))
        assertNull(Units.sharesFromMarketCap("PETR4", null, 10.0))
    }

    @Test
    fun `unmapped unit is detected against the published market cap`() {
        // A hypothetical Unit of 4 shares: naive cap is 4x the published one.
        val shares = 400_000_000.0
        val price = 40.0
        val published = price * shares / 4.0

        assertEquals(4, Units.detectMultiplier("XYZ11", price, shares, published))
        // Mapped tickers are never "detected" — they are already corrected.
        assertNull(Units.detectMultiplier("BPAC11", price, shares, published))
        // A 10% difference is noise, not a multiplier.
        assertNull(Units.detectMultiplier("XYZ11", price, shares, price * shares * 1.1))
    }

    @Test
    fun `unit ticker convention`() {
        assertTrue(Units.isUnitTicker("VALE11"))
        assertTrue(Units.isUnitTicker("bpac11"))
        assertFalse(Units.isUnitTicker("PETR4"))
        assertFalse(Units.isUnitTicker("GOOGL"))
    }
}
