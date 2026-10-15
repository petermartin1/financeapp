package com.financeapp.ui.components.charts

import java.util.Locale

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.ui.theme.Spacing
import com.financeapp.ui.animations.rememberPieSliceAnimation
import kotlin.math.cos
import kotlin.math.sin

/**
 * Data model for pie chart slices
 */
data class PieChartData(
    val label: String,
    val value: Float,
    val color: Color
)

/**
 * Professional pie chart component with legend and labels
 *
 * Features:
 * - Automatic percentage calculation
 * - Hover effects (future enhancement)
 * - Legend with color indicators
 * - Center hole for donut chart style
 * - Click interactions (future enhancement)
 */
@Composable
fun PieChart(
    data: List<PieChartData>,
    modifier: Modifier = Modifier,
    showLegend: Boolean = true,
    showLabels: Boolean = true,
    centerHoleRatio: Float = 0f, // 0 = full pie, 0.5 = donut with 50% hole
    totalLabel: String? = null,
    animationEnabled: Boolean = true,
    onSliceClick: ((Int) -> Unit)? = null,
    selectedIndex: Int? = null
) {
    if (data.isEmpty()) {
        EmptyChartState(
            message = "No data to display",
            modifier = modifier
        )
        return
    }

    val total = data.sumOf { it.value.toDouble() }.toFloat()

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Pie chart
            Box(
                modifier = Modifier
                    .weight(1f)
                    .aspectRatio(1f),
                contentAlignment = Alignment.Center
            ) {
                val sliceValues = data.map { it.value }
                // The tap handler outlives recompositions with unchanged slices; always call the latest callback.
                val currentOnSliceClick by rememberUpdatedState(onSliceClick)
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                        .then(
                            if (onSliceClick != null) {
                                Modifier.pointerInput(sliceValues, centerHoleRatio) {
                                    detectTapGestures { tap ->
                                        pieSliceAt(
                                            tapX = tap.x,
                                            tapY = tap.y,
                                            width = size.width.toFloat(),
                                            height = size.height.toFloat(),
                                            values = sliceValues,
                                            centerHoleRatio = centerHoleRatio
                                        )?.let { currentOnSliceClick?.invoke(it) }
                                    }
                                }
                            } else Modifier
                        )
                ) {
                    var startAngle = -90f

                    data.forEachIndexed { index, slice ->
                        val sweepAngle = (slice.value / total) * 360f

                        // Get animation progress for this slice (only if animation enabled)
                        val animProgress = if (animationEnabled) {
                            // We'll use a remembered value per index
                            1f // Placeholder - actual animation happens in AnimatedPieChart wrapper
                        } else {
                            1f
                        }

                        // Draw slice
                        drawArc(
                            color = slice.color,
                            startAngle = startAngle,
                            sweepAngle = sweepAngle,
                            useCenter = true,
                            size = Size(size.minDimension, size.minDimension),
                            topLeft = Offset(
                                (size.width - size.minDimension) / 2,
                                (size.height - size.minDimension) / 2
                            )
                        )

                        startAngle += sweepAngle
                    }

                    // Emphasize the selected slice by redrawing it slightly larger on top.
                    selectedIndex?.let { sel ->
                        if (sel in data.indices && total > 0f) {
                            val selStart = -90f + data.take(sel).sumOf { ((it.value / total) * 360f).toDouble() }.toFloat()
                            val selSweep = (data[sel].value / total) * 360f
                            val bump = size.minDimension * 0.04f
                            drawArc(
                                color = data[sel].color,
                                startAngle = selStart,
                                sweepAngle = selSweep,
                                useCenter = true,
                                size = Size(size.minDimension + bump, size.minDimension + bump),
                                topLeft = Offset(
                                    (size.width - size.minDimension - bump) / 2,
                                    (size.height - size.minDimension - bump) / 2
                                )
                            )
                        }
                    }

                    // Draw center hole for donut chart
                    if (centerHoleRatio > 0f) {
                        val holeSize = size.minDimension * centerHoleRatio
                        drawCircle(
                            color = Color.White,
                            radius = holeSize / 2,
                            center = center
                        )
                    }
                }

                // Center label for donut charts
                if (centerHoleRatio > 0f && totalLabel != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = totalLabel,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Legend
            if (showLegend) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = Spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    data.forEach { slice ->
                        val percentage = (slice.value / total) * 100
                        ChartLegendItem(
                            label = slice.label,
                            color = slice.color,
                            value = String.format(Locale.ROOT, "%.1f%%", percentage)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Donut chart variant (pie chart with center hole)
 */
@Composable
fun DonutChart(
    data: List<PieChartData>,
    modifier: Modifier = Modifier,
    showLegend: Boolean = true,
    totalLabel: String? = null,
    animationEnabled: Boolean = true,
    onSliceClick: ((Int) -> Unit)? = null,
    selectedIndex: Int? = null
) {
    PieChart(
        data = data,
        modifier = modifier,
        showLegend = showLegend,
        centerHoleRatio = 0.5f,
        totalLabel = totalLabel,
        animationEnabled = animationEnabled,
        onSliceClick = onSliceClick,
        selectedIndex = selectedIndex
    )
}

/**
 * AnimatedPieChart with staggered slice animations
 */
@Composable
fun AnimatedPieChart(
    data: List<PieChartData>,
    modifier: Modifier = Modifier,
    showLegend: Boolean = true,
    showLabels: Boolean = true,
    centerHoleRatio: Float = 0f,
    totalLabel: String? = null,
    onSliceClick: ((Int) -> Unit)? = null,
    selectedIndex: Int? = null
) {
    if (data.isEmpty()) {
        EmptyChartState(
            message = "No data to display",
            modifier = modifier
        )
        return
    }

    val total = data.sumOf { it.value.toDouble() }.toFloat()

    // Get animation progress for each slice
    val sliceAnimations = data.mapIndexed { index, _ ->
        rememberPieSliceAnimation(
            sliceIndex = index,
            sliceCount = data.size,
            durationMillis = 600,
            staggerMillis = 40
        )
    }

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Pie chart
            Box(
                modifier = Modifier
                    .weight(1f)
                    .aspectRatio(1f),
                contentAlignment = Alignment.Center
            ) {
                val sliceValues = data.map { it.value }
                // The tap handler outlives recompositions with unchanged slices; always call the latest callback.
                val currentOnSliceClick by rememberUpdatedState(onSliceClick)
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                        .then(
                            if (onSliceClick != null) {
                                Modifier.pointerInput(sliceValues, centerHoleRatio) {
                                    detectTapGestures { tap ->
                                        pieSliceAt(
                                            tapX = tap.x,
                                            tapY = tap.y,
                                            width = size.width.toFloat(),
                                            height = size.height.toFloat(),
                                            values = sliceValues,
                                            centerHoleRatio = centerHoleRatio
                                        )?.let { currentOnSliceClick?.invoke(it) }
                                    }
                                }
                            } else Modifier
                        )
                ) {
                    var startAngle = -90f

                    data.forEachIndexed { index, slice ->
                        val sweepAngle = (slice.value / total) * 360f
                        val animation = sliceAnimations[index]

                        // Apply animation to sweep angle
                        val animatedSweep = sweepAngle * animation.sweepProgress

                        // Draw slice
                        drawArc(
                            color = slice.color,
                            startAngle = startAngle,
                            sweepAngle = animatedSweep,
                            useCenter = true,
                            size = Size(size.minDimension, size.minDimension),
                            topLeft = Offset(
                                (size.width - size.minDimension) / 2,
                                (size.height - size.minDimension) / 2
                            )
                        )

                        startAngle += sweepAngle // Use full sweep for positioning, not animated
                    }

                    // Emphasize the selected slice by redrawing it slightly larger on top.
                    selectedIndex?.let { sel ->
                        if (sel in data.indices && total > 0f) {
                            val selStart = -90f + data.take(sel).sumOf { ((it.value / total) * 360f).toDouble() }.toFloat()
                            val selSweep = (data[sel].value / total) * 360f
                            val bump = size.minDimension * 0.04f
                            drawArc(
                                color = data[sel].color,
                                startAngle = selStart,
                                sweepAngle = selSweep,
                                useCenter = true,
                                size = Size(size.minDimension + bump, size.minDimension + bump),
                                topLeft = Offset(
                                    (size.width - size.minDimension - bump) / 2,
                                    (size.height - size.minDimension - bump) / 2
                                )
                            )
                        }
                    }

                    // Draw center hole for donut chart
                    if (centerHoleRatio > 0f) {
                        val holeSize = size.minDimension * centerHoleRatio
                        drawCircle(
                            color = Color.White,
                            radius = holeSize / 2,
                            center = center
                        )
                    }
                }

                // Center label for donut charts
                if (centerHoleRatio > 0f && totalLabel != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = totalLabel,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Legend
            if (showLegend) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = Spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    data.forEach { slice ->
                        val percentage = (slice.value / total) * 100
                        ChartLegendItem(
                            label = slice.label,
                            color = slice.color,
                            value = String.format(Locale.ROOT, "%.1f%%", percentage)
                        )
                    }
                }
            }
        }
    }
}

/**
 * AnimatedDonutChart with staggered slice animations
 */
@Composable
fun AnimatedDonutChart(
    data: List<PieChartData>,
    modifier: Modifier = Modifier,
    showLegend: Boolean = true,
    totalLabel: String? = null,
    onSliceClick: ((Int) -> Unit)? = null,
    selectedIndex: Int? = null
) {
    AnimatedPieChart(
        data = data,
        modifier = modifier,
        showLegend = showLegend,
        centerHoleRatio = 0.5f,
        totalLabel = totalLabel,
        onSliceClick = onSliceClick,
        selectedIndex = selectedIndex
    )
}
