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

    /**
     * Sector blending is OFF: ranking is vs. the AssetClass peer group only. Sector shrinkage (K=8) was
     * the worst variant on the 2016–2020 diagnostic window (negative US IC, Q5-Q1 < 0) — see ablation.
     */
    const val USE_SECTOR_BLEND = false

    // Universal downside-risk score caps (same for BR and US; chosen on 2016–2020 diagnostic window only).
    const val VALUE_TRAP_SCORE_CAP = 50
    const val NEGATIVE_CASH_CONVERSION_SCORE_CAP = 48
    const val LOW_CASH_CONVERSION_LIMIT = 0.40
    const val LOW_CASH_CONVERSION_SCORE_CAP = 62
    const val HIGH_LEVERAGE_NET_DEBT_EBIT = 4.0
    const val HIGH_LEVERAGE_SCORE_CAP = 60

    // Growth gate: negative robust growth cannot earn a high growth percentile.
    const val GROWTH_GATE_SEVERE = -0.10
    const val GROWTH_GATE_SEVERE_BONUS = 5.0
    const val GROWTH_GATE_SEVERE_CEIL = 35.0
    const val GROWTH_GATE_MILD_BONUS = 10.0
    const val GROWTH_GATE_MILD_CEIL = 45.0

    // GARP: PEGY carries half of the NON_FINANCIAL valuation pillar.
    private const val W_GARP_PEGY = 0.50
    private const val W_GARP_OTHER = 0.25

    private const val M_EV_EBIT = 0
    private const val M_FCF_YIELD = 1
    private const val M_PEGY = 2
    private const val M_PB_ADJ_ROE = 3
    private const val M_PE = 4
    private const val M_DY = 5
    private const val M_EV_NORM_EBIT = 6
    private const val M_PE_NORM = 7
    private const val M_ROIC = 8
    private const val M_ROIC_3Y = 9
    private const val M_ROE = 10
    private const val M_ROE_3Y = 11
    private const val M_ROE_STD = 12
    private const val M_GROWTH = 13
    private const val M_REV_YOY = 14
    private const val M_EARN_YOY = 15
    private const val M_MARGIN_DELTA = 16
    private const val M_CASH_CONV = 17
    private const val M_DILUTION = 18
    private const val M_NET_DEBT_EBIT = 19
    private const val M_PROFIT_CONSIST = 20
    private const val M_EARN_VOL = 21
    private const val M_PAYOUT_COH = 22
    private const val M_PB = 23

    private const val RAT_VAL_NF = 0
    private const val RAT_VAL_FIN = 1
    private const val RAT_VAL_CYC = 2
    private const val RAT_PROF_FIN = 3
    private const val RAT_PROF_NF = 4
    private const val RAT_GROWTH = 5
    private const val RAT_QUAL_FIN = 6
    private const val RAT_QUAL_NF = 7
    private const val RAT_VAL_CYC2 = 8
    private const val RAT_PROF_CYC = 9
    private const val RAT_GROWTH_CYC = 10
    private const val RAT_QUAL_CYC = 11

    private val RATIONALE_DESCS = arrayOf(
        "PEGY (50%), EV/EBIT e AdjFCF Yield",
        "P/VP ajustado ao ROE, PEGY (ou P/L) e DY",
        "EV/EBIT e P/L normalizados pelo ciclo",
        "ROE TTM, ROE médio 3a e estabilidade 5a",
        "ROIC TTM e ROIC médio 3 anos",
        "Regressão log-EPS 5–7a, receita YoY e margem YoY",
        "Consistência de lucro, volatilidade e payout",
        "FCF/Lucro 3a, diluição de ações e Dív.Líq/EBIT",
        "P/VP (50%), EV/EBIT e AdjFCF Yield",
        "Consistência de lucro e ROE",
        "Regressão log-EPS 5–7a e margem YoY",
        "Dív.Líq/EBIT, FCF/Lucro 3a e consistência de lucro",
    )

    private val INSUFFICIENT_RATIONALE = Array(RATIONALE_DESCS.size) { i ->
        "Dados insuficientes para ${RATIONALE_DESCS[i]}."
    }

    private val RATIONALE_TABLES = Array(RATIONALE_DESCS.size) { idx ->
        val desc = RATIONALE_DESCS[idx]
        Array(101) { p -> "Percentil $p% intra-setor/classe ($desc)." }
    }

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
        val numClasses = AssetClass.entries.size

        // Reusable scratch buffers shared across ALL 22 metric pools & 4 pillar re-ranks (zero repeated pool allocations)
        val scratch = PoolScratch(
            rawBuf = DoubleArray(n),
            allSortedBuf = DoubleArray(n),
            classBuf = DoubleArray(n),
            sectorBuf = DoubleArray(n),
            classCounts = IntArray(numClasses),
            classStarts = IntArray(numClasses),
            classOffsets = IntArray(numClasses),
            sectorCounts = IntArray(numSectors),
            sectorStarts = IntArray(numSectors),
            sectorOffsets = IntArray(numSectors),
            numSectors = numSectors,
        )

        val pEvEbit = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_EV_EBIT)
        val pFcfYield = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_FCF_YIELD)
        val pPegy = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_PEGY)
        val pPbAdjRoe = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_PB_ADJ_ROE)
        val pPe = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_PE)
        val pDy = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_DY)
        val pEvNormEbit = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_EV_NORM_EBIT)
        val pPeNorm = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_PE_NORM)

        val pRoic = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_ROIC)
        val pRoic3y = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_ROIC_3Y)
        val pRoe = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_ROE)
        val pRoe3y = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_ROE_3Y)
        val pRoeStd = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_ROE_STD)

        val pGrowth = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_GROWTH)
        val pRevYoY = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_REV_YOY)
        val pEarnYoY = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_EARN_YOY)
        val pMarginDelta = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_MARGIN_DELTA)

        val pCashConv = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_CASH_CONV)
        val pDilution = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_DILUTION)
        val pNetDebtEbit = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_NET_DEBT_EBIT)
        val pProfitConsist = buildMetricPoolPrimitive(eligible, classIds, sectorIds, false, scratch, M_PROFIT_CONSIST)
        val pEarnVol = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_EARN_VOL)
        val pPayoutCoh = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_PAYOUT_COH)
        val pPb = buildMetricPoolPrimitive(eligible, classIds, sectorIds, true, scratch, M_PB)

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

            valArr[i] = when (ac) {
                AssetClass.NON_FINANCIAL -> {
                    val a = pEvEbit[i]; val b = pFcfYield[i]; val c = pPegy[i]
                    expectedMetrics += 3
                    availableMetrics += countValid3(a, b, c)
                    combineWeighted3(c, W_GARP_PEGY, a, W_GARP_OTHER, b, W_GARP_OTHER)
                }
                AssetClass.FINANCIAL, AssetClass.REIT -> {
                    val a = pPbAdjRoe[i]
                    val b = if (!pPegy[i].isNaN()) pPegy[i] else pPe[i]
                    val c = pDy[i]
                    expectedMetrics += 3
                    availableMetrics += countValid3(a, b, c)
                    combine3(a, b, c)
                }
                AssetClass.CYCLICAL -> {
                    val a = pPb[i]; val b = pEvEbit[i]; val c = pFcfYield[i]
                    expectedMetrics += 3
                    availableMetrics += countValid3(a, b, c)
                    combineWeighted3(a, W_GARP_PEGY, b, W_GARP_OTHER, c, W_GARP_OTHER)
                }
            }

            profArr[i] = when (ac) {
                AssetClass.CYCLICAL -> {
                    val a = pProfitConsist[i]; val b = pRoe[i]
                    expectedMetrics += 2
                    availableMetrics += countValid2(a, b)
                    combine2(a, b)
                }
                AssetClass.NON_FINANCIAL -> {
                    val r1 = if (m.isCapitalNegativeCompounder) CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE else pRoic[i]
                    val r2 = if (m.isCapitalNegativeCompounder) CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE else pRoic3y[i]
                    expectedMetrics += 2
                    val roicCnt = countValid2(r1, r2)
                    val roicPillar = combine2(r1, r2)
                    // Fallback to ROE (with conservative neutral shrinkage) when ROIC is unavailable
                    // so companies without OperatingIncomeLoss or debt tags do not silently drop to 0/25 pts.
                    if (!roicPillar.isNaN()) {
                        availableMetrics += roicCnt
                        roicPillar
                    } else {
                        val re1 = pRoe[i]; val re2 = pRoe3y[i]
                        expectedMetrics += 2
                        availableMetrics += countValid2(re1, re2)
                        val roeFallback = combine2(re1, re2)
                        if (!roeFallback.isNaN()) (roeFallback + 50.0) * 0.5 else Double.NaN
                    }
                }
                AssetClass.FINANCIAL, AssetClass.REIT -> {
                    val a = pRoe[i]; val b = pRoe3y[i]; val c = pRoeStd[i]
                    expectedMetrics += 3
                    availableMetrics += countValid3(a, b, c)
                    combine3(a, b, c)
                }
            }

            growArr[i] = when (ac) {
                AssetClass.CYCLICAL -> {
                    val a = pGrowth[i]; val b = pMarginDelta[i]
                    expectedMetrics += 2
                    availableMetrics += countValid2(a, b)
                    combine2(a, b)
                }
                AssetClass.NON_FINANCIAL -> {
                    val a = pGrowth[i]; val b = pRevYoY[i]; val c = pMarginDelta[i]
                    expectedMetrics += 3
                    availableMetrics += countValid3(a, b, c)
                    combine3(a, b, c)
                }
                AssetClass.FINANCIAL, AssetClass.REIT -> {
                    val a = pGrowth[i]; val b = pEarnYoY[i]; val c = pRevYoY[i]
                    if (!c.isNaN()) {
                        expectedMetrics += 3
                        availableMetrics += countValid3(a, b, c)
                        combine3(a, b, c)
                    } else {
                        expectedMetrics += 2
                        availableMetrics += countValid2(a, b)
                        combine2(a, b)
                    }
                }
            }

            qualArr[i] = when (ac) {
                AssetClass.CYCLICAL -> {
                    val a = pNetDebtEbit[i]; val b = pCashConv[i]; val c = pProfitConsist[i]
                    expectedMetrics += 3
                    availableMetrics += countValid3(a, b, c)
                    combine3(a, b, c)
                }
                AssetClass.NON_FINANCIAL -> {
                    val a = pCashConv[i]; val b = pDilution[i]; val c = pNetDebtEbit[i]
                    expectedMetrics += 3
                    availableMetrics += countValid3(a, b, c)
                    combine3(a, b, c)
                }
                AssetClass.FINANCIAL, AssetClass.REIT -> {
                    val a = pProfitConsist[i]; val b = pEarnVol[i]; val c = pPayoutCoh[i]
                    expectedMetrics += 3
                    availableMetrics += countValid3(a, b, c)
                    combine3(a, b, c)
                }
            }

            covArr[i] = if (expectedMetrics > 0) availableMetrics.toDouble() / expectedMetrics.toDouble() else 0.0
        }

        // Re-rank each pillar to uniform [0, 100] within each AssetClass (when >= 10 peers)
        reRankPillarWithinClass(valArr, classIds, scratch)
        reRankPillarWithinClass(profArr, classIds, scratch)
        reRankPillarWithinClass(growArr, classIds, scratch)
        reRankPillarWithinClass(qualArr, classIds, scratch)

        // Growth gate: a company whose robust EPS growth is negative cannot earn a high growth percentile.
        for (i in 0 until n) {
            val g = eligible[i].metrics.robustGrowth
            val gp = pGrowth[i]
            if (g != null && g < 0.0 && !growArr[i].isNaN() && !gp.isNaN()) {
                val ceil = if (g < GROWTH_GATE_SEVERE) {
                    minOf(gp + GROWTH_GATE_SEVERE_BONUS, GROWTH_GATE_SEVERE_CEIL)
                } else {
                    minOf(gp + GROWTH_GATE_MILD_BONUS, GROWTH_GATE_MILD_CEIL)
                }
                growArr[i] = minOf(growArr[i], ceil)
            }
        }

        // Preserve explicit 95th-percentile floor for capital-negative compounders with positive NOPAT
        for (i in 0 until n) {
            if (eligible[i].metrics.isCapitalNegativeCompounder) {
                profArr[i] = CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE
            }
        }

        emitEligibleEvaluations(eligible, valArr, profArr, growArr, qualArr, covArr, out)
    }

    private fun emitEligibleEvaluations(
        eligible: List<EvaluatedRow>,
        valArr: DoubleArray,
        profArr: DoubleArray,
        growArr: DoubleArray,
        qualArr: DoubleArray,
        covArr: DoubleArray,
        out: Array<ScreenerEvaluation?>,
    ) {
        val n = eligible.size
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

            val valBoxed = if (valPct.isNaN()) null else valPct
            val profBoxed = if (profPct.isNaN()) null else profPct
            val growBoxed = if (growPct.isNaN()) null else growPct
            val qualBoxed = if (qualPct.isNaN()) null else qualPct

            val category = classifyCategory(r, valBoxed, profBoxed, qualBoxed)

            // Universal downside-risk caps (value trap, negative / low FCF conversion, high leverage).
            val preRiskScore = cappedScore
            if (category == LynchCategory.VALUE_TRAP) {
                cappedScore = minOf(cappedScore, VALUE_TRAP_SCORE_CAP)
            }
            if (ac == AssetClass.NON_FINANCIAL || ac == AssetClass.CYCLICAL) {
                val cc = m.cashConversion3y
                if (cc != null) {
                    if (cc < 0.0) {
                        cappedScore = minOf(cappedScore, NEGATIVE_CASH_CONVERSION_SCORE_CAP)
                    } else if (cc < LOW_CASH_CONVERSION_LIMIT) {
                        cappedScore = minOf(cappedScore, LOW_CASH_CONVERSION_SCORE_CAP)
                    }
                }
                val lev = m.netDebtToEbit
                if (lev != null && lev > HIGH_LEVERAGE_NET_DEBT_EBIT) {
                    cappedScore = minOf(cappedScore, HIGH_LEVERAGE_SCORE_CAP)
                }
            }
            val riskCapped = cappedScore < preRiskScore
            val finalScore = cappedScore.coerceIn(0, 100)

            val comps = ArrayList<ScoreComponent>(if (finalScore != baseInt) 5 else 4)
            comps.add(
                ScoreComponent(
                    key = "valuation",
                    label = "Valuation (25%)",
                    points = valPts,
                    maxPoints = PILLAR_WEIGHT,
                    rationale = cachedRationale(
                        valPct,
                        when (ac) {
                            AssetClass.NON_FINANCIAL -> RAT_VAL_NF
                            AssetClass.FINANCIAL, AssetClass.REIT -> RAT_VAL_FIN
                            AssetClass.CYCLICAL -> RAT_VAL_CYC2
                        },
                    ),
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
                        cachedRationale(
                            profPct,
                            when (ac) {
                                AssetClass.FINANCIAL, AssetClass.REIT -> RAT_PROF_FIN
                                AssetClass.CYCLICAL -> RAT_PROF_CYC
                                else -> RAT_PROF_NF
                            },
                        )
                    },
                ),
            )
            comps.add(
                ScoreComponent(
                    key = "growth",
                    label = "Crescimento e Momentum (25%)",
                    points = growPts,
                    maxPoints = PILLAR_WEIGHT,
                    rationale = cachedRationale(growPct, if (ac == AssetClass.CYCLICAL) RAT_GROWTH_CYC else RAT_GROWTH),
                ),
            )
            comps.add(
                ScoreComponent(
                    key = "quality",
                    label = "Qualidade e Solidez (25%)",
                    points = qualPts,
                    maxPoints = PILLAR_WEIGHT,
                    rationale = cachedRationale(
                        qualPct,
                        when (ac) {
                            AssetClass.FINANCIAL, AssetClass.REIT -> RAT_QUAL_FIN
                            AssetClass.CYCLICAL -> RAT_QUAL_CYC
                            else -> RAT_QUAL_NF
                        },
                    ),
                ),
            )
            if (finalScore != baseInt) {
                val riskDominates = riskCapped && !lossMaking
                val capKey = if (lossMaking) "LOSS_CAP" else if (riskDominates) "RISK_CAP" else "QUALITY_CAP"
                val capLabel = if (lossMaking) "Ajuste prejuízo TTM" else if (riskDominates) "Teto risco (armadilha/caixa/alavancagem)" else "Teto dados incompletos"
                val capRationale = if (lossMaking) {
                    "Lucro TTM não-positivo limita a nota a $LOSS_MAKING_SCORE_CAP."
                } else if (riskDominates) {
                    "Armadilha de valor, conversão de caixa 3a negativa/baixa ou Dív.Líq/EBIT > $HIGH_LEVERAGE_NET_DEBT_EBIT limitam a nota."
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

    private inline fun countValid2(a: Double, b: Double): Int =
        (if (a.isNaN()) 0 else 1) + (if (b.isNaN()) 0 else 1)

    private inline fun countValid3(a: Double, b: Double, c: Double): Int =
        (if (a.isNaN()) 0 else 1) + (if (b.isNaN()) 0 else 1) + (if (c.isNaN()) 0 else 1)

    private fun combine2(a: Double, b: Double): Double {
        var s = 0.0
        var c = 0
        if (!a.isNaN()) { s += a; c++ }
        if (!b.isNaN()) { s += b; c++ }
        if (c == 0) return Double.NaN
        if (c == 2) return s * 0.5
        val priorW = MISSING_METRIC_PRIOR_WEIGHT
        return (s + priorW * 50.0) / (c + priorW)
    }

    private fun combine3(a: Double, b: Double, cVal: Double): Double {
        var s = 0.0
        var c = 0
        if (!a.isNaN()) { s += a; c++ }
        if (!b.isNaN()) { s += b; c++ }
        if (!cVal.isNaN()) { s += cVal; c++ }
        if (c == 0) return Double.NaN
        if (c == 3) return s / 3.0
        val priorW = (3 - c) * MISSING_METRIC_PRIOR_WEIGHT
        return (s + priorW * 50.0) / (c + priorW)
    }

    private fun combineWeighted3(a: Double, wa: Double, b: Double, wb: Double, c: Double, wc: Double): Double {
        var s = 0.0
        var wp = 0.0
        var wm = 0.0
        if (!a.isNaN()) { s += a * wa; wp += wa } else wm += wa
        if (!b.isNaN()) { s += b * wb; wp += wb } else wm += wb
        if (!c.isNaN()) { s += c * wc; wp += wc } else wm += wc
        if (wp == 0.0) return Double.NaN
        if (wm == 0.0) return s / wp
        val priorW = wm * MISSING_METRIC_PRIOR_WEIGHT
        return (s + priorW * 50.0) / (wp + priorW)
    }

    private fun reRankPillarWithinClass(
        pillar: DoubleArray,
        classIds: IntArray,
        scratch: PoolScratch,
    ) {
        val n = pillar.size
        val classCounts = scratch.classCounts
        val classStarts = scratch.classStarts
        val classOffsets = scratch.classOffsets
        val classBuf = scratch.classBuf
        val numClasses = classCounts.size
        Arrays.fill(classCounts, 0)
        for (i in 0 until n) {
            if (!pillar[i].isNaN()) classCounts[classIds[i]]++
        }
        var off = 0
        for (c in 0 until numClasses) {
            classStarts[c] = off
            classOffsets[c] = off
            off += classCounts[c]
        }
        for (i in 0 until n) {
            val v = pillar[i]
            if (!v.isNaN()) classBuf[classOffsets[classIds[i]]++] = v
        }
        for (c in 0 until numClasses) {
            val cnt = classCounts[c]
            if (cnt >= 10) Arrays.sort(classBuf, classStarts[c], classStarts[c] + cnt)
        }
        for (i in 0 until n) {
            val v = pillar[i]
            if (v.isNaN()) continue
            val c = classIds[i]
            val cnt = classCounts[c]
            if (cnt >= 10) {
                pillar[i] = percentileInSortedRange(classBuf, classStarts[c], cnt, v, lowerIsBetter = false)
            }
        }
    }

    private fun cachedRationale(pct: Double, descIdx: Int): String =
        if (pct.isNaN()) INSUFFICIENT_RATIONALE[descIdx]
        else RATIONALE_TABLES[descIdx][pct.roundToInt().coerceIn(0, 100)]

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

    private class PoolScratch(
        val rawBuf: DoubleArray,
        val allSortedBuf: DoubleArray,
        val classBuf: DoubleArray,
        val sectorBuf: DoubleArray,
        val classCounts: IntArray,
        val classStarts: IntArray,
        val classOffsets: IntArray,
        val sectorCounts: IntArray,
        val sectorStarts: IntArray,
        val sectorOffsets: IntArray,
        val numSectors: Int,
    )

    private fun extractMetricPrimitive(
        m: FundamentalMetricsCalculator.ComputedMetrics,
        metricId: Int,
    ): Double {
        val raw: Double? = when (metricId) {
            M_EV_EBIT -> m.evToEbit
            M_FCF_YIELD -> m.fcfYield
            M_PEGY -> m.pegy
            M_PB_ADJ_ROE -> m.pbAdjustedByRoe
            M_PE -> m.pe
            M_DY -> m.dividendYieldTtm
            M_EV_NORM_EBIT -> m.evToNormalizedEbit
            M_PE_NORM -> m.peNormalized
            M_ROIC -> m.roic
            M_ROIC_3Y -> m.roic3yAvg
            M_ROE -> m.roe
            M_ROE_3Y -> m.roe3yAvg
            M_ROE_STD -> m.roe5yStdDev
            M_GROWTH -> m.robustGrowth
            M_REV_YOY -> m.revenueYoY
            M_EARN_YOY -> m.earningsYoY
            M_MARGIN_DELTA -> m.marginDeltaYoY
            M_CASH_CONV -> m.cashConversion3y
            M_DILUTION -> {
                val dil = m.shareDilution3y ?: return Double.NaN
                val lev = m.netDebtToEbit
                if (dil < 0.0 && lev != null && lev > LEVERED_BUYBACK_DEBT_LIMIT) 0.0 else dil
            }
            M_NET_DEBT_EBIT -> m.netDebtToEbit
            M_PROFIT_CONSIST -> m.profitConsistencyRatio
            M_EARN_VOL -> m.earningsVolatility
            M_PAYOUT_COH -> m.payoutCoherence
            M_PB -> m.pb
            else -> null
        }
        return if (raw != null && raw.isFinite()) raw else Double.NaN
    }

    private fun buildMetricPoolPrimitive(
        eligible: List<EvaluatedRow>,
        classIds: IntArray,
        sectorIds: IntArray,
        lowerIsBetter: Boolean,
        scratch: PoolScratch,
        metricId: Int,
    ): DoubleArray {
        val n = eligible.size
        val result = DoubleArray(n) { Double.NaN }
        val rawBuf = scratch.rawBuf
        val allSortedBuf = scratch.allSortedBuf
        var validCount = 0
        for (i in 0 until n) {
            val v = extractMetricPrimitive(eligible[i].metrics, metricId)
            rawBuf[i] = v
            if (!v.isNaN()) {
                allSortedBuf[validCount++] = v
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

        val classCounts = scratch.classCounts
        val sectorCounts = scratch.sectorCounts
        val classStarts = scratch.classStarts
        val classOffsets = scratch.classOffsets
        val sectorStarts = scratch.sectorStarts
        val sectorOffsets = scratch.sectorOffsets
        val classBuf = scratch.classBuf
        val sectorBuf = scratch.sectorBuf
        val numClasses = classCounts.size
        val numSectors = scratch.numSectors

        Arrays.fill(classCounts, 0)
        Arrays.fill(sectorCounts, 0)
        for (i in 0 until n) {
            val v = rawBuf[i]
            if (v.isNaN()) continue
            val w = v.coerceIn(lo, hi)
            rawBuf[i] = w
            classCounts[classIds[i]]++
            val sid = sectorIds[i]
            if (USE_SECTOR_BLEND && sid >= 0) sectorCounts[sid]++
        }

        var cOff = 0
        for (c in 0 until numClasses) {
            classStarts[c] = cOff
            classOffsets[c] = cOff
            cOff += classCounts[c]
        }
        var sOff = 0
        for (s in 0 until numSectors) {
            sectorStarts[s] = sOff
            sectorOffsets[s] = sOff
            if (sectorCounts[s] >= 2) sOff += sectorCounts[s]
        }

        for (i in 0 until n) {
            val w = rawBuf[i]
            if (w.isNaN()) continue
            val c = classIds[i]
            classBuf[classOffsets[c]++] = w
            val sid = sectorIds[i]
            if (sid >= 0 && sectorCounts[sid] >= 2) {
                sectorBuf[sectorOffsets[sid]++] = w
            }
        }

        for (c in 0 until numClasses) {
            val cnt = classCounts[c]
            if (cnt > 1) Arrays.sort(classBuf, classStarts[c], classStarts[c] + cnt)
        }
        for (s in 0 until numSectors) {
            val cnt = sectorCounts[s]
            if (cnt >= 2) Arrays.sort(sectorBuf, sectorStarts[s], sectorStarts[s] + cnt)
        }

        for (i in 0 until n) {
            val w = rawBuf[i]
            if (w.isNaN()) continue
            val c = classIds[i]
            val cCnt = classCounts[c]
            val classPct = if (cCnt >= 2) {
                percentileInSortedRange(classBuf, classStarts[c], cCnt, w, lowerIsBetter)
            } else {
                percentileInSortedRange(allSortedBuf, 0, validCount, w, lowerIsBetter)
            }
            val sid = sectorIds[i]
            val sCnt = if (sid >= 0) sectorCounts[sid] else 0
            result[i] = if (sCnt >= 2) {
                val secPct = percentileInSortedRange(sectorBuf, sectorStarts[sid], sCnt, w, lowerIsBetter)
                val weight = sCnt.toDouble() / (sCnt.toDouble() + SECTOR_SHRINKAGE_K)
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
    ): Double = percentileInSortedRange(sorted, 0, count, value, lowerIsBetter)

    internal fun percentileInSortedRange(
        sorted: DoubleArray,
        offset: Int,
        count: Int,
        value: Double,
        lowerIsBetter: Boolean,
    ): Double {
        if (count <= 1) return 50.0
        val lo = lowerBoundRange(sorted, offset, offset + count, value) - offset
        val hi = upperBoundRange(sorted, offset, offset + count, value) - offset
        val equalCount = (hi - lo).coerceAtLeast(1)
        val midRank = lo + 0.5 * (equalCount - 1)
        val pct = (midRank / (count - 1).toDouble()) * 100.0
        val clamped = pct.coerceIn(0.0, 100.0)
        return if (lowerIsBetter) 100.0 - clamped else clamped
    }

    private fun lowerBoundRange(arr: DoubleArray, start: Int, end: Int, target: Double): Int {
        var l = start
        var r = end
        while (l < r) {
            val mid = (l + r) ushr 1
            if (arr[mid] < target) l = mid + 1 else r = mid
        }
        return l
    }

    private fun upperBoundRange(arr: DoubleArray, start: Int, end: Int, target: Double): Int {
        var l = start
        var r = end
        while (l < r) {
            val mid = (l + r) ushr 1
            if (arr[mid] <= target) l = mid + 1 else r = mid
        }
        return l
    }
}
