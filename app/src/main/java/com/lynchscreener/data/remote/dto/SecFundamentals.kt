package com.lynchscreener.data.remote.dto

/**
 * Normalized output of the SEC company-facts parser.
 *
 * [netIncomeHistory] holds annual (10-K) net income, oldest first, used to
 * derive a 5-year earnings CAGR. [netIncomeByYear] keeps the fiscal years so
 * the detail screen can render the same bar chart as B3, and [quarterlyNetIncome]
 * holds isolated 3-month periods ("YYYYQn") for rolling TTM & YoY.
 */
data class SecFundamentals(
    val entityName: String?,
    val netIncomeHistory: List<Double>,
    val equity: Double?,
    val cash: Double?,
    val totalDebt: Double?,
    val sharesOutstanding: Double?,
    val dividendPerShare: Double?,
    val netIncomeByYear: Map<Int, Double> = emptyMap(),
    val quarterlyNetIncome: Map<String, Double> = emptyMap(),
)
