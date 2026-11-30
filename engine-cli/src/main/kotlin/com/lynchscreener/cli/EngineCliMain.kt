package com.lynchscreener.cli

import com.lynchscreener.domain.LynchScoringEngine
import com.lynchscreener.domain.TtmReconstructor
import com.lynchscreener.domain.Units
import com.lynchscreener.domain.model.AssetClass
import com.lynchscreener.domain.model.AssetClassClassifier
import com.lynchscreener.domain.model.CompanyScoringInput
import com.lynchscreener.domain.model.Financials
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.MarketSnapshot
import com.lynchscreener.domain.model.PeriodType
import com.lynchscreener.domain.model.RawPeriod
import com.lynchscreener.domain.model.SplitEvent
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.abs
import kotlin.math.pow

@Serializable
data class BatchRequestDto(
    val requests: List<ScoringRequestDto>,
)

@Serializable
data class ScoringRequestDto(
    val id: String,
    val asOfDate: String? = null,
    val growthWindowYears: Int = 7,
    val extraGrowthWindows: List<Int> = emptyList(),
    val includeBaseline: Boolean = true,
    val companies: List<CompanyInputDto>,
)

@Serializable
data class CompanyInputDto(
    val ticker: String,
    val market: String,
    val sector: String? = null,
    val industry: String? = null,
    val assetClass: String? = null,
    val currency: String? = null,
    val periods: List<RawPeriodDto> = emptyList(),
    val snapshot: MarketSnapshotDto = MarketSnapshotDto(),
)

@Serializable
data class RawPeriodDto(
    val periodEnd: String,
    val periodType: String,
    val periodStart: String? = null,
    val filingDate: String,
    val filingVersion: String? = null,
    val accountingBasis: String = "CON",
    val revenue: Double? = null,
    val ebit: Double? = null,
    val netIncome: Double? = null,
    val operatingCashFlow: Double? = null,
    val capex: Double? = null,
    val stockBasedCompensation: Double? = null,
    val totalDebt: Double? = null,
    val cashAndEquivalents: Double? = null,
    val shareholdersEquity: Double? = null,
    val minorityInterest: Double? = null,
    val periodEndShares: Double? = null,
    val dilutedShares: Double? = null,
    val dividendsPaid: Double? = null,
    val taxExpense: Double? = null,
    val pretaxIncome: Double? = null,
    val source: String = "UNKNOWN",
)

@Serializable
data class MarketSnapshotDto(
    val price: Double? = null,
    val sharesOutstanding: Double? = null,
    val marketCap: Double? = null,
    val dividendYieldTtm: Double? = null,
    val splits: List<SplitEventDto> = emptyList(),
    val reportedPe: Double? = null,
    val reportedPb: Double? = null,
    val reportedRoe: Double? = null,
)

@Serializable
data class SplitEventDto(
    val date: String,
    val factor: Double,
)

@Serializable
data class BatchResponseDto(
    val results: List<ScoringResponseDto>,
)

@Serializable
data class ScoringResponseDto(
    val id: String,
    val asOfDate: String? = null,
    val growthWindowYears: Int,
    val elapsedMs: Double,
    val companies: List<EvaluatedCompanyDto>,
)

@Serializable
data class EvaluatedCompanyDto(
    val ticker: String,
    val market: String,
    val sector: String? = null,
    val assetClass: String,
    val score: Int,
    val category: String,
    val qualityStatus: String,
    val qualityFlags: List<String>,
    val valuationPercentile: Double? = null,
    val profitabilityPercentile: Double? = null,
    val growthPercentile: Double? = null,
    val qualityPercentile: Double? = null,
    val metricCoverage: Double,
    val pe: Double? = null,
    val pb: Double? = null,
    val evToEbit: Double? = null,
    val fcfYield: Double? = null,
    val roic: Double? = null,
    val roe: Double? = null,
    val cashConversion3y: Double? = null,
    val robustGrowth: Double? = null,
    val pegy: Double? = null,
    val dividendYieldTtm: Double? = null,
    val netDebtToEbit: Double? = null,
    val marketCap: Double? = null,
    val ttmNetIncome: Double? = null,
    val ttmEbit: Double? = null,
    val ttmRevenue: Double? = null,
    val validAnnualCount: Int,
    val baselineScore: Int? = null,
    val baselineCategory: String? = null,
    val baselineDisqualified: Boolean? = null,
)

private fun Double?.finiteOrNull(): Double? =
    if (this != null && this.isFinite()) this else null

private fun CompanyInputDto.toDomain(): CompanyScoringInput {
    val mkt = Market.fromCode(market)
    val ac = if (!assetClass.isNullOrBlank()) {
        AssetClass.fromName(assetClass)
    } else {
        AssetClassClassifier.classify(sector, industry)
    }
    return CompanyScoringInput(
        ticker = ticker,
        market = mkt,
        sector = sector,
        industry = industry,
        assetClass = ac,
        currency = currency ?: if (mkt == Market.US) "USD" else "BRL",
        periods = periods.map { p ->
            RawPeriod(
                periodEnd = p.periodEnd,
                periodType = PeriodType.fromCode(p.periodType),
                periodStart = p.periodStart,
                filingDate = p.filingDate,
                filingVersion = p.filingVersion,
                accountingBasis = p.accountingBasis,
                revenue = p.revenue,
                ebit = p.ebit,
                netIncome = p.netIncome,
                operatingCashFlow = p.operatingCashFlow,
                capex = p.capex,
                stockBasedCompensation = p.stockBasedCompensation,
                totalDebt = p.totalDebt,
                cashAndEquivalents = p.cashAndEquivalents,
                shareholdersEquity = p.shareholdersEquity,
                minorityInterest = p.minorityInterest,
                periodEndShares = p.periodEndShares,
                dilutedShares = p.dilutedShares,
                dividendsPaid = p.dividendsPaid,
                taxExpense = p.taxExpense,
                pretaxIncome = p.pretaxIncome,
                source = p.source,
            )
        },
        snapshot = MarketSnapshot(
            price = snapshot.price,
            sharesOutstanding = snapshot.sharesOutstanding,
            marketCap = snapshot.marketCap,
            dividendYieldTtm = snapshot.dividendYieldTtm,
            splits = snapshot.splits.map { SplitEvent(it.date, it.factor) },
            reportedPe = snapshot.reportedPe,
            reportedPb = snapshot.reportedPb,
            reportedRoe = snapshot.reportedRoe,
        ),
    )
}

/**
 * Builds legacy v6 [Financials] strictly point-in-time (`filingDate <= asOfDate`)
 * using the naive v6 formulas (endpoint 5y CAGR, TTM P/L, P/VP, ROE, DY, without
 * DataQualityGate, ROIC, CashConversion, or normalized cyclical EBIT).
 */
private fun buildLegacyFinancials(
    input: CompanyScoringInput,
    asOfDate: String?,
): Financials {
    val series = TtmReconstructor.reconstruct(input.periods, input.snapshot.splits, asOfDate)
    val ttm = series.currentTtm
    val prior = series.priorTtm
    val bal = series.latestBalance
    val annuals = series.annuals

    val price = input.snapshot.price?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
    val shares = input.snapshot.sharesOutstanding?.takeIf { it > 0.0 }
        ?: series.latestPeriodEndShares
        ?: series.latestDilutedShares
    val unitDivisor = if (input.market == Market.BR) Units.shareCountDivisor(input.ticker) else 1
    val marketCap = input.snapshot.marketCap?.takeIf { it > 0.0 && it.isFinite() }
        ?: if (price > 0.0 && shares != null && shares > 0.0) price * shares / unitDivisor else null

    val ni = ttm?.netIncome?.finiteOrNull()
    val eq = bal?.shareholdersEquity?.finiteOrNull()
    val debt = bal?.totalDebt?.finiteOrNull()
    val cash = bal?.cashAndEquivalents?.finiteOrNull()

    val pe = if (marketCap != null && ni != null && ni != 0.0) (marketCap / ni).finiteOrNull() else null
    val pb = if (marketCap != null && eq != null && eq > 0.0) (marketCap / eq).finiteOrNull() else null
    val roe = if (ni != null && eq != null && eq != 0.0) (ni / eq).finiteOrNull() else null
    val divPaid = ttm?.dividendsPaid
    val dy = input.snapshot.dividendYieldTtm?.takeIf { it >= 0.0 && it.isFinite() }
        ?: if (marketCap != null && divPaid != null) (abs(divPaid) / marketCap).finiteOrNull() else null

    val priorNi = prior?.netIncome
    val earningsYoy = if (ni != null && priorNi != null && priorNi > 0.0) {
        ((ni / priorNi) - 1.0).finiteOrNull()
    } else {
        null
    }

    // Legacy naive endpoint-to-endpoint 5-year net income CAGR (last vs 5 years prior).
    val recent5 = annuals.takeLast(5)
    val niList = recent5.mapNotNull { p -> p.netIncome?.let { p.periodEnd to it } }
    val earningsConsistent = if (niList.size >= 3) niList.all { it.second > 0.0 } else null
    val earningsCagr5y = if (niList.size >= 2) {
        val first = niList.first()
        val last = niList.last()
        val days = TtmReconstructor.daysBetween(first.first, last.first)?.toDouble()
        val years = if (days != null && days > 200.0) days / 365.25 else (niList.size - 1).toDouble()
        if (first.second > 0.0 && last.second > 0.0 && years >= 0.8) {
            ((last.second / first.second).pow(1.0 / years) - 1.0).finiteOrNull()
        } else {
            null
        }
    } else {
        null
    }

    return Financials(
        ticker = input.ticker,
        market = input.market,
        sector = input.sector,
        subsector = input.industry,
        price = price,
        pe = pe,
        pb = pb,
        roe = roe,
        roic = null, // Legacy v6 had no local ROIC reconstruction; relied primarily on ROE.
        dividendYield = dy,
        earningsCagr5y = earningsCagr5y,
        earningsConsistent = earningsConsistent,
        earningsYoy = earningsYoy,
        totalDebt = debt,
        cashAndEquivalents = cash,
        equity = eq,
        netIncome12m = ni,
        sharesOutstanding = shares,
        marketCap = marketCap,
    )
}

fun main(args: Array<String>) {
    var inPath: String? = null
    var outPath: String? = null
    var i = 0
    while (i < args.size) {
        when (args[i]) {
            "--in" -> { inPath = args.getOrNull(i + 1); i += 2 }
            "--out" -> { outPath = args.getOrNull(i + 1); i += 2 }
            else -> i++
        }
    }

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val rawInput = if (inPath != null) {
        File(inPath).readText(Charsets.UTF_8)
    } else {
        System.`in`.bufferedReader(Charsets.UTF_8).readText()
    }

    val batch = json.decodeFromString<BatchRequestDto>(rawInput)
    val engine = LynchScoringEngine()
    val responses = ArrayList<ScoringResponseDto>(batch.requests.size)

    for (req in batch.requests) {
        val domainInputs = req.companies.map { it.toDomain() }
        val t0 = System.nanoTime()
        val evaluations = engine.scoreUniverse(
            inputs = domainInputs,
            asOfDate = req.asOfDate,
            growthWindowYears = req.growthWindowYears,
        )
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0

        val outCompanies = ArrayList<EvaluatedCompanyDto>(evaluations.size)
        for (idx in evaluations.indices) {
            val ev = evaluations[idx]
            val inp = domainInputs[idx]
            val m = ev.metrics
            val baseline = if (req.includeBaseline) {
                if (inp.snapshot.price != null && inp.snapshot.price!! > 0.0 && m.ttmNetIncome != null) {
                    engine.score(buildLegacyFinancials(inp, req.asOfDate))
                } else {
                    null
                }
            } else {
                null
            }

            outCompanies.add(
                EvaluatedCompanyDto(
                    ticker = ev.ticker,
                    market = ev.market.code,
                    sector = inp.sector,
                    assetClass = inp.assetClass.name,
                    score = ev.score,
                    category = ev.category.label,
                    qualityStatus = ev.qualityStatus.name,
                    qualityFlags = ev.qualityFlags.map { it.name },
                    valuationPercentile = ev.valuationPercentile.finiteOrNull(),
                    profitabilityPercentile = ev.profitabilityPercentile.finiteOrNull(),
                    growthPercentile = ev.growthPercentile.finiteOrNull(),
                    qualityPercentile = ev.qualityPercentile.finiteOrNull(),
                    metricCoverage = ev.metricCoverage.finiteOrNull() ?: 0.0,
                    pe = m.pe.finiteOrNull(),
                    pb = m.pb.finiteOrNull(),
                    evToEbit = m.evToEbit.finiteOrNull(),
                    fcfYield = m.fcfYield.finiteOrNull(),
                    roic = m.roic.finiteOrNull(),
                    roe = m.roe.finiteOrNull(),
                    cashConversion3y = m.cashConversion3y.finiteOrNull(),
                    robustGrowth = m.robustGrowth.finiteOrNull(),
                    pegy = m.pegy.finiteOrNull(),
                    dividendYieldTtm = m.dividendYieldTtm.finiteOrNull(),
                    netDebtToEbit = m.netDebtToEbit.finiteOrNull(),
                    marketCap = m.marketCap.finiteOrNull(),
                    ttmNetIncome = m.ttmNetIncome.finiteOrNull(),
                    ttmEbit = m.ttmEbit.finiteOrNull(),
                    ttmRevenue = m.ttmRevenue.finiteOrNull(),
                    validAnnualCount = m.validAnnualCount,
                    baselineScore = baseline?.totalScore,
                    baselineCategory = baseline?.category?.label,
                    baselineDisqualified = baseline?.disqualifiers?.isNotEmpty(),
                ),
            )
        }

        responses.add(
            ScoringResponseDto(
                id = req.id,
                asOfDate = req.asOfDate,
                growthWindowYears = req.growthWindowYears,
                elapsedMs = elapsedMs,
                companies = outCompanies,
            ),
        )

        // Optional extra growth windows (Plateau sensitivity) evaluated in-memory without re-parsing JSON!
        for (extraWin in req.extraGrowthWindows) {
            val t1 = System.nanoTime()
            val extraEvals = engine.scoreUniverse(
                inputs = domainInputs,
                asOfDate = req.asOfDate,
                growthWindowYears = extraWin,
            )
            val extraMs = (System.nanoTime() - t1) / 1_000_000.0
            val extraDtos = ArrayList<EvaluatedCompanyDto>(extraEvals.size)
            for (idx in extraEvals.indices) {
                val ev = extraEvals[idx]
                val inp = domainInputs[idx]
                extraDtos.add(
                    EvaluatedCompanyDto(
                        ticker = ev.ticker,
                        market = ev.market.code,
                        sector = inp.sector,
                        assetClass = inp.assetClass.name,
                        score = ev.score,
                        category = ev.category.label,
                        qualityStatus = ev.qualityStatus.name,
                        qualityFlags = emptyList(),
                        metricCoverage = ev.metricCoverage.finiteOrNull() ?: 0.0,
                        validAnnualCount = ev.metrics.validAnnualCount,
                    ),
                )
            }
            responses.add(
                ScoringResponseDto(
                    id = "${req.id}|w$extraWin",
                    asOfDate = req.asOfDate,
                    growthWindowYears = extraWin,
                    elapsedMs = extraMs,
                    companies = extraDtos,
                ),
            )
        }
    }

    val payload = json.encodeToString(BatchResponseDto(results = responses))
    if (outPath != null) {
        File(outPath).writeText(payload, Charsets.UTF_8)
    } else {
        println(payload)
    }
}
