package com.lynchscreener.data.local

import com.lynchscreener.data.local.entity.FinancialPeriodEntity
import com.lynchscreener.data.local.entity.MarketSnapshotEntity
import com.lynchscreener.domain.model.MarketSnapshot
import com.lynchscreener.domain.model.PeriodType
import com.lynchscreener.domain.model.RawPeriod
import com.lynchscreener.domain.model.SplitEvent

/** Room entity -> pure `:engine` domain mappers. */
fun FinancialPeriodEntity.toRawPeriod(): RawPeriod = RawPeriod(
    periodEnd = periodEnd,
    periodType = PeriodType.fromCode(periodType),
    periodStart = periodStart,
    filingDate = filingDate,
    filingVersion = filingVersion,
    accountingBasis = accountingBasis,
    revenue = revenue,
    ebit = ebit,
    netIncome = netIncome,
    operatingCashFlow = operatingCashFlow,
    capex = capex,
    stockBasedCompensation = stockBasedCompensation,
    totalDebt = totalDebt,
    cashAndEquivalents = cashAndEquivalents,
    shareholdersEquity = shareholdersEquity,
    minorityInterest = minorityInterest,
    periodEndShares = periodEndShares,
    dilutedShares = dilutedShares,
    dividendsPaid = dividendsPaid,
    taxExpense = taxExpense,
    pretaxIncome = pretaxIncome,
    source = source,
)

fun MarketSnapshotEntity?.toMarketSnapshot(splits: List<SplitEvent> = emptyList()): MarketSnapshot {
    if (this == null) return MarketSnapshot(splits = splits)
    val combinedSplits = if (splits.isNotEmpty()) {
        splits
    } else if (lastSplitDate != null && lastSplitFactor != null && lastSplitFactor > 0.0) {
        listOf(SplitEvent(lastSplitDate, lastSplitFactor))
    } else {
        emptyList()
    }
    return MarketSnapshot(
        price = price,
        sharesOutstanding = sharesOutstanding,
        marketCap = marketCap,
        dividendYieldTtm = dividendYieldTtm,
        splits = combinedSplits,
    )
}
