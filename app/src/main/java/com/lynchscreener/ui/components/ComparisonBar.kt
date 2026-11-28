package com.lynchscreener.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lynchscreener.ui.format.Formatters
import com.lynchscreener.ui.theme.LocalLynchColors
import kotlin.math.abs

/**
 * Refined comparison bar: company value vs. sector median.
 *
 * Treats values within ±5% of the sector median as neutral ("em linha") rather
 * than coloring rounding ties bright red.
 */
@Composable
fun ComparisonBar(
    label: String,
    companyValue: Double?,
    sectorValue: Double?,
    lowerIsBetter: Boolean,
    isPercent: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = LocalLynchColors.current

    val accent = when {
        companyValue == null || sectorValue == null -> colors.textPrimary
        lowerIsBetter && companyValue <= 0.0 -> colors.negative
        sectorValue != 0.0 && abs(companyValue - sectorValue) / abs(sectorValue) <= 0.05 -> colors.scoreGood
        lowerIsBetter && sectorValue <= 0.0 -> colors.positive
        lowerIsBetter && companyValue < sectorValue -> colors.positive
        !lowerIsBetter && companyValue > sectorValue -> colors.positive
        else -> colors.negative
    }

    val formattedCompany = if (isPercent) Formatters.percent(companyValue) else Formatters.ratio(companyValue)
    val formattedSector = if (isPercent) Formatters.percent(sectorValue) else Formatters.ratio(sectorValue)

    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.textSecondary,
            modifier = Modifier.width(44.dp),
        )
        Spacer(Modifier.width(8.dp))
        Canvas(
            Modifier
                .weight(1f)
                .height(14.dp),
        ) {
            val trackH = 6.dp.toPx()
            val topY = (size.height - trackH) / 2f
            val r = CornerRadius(trackH / 2f, trackH / 2f)

            drawRoundRect(
                color = colors.surfaceElevated,
                topLeft = Offset(0f, topY),
                size = Size(size.width, trackH),
                cornerRadius = r,
            )

            val posCompany = companyValue?.takeIf { it > 0.0 } ?: 0.0
            val posSector = sectorValue?.takeIf { it > 0.0 } ?: 0.0
            val max = (maxOf(posCompany, posSector) * 1.08).coerceAtLeast(1e-9)

            if (companyValue != null && companyValue > 0.0) {
                val fillW = ((companyValue / max).toFloat().coerceIn(0f, 1f) * size.width)
                    .coerceAtLeast(trackH)
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(0f, topY),
                    size = Size(fillW.coerceAtMost(size.width), trackH),
                    cornerRadius = r,
                )
            }
            if (sectorValue != null && sectorValue > 0.0) {
                val tickX = ((sectorValue / max).toFloat().coerceIn(0.02f, 0.98f) * size.width)
                drawRoundRect(
                    color = colors.textPrimary,
                    topLeft = Offset(tickX - 1.5.dp.toPx(), 1.dp.toPx()),
                    size = Size(3.dp.toPx(), size.height - 2.dp.toPx()),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.width(78.dp)) {
            Text(
                text = formattedCompany,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = accent,
                textAlign = TextAlign.End,
            )
            if (sectorValue != null) {
                Text(
                    text = "med. $formattedSector",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}
