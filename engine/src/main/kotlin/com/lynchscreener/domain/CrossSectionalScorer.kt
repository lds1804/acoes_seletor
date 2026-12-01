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
import kotlin.math.sqrt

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

    // Universal downside-risk score caps (same for BR and US; calibrated on 2016–2020 diagnostic window only).
    const val VALUE_TRAP_SCORE_CAP = 50
    const val NEGATIVE_CASH_CONVERSION_SCORE_CAP = 48
    const val LOW_CASH_CONVERSION_RAMP_END = 0.50
    const val HIGH_LEVERAGE_RAMP_START = 3.0
    const val HIGH_LEVERAGE_RAMP_END = 6.0
    const val HIGH_LEVERAGE_SCORE_CAP = 55
    const val NEGATIVE_GROWTH_CAP_AT_ZERO = 62.0
    const val NEGATIVE_GROWTH_CAP_SEVERE = 48.0
    const val NEGATIVE_GROWTH_SEVERE_THRESHOLD = -0.15
    const val CYCLICAL_RISK_DISCOUNT = 10.0
    const val LOSS_IN_SERIES_PENALTY_PER_YEAR = 8.0
    const val LOSS_IN_SERIES_MAX_YEARS = 3

    // Growth gate: negative robust growth cannot earn a high growth percentile.
    const val GROWTH_GATE_SEVERE = -0.10
    const val GROWTH_GATE_SEVERE_BONUS = 5.0
    const val GROWTH_GATE_SEVERE_CEIL = 35.0
    const val GROWTH_GATE_MILD_BONUS = 10.0
    const val GROWTH_GATE_MILD_CEIL = 45.0

    // GARP: PEGY carries 70% of the NON_FINANCIAL valuation pillar (only valuation metric with positive 2016–2020 IC in both BR & US).
    private const val W_GARP_PEGY = 0.70
    private const val W_GARP_OTHER = 0.15
    private const val W_CYC_PB = 0.50
    private const val W_CYC_OTHER = 0.25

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
    private const val RAT_GROWTH_FIN = 12

    private val RATIONALE_DESCS = arrayOf(
        "PEGY (70%), EV/EBIT e AdjFCF Yield",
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
        "Regressão log-EPS 5–7a, lucro YoY e receita YoY",
    )

    private val INSUFFICIENT_RATIONALE = Array(RATIONALE_DESCS.size) { i ->
        "Dados insuficientes para ${RATIONALE_DESCS[i]}."
    }

    private val RATIONALE_TABLES = Array(RATIONALE_DESCS.size) { idx ->
        val desc = RATIONALE_DESCS[idx]
        Array(101) { p -> "Percentil $p% intra-setor/classe ($desc)." }
    }

    fun evaluateUniverse(
        inputs: List<CompanyScoringInput>,
        asOfDate: String? = null,
        growthWindowYears: Int = 7,
    ): List<ScreenerEvaluation> {
        val total = inputs.size
        if (total == 0) return emptyList()

        val scorerScratch = scorerScratchHolder.get()
        scorerScratch.ensureUniverseCapacity(total)
        val out = arrayOfNulls<ScreenerEvaluation>(total)
        val allMetrics = scorerScratch.allMetrics
        val allGates = scorerScratch.allGates
        val brIndices = scorerScratch.brIndices
        val usIndices = scorerScratch.usIndices
        val metricsScratch = scorerScratch.metricsScratch
        var brCount = 0
        var usCount = 0

        for (i in 0 until total) {
            val inp = inputs[i]
            val m = FundamentalMetricsCalculator.computeInto(inp, asOfDate, growthWindowYears, metricsScratch)
            val g = DataQualityGate.evaluate(inp, m)
            if (g.isQuarantined) {
                out[i] = buildQuarantined(inp, m, g)
            } else {
                allMetrics[i] = m
                allGates[i] = g
                if (inp.market == Market.BR) {
                    brIndices[brCount++] = i
                } else {
                    usIndices[usCount++] = i
                }
            }
        }

        if (brCount > 0) scoreMarketEligible(inputs, scorerScratch, brIndices, brCount, out)
        if (usCount > 0) scoreMarketEligible(inputs, scorerScratch, usIndices, usCount, out)

        Arrays.fill(allMetrics, 0, total, null)
        Arrays.fill(allGates, 0, total, null)

        return ArrayList<ScreenerEvaluation>(total).apply {
            for (i in 0 until total) {
                out[i]?.let { add(it) }
            }
        }
    }

    private fun buildQuarantined(
        input: CompanyScoringInput,
        metrics: FundamentalMetricsCalculator.ComputedMetrics,
        gate: DataQualityGate.GateResult,
    ): ScreenerEvaluation {
        val comps = ArrayList<ScoreComponent>(2)
        for (flag in gate.flags) {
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
            ticker = input.ticker,
            market = input.market,
            score = 0,
            category = LynchCategory.UNRATED,
            qualityStatus = QualityStatus.QUARANTINED,
            qualityFlags = gate.flags,
            valuationPercentile = null,
            profitabilityPercentile = null,
            growthPercentile = null,
            qualityPercentile = null,
            metricCoverage = 0.0,
            metrics = metrics,
            components = comps,
        )
    }

    private fun scoreMarketEligible(
        inputs: List<CompanyScoringInput>,
        scorerScratch: ScorerScratch,
        eligibleIndices: IntArray,
        n: Int,
        out: Array<ScreenerEvaluation?>,
    ) {
        scorerScratch.ensureMarketCapacity(n)
        val allMetrics = scorerScratch.allMetrics
        val eligibleMetrics = scorerScratch.eligibleMetrics
        val classIds = scorerScratch.classIds
        val sectorIds = if (USE_SECTOR_BLEND) IntArray(n) { -1 } else EMPTY_INT_ARRAY
        var numSectors = 0
        if (USE_SECTOR_BLEND) {
            val sectorMap = HashMap<String, Int>(32)
            for (i in 0 until n) {
                val u = eligibleIndices[i]
                val inp = inputs[u]
                eligibleMetrics[i] = allMetrics[u]
                classIds[i] = inp.assetClass.ordinal
                val sec = inp.sector
                if (!sec.isNullOrBlank()) {
                    var id = sectorMap[sec]
                    if (id == null) {
                        id = sectorMap.size
                        sectorMap[sec] = id
                    }
                    sectorIds[i] = id
                }
            }
            numSectors = sectorMap.size
        } else {
            for (i in 0 until n) {
                val u = eligibleIndices[i]
                eligibleMetrics[i] = allMetrics[u]
                classIds[i] = inputs[u].assetClass.ordinal
            }
        }

        // Reusable ThreadLocal scratch buffers shared across ALL metric pools & 4 pillar re-ranks
        val scratch = if (USE_SECTOR_BLEND) {
            PoolScratch(
                rawBuf = scorerScratch.rawBuf,
                allSortedBuf = scorerScratch.allSortedBuf,
                classBuf = scorerScratch.classBuf,
                sectorBuf = DoubleArray(n),
                classCounts = scorerScratch.classCounts,
                classStarts = scorerScratch.classStarts,
                classOffsets = scorerScratch.classOffsets,
                sectorCounts = IntArray(numSectors),
                sectorStarts = IntArray(numSectors),
                sectorOffsets = IntArray(numSectors),
                numSectors = numSectors,
            )
        } else {
            scorerScratch.poolScratch
        }

        val mNF = 1 shl AssetClass.NON_FINANCIAL.ordinal
        val mFIN = 1 shl AssetClass.FINANCIAL.ordinal
        val mCYC = 1 shl AssetClass.CYCLICAL.ordinal
        val mREIT = 1 shl AssetClass.REIT.ordinal
        val mFinReit = mFIN or mREIT
        val mNfCyc = mNF or mCYC
        val mAll = mNF or mFIN or mCYC or mREIT
        val metricBufs = scorerScratch.metricBufs

        val pEvEbit = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, true, scratch, metricBufs[M_EV_EBIT], M_EV_EBIT, mNfCyc)
        val pFcfYield = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_FCF_YIELD], M_FCF_YIELD, mNfCyc)
        val pPegy = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, true, scratch, metricBufs[M_PEGY], M_PEGY, mNF or mFinReit)
        val pPbAdjRoe = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, true, scratch, metricBufs[M_PB_ADJ_ROE], M_PB_ADJ_ROE, mFinReit)
        val pPe = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, true, scratch, metricBufs[M_PE], M_PE, mFinReit)
        val pDy = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_DY], M_DY, mFinReit)

        val pRoic = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_ROIC], M_ROIC, mNF)
        val pRoic3y = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_ROIC_3Y], M_ROIC_3Y, mNF)
        val pRoe = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_ROE], M_ROE, mAll)
        val pRoe3y = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_ROE_3Y], M_ROE_3Y, mNF or mFinReit)
        val pRoeStd = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, true, scratch, metricBufs[M_ROE_STD], M_ROE_STD, mFinReit)

        val pGrowth = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_GROWTH], M_GROWTH, mAll)
        val pRevYoY = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_REV_YOY], M_REV_YOY, mNF or mFinReit)
        val pEarnYoY = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_EARN_YOY], M_EARN_YOY, mFinReit)
        val pMarginDelta = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_MARGIN_DELTA], M_MARGIN_DELTA, mNfCyc)

        val pCashConv = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_CASH_CONV], M_CASH_CONV, mNfCyc)
        val pDilution = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, true, scratch, metricBufs[M_DILUTION], M_DILUTION, mNF)
        val pNetDebtEbit = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, true, scratch, metricBufs[M_NET_DEBT_EBIT], M_NET_DEBT_EBIT, mNfCyc)
        val pProfitConsist = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, false, scratch, metricBufs[M_PROFIT_CONSIST], M_PROFIT_CONSIST, mCYC or mFinReit)
        val pEarnVol = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, true, scratch, metricBufs[M_EARN_VOL], M_EARN_VOL, mFinReit)
        val pPayoutCoh = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, true, scratch, metricBufs[M_PAYOUT_COH], M_PAYOUT_COH, mFinReit)
        val pPb = buildMetricPoolPrimitive(eligibleMetrics, n, classIds, sectorIds, true, scratch, metricBufs[M_PB], M_PB, mCYC)

        val valArr = scorerScratch.valArr
        val profArr = scorerScratch.profArr
        val growArr = scorerScratch.growArr
        val qualArr = scorerScratch.qualArr
        val covArr = scorerScratch.covArr
        Arrays.fill(valArr, 0, n, Double.NaN)
        Arrays.fill(profArr, 0, n, Double.NaN)
        Arrays.fill(growArr, 0, n, Double.NaN)
        Arrays.fill(qualArr, 0, n, Double.NaN)

        for (i in 0 until n) {
            val m = eligibleMetrics[i]!!
            val ac = m.assetClass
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
                    combineWeighted3(a, W_CYC_PB, b, W_CYC_OTHER, c, W_CYC_OTHER)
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
        reRankPillarWithinClass(valArr, n, classIds, scratch)
        reRankPillarWithinClass(profArr, n, classIds, scratch)
        reRankPillarWithinClass(growArr, n, classIds, scratch)
        reRankPillarWithinClass(qualArr, n, classIds, scratch)

        // Growth gate: a company whose robust EPS growth is negative cannot earn a high growth percentile.
        for (i in 0 until n) {
            val g = eligibleMetrics[i]!!._robustGrowth
            val gp = pGrowth[i]
            if (!g.isNaN() && g < 0.0 && !growArr[i].isNaN() && !gp.isNaN()) {
                val ceil = if (g < GROWTH_GATE_SEVERE) {
                    minOf(gp + GROWTH_GATE_SEVERE_BONUS, GROWTH_GATE_SEVERE_CEIL)
                } else {
                    minOf(gp + GROWTH_GATE_MILD_BONUS, GROWTH_GATE_MILD_CEIL)
                }
                growArr[i] = minOf(growArr[i], ceil)
            }
        }

        // Preserve explicit 95th-percentile floor for capital-negative NON_FINANCIAL compounders with positive NOPAT
        for (i in 0 until n) {
            val m = eligibleMetrics[i]!!
            if (m.assetClass == AssetClass.NON_FINANCIAL && m.isCapitalNegativeCompounder) {
                profArr[i] = CAPITAL_NEGATIVE_COMPOUNDER_PERCENTILE
            }
        }

        emitEligibleEvaluations(inputs, scorerScratch, eligibleIndices, n, out)
        Arrays.fill(eligibleMetrics, 0, n, null)
    }

    private fun emitEligibleEvaluations(
        inputs: List<CompanyScoringInput>,
        scorerScratch: ScorerScratch,
        eligibleIndices: IntArray,
        n: Int,
        out: Array<ScreenerEvaluation?>,
    ) {
        val classIds = scorerScratch.classIds
        val valArr = scorerScratch.valArr
        val profArr = scorerScratch.profArr
        val growArr = scorerScratch.growArr
        val qualArr = scorerScratch.qualArr
        val covArr = scorerScratch.covArr
        val rawComp = scorerScratch.rawComp
        val eligibleMetrics = scorerScratch.eligibleMetrics
        val allGates = scorerScratch.allGates

        // Align 4-pillar composite dispersion across AssetClasses (when classCount >= 10) so
        // lower inter-pillar covariance (e.g. FINANCIAL) does not compress its upper tail vs REIT/NON_FINANCIAL.
        var allSum = 0.0
        val numClasses = AssetClass.entries.size
        val cCnt = scorerScratch.cCnt
        val cSum = scorerScratch.cSum
        Arrays.fill(cCnt, 0)
        Arrays.fill(cSum, 0.0)
        for (i in 0 until n) {
            val v = if (valArr[i].isNaN()) 50.0 else valArr[i]
            val p = if (profArr[i].isNaN()) 50.0 else profArr[i]
            val g = if (growArr[i].isNaN()) 50.0 else growArr[i]
            val q = if (qualArr[i].isNaN()) 50.0 else qualArr[i]
            val comp = 0.25 * (v + p + g + q)
            rawComp[i] = comp
            allSum += comp
            val c = classIds[i]
            cCnt[c]++
            cSum[c] += comp
        }
        val allMean = if (n > 0) allSum / n.toDouble() else 50.0
        var allVarSum = 0.0
        val cMean = scorerScratch.cMean
        val cVarSum = scorerScratch.cVarSum
        for (c in 0 until numClasses) {
            cMean[c] = if (cCnt[c] > 0) cSum[c] / cCnt[c].toDouble() else 50.0
            cVarSum[c] = 0.0
        }
        for (i in 0 until n) {
            val dAll = rawComp[i] - allMean
            allVarSum += dAll * dAll
            val c = classIds[i]
            val dC = rawComp[i] - cMean[c]
            cVarSum[c] += dC * dC
        }
        val allStd = if (n > 1) sqrt(allVarSum / n.toDouble()) else 0.0
        val cStd = scorerScratch.cStd
        for (c in 0 until numClasses) {
            cStd[c] = if (cCnt[c] > 1) sqrt(cVarSum[c] / cCnt[c].toDouble()) else 0.0
        }

        for (i in 0 until n) {
            val u = eligibleIndices[i]
            val inp = inputs[u]
            val m = eligibleMetrics[i]!!
            val gate = allGates[u]!!
            val ac = inp.assetClass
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
            val c = classIds[i]
            val alignedScoreDouble = if (ac != AssetClass.CYCLICAL && cCnt[c] >= 10 && allStd > 1e-6 && cStd[c] > 1e-6) {
                50.0 + (rawComp[i] - cMean[c]) * (allStd / cStd[c])
            } else {
                baseInt.toDouble()
            }
            val cyclicalPenalty = if (ac == AssetClass.CYCLICAL) CYCLICAL_RISK_DISCOUNT else 0.0
            val lossSeriesPenalty = if (m.lossYearsInLast5 > 0) {
                LOSS_IN_SERIES_PENALTY_PER_YEAR * minOf(m.lossYearsInLast5, LOSS_IN_SERIES_MAX_YEARS)
            } else {
                0.0
            }
            val totalRiskPenalty = cyclicalPenalty + lossSeriesPenalty
            val lossMaking = !m._ttmNetIncome.isNaN() && m._ttmNetIncome <= 0.0
            val hasIncompleteAccounting = coverage < MIN_FULL_SCORE_COVERAGE
            var cappedDouble = alignedScoreDouble - totalRiskPenalty
            if (lossMaking) {
                cappedDouble = minOf(cappedDouble, LOSS_MAKING_SCORE_CAP.toDouble())
            }
            if (hasIncompleteAccounting) {
                cappedDouble = minOf(cappedDouble, INCOMPLETE_DATA_SCORE_CAP.toDouble())
            }

            val category = classifyCategory(inp, m, valPct, profPct, qualPct)

            // Non-redundant universal downside-risk guards (identical across BR and US;
            // validated on 2016–2020 diagnostic window). Moderate leverage & cash conversion
            // are already scored continuously in the Quality pillar.
            val preRiskDouble = cappedDouble
            if (category == LynchCategory.VALUE_TRAP) {
                cappedDouble = minOf(cappedDouble, VALUE_TRAP_SCORE_CAP.toDouble())
            }

            // Shrinking multi-year earnings cannot enter the Top-20 compounder tier (smooth cap 62 -> 48).
            val rg = m._robustGrowth
            if (!rg.isNaN() && rg < 0.0) {
                val t = (-rg / (-NEGATIVE_GROWTH_SEVERE_THRESHOLD)).coerceIn(0.0, 1.0)
                val negGrowthCap = NEGATIVE_GROWTH_CAP_AT_ZERO - (NEGATIVE_GROWTH_CAP_AT_ZERO - NEGATIVE_GROWTH_CAP_SEVERE) * t
                cappedDouble = minOf(cappedDouble, negGrowthCap)
            }

            if (ac == AssetClass.NON_FINANCIAL || ac == AssetClass.CYCLICAL) {
                val cc = m._cashConversion3y
                if (!cc.isNaN() && cc < 0.0) {
                    cappedDouble = minOf(cappedDouble, NEGATIVE_CASH_CONVERSION_SCORE_CAP.toDouble())
                }
                if (!m._ttmEbit.isNaN() && m._ttmEbit <= 0.0 &&
                    !m._latestDebt.isNaN() && !m._latestCash.isNaN() &&
                    (m._latestDebt - m._latestCash) > 0.0
                ) {
                    cappedDouble = minOf(cappedDouble, HIGH_LEVERAGE_SCORE_CAP.toDouble())
                }
            }
            val riskCapped = totalRiskPenalty > 0.0 || cappedDouble < preRiskDouble - 1e-9
            val finalScore = cappedDouble.roundToInt().coerceIn(0, 100)

            val c0 = ScoreComponent(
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
            )
            val c1 = ScoreComponent(
                key = "profitability",
                label = "Rentabilidade Real (25%)",
                points = profPts,
                maxPoints = PILLAR_WEIGHT,
                rationale = if (ac == AssetClass.NON_FINANCIAL && m.isCapitalNegativeCompounder) {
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
            )
            val c2 = ScoreComponent(
                key = "growth",
                label = "Crescimento e Momentum (25%)",
                points = growPts,
                maxPoints = PILLAR_WEIGHT,
                rationale = cachedRationale(
                    growPct,
                    when (ac) {
                        AssetClass.CYCLICAL -> RAT_GROWTH_CYC
                        AssetClass.FINANCIAL, AssetClass.REIT -> RAT_GROWTH_FIN
                        else -> RAT_GROWTH
                    },
                ),
            )
            val c3 = ScoreComponent(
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
            )
            val comps: List<ScoreComponent> = if (finalScore != baseInt) {
                val riskDominates = riskCapped && !lossMaking
                val capKey = when {
                    lossMaking -> "LOSS_CAP"
                    riskDominates -> "RISK_CAP"
                    hasIncompleteAccounting && finalScore < baseInt -> "QUALITY_CAP"
                    else -> "CLASS_ALIGN"
                }
                val capLabel = when (capKey) {
                    "LOSS_CAP" -> "Ajuste prejuízo TTM"
                    "RISK_CAP" -> "Teto risco (cíclico/série/armadilha/caixa/alavancagem)"
                    "QUALITY_CAP" -> "Teto dados incompletos"
                    else -> "Normalização entre classes"
                }
                val capRationale = when (capKey) {
                    "LOSS_CAP" -> "Lucro TTM não-positivo limita a nota a $LOSS_MAKING_SCORE_CAP."
                    "RISK_CAP" -> "Desconto de risco (setor cíclico, prejuízos na série, armadilha de valor, retração de lucro, FCF/Lucro 3a ou Dív.Líq/EBIT)."
                    "QUALITY_CAP" -> "Cobertura contábil parcial (DFC/dívida ausente ou cobertura < 70%) limita a nota a $INCOMPLETE_DATA_SCORE_CAP."
                    else -> "Ajuste de dispersão do composto para paridade de cauda entre classes de ativos."
                }
                FixedComponents5(
                    c0,
                    c1,
                    c2,
                    c3,
                    ScoreComponent(
                        key = capKey,
                        label = capLabel,
                        points = (finalScore - baseInt).toDouble(),
                        maxPoints = 0.0,
                        rationale = capRationale,
                    ),
                )
            } else {
                FixedComponents4(c0, c1, c2, c3)
            }

            out[u] = ScreenerEvaluation(
                ticker = inp.ticker,
                market = inp.market,
                score = finalScore,
                category = category,
                qualityStatus = gate.status,
                qualityFlags = gate.flags,
                valuationPercentile = if (valPct.isNaN()) null else valPct,
                profitabilityPercentile = if (profPct.isNaN()) null else profPct,
                growthPercentile = if (growPct.isNaN()) null else growPct,
                qualityPercentile = if (qualPct.isNaN()) null else qualPct,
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
        n: Int,
        classIds: IntArray,
        scratch: PoolScratch,
    ) {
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
        input: CompanyScoringInput,
        m: FundamentalMetricsCalculator.ComputedMetrics,
        valPct: Double,
        profPct: Double,
        qualPct: Double,
    ): LynchCategory {
        val ac = input.assetClass
        val lossMaking = !m._ttmNetIncome.isNaN() && m._ttmNetIncome <= 0.0
        if (lossMaking) {
            val revYoy = if (m._revenueYoY.isNaN()) -1.0 else m._revenueYoY
            val marginDelta = if (m._marginDeltaYoY.isNaN()) -1.0 else m._marginDeltaYoY
            return if (revYoy > 0.12 && marginDelta > 0.02) {
                LynchCategory.TURNAROUND
            } else {
                LynchCategory.VALUE_TRAP
            }
        }

        val vp = if (valPct.isNaN()) 0.0 else valPct
        val pp = if (profPct.isNaN()) 0.0 else profPct
        val qp = if (qualPct.isNaN()) 0.0 else qualPct
        val cheap = vp >= 65.0 || (!m._pe.isNaN() && m._pe in 0.0..10.0)
        val poorFundamentals = (!profPct.isNaN() && profPct < 25.0) ||
            ((if (m._robustGrowth.isNaN()) 0.0 else m._robustGrowth) < 0.0 && (if (m._earningsYoY.isNaN()) 0.0 else m._earningsYoY) < -0.15) ||
            (!m._cashConversion3y.isNaN() && m._cashConversion3y < 0.40 && m.lossYearsInLast5 > 0)
        if (cheap && poorFundamentals) return LynchCategory.VALUE_TRAP

        if (ac == AssetClass.CYCLICAL) return LynchCategory.CYCLICAL

        val growth = m._robustGrowth
        if (ac == AssetClass.NON_FINANCIAL &&
            !growth.isNaN() && growth >= 0.15 &&
            (m._revenueYoY.isNaN() || m._revenueYoY > 0.0) &&
            m.lossYearsInLast5 == 0 &&
            pp >= 45.0
        ) {
            return LynchCategory.FAST_GROWER
        }

        if (!m._pb.isNaN() && m._pb < 1.0 &&
            ((if (m._netCashToMarketCap.isNaN()) 0.0 else m._netCashToMarketCap) >= 0.20 ||
                (LynchScoringEngine.isAssetHeavySector(input.sector, input.industry) && (if (m._roic.isNaN()) 0.0 else m._roic) >= 0.08))
        ) {
            return LynchCategory.ASSET_PLAY
        }

        if ((!growth.isNaN() && growth >= 0.06 && pp >= 45.0) ||
            (pp >= 60.0 && qp >= 50.0)
        ) {
            return LynchCategory.STALWART
        }

        return LynchCategory.SLOW_GROWER
    }

    // -----------------------------------------------------------------
    // Primitive zero-boxing winsorized percentile pool
    // -----------------------------------------------------------------

    private val EMPTY_INT_ARRAY = IntArray(0)
    private val EMPTY_DOUBLE_ARRAY = DoubleArray(0)

    private class FixedComponents4(
        private val c0: ScoreComponent,
        private val c1: ScoreComponent,
        private val c2: ScoreComponent,
        private val c3: ScoreComponent,
    ) : kotlin.collections.AbstractList<ScoreComponent>() {
        override val size: Int get() = 4
        override fun get(index: Int): ScoreComponent = when (index) {
            0 -> c0
            1 -> c1
            2 -> c2
            3 -> c3
            else -> throw IndexOutOfBoundsException("Index $index out of bounds for size 4")
        }
    }

    private class FixedComponents5(
        private val c0: ScoreComponent,
        private val c1: ScoreComponent,
        private val c2: ScoreComponent,
        private val c3: ScoreComponent,
        private val c4: ScoreComponent,
    ) : kotlin.collections.AbstractList<ScoreComponent>() {
        override val size: Int get() = 5
        override fun get(index: Int): ScoreComponent = when (index) {
            0 -> c0
            1 -> c1
            2 -> c2
            3 -> c3
            4 -> c4
            else -> throw IndexOutOfBoundsException("Index $index out of bounds for size 5")
        }
    }

    private class ScorerScratch {
        val metricsScratch = FundamentalMetricsCalculator.MetricsScratch()
        var universeCap = 0
        var allMetrics = emptyArray<FundamentalMetricsCalculator.ComputedMetrics?>()
        var allGates = emptyArray<DataQualityGate.GateResult?>()
        var brIndices = EMPTY_INT_ARRAY
        var usIndices = EMPTY_INT_ARRAY

        var cap = 0
        var eligibleMetrics = emptyArray<FundamentalMetricsCalculator.ComputedMetrics?>()
        var classIds = EMPTY_INT_ARRAY
        var rawBuf = EMPTY_DOUBLE_ARRAY
        var allSortedBuf = EMPTY_DOUBLE_ARRAY
        var classBuf = EMPTY_DOUBLE_ARRAY
        var valArr = EMPTY_DOUBLE_ARRAY
        var profArr = EMPTY_DOUBLE_ARRAY
        var growArr = EMPTY_DOUBLE_ARRAY
        var qualArr = EMPTY_DOUBLE_ARRAY
        var covArr = EMPTY_DOUBLE_ARRAY
        var rawComp = EMPTY_DOUBLE_ARRAY
        var metricBufs = Array(24) { EMPTY_DOUBLE_ARRAY }
        val classCounts = IntArray(AssetClass.entries.size)
        val classStarts = IntArray(AssetClass.entries.size)
        val classOffsets = IntArray(AssetClass.entries.size)
        val cCnt = IntArray(AssetClass.entries.size)
        val cSum = DoubleArray(AssetClass.entries.size)
        val cMean = DoubleArray(AssetClass.entries.size)
        val cVarSum = DoubleArray(AssetClass.entries.size)
        val cStd = DoubleArray(AssetClass.entries.size)
        var poolScratch = PoolScratch(
            rawBuf = EMPTY_DOUBLE_ARRAY,
            allSortedBuf = EMPTY_DOUBLE_ARRAY,
            classBuf = EMPTY_DOUBLE_ARRAY,
            sectorBuf = EMPTY_DOUBLE_ARRAY,
            classCounts = classCounts,
            classStarts = classStarts,
            classOffsets = classOffsets,
            sectorCounts = EMPTY_INT_ARRAY,
            sectorStarts = EMPTY_INT_ARRAY,
            sectorOffsets = EMPTY_INT_ARRAY,
            numSectors = 0,
        )

        fun ensureUniverseCapacity(n: Int) {
            if (n <= universeCap) return
            val newCap = maxOf(n, maxOf(64, universeCap * 2))
            universeCap = newCap
            allMetrics = arrayOfNulls(newCap)
            allGates = arrayOfNulls(newCap)
            brIndices = IntArray(newCap)
            usIndices = IntArray(newCap)
        }

        fun ensureMarketCapacity(n: Int) {
            if (n <= cap) return
            val newCap = maxOf(n, maxOf(64, cap * 2))
            cap = newCap
            eligibleMetrics = arrayOfNulls(newCap)
            classIds = IntArray(newCap)
            rawBuf = DoubleArray(newCap)
            allSortedBuf = DoubleArray(newCap)
            classBuf = DoubleArray(newCap)
            valArr = DoubleArray(newCap)
            profArr = DoubleArray(newCap)
            growArr = DoubleArray(newCap)
            qualArr = DoubleArray(newCap)
            covArr = DoubleArray(newCap)
            rawComp = DoubleArray(newCap)
            for (k in metricBufs.indices) {
                metricBufs[k] = DoubleArray(newCap)
            }
            poolScratch = PoolScratch(
                rawBuf = rawBuf,
                allSortedBuf = allSortedBuf,
                classBuf = classBuf,
                sectorBuf = EMPTY_DOUBLE_ARRAY,
                classCounts = classCounts,
                classStarts = classStarts,
                classOffsets = classOffsets,
                sectorCounts = EMPTY_INT_ARRAY,
                sectorStarts = EMPTY_INT_ARRAY,
                sectorOffsets = EMPTY_INT_ARRAY,
                numSectors = 0,
            )
        }
    }

    private val scorerScratchHolder = object : ThreadLocal<ScorerScratch>() {
        override fun initialValue(): ScorerScratch = ScorerScratch()
    }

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
        val raw = when (metricId) {
            M_EV_EBIT -> m._evToEbit
            M_FCF_YIELD -> m._fcfYield
            M_PEGY -> m._pegy
            M_PB_ADJ_ROE -> m._pbAdjustedByRoe
            M_PE -> m._pe
            M_DY -> m._dividendYieldTtm
            M_EV_NORM_EBIT -> m._evToNormalizedEbit
            M_PE_NORM -> m._peNormalized
            M_ROIC -> m._roic
            M_ROIC_3Y -> m._roic3yAvg
            M_ROE -> m._roe
            M_ROE_3Y -> m._roe3yAvg
            M_ROE_STD -> m._roe5yStdDev
            M_GROWTH -> m._robustGrowth
            M_REV_YOY -> m._revenueYoY
            M_EARN_YOY -> m._earningsYoY
            M_MARGIN_DELTA -> m._marginDeltaYoY
            M_CASH_CONV -> m._cashConversion3y
            M_DILUTION -> {
                val dil = m._shareDilution3y
                if (dil.isNaN()) return Double.NaN
                val lev = m._netDebtToEbit
                if (dil < 0.0 && !lev.isNaN() && lev > LEVERED_BUYBACK_DEBT_LIMIT) 0.0 else dil
            }
            M_NET_DEBT_EBIT -> m._netDebtToEbit
            M_PROFIT_CONSIST -> m._profitConsistencyRatio
            M_EARN_VOL -> m._earningsVolatility
            M_PAYOUT_COH -> m._payoutCoherence
            M_PB -> m._pb
            else -> Double.NaN
        }
        return if (raw.isFinite()) raw else Double.NaN
    }

    private fun buildMetricPoolPrimitive(
        eligibleMetrics: Array<FundamentalMetricsCalculator.ComputedMetrics?>,
        n: Int,
        classIds: IntArray,
        sectorIds: IntArray,
        lowerIsBetter: Boolean,
        scratch: PoolScratch,
        result: DoubleArray,
        metricId: Int,
        classMask: Int,
    ): DoubleArray {
        Arrays.fill(result, 0, n, Double.NaN)
        val rawBuf = scratch.rawBuf
        val allSortedBuf = scratch.allSortedBuf
        var validCount = 0
        for (i in 0 until n) {
            if ((classMask and (1 shl classIds[i])) == 0) {
                rawBuf[i] = Double.NaN
                continue
            }
            val v = extractMetricPrimitive(eligibleMetrics[i]!!, metricId)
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
        val classStarts = scratch.classStarts
        val classOffsets = scratch.classOffsets
        val classBuf = scratch.classBuf
        val numClasses = classCounts.size

        Arrays.fill(classCounts, 0)
        if (USE_SECTOR_BLEND) Arrays.fill(scratch.sectorCounts, 0)
        for (i in 0 until n) {
            val v = rawBuf[i]
            if (v.isNaN()) continue
            val w = if (v < lo) lo else if (v > hi) hi else v
            rawBuf[i] = w
            classCounts[classIds[i]]++
            if (USE_SECTOR_BLEND) {
                val sid = sectorIds[i]
                if (sid >= 0) scratch.sectorCounts[sid]++
            }
        }

        // Fast path: when only one AssetClass is active (and sector blend is off),
        // allSortedBuf is already sorted — clamp in-place and skip classBuf copy + second sort!
        if (!USE_SECTOR_BLEND) {
            var activeClasses = 0
            for (c in 0 until numClasses) {
                if (classCounts[c] > 0) activeClasses++
            }
            if (activeClasses == 1) {
                for (j in 0 until validCount) {
                    val v = allSortedBuf[j]
                    if (v < lo) allSortedBuf[j] = lo else if (v > hi) allSortedBuf[j] = hi
                }
                for (i in 0 until n) {
                    val w = rawBuf[i]
                    if (w.isNaN()) continue
                    result[i] = percentileInSortedRange(allSortedBuf, 0, validCount, w, lowerIsBetter)
                }
                return result
            }
        }

        var cOff = 0
        for (c in 0 until numClasses) {
            classStarts[c] = cOff
            classOffsets[c] = cOff
            cOff += classCounts[c]
        }

        if (USE_SECTOR_BLEND) {
            val sectorCounts = scratch.sectorCounts
            val sectorStarts = scratch.sectorStarts
            val sectorOffsets = scratch.sectorOffsets
            val sectorBuf = scratch.sectorBuf
            val numSectors = scratch.numSectors
            var sOff = 0
            for (s in 0 until numSectors) {
                sectorStarts[s] = sOff
                sectorOffsets[s] = sOff
                if (sectorCounts[s] >= 2) sOff += sectorCounts[s]
            }
            for (i in 0 until n) {
                val w = rawBuf[i]
                if (w.isNaN()) continue
                classBuf[classOffsets[classIds[i]]++] = w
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
        } else {
            for (i in 0 until n) {
                val w = rawBuf[i]
                if (w.isNaN()) continue
                classBuf[classOffsets[classIds[i]]++] = w
            }
            for (c in 0 until numClasses) {
                val cnt = classCounts[c]
                if (cnt > 1) Arrays.sort(classBuf, classStarts[c], classStarts[c] + cnt)
            }
            for (i in 0 until n) {
                val w = rawBuf[i]
                if (w.isNaN()) continue
                val c = classIds[i]
                val cCnt = classCounts[c]
                result[i] = if (cCnt >= 2) {
                    percentileInSortedRange(classBuf, classStarts[c], cCnt, w, lowerIsBetter)
                } else {
                    percentileInSortedRange(allSortedBuf, 0, validCount, w, lowerIsBetter)
                }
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
        val end = offset + count
        val loAbs = lowerBoundRange(sorted, offset, end, value)
        val lo = loAbs - offset
        val hi = if (loAbs < end && sorted[loAbs] == value) {
            if (loAbs + 1 < end && sorted[loAbs + 1] == value) {
                upperBoundRange(sorted, loAbs + 1, end, value) - offset
            } else {
                lo + 1
            }
        } else {
            lo
        }
        val equalCount = (hi - lo).coerceAtLeast(1)
        val midRank = lo + 0.5 * (equalCount - 1)
        val pct = (midRank / (count - 1).toDouble()) * 100.0
        val clamped = if (pct < 0.0) 0.0 else if (pct > 100.0) 100.0 else pct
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
