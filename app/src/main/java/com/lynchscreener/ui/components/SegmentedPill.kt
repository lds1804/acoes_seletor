package com.lynchscreener.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.lynchscreener.ui.theme.LocalLynchColors

/**
 * Lightweight segmented control WITHOUT `BoxWithConstraints` (`SubcomposeLayout`).
 *
 * Uses `onSizeChanged` + RenderNode `graphicsLayer` translation so sliding between
 * options never triggers subcomposition or layout thrashing.
 */
@Composable
fun SegmentedPill(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    subtle: Boolean = false,
) {
    val colors = LocalLynchColors.current
    val count = options.size.coerceAtLeast(1)
    var totalWidthPx by remember { mutableIntStateOf(0) }
    val animatedIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 500f),
        label = "segmentedSlide",
    )

    val containerShape = RoundedCornerShape(12.dp)
    val indicatorColor = if (subtle) colors.surfaceCard else colors.accentPrimary
    val selectedTextColor = if (subtle) colors.textPrimary else colors.onAccent

    Box(
        modifier = modifier
            .clip(containerShape)
            .background(colors.surfaceElevated)
            .border(1.dp, colors.borderSubtle, containerShape)
            .onSizeChanged { totalWidthPx = it.width }
            .padding(3.dp),
    ) {
        if (totalWidthPx > 0) {
            Box(
                Modifier
                    .layout { measurable, constraints ->
                        val segW = constraints.maxWidth / count
                        val placeable = measurable.measure(
                            Constraints.fixed(segW, constraints.maxHeight),
                        )
                        layout(segW, constraints.maxHeight) {
                            placeable.place(0, 0)
                        }
                    }
                    .graphicsLayer {
                        val segW = size.width
                        translationX = segW * animatedIndex
                    }
                    .clip(RoundedCornerShape(9.dp))
                    .background(indicatorColor)
                    .then(
                        if (subtle) Modifier.border(1.dp, colors.borderSubtle, RoundedCornerShape(9.dp))
                        else Modifier,
                    ),
            )
        }

        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val interactionSource = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(interactionSource = interactionSource, indication = null) {
                            onSelect(index)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) selectedTextColor else colors.textSecondary,
                    )
                }
            }
        }
    }
}
