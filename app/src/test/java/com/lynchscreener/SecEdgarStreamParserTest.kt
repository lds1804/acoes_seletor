package com.lynchscreener

import com.lynchscreener.data.local.entity.FinancialPeriodEntity
import com.lynchscreener.data.remote.parser.SecEdgarStreamParser
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Adversarial & memory-streaming tests for [SecEdgarStreamParser].
 */
class SecEdgarStreamParserTest {

    @Test
    fun `zero debt double-counting when LongTermDebt, LongTermDebtNoncurrent, LongTermDebtCurrent and DebtCurrent coexist`() {
        val json = """
            {
              "entityName": "ACME CORP",
              "facts": {
                "us-gaap": {
                  "Revenues": { "units": { "USD": [
                    {"start":"2024-01-01","end":"2024-12-31","val":10000,"form":"10-K","filed":"2025-02-15","accn":"0001"}
                  ]}},
                  "NetIncomeLoss": { "units": { "USD": [
                    {"start":"2024-01-01","end":"2024-12-31","val":2000,"form":"10-K","filed":"2025-02-15","accn":"0001"}
                  ]}},
                  "LongTermDebt": { "units": { "USD": [
                    {"end":"2024-12-31","val":1200,"form":"10-K","filed":"2025-02-15"}
                  ]}},
                  "LongTermDebtNoncurrent": { "units": { "USD": [
                    {"end":"2024-12-31","val":1000,"form":"10-K","filed":"2025-02-15"}
                  ]}},
                  "LongTermDebtCurrent": { "units": { "USD": [
                    {"end":"2024-12-31","val":200,"form":"10-K","filed":"2025-02-15"}
                  ]}},
                  "DebtCurrent": { "units": { "USD": [
                    {"end":"2024-12-31","val":350,"form":"10-K","filed":"2025-02-15"}
                  ]}},
                  "ShortTermBorrowings": { "units": { "USD": [
                    {"end":"2024-12-31","val":150,"form":"10-K","filed":"2025-02-15"}
                  ]}}
                }
              }
            }
        """.trimIndent()

        val parsed = SecEdgarStreamParser.parseStream("ACME", json.byteInputStream())
        val fy24 = parsed.periods.single { it.periodType == FinancialPeriodEntity.PeriodType.ANNUAL }
        // Must pick LongTermDebtNoncurrent (1000) + DebtCurrent (350) = 1350 (NEVER 1000+1200+200+350+150!)
        assertEquals(1350.0, fy24.totalDebt!!, 1e-6)
    }

    @Test
    fun `LongTermDebt without Noncurrent never double-counts LongTermDebtCurrent`() {
        val json = """
            {
              "entityName": "BETA INC",
              "facts": {
                "us-gaap": {
                  "NetIncomeLoss": { "units": { "USD": [
                    {"start":"2024-01-01","end":"2024-12-31","val":1500,"form":"10-K","filed":"2025-02-10"}
                  ]}},
                  "LongTermDebt": { "units": { "USD": [
                    {"end":"2024-12-31","val":1200,"form":"10-K","filed":"2025-02-10"}
                  ]}},
                  "LongTermDebtCurrent": { "units": { "USD": [
                    {"end":"2024-12-31","val":200,"form":"10-K","filed":"2025-02-10"}
                  ]}},
                  "ShortTermBorrowings": { "units": { "USD": [
                    {"end":"2024-12-31","val":150,"form":"10-K","filed":"2025-02-10"}
                  ]}}
                }
              }
            }
        """.trimIndent()

        val parsed = SecEdgarStreamParser.parseStream("BETA", json.byteInputStream())
        val fy24 = parsed.periods.single()
        // LongTermDebt (1200) already includes LongTermDebtCurrent (200); only ShortTermBorrowings (150) is added -> 1350
        assertEquals(1350.0, fy24.totalDebt!!, 1e-6)
    }

    @Test
    fun `fallback chain, restatement by filingDate, non-calendar FY, YTD cashflow decumulation and null preservation`() {
        val json = """
            {
              "entityName": "NONCAL CORP",
              "facts": {
                "dei": {
                  "EntityCommonStockSharesOutstanding": { "units": { "shares": [
                    {"end":"2025-01-26","val":24800,"form":"10-K","filed":"2025-02-26"}
                  ]}}
                },
                "us-gaap": {
                  "SalesRevenueNet": { "units": { "USD": [
                    {"start":"2024-01-29","end":"2025-01-26","val":50000,"form":"10-K","filed":"2025-02-26","accn":"acc-1"},
                    {"start":"2024-01-29","end":"2025-01-26","val":51200,"form":"10-K/A","filed":"2025-04-10","accn":"acc-2"},
                    {"start":"2024-01-29","end":"2024-04-28","val":12000,"form":"10-Q","filed":"2024-05-29"},
                    {"start":"2024-04-29","end":"2024-07-28","val":13000,"form":"10-Q","filed":"2024-08-28"}
                  ]}},
                  "NetIncomeLoss": { "units": { "USD": [
                    {"start":"2024-01-29","end":"2025-01-26","val":18000,"form":"10-K","filed":"2025-02-26"},
                    {"start":"2024-01-29","end":"2024-04-28","val":4000,"form":"10-Q","filed":"2024-05-29"},
                    {"start":"2024-04-29","end":"2024-07-28","val":4500,"form":"10-Q","filed":"2024-08-28"}
                  ]}},
                  "NetCashProvidedByUsedInOperatingActivities": { "units": { "USD": [
                    {"start":"2024-01-29","end":"2024-04-28","val":4200,"form":"10-Q","filed":"2024-05-29"},
                    {"start":"2024-01-29","end":"2024-07-28","val":9100,"form":"10-Q","filed":"2024-08-28"}
                  ]}}
                }
              }
            }
        """.trimIndent()

        val parsed = SecEdgarStreamParser.parseStream("NVDA", json.byteInputStream())
        val fy = parsed.periods.single { it.periodType == FinancialPeriodEntity.PeriodType.ANNUAL }
        // Restatement filed 2025-04-10 (51200) MUST beat original 2025-02-26 (50000)
        assertEquals(51_200.0, fy.revenue!!, 1e-6)
        assertEquals("2025-01-26", fy.periodEnd)
        assertEquals(24_800.0, fy.periodEndShares!!, 1e-6)
        // Missing debt and capex MUST remain null (ZERO silent 0.0!)
        assertNull(fy.totalDebt)
        assertNull(fy.capex)

        // 10-Q YTD Cash Flow de-cumulation: Q2 = 6M (9100) - Q1 (4200) = 4900!
        val q2 = parsed.periods.single { it.periodType == FinancialPeriodEntity.PeriodType.QUARTERLY && it.periodEnd == "2024-07-28" }
        assertEquals(4_900.0, q2.operatingCashFlow!!, 1e-6)
    }

    @Test
    fun `streaming parser handles over 6 MB JSON stream without loading full payload into RAM`() {
        // Dynamically streamed > 6 MB JSON (never materialized as a single String!)
        val generator = LargeSecJsonInputStream(noiseTagCount = 450, factsPerNoiseTag = 120)
        val rt = Runtime.getRuntime()
        System.gc()
        val beforeUsed = rt.totalMemory() - rt.freeMemory()

        val t0 = System.nanoTime()
        val parsed = SecEdgarStreamParser.parseStream("STREAM_TEST", generator)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0

        System.gc()
        val afterUsed = rt.totalMemory() - rt.freeMemory()
        val retainedMb = (afterUsed - beforeUsed).coerceAtLeast(0L) / (1024.0 * 1024.0)
        val streamedMb = generator.bytesEmitted / (1024.0 * 1024.0)

        println(
            "STREAM_BENCHMARK_SEC: streamed=${"%.2f".format(streamedMb)} MB in ${"%.1f".format(elapsedMs)} ms, " +
                "retainedHeapDelta=${"%.2f".format(retainedMb)} MB, periods=${parsed.periods.size}",
        )

        assertTrue("Fixture streamado deve ter > 5 MB (foi ${"%.2f".format(streamedMb)} MB)", streamedMb > 5.0)
        assertTrue("Delta de heap retido excedeu 5 MB: ${"%.2f".format(retainedMb)} MB", retainedMb < 5.0)
        assertEquals("LARGE STREAM CORP", parsed.entityName)
        val fy = parsed.periods.singleOrNull { it.periodEnd == "2024-12-31" }
        assertNotNull(fy)
        assertEquals(245_100.0, fy!!.revenue!!, 1e-6)
        assertEquals(88_100.0, fy.netIncome!!, 1e-6)
        assertEquals(44_500.0, fy.capex!!, 1e-6)
    }

    /**
     * Generates a valid > 6 MB SEC EDGAR companyfacts JSON directly as a byte stream,
     * never holding the entire JSON document in memory.
     */
    private class LargeSecJsonInputStream(
        private val noiseTagCount: Int,
        private val factsPerNoiseTag: Int,
    ) : InputStream() {
        var bytesEmitted: Long = 0L
            private set

        private val chunks = iterator<ByteArray> {
            yield("""{"entityName":"LARGE STREAM CORP","facts":{"us-gaap":{""".toByteArray(StandardCharsets.UTF_8))
            val factBlock = buildString {
                for (j in 0 until factsPerNoiseTag) {
                    if (j > 0) append(',')
                    append("""{"start":"2020-01-01","end":"2020-12-31","val":12345678,"form":"10-K","filed":"2021-02-20","accn":"0000-21-000$j"}""")
                }
            }
            for (i in 0 until noiseTagCount) {
                val chunk = """"IrrelevantTag_$i":{"units":{"USD":[$factBlock]}},""".toByteArray(StandardCharsets.UTF_8)
                yield(chunk)
            }
            yield(
                """
                "RevenueFromContractWithCustomerExcludingAssessedTax":{"units":{"USD":[
                    {"start":"2024-01-01","end":"2024-12-31","val":245100,"form":"10-K","filed":"2025-02-15","accn":"real-1"}
                ]}},
                "NetIncomeLoss":{"units":{"USD":[
                    {"start":"2024-01-01","end":"2024-12-31","val":88100,"form":"10-K","filed":"2025-02-15","accn":"real-1"}
                ]}},
                "PaymentsToAcquirePropertyPlantAndEquipment":{"units":{"USD":[
                    {"start":"2024-01-01","end":"2024-12-31","val":44500,"form":"10-K","filed":"2025-02-15","accn":"real-1"}
                ]}}
                }}}
                """.trimIndent().toByteArray(StandardCharsets.UTF_8),
            )
        }

        private var current: ByteArray = ByteArray(0)
        private var pos = 0

        override fun read(): Int {
            if (pos >= current.size) {
                if (!chunks.hasNext()) return -1
                current = chunks.next()
                pos = 0
            }
            bytesEmitted++
            return current[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= current.size) {
                if (!chunks.hasNext()) return -1
                current = chunks.next()
                pos = 0
            }
            val n = minOf(len, current.size - pos)
            System.arraycopy(current, pos, b, off, n)
            pos += n
            bytesEmitted += n
            return n
        }
    }
}
