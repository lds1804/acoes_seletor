package com.lynchscreener.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynchscreener.ui.theme.LocalLynchColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
 * Animated app emblem matching the adaptive launcher & splash icon:
 * obsidian-emerald squircle + sweeping Lynch Score gauge + 3 ascending GARP bars
 * + golden tenbagger spark. Runs a finite one-shot entrance animation (0 FPS idle)
 * and replays on tap.
 */
@Composable
fun BrandMark(modifier: Modifier = Modifier) {
    val colors = LocalLynchColors.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    val sparkPath = remember { Path() }

    LaunchedEffect(Unit) {
        delay(220L)
        progress.animateTo(1f, tween(durationMillis = 820, easing = FastOutSlowInEasing))
    }

    val shape = RoundedCornerShape(11.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(36.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF0E1B24), Color(0xFF0A241E)),
                ),
            )
            .border(1.dp, colors.accentPrimary.copy(alpha = 0.38f), shape)
            .semantics { contentDescription = "Ícone animado Lynch Screener" }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Image,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    scope.launch {
                        progress.snapTo(0f)
                        progress.animateTo(1f, tween(durationMillis = 780, easing = FastOutSlowInEasing))
                    }
                },
            ),
    ) {
        Canvas(Modifier.size(26.dp)) {
            val p = progress.value
            val w = size.width
            val h = size.height
            val stroke = w * 0.105f
            val arcInset = stroke / 2f + w * 0.03f
            val arcTopLeft = Offset(arcInset, arcInset)
            val arcSize = Size(w - arcInset * 2f, h - arcInset * 2f)

            // Subtle radial emerald glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(colors.accentPrimary.copy(alpha = 0.22f), Color.Transparent),
                    center = center,
                    radius = w * 0.55f,
                ),
                radius = w * 0.55f,
            )

            // 260° gauge track
            drawArc(
                color = Color(0xFF94A3B8).copy(alpha = 0.20f),
                startAngle = 140f,
                sweepAngle = 260f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )

            // Sweeping emerald score arc
            val arcProg = ((p - 0.05f) / 0.75f).coerceIn(0f, 1f)
            if (arcProg > 0f) {
                drawArc(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF059669), Color(0xFF10B981), Color(0xFF6EE7B7)),
                        start = Offset(0f, h),
                        end = Offset(w, 0f),
                    ),
                    startAngle = 140f,
                    sweepAngle = 214f * arcProg,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }

            // 3 staggered ascending earnings bars inside the ring
            val baseline = h * 0.72f
            val barW = w * 0.115f
            val r = CornerRadius(barW / 2f, barW / 2f)

            val b1 = ((p - 0.12f) / 0.42f).coerceIn(0f, 1f)
            val b2 = ((p - 0.24f) / 0.44f).coerceIn(0f, 1f)
            val b3 = ((p - 0.36f) / 0.46f).coerceIn(0f, 1f)

            if (b1 > 0f) {
                val bh = h * 0.20f * b1
                drawRoundRect(
                    color = Color(0xFF34D399).copy(alpha = 0.82f),
                    topLeft = Offset(w * 0.29f, baseline - bh),
                    size = Size(barW, bh),
                    cornerRadius = r,
                )
            }
            if (b2 > 0f) {
                val bh = h * 0.32f * b2
                drawRoundRect(
                    color = Color(0xFF6EE7B7).copy(alpha = 0.92f),
                    topLeft = Offset(w * 0.442f, baseline - bh),
                    size = Size(barW, bh),
                    cornerRadius = r,
                )
            }
            if (b3 > 0f) {
                val bh = h * 0.44f * b3
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.White, Color(0xFF6EE7B7)),
                        startY = baseline - bh,
                        endY = baseline,
                    ),
                    topLeft = Offset(w * 0.595f, baseline - bh),
                    size = Size(barW, bh),
                    cornerRadius = r,
                )
            }

            // Golden tenbagger 4-point spark star
            val sparkProg = ((p - 0.55f) / 0.45f).coerceIn(0f, 1f)
            if (sparkProg > 0f) {
                val cx = w * 0.345f
                val cy = h * 0.355f
                val outer = w * 0.088f
                val inner = outer * 0.30f
                sparkPath.reset()
                sparkPath.moveTo(cx, cy - outer)
                sparkPath.lineTo(cx + inner, cy - inner)
                sparkPath.lineTo(cx + outer, cy)
                sparkPath.lineTo(cx + inner, cy + inner)
                sparkPath.lineTo(cx, cy + outer)
                sparkPath.lineTo(cx - inner, cy + inner)
                sparkPath.lineTo(cx - outer, cy)
                sparkPath.lineTo(cx - inner, cy - inner)
                sparkPath.close()

                withTransform({
                    rotate(degrees = (1f - sparkProg) * -55f, pivot = Offset(cx, cy))
                    scale(scaleX = sparkProg, scaleY = sparkProg, pivot = Offset(cx, cy))
                }) {
                    drawPath(path = sparkPath, color = Color(0xFFFBBF24))
                }
            }
        }
    }
}
