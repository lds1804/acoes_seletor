package com.lynchscreener.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynchscreener.domain.model.AssetClassClassifier
import com.lynchscreener.domain.model.LynchFlag
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.QualityStatus
import com.lynchscreener.domain.model.RankingItem
import com.lynchscreener.ui.format.Formatters
import com.lynchscreener.ui.theme.LocalLynchColors
import com.lynchscreener.ui.theme.LynchColors
import com.lynchscreener.ui.theme.categoryColor
import com.lynchscreener.ui.theme.scoreColor

/**
 * High-performance, single-pass flagship fintech ranking card.
 *
 * Top-3 ranks receive a subtle ambient corner sheen; metrics sit in a crisp
 * divided tabular strip for effortless vertical scanning at 90Hz.
 */
@Composable
fun StockRankCard(
    item: RankingItem,
    market: Market,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalLynchColors.current
    val c = item.company
    val flags = c.flags
    val isTop3 = item.overallRank in 1..3
    val ringTint = scoreColor(c.lynchScore, colors)
    val cardShape = RoundedCornerShape(18.dp)
    val metricStripShape = RoundedCornerShape(12.dp)
    val borderColor = if (item.overallRank == 1) {
        colors.accentPrimary.copy(alpha = 0.38f)
    } else {
        colors.borderSubtle
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(colors.surfaceCard)
            .drawBehind {
                if (isTop3) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(ringTint.copy(alpha = 0.09f), Color.Transparent),
                            center = Offset(size.width * 0.92f, size.height * 0.18f),
                            radius = size.width * 0.55f,
                        ),
                        radius = size.width * 0.55f,
                        center = Offset(size.width * 0.92f, size.height * 0.18f),
                    )
                }
            }
            .border(1.dp, borderColor, cardShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        // Row 1: Rank + Ticker/Price/Company + Score Ring
        Row(verticalAlignment = Alignment.CenterVertically) {
            RankPill(item.overallRank)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = c.ticker,
                        style = MaterialTheme.typography.titleMedium,
                        fontSize = 17.sp,
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = Formatters.price(c.price, market),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.textPrimary.copy(alpha = 0.85f),
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (c.lynchCategory != "Sem classificação") {
                        Spacer(Modifier.width(8.dp))
                        MiniSeal(
                            text = c.lynchCategory,
                            color = categoryColor(c.lynchCategory, colors),
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = c.name ?: (c.sector ?: "—"),
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (c.lynchCategory != "Sem classificação") {
                LynchScoreRing(score = c.lynchScore, size = 46.dp, strokeWidth = 4.dp, animate = false)
            } else {
                PendingScoreBadge()
            }
        }

        Spacer(Modifier.height(8.dp))

        // Row 2: Clean micro-metadata line (sector + sector rank + seals)
        Row(verticalAlignment = Alignment.CenterVertically) {
            val sector = c.sector ?: "Outros"
            Icon(
                sectorIcon(sector),
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(12.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = "$sector · #${item.sectorRank}",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 11.sp,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if ((c.netCashToMarketCap ?: 0.0) > 0.0) {
                Spacer(Modifier.width(6.dp))
                MiniSeal(text = "Caixa Líq.", color = colors.positive)
            }
            val qStatus = c.parsedQualityStatus
            val qFlags = c.parsedQualityFlags
            when {
                qStatus == QualityStatus.QUARANTINED -> {
                    Spacer(Modifier.width(6.dp))
                    val reason = qFlags.firstOrNull { it.quarantines }?.label ?: "Quarentena"
                    MiniSeal(text = "⛔ $reason", color = colors.negative)
                }
                qFlags.isNotEmpty() -> {
                    Spacer(Modifier.width(6.dp))
                    val primary = qFlags.first()
                    val extra = if (qFlags.size > 1) " +${qFlags.size - 1}" else ""
                    MiniSeal(text = "⚠ ${primary.label}$extra", color = colors.scoreNeutral)
                }
                flags.isNotEmpty() -> {
                    Spacer(Modifier.width(6.dp))
                    val primary = flags.first()
                    val extra = if (flags.size > 1) " +${flags.size - 1}" else ""
                    val tone = if (primary in SEVERE_FLAGS) colors.negative else colors.scoreNeutral
                    MiniSeal(text = "⚠ ${primary.label}$extra", color = tone)
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Row 3: Divided 5-column institutional metric strip (shows ROIC only for NON_FINANCIAL)
        val ac = AssetClassClassifier.classify(c.sector, c.subsector)
        val isFinOrReit = ac == com.lynchscreener.domain.model.AssetClass.FINANCIAL ||
            ac == com.lynchscreener.domain.model.AssetClass.REIT
        val showRoic = ac == com.lynchscreener.domain.model.AssetClass.NON_FINANCIAL && c.roic != null
        val profLabel = if (showRoic) "ROIC" else "ROE"
        val profValue = if (showRoic) c.roic else c.roe

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(metricStripShape)
                .background(colors.background.copy(alpha = 0.72f))
                .border(1.dp, colors.borderSubtle.copy(alpha = 0.65f), metricStripShape)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            IndicatorValue(
                label = "PEGY",
                value = Formatters.ratio(c.pegy),
                valueColor = pegyColor(c.pegy, colors),
                modifier = Modifier.weight(1f),
            )
            MetricDivider(colors.borderSubtle)
            IndicatorValue(
                label = "P/L",
                value = Formatters.ratio(c.pe),
                modifier = Modifier.weight(1f).padding(start = 6.dp),
            )
            MetricDivider(colors.borderSubtle)
            val cc = c.cashConversion
            IndicatorValue(
                label = if (cc != null && !isFinOrReit) "FCF/L" else "P/VP",
                value = if (cc != null && !isFinOrReit) Formatters.percent(cc) else Formatters.ratio(c.pb),
                valueColor = if (cc != null && !isFinOrReit && cc < 0.60) colors.scoreNeutral else Color.Unspecified,
                modifier = Modifier.weight(1f).padding(start = 6.dp),
            )
            MetricDivider(colors.borderSubtle)
            IndicatorValue(
                label = profLabel,
                value = Formatters.percent(profValue),
                valueColor = if ((profValue ?: 0.0) >= 0.18) colors.positive else Color.Unspecified,
                modifier = Modifier.weight(1.08f).padding(start = 6.dp),
            )
            MetricDivider(colors.borderSubtle)
            IndicatorValue(
                label = "DY",
                value = Formatters.percent(c.dividendYield),
                modifier = Modifier.weight(1f).padding(start = 6.dp),
            )
        }
    }
}

@Composable
private fun MetricDivider(color: Color) {
    Box(
        Modifier
            .width(1.dp)
            .height(24.dp)
            .background(color.copy(alpha = 0.6f)),
    )
}

private val SEVERE_FLAGS = setOf(
    LynchFlag.INCOMPLETE_DATA,
    LynchFlag.THIN_EQUITY,
    LynchFlag.PROFIT_DROP,
)

@Composable
private fun PendingScoreBadge() {
    val colors = LocalLynchColors.current
    Box(
        modifier = Modifier
            .size(46.dp)
            .clip(CircleShape)
            .border(1.dp, colors.borderSubtle, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text("—", style = MaterialTheme.typography.labelMedium, color = colors.textMuted)
    }
}

private fun pegyColor(pegy: Double?, colors: LynchColors): Color =
    when {
        pegy == null -> colors.textPrimary
        pegy < 1.0 -> colors.positive
        pegy < 1.5 -> colors.scoreNeutral
        else -> colors.negative
    }
