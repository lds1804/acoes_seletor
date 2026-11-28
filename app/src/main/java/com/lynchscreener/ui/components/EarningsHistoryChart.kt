package com.lynchscreener.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynchscreener.ui.detail.EarningsYear
import com.lynchscreener.ui.format.Formatters
import com.lynchscreener.ui.theme.LocalLynchColors
import java.util.Locale
import kotlin.math.abs

private val ptBr = Locale("pt", "BR")

private fun compactAmount(value: Double): String {
    val a = abs(value)
    val (divisor, suffix) = when {
        a >= 1_000_000_000.0 -> 1_000_000_000.0 to " bi"
        a >= 1_000_000.0 -> 1_000_000.0 to " mi"
        a >= 1_000.0 -> 1_000_000.0 to " mil"
        else -> 1.0 to ""
    }
    val scaled = value / divisor
    val text = if (a >= 1_000.0) {
        String.format(ptBr, "%.1f", scaled)
    } else {
        String.format(ptBr, "%.0f", scaled)
    }
    return "$text$suffix"
}

/**
 * Editorial financial column chart with subtle dashed reference gridlines and
 * spotlight emphasis on the most recent fiscal year.
 */
@Composable
fun EarningsHistoryChart(
    years: List<EarningsYear>,
    modifier: Modifier = Modifier,
) {
    if (years.isEmpty()) return
    val colors = LocalLynchColors.current
    val maxAbs = years.maxOf { abs(it.value) }.coerceAtLeast(1.0)
    val hasNegative = years.any { it.value < 0 }
    val lastIdx = years.lastIndex

    Column(modifier.fillMaxWidth()) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(112.dp),
        ) {
            val slot = size.width / years.size
            val barWidth = (slot * 0.56f).coerceAtMost(38.dp.toPx())
            val baseline = if (hasNegative) size.height * 0.68f else size.height - 2.dp.toPx()
            val amplitude = if (hasNegative) size.height * 0.64f else size.height * 0.90f
            val corner = CornerRadius(6.dp.toPx(), 6.dp.toPx())
            val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)

            // Subtle reference gridlines (50% and 100%)
            for (step in listOf(0.5f, 1.0f)) {
                val gy = baseline - amplitude * step
                drawLine(
                    color = colors.borderSubtle.copy(alpha = 0.55f),
                    start = Offset(0f, gy),
                    end = Offset(size.width, gy),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = dash,
                )
            }

            // Solid zero baseline
            drawLine(
                color = colors.borderSubtle,
                start = Offset(0f, baseline),
                end = Offset(size.width, baseline),
                strokeWidth = 1.dp.toPx(),
            )

            years.forEachIndexed { i, point ->
                val ratio = (abs(point.value) / maxAbs).toFloat()
                val h = (amplitude * ratio).coerceAtLeast(4.dp.toPx())
                val left = i * slot + (slot - barWidth) / 2f
                val loss = point.value < 0
                val isLatest = i == lastIdx
                val top = if (loss) baseline else baseline - h
                val brush = when {
                    loss -> Brush.verticalGradient(
                        listOf(colors.negative, colors.negative.copy(alpha = 0.45f)),
                        startY = top,
                        endY = top + h,
                    )
                    isLatest -> Brush.verticalGradient(
                        listOf(colors.accentPrimary, colors.accentPrimary.copy(alpha = 0.55f)),
                        startY = top,
                        endY = top + h,
                    )
                    else -> Brush.verticalGradient(
                        listOf(colors.accentPrimary.copy(alpha = 0.72f), colors.accentPrimary.copy(alpha = 0.25f)),
                        startY = top,
                        endY = top + h,
                    )
                }
                drawRoundRect(
                    brush = brush,
                    topLeft = Offset(left, top),
                    size = Size(barWidth, h),
                    cornerRadius = corner,
                )
            }
        }

        Spacer(Modifier.height(7.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            years.forEachIndexed { i, point ->
                val isLatest = i == lastIdx
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = compactAmount(point.value),
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 9.5.sp,
                        color = when {
                            point.value < 0 -> colors.negative
                            isLatest -> colors.textPrimary
                            else -> colors.textSecondary
                        },
                        fontWeight = if (isLatest) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = point.year.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        color = if (isLatest) colors.accentPrimary else colors.textMuted,
                        fontWeight = if (isLatest) FontWeight.Bold else FontWeight.Medium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
fun EarningsCagrSeal(cagr: Double?, consistent: Boolean?, modifier: Modifier = Modifier) {
    val colors = LocalLynchColors.current
    val tone: Color = when {
        cagr == null -> colors.textMuted
        consistent == false -> colors.negative
        cagr >= 0.15 -> colors.accentPrimary
        cagr >= 0.05 -> colors.scoreNeutral
        else -> colors.textSecondary
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(tone.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Box(Modifier.size(5.dp).clip(RoundedCornerShape(3.dp)).background(tone))
        Spacer(Modifier.width(6.dp))
        Text(
            text = if (cagr != null) Formatters.percent(cagr) + " a.a." else "sem série",
            style = MaterialTheme.typography.labelSmall,
            color = tone,
            fontWeight = FontWeight.Bold,
        )
    }
}
