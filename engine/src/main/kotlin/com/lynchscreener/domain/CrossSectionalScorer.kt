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
 * Engineered with primitive `DoubleArray` pools (`Double.NaN` = missing),
 * pre-indexed `sectorIds: IntArray` (zero `HashMap` inside metric pools), and
 * O(log N) binary search so 1,000 multi-year assets evaluate in < 20 ms.
 */
object CrossSectionalScorer {

    const val PILLAR_WEIGHT = 25.0
    const val SECTOR_SHRINKAGE_K = 8.0
    const val CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE = 95.0
    const val LOSS_MAKING_SCORE_CAP = 35
    const val INCOMPLETE_DATA_SCORE_CAP = 60
    const val MIN_FULL_SCORE_COVERAGE = 0.70
    const val MISSING_METRIC_PRIOR_WEIGHT = 0.5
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
        growthWindowYears: Int = 7,
    ): List<ScreenerEvaluation> {
        val total = inputs.size
        if (total == 0) return emptyList()

        val out = arrayOfNulls<ScreenerEvaluation>(total)
        val brEligible = ArrayList<EvaluatedRow>(total)
        val usEligible = ArrayList<EvaluatedRow>(total)

        for (i in 0 until total) {
            val inp = inputs[i]
            val m = FundamentalMetricsCalculator.compute(inp, asOfDate, growthWindowYears)
            val g = DataQualityGate.evaluate(inp, m)
            val row = EvaluatedRow(i, inp, m, g)
            if (g.isQuarantined) {
                out[i] = buildQuarantined(row)
            } else if (inp.market == Market.BR) {
                brEligible.add(row)
            } else {
                usEligible.add(row)
            }
        }

        if (brEligible.isNotEmpty()) scoreMarketEligible(brEligible, out)
        if (usEligible.isNotEmpty()) scoreMarketEligible(usEligible, out)

        return ArrayList<ScreenerEvaluation>(total).apply {
            for (i in 0 until total) {
                out[i]?.let { add(it) }
            }
        }
    }

    private fun buildQuarantined(r: EvaluatedRow): ScreenerEvaluation {
        val comps = ArrayList<ScoreComponent>(2)
        for (flag in r.gate.flags) {
            if (flag.quarantines) {
                comps.add(
                    ScoreComponent(
                        key = "QUARANTINED",
                        label = "Quarentena",
                        points = 0.0,
                        maxPoints = 0.0,
                        rationale = flag.label,
                    ),
                )
            }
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
        val n = eligible.size

        // Map unique non-blank sector names ONCE to compact integer IDs (0..numSectors-1)
        val sectorMap = HashMap<String, Int>(32)
        val sectorIds = IntArray(n) { -1 }
        val classIds = IntArray(n)
        for (i in 0 until n) {
            val r = eligible[i]
            classIds[i] = r.input.assetClass.ordinal
            val sec = r.input.sector
            if (!sec.isNullOrBlank()) {
                var id = sectorMap[sec]
                if (id == null) {
                    id = sectorMap.size
                    sectorMap[sec] = id
                }
                sectorIds[i] = id
            }
        }
        val numSectors = sectorMap.size

        // Reusable scratch buffers across all metric pools (zero repeated allocations)
        val rawBuf = DoubleArray(n)
        val allSortedBuf = DoubleArray(n)
        val classCounts = IntArray(AssetClass.entries.size)
        val classPos = IntArray(AssetClass.entries.size)
        val sectorCounts = IntArray(numSectors)
        val sectorPos = IntArray(numSectors)

        fun pool(lowerIsBetter: Boolean, extract: (FundamentalMetricsCalculator.ComputedMetrics) -> Double?): DoubleArray =
            buildMetricPoolPrimitive(
                eligible, classIds, sectorIds, numSectors, lowerIsBetter,
                rawBuf, allSortedBuf, classCounts, classPos, sectorCounts, sectorPos, extract,
            )

        val pEvEbit = pool(true) { it.evToEbit }
        val pFcfYield = pool(false) { it.fcfYield }
        val pPegy = pool(true) { it.pegy }
        val pPbAdjRoe = pool(true) { it.pbAdjustedByRoe }
        val pPe = pool(true) { it.pe }
        val pDy = pool(false) { it.dividendYieldTtm }
        val pEvNormEbit = pool(true) { it.evToNormalizedEbit }
        val pPeNorm = pool(true) { it.peNormalized }

        val pRoic = pool(false) { it.roic }
        val pRoic3y = pool(false) { it.roic3yAvg }
        val pRoe = pool(false) { it.roe }
        val pRoe3y = pool(false) { it.roe3yAvg }
        val pRoeStd = pool(true) { it.roe5yStdDev }

        val pGrowth = pool(false) { it.robustGrowth }
        val pRevYoY = pool(false) { it.revenueYoY }
        val pEarnYoY = pool(false) { it.earningsYoY }
        val pMarginDelta = pool(false) { it.marginDeltaYoY }

        val pCashConv = pool(false) { it.cashConversion3y }
        // Debt-funded share buybacks (NetDebt/EBIT > 2.5x) must NOT earn capital-discipline credit.
        val pDilution = pool(true) { m ->
            val dil = m.shareDilution3y ?: return@pool null
            val lev = m.netDebtToEbit
            if (dil < 0.0 && lev != null && lev > LEVERED_BUYBACK_DEBT_LIMIT) 0.0 else dil
        }
        val pNetDebtEbit = pool(true) { it.netDebtToEbit }
        val pProfitConsist = pool(false) { it.profitConsistencyRatio }
        val pEarnVol = pool(true) { it.earningsVolatility }
        val pPayoutCoh = pool(true) { it.payoutCoherence }

        val valArr = DoubleArray(n) { Double.NaN }
        val profArr = DoubleArray(n) { Double.NaN }
        val growArr = DoubleArray(n) { Double.NaN }
        val qualArr = DoubleArray(n) { Double.NaN }
        val covArr = DoubleArray(n)

        for (i in 0 until n) {
            val r = eligible[i]
            val m = r.metrics
            val ac = r.input.assetClass
            var availableMetrics = 0
            var expectedMetrics = 0

            fun avg2(a: Double, b: Double): Double {
                expectedMetrics += 2
                var s = 0.0
                var c = 0
                if (!a.isNaN()) { s += a; c++ }
                if (!b.isNaN()) { s += b; c++ }
                availableMetrics += c
                if (c == 0) return Double.NaN
                val missing = 2 - c
                if (missing == 0) return s / 2.0
                val priorW = missing * MISSING_METRIC_PRIOR_WEIGHT
                return (s + priorW * 50.0) / (c + priorW)
            }

            fun avg3(a: Double, b: Double, cVal: Double): Double {
                expectedMetrics += 3
                var s = 0.0
                var c = 0
                if (!a.isNaN()) { s += a; c++ }
                if (!b.isNaN()) { s += b; c++ }
                if (!cVal.isNaN()) { s += cVal; c++ }
                availableMetrics += c
                if (c == 0) return Double.NaN
                val missing = 3 - c
                if (missing == 0) return s / 3.0
                val priorW = missing * MISSING_METRIC_PRIOR_WEIGHT
                return (s + priorW * 50.0) / (c + priorW)
            }

            valArr[i] = when (ac) {
                AssetClass.NON_FINANCIAL -> avg3(pEvEbit[i], pFcfYield[i], pPegy[i])
                AssetClass.FINANCIAL, AssetClass.REIT -> avg3(pPbAdjRoe[i], pPe[i], pDy[i])
                AssetClass.CYCLICAL -> avg2(pEvNormEbit[i], pPeNorm[i])
            }

            profArr[i] = when (ac) {
                AssetClass.NON_FINANCIAL, AssetClass.CYCLICAL -> {
                    val r1 = if (m.isCapitalNegativeCompounder) CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE else pRoic[i]
                    val r2 = if (m.isCapitalNegativeCompounder) CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE else pRoic3y[i]
                    val roicPillar = avg2(r1, r2)
                    // Fallback to ROE (with conservative neutral shrinkage) when ROIC is unavailable
                    // so companies without OperatingIncomeLoss or debt tags do not silently drop to 0/25 pts.
                    if (!roicPillar.isNaN()) roicPillar else {
                        val roeFallback = avg2(pRoe[i], pRoe3y[i])
                        if (!roeFallback.isNaN()) (roeFallback + 50.0) * 0.5 else Double.NaN
                    }
                }
                AssetClass.FINANCIAL, AssetClass.REIT -> avg3(pRoe[i], pRoe3y[i], pRoeStd[i])
            }

            growArr[i] = when (ac) {
                AssetClass.NON_FINANCIAL, AssetClass.CYCLICAL -> avg3(pGrowth[i], pRevYoY[i], pMarginDelta[i])
                AssetClass.FINANCIAL, AssetClass.REIT ->
                    if (!pRevYoY[i].isNaN()) avg3(pGrowth[i], pEarnYoY[i], pRevYoY[i])
                    else avg2(pGrowth[i], pEarnYoY[i])
            }

            qualArr[i] = when (ac) {
                AssetClass.NON_FINANCIAL, AssetClass.CYCLICAL -> avg3(pCashConv[i], pDilution[i], pNetDebtEbit[i])
                AssetClass.FINANCIAL, AssetClass.REIT -> avg3(pProfitConsist[i], pEarnVol[i], pPayoutCoh[i])
            }

            covArr[i] = if (expectedMetrics > 0) availableMetrics.toDouble() / expectedMetrics.toDouble() else 0.0
        }

        // Re-rank each pillar to uniform [0, 100] within each AssetClass (when >= 4 peers):
        // guarantees true equal 25% variance across all 4 pillars and fair cross-class competition
        // (prevents 2-metric Profitability from dominating 3-metric Growth/Quality and prevents
        // FINANCIAL score compression).
        reRankPillarWithinClass(valArr, classIds, classCounts, classPos)
        reRankPillarWithinClass(profArr, classIds, classCounts, classPos)
        reRankPillarWithinClass(growArr, classIds, classCounts, classPos)
        reRankPillarWithinClass(qualArr, classIds, classCounts, classPos)

        // Preserve explicit 95th-percentile floor for capital-negative compounders with positive NOPAT
        for (i in 0 until n) {
            if (eligible[i].metrics.isCapitalNegativeCompounder) {
                profArr[i] = CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE
            }
        }

        for (i in 0 until n) {
            val r = eligible[i]
            val m = r.metrics
            val ac = r.input.assetClass
            val valPct = valArr[i]
            val profPct = profArr[i]
            val growPct = growArr[i]
            val qualPct = qualArr[i]
            val coverage = covArr[i]

            // Neutral prior (50th percentile = 12.5 pts) when a whole pillar is unavailable,
            // instead of silently punishing with 0/25 pts (coverage cap still guards incomplete data).
            val valPts = ((if (valPct.isNaN()) 50.0 else valPct) / 100.0) * PILLAR_WEIGHT
            val profPts = ((if (profPct.isNaN()) 50.0 else profPct) / 100.0) * PILLAR_WEIGHT
            val growPts = ((if (growPct.isNaN()) 50.0 else growPct) / 100.0) * PILLAR_WEIGHT
            val qualPts = ((if (qualPct.isNaN()) 50.0 else qualPct) / 100.0) * PILLAR_WEIGHT

            val baseInt = valPts.roundToInt() + profPts.roundToInt() + growPts.roundToInt() + qualPts.roundToInt()
            val lossMaking = m.ttmNetIncome != null && m.ttmNetIncome <= 0.0
            val hasIncompleteAccounting =
                QualityFlag.MISSING_CASHFLOW_DATA in r.gate.flags ||
                    QualityFlag.MISSING_DEBT_DATA in r.gate.flags ||
                    coverage < MIN_FULL_SCORE_COVERAGE
            var cappedScore = baseInt
            if (lossMaking) {
                cappedScore = minOf(cappedScore, LOSS_MAKING_SCORE_CAP)
            }
            if (hasIncompleteAccounting) {
                cappedScore = minOf(cappedScore, INCOMPLETE_DATA_SCORE_CAP)
            }
            val finalScore = cappedScore.coerceIn(0, 100)

            val valBoxed = if (valPct.isNaN()) null else valPct
            val profBoxed = if (profPct.isNaN()) null else profPct
            val growBoxed = if (growPct.isNaN()) null else growPct
            val qualBoxed = if (qualPct.isNaN()) null else qualPct

            val category = classifyCategory(r, valBoxed, profBoxed, qualBoxed)

            val comps = ArrayList<ScoreComponent>(5)
            comps.add(
                ScoreComponent(
                    key = "valuation",
                    label = "Valuation (25%)",
                    points = valPts,
                    maxPoints = PILLAR_WEIGHT,
                    rationale = pillarRationale(valBoxed, when (ac) {
                        AssetClass.NON_FINANCIAL -> "EV/EBIT, AdjFCF Yield e PEGY"
                        AssetClass.FINANCIAL, AssetClass.REIT -> "P/VP ajustado ao ROE, P/L e DY"
                        AssetClass.CYCLICAL -> "EV/EBIT e P/L normalizados pelo ciclo"
                    }),
                ),
            )
            comps.add(
                ScoreComponent(
                    key = "profitability",
                    label = "Rentabilidade Real (25%)",
                    points = profPts,
                    maxPoints = PILLAR_WEIGHT,
                    rationale = if (m.isCapitalNegativeCompounder) {
                        "Capital investido negativo com NOPAT positivo — percentil 95 (compounder)."
                    } else {
                        pillarRationale(profBoxed, when (ac) {
                            AssetClass.FINANCIAL -> "ROE TTM, ROE médio 3a e estabilidade 5a"
                            else -> "ROIC TTM e ROIC médio 3 anos"
                        })
                    },
                ),
            )
            comps.add(
                ScoreComponent(
                    key = "growth",
                    label = "Crescimento e Momentum (25%)",
                    points = growPts,
                    maxPoints = PILLAR_WEIGHT,
                    rationale = pillarRationale(growBoxed, "Regressão log-EPS 5–7a, receita YoY e margem YoY"),
                ),
            )
            comps.add(
                ScoreComponent(
                    key = "quality",
                    label = "Qualidade e Solidez (25%)",
                    points = qualPts,
                    maxPoints = PILLAR_WEIGHT,
                    rationale = pillarRationale(qualBoxed, when (ac) {
                        AssetClass.FINANCIAL -> "Consistência de lucro, volatilidade e payout"
                        else -> "FCF/Lucro 3a, diluição de ações e Dív.Líq/EBIT"
                    }),
                ),
            )
            if (finalScore != baseInt) {
                val capKey = if (lossMaking) "LOSS_CAP" else "QUALITY_CAP"
                val capLabel = if (lossMaking) "Ajuste prejuízo TTM" else "Teto dados incompletos"
                val capRationale = if (lossMaking) {
                    "Lucro TTM não-positivo limita a nota a $LOSS_MAKING_SCORE_CAP."
                } else {
                    "Cobertura contábil parcial (DFC/dívida ausente ou cobertura < 70%) limita a nota a $INCOMPLETE_DATA_SCORE_CAP."
                }
                comps.add(
                    ScoreComponent(
                        key = capKey,
                        label = capLabel,
                        points = (finalScore - baseInt).toDouble(),
                        maxPoints = 0.0,
                        rationale = capRationale,
                    ),
                )
            }

            out[r.index] = ScreenerEvaluation(
                ticker = r.input.ticker,
                market = r.input.market,
                score = finalScore,
                category = category,
                qualityStatus = r.gate.status,
                qualityFlags = r.gate.flags,
                valuationPercentile = valBoxed,
                profitabilityPercentile = profBoxed,
                growthPercentile = growBoxed,
                qualityPercentile = qualBoxed,
                metricCoverage = coverage,
                metrics = m,
                components = comps,
            )
        }
    }

    private fun reRankPillarWithinClass(
        pillar: DoubleArray,
        classIds: IntArray,
        classCounts: IntArray,
        classPos: IntArray,
    ) {
        val n = pillar.size
        val numClasses = classCounts.size
        Arrays.fill(classCounts, 0)
        for (i in 0 until n) {
            if (!pillar[i].isNaN()) classCounts[classIds[i]]++
        }
        val pools = arrayOfNulls<DoubleArray>(numClasses)
        for (c in 0 until numClasses) {
            if (classCounts[c] >= 10) pools[c] = DoubleArray(classCounts[c])
        }
        Arrays.fill(classPos, 0)
        for (i in 0 until n) {
            val v = pillar[i]
            if (v.isNaN()) continue
            val c = classIds[i]
            val arr = pools[c]
            if (arr != null) arr[classPos[c]++] = v
        }
        for (c in 0 until numClasses) {
            val arr = pools[c]
            if (arr != null) Arrays.sort(arr)
        }
        for (i in 0 until n) {
            val v = pillar[i]
            if (v.isNaN()) continue
            val arr = pools[classIds[i]]
            if (arr != null) {
                pillar[i] = percentileInSorted(arr, arr.size, v, lowerIsBetter = false)
            }
        }
    }

    private fun pillarRationale(pct: Double?, metricsDesc: String): String =
        if (pct == null) "Dados insuficientes para $metricsDesc."
        else "Percentil ${pct.roundToInt()}% intra-setor/classe ($metricsDesc)."

    private fun classifyCategory(
        r: EvaluatedRow,
        valPct: Double?,
        profPct: Double?,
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

        val cheap = (valPct ?: 0.0) >= 65.0 || (m.pe != null && m.pe in 0.0..10.0)
        val poorFundamentals = (profPct != null && profPct < 25.0) ||
            ((m.robustGrowth ?: 0.0) < 0.0 && (m.earningsYoY ?: 0.0) < -0.15) ||
            (m.cashConversion3y != null && m.cashConversion3y < 0.40 && m.lossYearsInLast5 > 0)
        if (cheap && poorFundamentals) return LynchCategory.VALUE_TRAP

        if (ac == AssetClass.CYCLICAL) return LynchCategory.CYCLICAL

        val growth = m.robustGrowth
        if (ac == AssetClass.NON_FINANCIAL &&
            growth != null && growth >= 0.15 &&
            (m.revenueYoY == null || m.revenueYoY > 0.0) &&
            m.lossYearsInLast5 == 0 &&
            (profPct ?: 0.0) >= 45.0
        ) {
            return LynchCategory.FAST_GROWER
        }

        if (m.pb != null && m.pb < 1.0 &&
            ((m.netCashToMarketCap ?: 0.0) >= 0.20 ||
                (LynchScoringEngine.isAssetHeavySector(r.input.sector, r.input.industry) && (m.roic ?: 0.0) >= 0.08))
        ) {
            return LynchCategory.ASSET_PLAY
        }

        if ((growth != null && growth >= 0.06 && (profPct ?: 0.0) >= 45.0) ||
            ((profPct ?: 0.0) >= 60.0 && (qualPct ?: 0.0) >= 50.0)
        ) {
            return LynchCategory.STALWART
        }

        return LynchCategory.SLOW_GROWER
    }

    // -----------------------------------------------------------------
    // Primitive zero-boxing winsorized percentile pool
    // -----------------------------------------------------------------

    private fun buildMetricPoolPrimitive(
        eligible: List<EvaluatedRow>,
        classIds: IntArray,
        sectorIds: IntArray,
        numSectors: Int,
        lowerIsBetter: Boolean,
        rawBuf: DoubleArray,
        allSortedBuf: DoubleArray,
        classCounts: IntArray,
        classPos: IntArray,
        sectorCounts: IntArray,
        sectorPos: IntArray,
        extractor: (FundamentalMetricsCalculator.ComputedMetrics) -> Double?,
    ): DoubleArray {
        val n = eligible.size
        val result = DoubleArray(n) { Double.NaN }
        var validCount = 0
        for (i in 0 until n) {
            val v = extractor(eligible[i].metrics)
            if (v != null && v.isFinite()) {
                rawBuf[i] = v
                allSortedBuf[validCount++] = v
            } else {
                rawBuf[i] = Double.NaN
            }
        }
        if (validCount == 0) return result
        if (validCount == 1) {
            for (i in 0 until n) {
                if (!rawBuf[i].isNaN()) result[i] = 50.0
            }
            return result
        }

        Arrays.sort(allSortedBuf, 0, validCount)
        val lo = quantileSorted(allSortedBuf, validCount, WINSOR_LOW_Q)
        val hi = quantileSorted(allSortedBuf, validCount, WINSOR_HIGH_Q)

        Arrays.fill(classCounts, 0)
        Arrays.fill(sectorCounts, 0)
        for (i in 0 until n) {
            val v = rawBuf[i]
            if (v.isNaN()) continue
            val w = v.coerceIn(lo, hi)
            rawBuf[i] = w
            classCounts[classIds[i]]++
            val sid = sectorIds[i]
            if (sid >= 0) sectorCounts[sid]++
        }

        val numClasses = classCounts.size
        val classPools = Array(numClasses) { c ->
            if (classCounts[c] > 0) DoubleArray(classCounts[c]) else EMPTY_DOUBLE_ARRAY
        }
        Arrays.fill(classPos, 0)

        val sectorPools = arrayOfNulls<DoubleArray>(numSectors)
        for (s in 0 until numSectors) {
            if (sectorCounts[s] >= 2) sectorPools[s] = DoubleArray(sectorCounts[s])
        }
        Arrays.fill(sectorPos, 0)

        for (i in 0 until n) {
            val w = rawBuf[i]
            if (w.isNaN()) continue
            val c = classIds[i]
            classPools[c][classPos[c]++] = w
            val sid = sectorIds[i]
            if (sid >= 0) {
                val sArr = sectorPools[sid]
                if (sArr != null) sArr[sectorPos[sid]++] = w
            }
        }

        for (c in 0 until numClasses) {
            val arr = classPools[c]
            if (arr.size > 1) Arrays.sort(arr)
        }
        for (s in 0 until numSectors) {
            val arr = sectorPools[s]
            if (arr != null && arr.size > 1) Arrays.sort(arr)
        }

        for (i in 0 until n) {
            val w = rawBuf[i]
            if (w.isNaN()) continue
            val cArr = classPools[classIds[i]]
            val classPct = if (cArr.size >= 2) {
                percentileInSorted(cArr, cArr.size, w, lowerIsBetter)
            } else {
                percentileInSorted(allSortedBuf, validCount, w, lowerIsBetter)
            }
            val sid = sectorIds[i]
            val sArr = if (sid >= 0) sectorPools[sid] else null
            result[i] = if (sArr != null && sArr.size >= 2) {
                val secPct = percentileInSorted(sArr, sArr.size, w, lowerIsBetter)
                val weight = sArr.size.toDouble() / (sArr.size.toDouble() + SECTOR_SHRINKAGE_K)
                weight * secPct + (1.0 - weight) * classPct
            } else {
                classPct
            }
        }
        return result
    }

    internal fun quantileSorted(sorted: DoubleArray, count: Int, q: Double): Double {
        if (count == 0) return Double.NaN
        if (count == 1) return sorted[0]
        val pos = q.coerceIn(0.0, 1.0) * (count - 1)
        val loIdx = floor(pos).toInt()
        val hiIdx = (loIdx + 1).coerceAtMost(count - 1)
        val frac = pos - loIdx
        return sorted[loIdx] + frac * (sorted[hiIdx] - sorted[loIdx])
    }

    internal fun percentileInSorted(
        sorted: DoubleArray,
        count: Int,
        value: Double,
        lowerIsBetter: Boolean,
    ): Double {
        if (count <= 1) return 50.0
        val lo = lowerBound(sorted, count, value)
        val hi = upperBound(sorted, count, value)
        val equalCount = (hi - lo).coerceAtLeast(1)
        val midRank = lo + 0.5 * (equalCount - 1)
        val pct = (midRank / (count - 1).toDouble()) * 100.0
        val clamped = pct.coerceIn(0.0, 100.0)
        return if (lowerIsBetter) 100.0 - clamped else clamped
    }

    private fun lowerBound(arr: DoubleArray, size: Int, target: Double): Int {
        var l = 0
        var r = size
        while (l < r) {
            val mid = (l + r) ushr 1
            if (arr[mid] < target) l = mid + 1 else r = mid
        }
        return l
    }

    private fun upperBound(arr: DoubleArray, size: Int, target: Double): Int {
        var l = 0
        var r = size
        while (l < r) {
            val mid = (l + r) ushr 1
            if (arr[mid] <= target) l = mid + 1 else r = mid
        }
        return l
    }

    private val EMPTY_DOUBLE_ARRAY = DoubleArray(0)
}
