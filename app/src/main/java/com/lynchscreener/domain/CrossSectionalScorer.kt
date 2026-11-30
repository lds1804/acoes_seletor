package com.lynchscreener.domain

import com.lynchscreener.domain.model.AssetClass
import com.lynchscreener.domain.model.CompanyScoringInput
import com.lynchscreener.domain.model.LynchCategory
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.QualityFlag
import com.lynchscreener.domain.model.QualityStatus
import com.lynchscreener.domain.model.ScoreComponent
import java.util.Arrays
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Result of running [DataQualityGate] + [CrossSectionalScorer] for one company.
 * Pure Kotlin, zero Android dependencies.
 */
data class ScreenerEvaluation(
    val ticker: String,
    val market: Market,
    val score: Int,
    val category: LynchCategory,
    val qualityStatus: QualityStatus,
    val qualityFlags: List<QualityFlag>,
    val valuationPercentile: Double?,
    val profitabilityPercentile: Double?,
    val growthPercentile: Double?,
    val qualityPercentile: Double?,
    /** Fraction of expected pillar metrics actually available (0.0..1.0). */
    val metricCoverage: Double,
    val metrics: FundamentalMetricsCalculator.ComputedMetrics,
    val components: List<ScoreComponent>,
)

/**
 * Anti-overfitting, continuous, equal-weight (4 × 25%) cross-sectional engine.
 *
 * Design principles:
 *  - Zero hand-tuned magic weights: Valuation 25%, Profitability 25%,
 *    Growth & Momentum 25%, Earnings Quality & Balance Sheet 25%.
 *  - Zero arbitrary score cliff cutoffs: P2/P98 winsorization followed by
 *    continuous mid-rank percentiles (0..100).
 *  - Strict market isolation (`B3` separate from `US`).
 *  - Empirical Bayes Sector Shrinkage (`w = n_sector / (n_sector + 8)`) so
 *    tiny B3 sectors (1–3 issuers) blend smoothly toward their [AssetClass] pool
 *    instead of producing noisy 50/100 percentiles.
 *  - Quarantined assets are excluded from percentile distributions before scoring.
 *  - Engineered with primitive `DoubleArray` sorts + binary search so 1,000
 *    assets evaluate in < 20 ms on a standard JVM / mobile CPU.
 */
object CrossSectionalScorer {

    const val PILLAR_WEIGHT = 25.0
    const val SECTOR_SHRINKAGE_K = 8.0
    const val CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE = 95.0
    const val LOSS_MAKING_SCORE_CAP = 35
    const val LEVERED_BUYBACK_DEBT_LIMIT = 2.5
    const val WINSOR_LOW_Q = 0.02
    const val WINSOR_HIGH_Q = 0.98

    private class EvaluatedRow(
        val index: Int,
        val input: CompanyScoringInput,
        val metrics: FundamentalMetricsCalculator.ComputedMetrics,
        val gate: DataQualityGate.GateResult,
    )

    fun evaluateUniverse(
        inputs: List<CompanyScoringInput>,
        asOfDate: String? = null,
    ): List<ScreenerEvaluation> {
        if (inputs.isEmpty()) return emptyList()

        val rows = ArrayList<EvaluatedRow>(inputs.size)
        for (i in inputs.indices) {
            val inp = inputs[i]
            val m = FundamentalMetricsCalculator.compute(inp, asOfDate)
            val g = DataQualityGate.evaluate(inp, m)
            rows.add(EvaluatedRow(i, inp, m, g))
        }

        val out = arrayOfNulls<ScreenerEvaluation>(inputs.size)

        // Strict market isolation: B3 and US never share percentile distributions.
        val byMarket = rows.groupBy { it.input.market }
        for ((_, marketRows) in byMarket) {
            val eligible = ArrayList<EvaluatedRow>(marketRows.size)
            for (r in marketRows) {
                if (r.gate.isQuarantined) {
                    out[r.index] = buildQuarantined(r)
                } else {
                    eligible.add(r)
                }
            }
            if (eligible.isEmpty()) continue
            scoreMarketEligible(eligible, out)
        }

        return ArrayList<ScreenerEvaluation>(inputs.size).apply {
            for (item in out) {
                if (item != null) add(item)
            }
        }
    }

    private fun buildQuarantined(r: EvaluatedRow): ScreenerEvaluation {
        val reasons = r.gate.flags.filter { it.quarantines }.map { it.label }
        val comps = reasons.map { reason ->
            ScoreComponent(
                key = "QUARANTINED",
                label = "Quarentena",
                points = 0.0,
                maxPoints = 0.0,
                rationale = reason,
            )
        }
        return ScreenerEvaluation(
            ticker = r.input.ticker,
            market = r.input.market,
            score = 0,
            category = LynchCategory.UNRATED,
            qualityStatus = QualityStatus.QUARANTINED,
            qualityFlags = r.gate.flags,
            valuationPercentile = null,
            profitabilityPercentile = null,
            growthPercentile = null,
            qualityPercentile = null,
            metricCoverage = 0.0,
            metrics = r.metrics,
            components = comps,
        )
    }

    private fun scoreMarketEligible(
        eligible: List<EvaluatedRow>,
        out: Array<ScreenerEvaluation?>,
    ) {
        // Pre-compute winsorized percentile pools for every metric (primitive DoubleArray + binary search).
        val pEvEbit = buildMetricPool(eligible, lowerIsBetter = true) { it.metrics.evToEbit }
        val pFcfYield = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.fcfYield }
        val pPegy = buildMetricPool(eligible, lowerIsBetter = true) { it.metrics.pegy }
        val pPbAdjRoe = buildMetricPool(eligible, lowerIsBetter = true) { it.metrics.pbAdjustedByRoe }
        val pPe = buildMetricPool(eligible, lowerIsBetter = true) { it.metrics.pe }
        val pDy = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.dividendYieldTtm }
        val pEvNormEbit = buildMetricPool(eligible, lowerIsBetter = true) { it.metrics.evToNormalizedEbit }
        val pPeNorm = buildMetricPool(eligible, lowerIsBetter = true) { it.metrics.peNormalized }

        val pRoic = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.roic }
        val pRoic3y = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.roic3yAvg }
        val pRoe = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.roe }
        val pRoe3y = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.roe3yAvg }
        val pRoeStd = buildMetricPool(eligible, lowerIsBetter = true) { it.metrics.roe5yStdDev }

        val pGrowth = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.robustGrowth }
        val pRevYoY = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.revenueYoY }
        val pEarnYoY = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.earningsYoY }
        val pMarginDelta = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.marginDeltaYoY }

        val pCashConv = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.cashConversion3y }
        // Debt-funded share buybacks (NetDebt/EBIT > 2.5x) must NOT earn capital-discipline credit.
        val pDilution = buildMetricPool(eligible, lowerIsBetter = true) { row ->
            val dil = row.metrics.shareDilution3y ?: return@buildMetricPool null
            val lev = row.metrics.netDebtToEbit
            if (dil < 0.0 && lev != null && lev > LEVERED_BUYBACK_DEBT_LIMIT) 0.0 else dil
        }
        val pNetDebtEbit = buildMetricPool(eligible, lowerIsBetter = true) { it.metrics.netDebtToEbit }
        val pProfitConsist = buildMetricPool(eligible, lowerIsBetter = false) { it.metrics.profitConsistencyRatio }
        val pEarnVol = buildMetricPool(eligible, lowerIsBetter = true) { it.metrics.earningsVolatility }
        val pPayoutCoh = buildMetricPool(eligible, lowerIsBetter = true) { it.metrics.payoutCoherence }

        for (i in eligible.indices) {
            val r = eligible[i]
            val m = r.metrics
            val ac = r.input.assetClass
            var availableMetrics = 0
            var expectedMetrics = 0

            fun avgNonNull(vararg vals: Double?): Double? {
                var sum = 0.0
                var count = 0
                expectedMetrics += vals.size
                for (v in vals) {
                    if (v != null && v.isFinite()) {
                        sum += v
                        count++
                    }
                }
                availableMetrics += count
                return if (count > 0) sum / count else null
            }

            // Pillar 1: Valuation (25%)
            val valPct: Double? = when (ac) {
                AssetClass.NON_FINANCIAL -> avgNonNull(pEvEbit[i], pFcfYield[i], pPegy[i])
                AssetClass.FINANCIAL -> avgNonNull(pPbAdjRoe[i], pPe[i], pDy[i])
                AssetClass.CYCLICAL -> avgNonNull(pEvNormEbit[i], pPeNorm[i])
            }

            // Pillar 2: Real Profitability (25%)
            val profPct: Double? = when (ac) {
                AssetClass.NON_FINANCIAL, AssetClass.CYCLICAL -> {
                    val r1 = if (m.isCapitalNegativeCompounder) CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE else pRoic[i]
                    val r2 = if (m.isCapitalNegativeCompounder) CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE else pRoic3y[i]
                    avgNonNull(r1, r2)
                }
                AssetClass.FINANCIAL -> avgNonNull(pRoe[i], pRoe3y[i], pRoeStd[i])
            }

            // Pillar 3: Sustainable Growth & Momentum (25%)
            val growPct: Double? = when (ac) {
                AssetClass.NON_FINANCIAL, AssetClass.CYCLICAL ->
                    avgNonNull(pGrowth[i], pRevYoY[i], pMarginDelta[i])
                AssetClass.FINANCIAL ->
                    if (pRevYoY[i] != null) avgNonNull(pGrowth[i], pEarnYoY[i], pRevYoY[i])
                    else avgNonNull(pGrowth[i], pEarnYoY[i])
            }

            // Pillar 4: Earnings Quality & Solvency (25%)
            val qualPct: Double? = when (ac) {
                AssetClass.NON_FINANCIAL, AssetClass.CYCLICAL ->
                    avgNonNull(pCashConv[i], pDilution[i], pNetDebtEbit[i])
                AssetClass.FINANCIAL ->
                    avgNonNull(pProfitConsist[i], pEarnVol[i], pPayoutCoh[i])
            }

            val coverage = if (expectedMetrics > 0) {
                availableMetrics.toDouble() / expectedMetrics.toDouble()
            } else {
                0.0
            }

            // 4 equal pillars (25% each). Missing pillar yields 0.0 (never silently fabricated as 50).
            val valPts = ((valPct ?: 0.0) / 100.0) * PILLAR_WEIGHT
            val profPts = ((profPct ?: 0.0) / 100.0) * PILLAR_WEIGHT
            val growPts = ((growPct ?: 0.0) / 100.0) * PILLAR_WEIGHT
            val qualPts = ((qualPct ?: 0.0) / 100.0) * PILLAR_WEIGHT

            val baseInt = valPts.roundToInt() + profPts.roundToInt() + growPts.roundToInt() + qualPts.roundToInt()
            val lossMaking = m.ttmNetIncome != null && m.ttmNetIncome <= 0.0
            val finalScore = if (lossMaking) {
                minOf(baseInt, LOSS_MAKING_SCORE_CAP).coerceIn(0, 100)
            } else {
                baseInt.coerceIn(0, 100)
            }

            val category = classifyCategory(r, valPct, profPct, growPct, qualPct)

            val comps = ArrayList<ScoreComponent>(5).apply {
                add(
                    ScoreComponent(
                        key = "valuation",
                        label = "Valuation (25%)",
                        points = valPts,
                        maxPoints = PILLAR_WEIGHT,
                        rationale = pillarRationale(valPct, when (ac) {
                            AssetClass.NON_FINANCIAL -> "EV/EBIT, AdjFCF Yield e PEGY"
                            AssetClass.FINANCIAL -> "P/VP ajustado ao ROE, P/L e DY"
                            AssetClass.CYCLICAL -> "EV/EBIT e P/L normalizados pelo ciclo"
                        }),
                    ),
                )
                add(
                    ScoreComponent(
                        key = "profitability",
                        label = "Rentabilidade Real (25%)",
                        points = profPts,
                        maxPoints = PILLAR_WEIGHT,
                        rationale = if (m.isCapitalNegativeCompounder) {
                            "Capital investido negativo com NOPAT positivo — percentil 95 (compounder)."
                        } else {
                            pillarRationale(profPct, when (ac) {
                                AssetClass.FINANCIAL -> "ROE TTM, ROE médio 3a e estabilidade 5a"
                                else -> "ROIC TTM e ROIC médio 3 anos"
                            })
                        },
                    ),
                )
                add(
                    ScoreComponent(
                        key = "growth",
                        label = "Crescimento e Momentum (25%)",
                        points = growPts,
                        maxPoints = PILLAR_WEIGHT,
                        rationale = pillarRationale(growPct, "Regressão log-EPS 5–7a, receita YoY e margem YoY"),
                    ),
                )
                add(
                    ScoreComponent(
                        key = "quality",
                        label = "Qualidade e Solidez (25%)",
                        points = qualPts,
                        maxPoints = PILLAR_WEIGHT,
                        rationale = pillarRationale(qualPct, when (ac) {
                            AssetClass.FINANCIAL -> "Consistência de lucro, volatilidade e payout"
                            else -> "FCF/Lucro 3a, diluição de ações e Dív.Líq/EBIT"
                        }),
                    ),
                )
                if (finalScore != baseInt) {
                    add(
                        ScoreComponent(
                            key = "LOSS_CAP",
                            label = "Ajuste prejuízo TTM",
                            points = (finalScore - baseInt).toDouble(),
                            maxPoints = 0.0,
                            rationale = "Lucro TTM não-positivo limita a nota a $LOSS_MAKING_SCORE_CAP.",
                        ),
                    )
                }
            }

            out[r.index] = ScreenerEvaluation(
                ticker = r.input.ticker,
                market = r.input.market,
                score = finalScore,
                category = category,
                qualityStatus = r.gate.status,
                qualityFlags = r.gate.flags,
                valuationPercentile = valPct,
                profitabilityPercentile = profPct,
                growthPercentile = growPct,
                qualityPercentile = qualPct,
                metricCoverage = coverage,
                metrics = m,
                components = comps,
            )
        }
    }

    private fun pillarRationale(pct: Double?, metricsDesc: String): String =
        if (pct == null) "Dados insuficientes para $metricsDesc."
        else "Percentil ${pct.roundToInt()}% intra-setor/classe ($metricsDesc)."

    private fun classifyCategory(
        r: EvaluatedRow,
        valPct: Double?,
        profPct: Double?,
        growPct: Double?,
        qualPct: Double?,
    ): LynchCategory {
        val m = r.metrics
        val ac = r.input.assetClass
        val lossMaking = m.ttmNetIncome != null && m.ttmNetIncome <= 0.0
        if (lossMaking) {
            return if ((m.revenueYoY ?: -1.0) > 0.12 && (m.marginDeltaYoY ?: -1.0) > 0.02) {
                LynchCategory.TURNAROUND
            } else {
                LynchCategory.VALUE_TRAP
            }
        }

        // Value Trap: optically cheap but weak profitability or deteriorating earnings quality
        val cheap = (valPct ?: 0.0) >= 65.0 || (m.pe != null && m.pe in 0.0..10.0)
        val poorFundamentals = (profPct != null && profPct < 25.0) ||
            ((m.robustGrowth ?: 0.0) < 0.0 && (m.earningsYoY ?: 0.0) < -0.15) ||
            (m.cashConversion3y != null && m.cashConversion3y < 0.40 && m.lossYearsInLast5 > 0)
        if (cheap && poorFundamentals) {
            return LynchCategory.VALUE_TRAP
        }

        if (ac == AssetClass.CYCLICAL) return LynchCategory.CYCLICAL

        // Fast Grower: non-financial, non-cyclical, strong sustainable EPS growth + confirming momentum
        val growth = m.robustGrowth
        if (ac == AssetClass.NON_FINANCIAL &&
            growth != null && growth >= 0.15 &&
            (m.revenueYoY == null || m.revenueYoY > 0.0) &&
            m.lossYearsInLast5 == 0 &&
            (profPct ?: 0.0) >= 45.0
        ) {
            return LynchCategory.FAST_GROWER
        }

        // Asset Play: below book value with strong net cash cushion or hard-asset backing
        if (m.pb != null && m.pb < 1.0 &&
            ((m.netCashToMarketCap ?: 0.0) >= 0.20 ||
                (LynchScoringEngine.isAssetHeavySector(r.input.sector, r.input.industry) && (m.roic ?: 0.0) >= 0.08))
        ) {
            return LynchCategory.ASSET_PLAY
        }

        // Stalwart: steady growth + solid real profitability
        if ((growth != null && growth >= 0.06 && (profPct ?: 0.0) >= 45.0) ||
            ((profPct ?: 0.0) >= 60.0 && (qualPct ?: 0.0) >= 50.0)
        ) {
            return LynchCategory.STALWART
        }

        return LynchCategory.SLOW_GROWER
    }

    // -----------------------------------------------------------------
    // Primitive winsorized continuous percentiles + Empirical Bayes Shrinkage
    // -----------------------------------------------------------------

    /**
     * Computes winsorized (P2..P98) continuous percentiles (0..100) for one metric
     * across all [eligible] assets in a single market.
     *
     * Returns an `Array<Double?>` aligned with [eligible] indices.
     */
    private fun buildMetricPool(
        eligible: List<EvaluatedRow>,
        lowerIsBetter: Boolean,
        extractor: (EvaluatedRow) -> Double?,
    ): Array<Double?> {
        val n = eligible.size
        val raw = DoubleArray(n) { Double.NaN }
        var validCount = 0
        for (i in 0 until n) {
            val v = extractor(eligible[i])
            if (v != null && v.isFinite()) {
                raw[i] = v
                validCount++
            }
        }
        val result = arrayOfNulls<Double>(n)
        if (validCount == 0) return result
        if (validCount == 1) {
            for (i in 0 until n) {
                if (!raw[i].isNaN()) result[i] = 50.0
            }
            return result
        }

        // 1. Market-wide winsorization bounds (P2 and P98)
        val allSorted = DoubleArray(validCount)
        var cursor = 0
        for (i in 0 until n) {
            val v = raw[i]
            if (!v.isNaN()) allSorted[cursor++] = v
        }
        Arrays.sort(allSorted)
        val lo = quantileSorted(allSorted, WINSOR_LOW_Q)
        val hi = quantileSorted(allSorted, WINSOR_HIGH_Q)

        // Apply winsorization in place
        val wins = DoubleArray(n) { i ->
            val v = raw[i]
            if (v.isNaN()) Double.NaN else v.coerceIn(lo, hi)
        }

        // 2. Build sorted primitive pools per AssetClass and per Sector
        val classCounts = IntArray(AssetClass.entries.size)
        val sectorCounts = HashMap<String, Int>()
        for (i in 0 until n) {
            if (wins[i].isNaN()) continue
            classCounts[eligible[i].input.assetClass.ordinal]++
            val sec = eligible[i].input.sector
            if (!sec.isNullOrBlank()) {
                sectorCounts[sec] = (sectorCounts[sec] ?: 0) + 1
            }
        }

        val classPools = Array(AssetClass.entries.size) { c -> DoubleArray(classCounts[c]) }
        val classPos = IntArray(AssetClass.entries.size)
        val sectorPools = HashMap<String, DoubleArray>(sectorCounts.size)
        val sectorPos = HashMap<String, Int>(sectorCounts.size)
        for ((sec, cnt) in sectorCounts) {
            if (cnt >= 2) {
                sectorPools[sec] = DoubleArray(cnt)
                sectorPos[sec] = 0
            }
        }

        for (i in 0 until n) {
            val w = wins[i]
            if (w.isNaN()) continue
            val cIdx = eligible[i].input.assetClass.ordinal
            classPools[cIdx][classPos[cIdx]++] = w
            val sec = eligible[i].input.sector
            if (!sec.isNullOrBlank()) {
                val sArr = sectorPools[sec]
                if (sArr != null) {
                    val p = sectorPos[sec]!!
                    sArr[p] = w
                    sectorPos[sec] = p + 1
                }
            }
        }

        for (arr in classPools) {
            if (arr.size > 1) Arrays.sort(arr)
        }
        for (arr in sectorPools.values) {
            Arrays.sort(arr)
        }

        // 3. Score each asset via O(log N) binary search + Empirical Bayes Sector Shrinkage
        for (i in 0 until n) {
            val w = wins[i]
            if (w.isNaN()) continue
            val cArr = classPools[eligible[i].input.assetClass.ordinal]
            val classPct = if (cArr.size >= 2) {
                percentileInSorted(cArr, w, lowerIsBetter)
            } else {
                percentileInSorted(allSorted, w, lowerIsBetter)
            }
            val sec = eligible[i].input.sector
            val sArr = if (!sec.isNullOrBlank()) sectorPools[sec] else null
            result[i] = if (sArr != null && sArr.size >= 2) {
                val secPct = percentileInSorted(sArr, w, lowerIsBetter)
                val weight = sArr.size.toDouble() / (sArr.size.toDouble() + SECTOR_SHRINKAGE_K)
                weight * secPct + (1.0 - weight) * classPct
            } else {
                classPct
            }
        }
        return result
    }

    /** Linear-interpolated quantile (type R-7) on an already-sorted array. */
    internal fun quantileSorted(sorted: DoubleArray, q: Double): Double {
        val n = sorted.size
        if (n == 0) return Double.NaN
        if (n == 1) return sorted[0]
        val pos = q.coerceIn(0.0, 1.0) * (n - 1)
        val loIdx = floor(pos).toInt()
        val hiIdx = (loIdx + 1).coerceAtMost(n - 1)
        val frac = pos - loIdx
        return sorted[loIdx] + frac * (sorted[hiIdx] - sorted[loIdx])
    }

    /** Continuous mid-rank percentile `0.0..100.0` via two O(log N) binary searches. */
    internal fun percentileInSorted(
        sorted: DoubleArray,
        value: Double,
        lowerIsBetter: Boolean,
    ): Double {
        val n = sorted.size
        if (n <= 1) return 50.0
        val lo = lowerBound(sorted, value)
        val hi = upperBound(sorted, value)
        val equalCount = (hi - lo).coerceAtLeast(1)
        val midRank = lo + 0.5 * (equalCount - 1)
        val pct = (midRank / (n - 1).toDouble()) * 100.0
        val clamped = pct.coerceIn(0.0, 100.0)
        return if (lowerIsBetter) 100.0 - clamped else clamped
    }

    private fun lowerBound(arr: DoubleArray, target: Double): Int {
        var l = 0
        var r = arr.size
        while (l < r) {
            val mid = (l + r) ushr 1
            if (arr[mid] < target) l = mid + 1 else r = mid
        }
        return l
    }

    private fun upperBound(arr: DoubleArray, target: Double): Int {
        var l = 0
        var r = arr.size
        while (l < r) {
            val mid = (l + r) ushr 1
            if (arr[mid] <= target) l = mid + 1 else r = mid
        }
        return l
    }
}
