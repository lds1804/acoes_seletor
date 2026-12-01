package com.lynchscreener.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lynchscreener.domain.LynchScoringEngine
import com.lynchscreener.domain.model.LynchFlag
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.RankedCompany
import com.lynchscreener.domain.model.ScoreComponent
import com.lynchscreener.ui.components.ComparisonBar
import com.lynchscreener.ui.components.IndicatorLabel
import com.lynchscreener.ui.components.LynchScoreRing
import com.lynchscreener.ui.components.MiniSeal
import com.lynchscreener.ui.components.SmoothProgressBar
import com.lynchscreener.ui.components.ambientTopGlow
import com.lynchscreener.ui.components.sectorIcon
import com.lynchscreener.ui.detail.DetailUiState
import com.lynchscreener.ui.detail.DetailViewModel
import com.lynchscreener.ui.format.Formatters
import com.lynchscreener.ui.theme.LocalLynchColors
import com.lynchscreener.ui.theme.categoryColor
import com.lynchscreener.ui.theme.scoreColor
import com.lynchscreener.ui.theme.scoreLabel
import kotlin.math.roundToInt

@Composable
fun StockDetailScreen(viewModel: DetailViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val company = state.company
    val colors = LocalLynchColors.current
    var showPositionSheet by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            .ambientTopGlow()
            .statusBarsPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, "Voltar", tint = colors.textPrimary)
            }
            Column {
                Text(
                    company?.ticker ?: "—",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    if (company != null && Market.fromCode(company.market) == Market.BR) "B3 · Brasil" else "S&P 500 · EUA",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted,
                )
            }
            Spacer(Modifier.weight(1f))
            if (company != null) {
                IconButton(onClick = { showPositionSheet = true }) {
                    val saved = state.portfolioPosition != null
                    Icon(
                        imageVector = if (saved) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
                        contentDescription = if (saved) "Editar posição na carteira" else "Adicionar à carteira",
                        tint = if (saved) colors.accentPrimary else colors.textSecondary,
                    )
                }
            }
            IconButton(
                enabled = !state.isRefreshing,
                onClick = viewModel::refreshNow,
            ) {
                if (state.isRefreshing) {
                    SpinningRefresh(color = colors.accentPrimary)
                } else {
                    Icon(Icons.Rounded.Refresh, "Atualizar agora", tint = colors.accentPrimary)
                }
            }
        }

        if (company == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Carregando…", color = colors.textSecondary)
            }
            return@Column
        }

        val market = Market.fromCode(company.market)
        val ac = com.lynchscreener.domain.model.AssetClassClassifier.classify(company.sector, company.subsector)
        val isFinancial = ac == com.lynchscreener.domain.model.AssetClass.FINANCIAL ||
            ac == com.lynchscreener.domain.model.AssetClass.REIT

        LazyColumn(
            modifier = Modifier.navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { HeroCard(company, market, state) }
            item { ScoreBreakdownCard(state.components, isFinancial) }
            item { EarningsCard(state) }
            item { SectorComparisonCard(state) }
            item { FundamentalsGrid(company, market) }
            item { FooterCard(company) }
        }
    }

    if (showPositionSheet && company != null) {
        PositionEditorSheet(
            initialTicker = company.ticker,
            lockedTicker = true,
            initialMarket = Market.fromCode(company.market),
            existing = state.portfolioPosition,
            suggestedPrice = company.price,
            onDismiss = { showPositionSheet = false },
            onSave = { _, _, _, qty, avgPrice, targetWeightPct, exitPl, exitPvp, notes ->
                viewModel.savePosition(qty, avgPrice, targetWeightPct, exitPl, exitPvp, notes)
                showPositionSheet = false
            },
        )
    }
}

@Composable
private fun SpinningRefresh(color: androidx.compose.ui.graphics.Color) {
    val transition = rememberInfiniteTransition(label = "spin")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "spinAngle",
    )
    Icon(
        Icons.Rounded.Refresh,
        null,
        tint = color,
        modifier = Modifier.rotate(angle),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroCard(company: RankedCompany, market: Market, state: DetailUiState) {
    val colors = LocalLynchColors.current
    val flags = company.flags
    val ringColor = scoreColor(company.lynchScore, colors)
    val heroShape = RoundedCornerShape(20.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(heroShape)
            .background(colors.surfaceCard)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(ringColor.copy(alpha = 0.14f), Color.Transparent),
                        center = Offset(size.width * 0.85f, size.height * 0.28f),
                        radius = size.width * 0.65f,
                    ),
                    radius = size.width * 0.65f,
                    center = Offset(size.width * 0.85f, size.height * 0.28f),
                )
            }
            .border(1.dp, ringColor.copy(alpha = 0.28f), heroShape),
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(company.name ?: "—", style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SectorBadge(company.sector ?: "Outros", withSectorIcon = true)
                        MiniSeal(
                            text = company.lynchCategory,
                            color = categoryColor(company.lynchCategory, colors),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = Formatters.price(company.price, market),
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "#${state.overallRank ?: "—"} no ${if (market == Market.BR) "Brasil" else "S&P 500"} · #${state.sectorRank ?: "—"} no setor",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LynchScoreRing(score = company.lynchScore, size = 86.dp, strokeWidth = 7.dp, animate = true)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        scoreLabel(company.lynchScore),
                        style = MaterialTheme.typography.labelMedium,
                        color = scoreColor(company.lynchScore, colors),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (flags.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    flags.forEach { flag ->
                        val isSevere = flag == LynchFlag.INCOMPLETE_DATA ||
                            flag == LynchFlag.THIN_EQUITY ||
                            flag == LynchFlag.PROFIT_DROP
                        MiniSeal(
                            text = "⚠ ${flag.label}",
                            color = if (isSevere) colors.negative else colors.scoreNeutral,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectorBadge(text: String, withSectorIcon: Boolean) {
    val colors = LocalLynchColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        if (withSectorIcon) {
            Icon(sectorIcon(text), null, tint = colors.textSecondary, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
    }
}

@Composable
private fun ScoreBreakdownCard(components: List<ScoreComponent>, isFinancial: Boolean) {
    val colors = LocalLynchColors.current
    SectionCard("Raio-X do Score Peter Lynch") {
        if (isFinancial) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.infoBanner,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Regra de Setor Financeiro aplicada: passivo bancário não penalizado.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onInfoBanner,
                    modifier = Modifier.padding(10.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        if (components.isEmpty()) {
            Text("Sem detalhes de pontuação.", color = colors.textSecondary)
        } else {
            components.forEach { component ->
                val isDisqualified = component.key == "DISQUALIFIED"
                val shown = component.points.roundToInt()
                val isPenalty = component.key == "CEILING" || shown < 0
                val penaltyTone = if (shown <= -12) colors.negative else colors.scoreNeutral

                Column(Modifier.padding(vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            component.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isPenalty) penaltyTone else colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        when {
                            isPenalty -> Text(
                                "$shown pts",
                                style = MaterialTheme.typography.labelMedium,
                                color = penaltyTone,
                                fontWeight = FontWeight.Bold,
                            )
                            !isDisqualified && component.maxPoints > 0 -> Text(
                                "$shown/${component.maxPoints.roundToInt()} pts",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.accentPrimary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    if (!isDisqualified && !isPenalty && component.maxPoints > 0) {
                        Spacer(Modifier.height(6.dp))
                        SmoothProgressBar(
                            progress = (component.points / component.maxPoints).toFloat(),
                            color = colors.accentPrimary,
                            trackColor = colors.surfaceElevated,
                            height = 6.dp,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        component.rationale,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isPenalty) penaltyTone else colors.textSecondary,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = colors.borderSubtle)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Soma dos critérios",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${components.sumOf { it.points.roundToInt() }} pts",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun EarningsCard(state: DetailUiState) {
    val company = state.company ?: return
    val colors = LocalLynchColors.current
    val isBr = Market.fromCode(company.market) == Market.BR
    val history = state.earningsHistory

    if (history.isEmpty()) {
        SectionCard("Histórico de Lucros") {
            Text(
                text = if (isBr) {
                    "Ainda não coletado. O histórico vem dos demonstrativos anuais (DFP) " +
                        "e trimestrais (ITR) da CVM e é baixado em segundo plano no Wi-Fi."
                } else {
                    "Ainda não coletado. O histórico vem dos formulários 10-K/10-Q da SEC EDGAR " +
                        "— toque em Atualizar no topo ou aguarde a fila de balanços."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
            )
        }
        return
    }

    val first = history.first().value
    val last = history.last().value
    val lossYears = history.count { it.value < 0 }
    val sourceLabel = if (isBr) "CVM" else "SEC EDGAR"

    SectionCard("Histórico de Lucros") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (!isBr || state.earningsBasis == "CONSOLIDATED") {
                        "Lucro líquido (Consolidado)"
                    } else {
                        "Lucro líquido (Controladores)"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted,
                )
                Text(
                    text = "$sourceLabel · ${history.first().year}–${history.last().year}",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            }
            com.lynchscreener.ui.components.EarningsCagrSeal(
                cagr = company.earningsCagr5y,
                consistent = state.earningsConsistent,
            )
        }

        Spacer(Modifier.height(14.dp))
        com.lynchscreener.ui.components.EarningsHistoryChart(years = history)
        Spacer(Modifier.height(10.dp))

        TtmLine(company)
        Spacer(Modifier.height(10.dp))

        val (verdict, tone) = when {
            state.earningsConsistent == true && lossYears == 0 && last > first ->
                "Lucro crescente e sem anos de prejuízo — padrão de qualidade." to colors.positive
            lossYears > 0 ->
                "${lossYears}x de prejuízo na série — crescimento não confiável." to colors.negative
            last <= first ->
                "Lucro estagnado ou em queda no período." to colors.textSecondary
            else ->
                "Série curta para concluir tendência." to colors.textMuted
        }
        Text(
            text = verdict,
            style = MaterialTheme.typography.bodySmall,
            color = tone,
        )
    }
}

@Composable
private fun TtmLine(company: RankedCompany) {
    val colors = LocalLynchColors.current
    val quarter = company.ttmQuarter ?: return
    val market = Market.fromCode(company.market)
    val quarterly = quarter.endsWith("Q1") || quarter.endsWith("Q2") ||
        quarter.endsWith("Q3") || quarter.endsWith("Q4")
    val label = if (quarterly) {
        "TTM — últimos 4 trimestres até $quarter"
    } else {
        "TTM — ano fiscal ${quarter.removePrefix("FY")} (trimestres insuficientes)"
    }
    val yoy = company.earningsYoy
    val tone = when {
        yoy == null -> colors.textMuted
        yoy > 0.0 -> colors.positive
        yoy < 0.0 -> colors.negative
        else -> colors.textSecondary
    }

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
            Text(
                text = Formatters.compact(company.ttmNetIncome, market) + " no período",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
            )
        }
        Text(
            text = Formatters.signedPercent(yoy) + " vs. 12m anteriores",
            style = MaterialTheme.typography.labelMedium,
            color = tone,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun SectorComparisonCard(state: DetailUiState) {
    val stats = state.sectorStats ?: return
    val company = state.company ?: return
    SectionCard("Empresa vs. Mediana do Setor (${stats.sector})") {
        ComparisonBar("P/L", company.pe, stats.medianPe, lowerIsBetter = true, isPercent = false)
        Spacer(Modifier.height(10.dp))
        ComparisonBar("P/VP", company.pb, stats.medianPb, lowerIsBetter = true, isPercent = false)
        Spacer(Modifier.height(10.dp))
        ComparisonBar("ROE", company.roe, stats.medianRoe, lowerIsBetter = false, isPercent = true)
        Spacer(Modifier.height(10.dp))
        ComparisonBar("DY", company.dividendYield, null, lowerIsBetter = false, isPercent = true)
    }
}

@Composable
private fun FundamentalsGrid(company: RankedCompany, market: Market) {
    val colors = LocalLynchColors.current
    val netDebt = company.netDebt
    val (debtLabel, debtValue, debtColor) = when {
        netDebt == null -> Triple("Caixa / Dívida", "—", null)
        netDebt < 0.0 -> Triple(
            "Caixa líquido",
            Formatters.compact(-netDebt, market),
            colors.positive,
        )
        else -> Triple(
            "Dívida líquida",
            Formatters.compact(netDebt, market),
            if ((company.netCashToMarketCap ?: 0.0) < -0.30) colors.negative else null,
        )
    }

    SectionCard("Fundamentos") {
        val cc = company.cashConversion
        val pegyVal = company.pegy
        val items = listOf(
            Triple("Valor de mercado", Formatters.compact(company.marketCap, market), null),
            Triple("Patrimônio líquido", Formatters.compact(company.equity, market), null),
            Triple("ROIC", Formatters.percent(company.roic), if ((company.roic ?: 0.0) >= 0.15) colors.positive else null),
            Triple(
                "FCF / Lucro",
                Formatters.percent(cc),
                when {
                    cc == null -> null
                    cc >= 0.80 -> colors.positive
                    cc < 0.60 -> colors.negative
                    else -> null
                },
            ),
            Triple("EV / EBIT", Formatters.ratio(company.evToEbit), null),
            Triple("AdjFCF Yield", Formatters.percent(company.fcfYield), if ((company.fcfYield ?: 0.0) >= 0.06) colors.positive else null),
            Triple(debtLabel, debtValue, debtColor),
            Triple("Lucro líquido 12m", Formatters.compact(company.netIncome12m, market), null),
            Triple(
                "Cresc. robusto (EPS)",
                Formatters.percent(company.robustGrowth ?: company.earningsCagr5y),
                if (company.earningsConsistent == false) colors.negative else null,
            ),
            Triple(
                "PEGY",
                Formatters.ratio(pegyVal),
                if (pegyVal != null && pegyVal < 1.0) colors.positive else null,
            ),
            Triple("Qualidade de dados", company.parsedQualityStatus.label, when (company.parsedQualityStatus) {
                com.lynchscreener.domain.model.QualityStatus.VALID -> colors.positive
                com.lynchscreener.domain.model.QualityStatus.WARNING -> colors.scoreNeutral
                com.lynchscreener.domain.model.QualityStatus.QUARANTINED -> colors.negative
            }),
            Triple("Liquidez diária", Formatters.compact(company.liquidity, market), null),
        )
        items.chunked(2).forEach { rowItems ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowItems.forEach { (label, value, color) ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.surfaceElevated,
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            IndicatorLabel(label)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                value,
                                style = MaterialTheme.typography.titleSmall,
                                color = color ?: colors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                if (rowItems.size == 1) Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun FooterCard(company: RankedCompany) {
    val colors = LocalLynchColors.current
    Text(
        "Preço: ${Formatters.relative(company.priceUpdatedAt)} · Balanço: ${Formatters.relative(company.fundamentalsUpdatedAt)}",
        style = MaterialTheme.typography.labelSmall,
        color = colors.textMuted,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    val colors = LocalLynchColors.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceCard,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(18.dp)),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}
