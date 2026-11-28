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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynchscreener.domain.model.LynchFlag
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.RankingItem
import com.lynchscreener.ui.format.Formatters
import com.lynchscreener.ui.theme.LocalLynchColors
import com.lynchscreener.ui.theme.LynchColors
import com.lynchscreener.ui.theme.categoryColor

/**
 * High-performance, single-pass ranking card.
 *
 * Avoids `Surface` elevation layers, `FlowRow` intrinsic multi-passes and
 * spring animations so 90Hz LazyColumn flings stay locked under 6ms/frame.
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
    val cardShape = RoundedCornerShape(16.dp)
    val metricStripShape = RoundedCornerShape(11.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(colors.surfaceCard)
            .border(1.dp, colors.borderSubtle, cardShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        // Row 1: Rank + Ticker + Category + Name | Score Ring
        Row(verticalAlignment = Alignment.CenterVertically) {
            RankPill(item.overallRank)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = c.ticker,
                        style = MaterialTheme.typography.titleMedium,
                        fontSize = 16.5.sp,
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = Formatters.price(c.price, market),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.textSecondary,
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
                Spacer(Modifier.height(2.dp))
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
                        text = "${c.name ?: sector} · #$${item.sectorRank}".replace("#$", "#"),
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.5.sp,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if ((c.netCashToMarketCap ?: 0.0) > 0.0) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "● Caixa Líq.",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = colors.positive,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    if (flags.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        val primary = flags.first()
                        val extra = if (flags.size > 1) "+${flags.size - 1}" else ""
                        val tone = if (primary in SEVERE_FLAGS) colors.negative else colors.scoreNeutral
                        Text(
                            text = "⚠ ${primary.label}$extra",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = tone,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            if (c.lynchCategory != "Sem classificação") {
                LynchScoreRing(score = c.lynchScore, size = 44.dp, strokeWidth = 4.dp, animate = false)
            } else {
                PendingScoreBadge()
            }
        }

        Spacer(Modifier.height(10.dp))

        // Row 2: Tinted 5-column metric strip
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(metricStripShape)
                .background(colors.background.copy(alpha = 0.65f))
                .padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            IndicatorValue(
                label = "PEGY",
                value = Formatters.ratio(c.pegy),
                valueColor = pegyColor(c.pegy, colors),
                modifier = Modifier.weight(1f),
            )
            IndicatorValue(
                label = "P/L",
                value = Formatters.ratio(c.pe),
                modifier = Modifier.weight(1f),
            )
            IndicatorValue(
                label = "P/VP",
                value = Formatters.ratio(c.pb),
                modifier = Modifier.weight(1f),
            )
            IndicatorValue(
                label = "ROE",
                value = Formatters.percent(c.roe),
                valueColor = if ((c.roe ?: 0.0) >= 0.20) colors.positive else Color.Unspecified,
                modifier = Modifier.weight(1.05f),
            )
            IndicatorValue(
                label = "DY",
                value = Formatters.percent(c.dividendYield),
                modifier = Modifier.weight(1f),
            )
        }
    }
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
            .size(44.dp)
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
