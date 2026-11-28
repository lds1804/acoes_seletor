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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lynchscreener.ui.format.Formatters
import com.lynchscreener.ui.theme.LocalLynchColors

/**
 * Clean Canvas-based comparison bar: company value vs. sector median.
 *
 * When [lowerIsBetter] is true (P/L, P/VP), non-positive values (losses or
 * negative equity) are treated as worse rather than "cheaper".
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

    val better: Boolean? = when {
        companyValue == null || sectorValue == null -> null
        lowerIsBetter && companyValue <= 0.0 -> false
        lowerIsBetter && sectorValue <= 0.0 -> true
        lowerIsBetter -> companyValue < sectorValue
        else -> companyValue > sectorValue
    }
    val accent = when (better) {
        true -> colors.positive
        false -> colors.negative
        null -> colors.textSecondary
    }

    val formattedCompany = if (isPercent) Formatters.percent(companyValue) else Formatters.ratio(companyValue)
    val formattedSector = if (isPercent) Formatters.percent(sectorValue) else Formatters.ratio(sectorValue)

    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted,
            modifier = Modifier.width(44.dp),
        )
        Spacer(Modifier.width(8.dp))
        Canvas(
            Modifier
                .weight(1f)
                .height(10.dp),
        ) {
            val cy = size.height / 2
            val strokeW = 4.dp.toPx()

            drawLine(
                color = colors.surfaceElevated,
                start = Offset(0f, cy),
                end = Offset(size.width, cy),
                strokeWidth = strokeW,
                cap = StrokeCap.Round,
            )

            val posCompany = companyValue?.takeIf { it > 0.0 } ?: 0.0
            val posSector = sectorValue?.takeIf { it > 0.0 } ?: 0.0
            val max = maxOf(posCompany, posSector).coerceAtLeast(1e-9)

            if (companyValue != null && companyValue > 0.0) {
                val companyEnd = (companyValue / max).toFloat().coerceIn(0f, 1f) * size.width
                drawLine(
                    color = accent,
                    start = Offset(0f, cy),
                    end = Offset(companyEnd, cy),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round,
                )
            }
            if (sectorValue != null && sectorValue > 0.0) {
                val tickX = (sectorValue / max).toFloat().coerceIn(0f, 1f) * size.width
                drawLine(
                    color = colors.textSecondary,
                    start = Offset(tickX, cy - 4.dp.toPx()),
                    end = Offset(tickX, cy + 4.dp.toPx()),
                    strokeWidth = 2.dp.toPx(),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.width(76.dp)) {
            Text(
                text = formattedCompany,
                style = MaterialTheme.typography.titleSmall,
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
