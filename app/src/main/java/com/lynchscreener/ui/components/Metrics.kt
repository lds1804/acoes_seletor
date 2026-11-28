package com.lynchscreener.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynchscreener.ui.theme.LocalLynchColors

/** Uppercase muted label for indicator names (P/L, P/VP, ROE, DY, PEGY). */
@Composable
fun IndicatorLabel(text: String, modifier: Modifier = Modifier) {
    val colors = LocalLynchColors.current
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        fontSize = 9.5.sp,
        letterSpacing = 0.5.sp,
        color = colors.textMuted,
        maxLines = 1,
        modifier = modifier,
    )
}

/** A label + numeric value pair (tabular figures). */
@Composable
fun IndicatorValue(
    label: String,
    value: String,
    valueColor: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
) {
    val colors = LocalLynchColors.current
    Column(modifier = modifier) {
        IndicatorLabel(label)
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = if (valueColor == Color.Unspecified) colors.textPrimary else valueColor,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Small translucent seal/badge (e.g. "Caixa Líq.", category, alert). */
@Composable
fun MiniSeal(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.13f))
            .padding(horizontal = 7.dp, vertical = 2.5.dp),
    )
}

/** Top-3 position pill: gold / silver / bronze subtle fills. */
@Composable
fun RankPill(rank: Int, modifier: Modifier = Modifier) {
    val colors = LocalLynchColors.current
    val (bg, fg, borderCol) = when (rank) {
        1 -> Triple(Color(0xFFFBBF24).copy(alpha = 0.15f), Color(0xFFFBBF24), Color(0xFFFBBF24).copy(alpha = 0.35f))
        2 -> Triple(Color(0xFFCBD5E1).copy(alpha = 0.14f), Color(0xFFE2E8F0), Color(0xFFCBD5E1).copy(alpha = 0.30f))
        3 -> Triple(Color(0xFFE0A96D).copy(alpha = 0.15f), Color(0xFFE0A96D), Color(0xFFE0A96D).copy(alpha = 0.32f))
        else -> Triple(colors.surfaceElevated, colors.textSecondary, colors.borderSubtle)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, borderCol, RoundedCornerShape(8.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(
            text = "#$rank",
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * Custom rounded progress bar without Material 3's stop-dot or track gap.
 */
@Composable
fun SmoothProgressBar(
    progress: Float,
    color: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp,
) {
    val clamped = progress.coerceIn(0f, 1f)
    Canvas(modifier.fillMaxWidth().height(height)) {
        val r = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(color = trackColor, size = size, cornerRadius = r)
        if (clamped > 0f) {
            val fillWidth = (size.width * clamped).coerceAtLeast(size.height)
            drawRoundRect(
                color = color,
                size = Size(fillWidth.coerceAtMost(size.width), size.height),
                cornerRadius = r,
            )
        }
    }
}

/**
 * Custom themed filter pill (replaces Material 3's blue-tinted FilterChip so
 * chips harmonize with the emerald/slate palette).
 */
@Composable
fun LynchFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
) {
    val colors = LocalLynchColors.current
    val shape = RoundedCornerShape(10.dp)
    val bg = if (selected) colors.accentPrimary.copy(alpha = 0.16f) else colors.surfaceCard
    val border = if (selected) colors.accentPrimary.copy(alpha = 0.65f) else colors.borderSubtle
    val fg = if (selected) colors.accentPrimary else colors.textSecondary

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(34.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/**
 * Subtle top radial ambient glow that gives screens depth without extra GPU layers.
 */
@Composable
fun Modifier.ambientTopGlow(): Modifier {
    val accent = LocalLynchColors.current.accentPrimary
    return this.drawBehind {
        val radius = size.width * 0.85f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.08f), Color.Transparent),
                center = Offset(size.width * 0.18f, -size.height * 0.04f),
                radius = radius,
            ),
            radius = radius,
            center = Offset(size.width * 0.18f, -size.height * 0.04f),
        )
    }
}

/**
 * Minimalist geometric brand emblem (emerald gradient squircle + rising bars).
 */
@Composable
fun BrandMark(modifier: Modifier = Modifier) {
    val colors = LocalLynchColors.current
    val shape = RoundedCornerShape(9.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(30.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(colors.accentPrimary, colors.accentPrimary.copy(alpha = 0.55f)),
                ),
            ),
    ) {
        Canvas(Modifier.size(15.dp)) {
            val w = size.width
            val h = size.height
            val barW = w * 0.22f
            val r = CornerRadius(barW / 2f, barW / 2f)
            val c = colors.onAccent
            drawRoundRect(c.copy(alpha = 0.7f), Offset(0f, h * 0.55f), Size(barW, h * 0.45f), r)
            drawRoundRect(c.copy(alpha = 0.85f), Offset(w * 0.39f, h * 0.30f), Size(barW, h * 0.70f), r)
            drawRoundRect(c, Offset(w * 0.78f, 0f), Size(barW, h), r)
        }
    }
}
