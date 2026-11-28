package com.lynchscreener

import com.lynchscreener.data.remote.parser.SecCompanyFactsParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SecCompanyFactsParserTest {

    @Test
    fun `annual 10-K ignores comparative Q4 rows and prefers restatement`() {
        val raw = """
            {
              "entityName": "ACME CORP",
              "facts": {
                "us-gaap": {
                  "NetIncomeLoss": {
                    "units": {
                      "EUR": [
                        {"start": "2024-01-01", "end": "2024-12-31", "val": 999999, "form": "10-K", "filed": "2025-02-15"}
                      ],
                      "USD": [
                        {"start": "2023-01-01", "end": "2023-12-31", "val": 1000, "form": "10-K", "filed": "2024-02-15"},
                        {"start": "2023-01-01", "end": "2023-12-31", "val": 1100, "form": "10-K", "filed": "2025-02-15"},
                        {"start": "2024-01-01", "end": "2024-12-31", "val": 1500, "form": "10-K", "filed": "2025-02-15"},
                        {"start": "2024-10-01", "end": "2024-12-31", "val": 420, "form": "10-K", "filed": "2025-02-20"}
                      ]
                    }
                  },
                  "StockholdersEquity": {
                    "units": {
                      "USD": [
                        {"end": "2024-12-31", "val": 8000, "form": "10-K", "filed": "2025-02-15"}
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val parsed = SecCompanyFactsParser.parse(raw)

        assertEquals("ACME CORP", parsed.entityName)
        // EUR ignored, 2023 restated to 1100, and 3-month Q4 (420) NOT overwriting annual 2024 (1500).
        assertEquals(mapOf(2023 to 1100.0, 2024 to 1500.0), parsed.netIncomeByYear)
        assertEquals(listOf(1100.0, 1500.0), parsed.netIncomeHistory)
        assertEquals(420.0, parsed.quarterlyNetIncome["2024Q4"]!!, 1e-9)
        assertEquals(8000.0, parsed.equity!!, 1e-9)
    }

    @Test
    fun `freshest debt tag wins over deprecated tag and quarterly dividends sum to annual`() {
        val raw = """
            {
              "entityName": "DIVIDEND INC",
              "facts": {
                "dei": {
                  "EntityCommonStockSharesOutstanding": {
                    "units": {
                      "shares": [
                        {"end": "2025-10-31", "val": 500000000, "form": "10-Q", "filed": "2025-11-05"}
                      ]
                    }
                  }
                },
                "us-gaap": {
                  "LongTermDebtNoncurrent": {
                    "units": {
                      "USD": [
                        {"end": "2020-12-31", "val": 99000, "form": "10-K", "filed": "2021-02-10"}
                      ]
                    }
                  },
                  "LongTermDebt": {
                    "units": {
                      "USD": [
                        {"end": "2025-09-30", "val": 12000, "form": "10-Q", "filed": "2025-11-01"}
                      ]
                    }
                  },
                  "DebtCurrent": {
                    "units": {
                      "USD": [
                        {"end": "2025-09-30", "val": 3000, "form": "10-Q", "filed": "2025-11-01"}
                      ]
                    }
                  },
                  "CommonStockDividendsPerShareDeclared": {
                    "units": {
                      "USD/shares": [
                        {"start": "2024-10-01", "end": "2024-12-31", "val": 0.25, "form": "10-K", "filed": "2025-02-10"},
                        {"start": "2025-01-01", "end": "2025-03-31", "val": 0.25, "form": "10-Q", "filed": "2025-05-01"},
                        {"start": "2025-04-01", "end": "2025-06-30", "val": 0.25, "form": "10-Q", "filed": "2025-08-01"},
                        {"start": "2025-07-01", "end": "2025-09-30", "val": 0.30, "form": "10-Q", "filed": "2025-11-01"}
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val parsed = SecCompanyFactsParser.parse(raw)

        // 12,000 (2025 LongTermDebt) + 3,000 (2025 DebtCurrent) = 15,000 — NOT 99,000 from 2020.
        assertEquals(15_000.0, parsed.totalDebt!!, 1e-9)
        // Sum of 4 trailing quarters: 0.25 + 0.25 + 0.25 + 0.30 = 1.05 (NOT 0.30 single quarter).
        assertEquals(1.05, parsed.dividendPerShare!!, 1e-9)
        assertTrue(parsed.sharesOutstanding == 500_000_000.0)
    }
}
