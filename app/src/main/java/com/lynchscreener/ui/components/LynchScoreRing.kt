package com.lynchscreener.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynchscreener.ui.theme.LocalLynchColors
import com.lynchscreener.ui.theme.scoreColor

/**
 * Circular 0..100 score gauge drawn with native [Canvas].
 *
 * Performance: [animate] defaults to `false` so list items render with ZERO
 * coroutines or per-frame animations during fast 90Hz scrolling. Set
 * `animate = true` only on the detail screen hero card.
 */
@Composable
fun LynchScoreRing(
    score: Int,
    modifier: Modifier = Modifier,
    size: Dp = 46.dp,
    strokeWidth: Dp = 4.dp,
    animate: Boolean = false,
) {
    val colors = LocalLynchColors.current
    val color = scoreColor(score, colors)
    val target = (score.coerceIn(0, 100)) / 100f
    val fontSize = if (size >= 72.dp) 24.sp else 13.sp

    val anim = if (animate) remember { Animatable(0f) } else null
    if (anim != null) {
        LaunchedEffect(target) {
            anim.animateTo(target, animationSpec = tween(durationMillis = 480))
        }
    }

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val fraction = anim?.value ?: target
            val stroke = strokeWidth.toPx()
            val inset = stroke / 2f
            val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
            val topLeft = Offset(inset, inset)

            // Subtle inner tint + track
            drawCircle(
                color = color.copy(alpha = 0.07f),
                radius = (this.size.minDimension - stroke * 2f) / 2f,
            )
            drawArc(
                color = color.copy(alpha = 0.16f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
            if (fraction > 0f) {
                drawArc(
                    color = color,
                    startAngle = -90f,
                    sweepAngle = 360f * fraction,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
        Text(
            text = score.toString(),
            fontSize = fontSize,
            color = color,
            fontWeight = FontWeight.Bold,
        )
    }
}
