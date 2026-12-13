package com.financeapp.ui.components.charts

import java.util.Locale

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.financeapp.ui.theme.Spacing

/**
 * Data model for bar chart
 */
data class BarChartData(
    val label: String,
    val value: Float,
    val color: Color
)

/**
 * Data model for grouped bar chart
 */
data class GroupedBarData(
    val label: String,
    val values: List<BarValue>
)

data class BarValue(
    val value: Float,
    val color: Color,
    val legend: String
)

/**
 * Professional bar chart component
 *
 * Features:
 * - Axis labels and grid lines
 * - Grouped or stacked bars
 * - Tooltips (future enhancement)
 * - Horizontal or vertical orientation
 */
@Composable
fun BarChart(
    data: List<BarChartData>,
    modifier: Modifier = Modifier,
    showGrid: Boolean = true,
    showLabels: Boolean = true,
    maxValue: Float? = null
) {
    if (data.isEmpty()) {
        EmptyChartState(
            message = "No data to display",
            modifier = modifier
        )
        return
    }

    val chartMax = maxValue ?: data.maxOf { it.value } * 1.1f
    val textMeasurer = rememberTextMeasurer()

    Column(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .padding(vertical = Spacing.md)
        ) {
            val barWidth = size.width / (data.size * 2 + 1)
            val chartHeight = size.height * 0.85f
            val labelHeight = size.height * 0.15f

            // Draw grid lines
            if (showGrid) {
                val gridLines = 5
                for (i in 0..gridLines) {
                    val y = chartHeight * (i.toFloat() / gridLines)
                    drawLine(
                        color = Color.LightGray.copy(alpha = 0.3f),
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1.dp.toPx()
                    )
                }
            }

            // Draw bars
            data.forEachIndexed { index, bar ->
                val x = barWidth * (index * 2 + 1)
                val barHeight = (bar.value / chartMax) * chartHeight

                // Bar
                drawRect(
                    color = bar.color,
                    topLeft = Offset(x, chartHeight - barHeight),
                    size = Size(barWidth, barHeight)
                )

                // Label
                if (showLabels) {
                    drawText(
                        textMeasurer = textMeasurer,
                        text = bar.label,
                        topLeft = Offset(
                            x + barWidth / 2 - 20.dp.toPx(),
                            chartHeight + 8.dp.toPx()
                        ),
                        style = TextStyle(
                            fontSize = 10.sp,
                            color = Color.Gray
                        )
                    )
                }
            }
        }
    }
}

/**
 * The value at the top of a grouped bar chart: 10% above the largest visible bar, and always
 * positive so all-zero or all-negative data never divides by zero or flips the bars. Series in
 * [hiddenSeries] (by position in each group) are ignored, so the visible bars fill the chart.
 */
internal fun groupedBarChartMax(data: List<GroupedBarData>, hiddenSeries: Set<Int> = emptySet()): Float {
    val largest = data.flatMap { group -> group.values.filterIndexed { i, _ -> i !in hiddenSeries } }
        .maxOfOrNull { it.value } ?: 0f
    return if (largest > 0f) largest * 1.1f else 1f
}

/**
 * The group under a tap at [x] on a plot [width] wide with [groupCount] groups, or null when the tap
 * misses every group. Group i owns the column [i, i + 1) * width / (groupCount + 1), the same
 * spacing the bars are drawn with, so a tap above a short bar still picks its month (TODO 2.7).
 */
internal fun groupedBarGroupAt(x: Float, width: Float, groupCount: Int): Int? {
    if (groupCount <= 0 || width <= 0f || x < 0f) return null
    val index = (x / (width / (groupCount + 1))).toInt()
    return index.takeIf { it < groupCount }
}

/** Test tag on the grouped bar chart's plot area (the canvas that takes bar taps). */
const val GROUPED_BAR_PLOT_TAG = "groupedBarPlot"

/**
 * Grouped bar chart (multiple bars per category).
 *
 * Tapping a group's column calls [onGroupClick] with its index; [selectedGroupIndex] shades that
 * group. Clicking a legend entry hides or shows its series (the last visible one can't be hidden).
 */
@Composable
fun GroupedBarChart(
    data: List<GroupedBarData>,
    modifier: Modifier = Modifier,
    showGrid: Boolean = true,
    showLabels: Boolean = true,
    showLegend: Boolean = true,
    onGroupClick: ((Int) -> Unit)? = null,
    selectedGroupIndex: Int? = null
) {
    if (data.isEmpty()) {
        EmptyChartState(
            message = "No data to display",
            modifier = modifier
        )
        return
    }

    // Hidden series, by position; reset when the series themselves change.
    val legends = data.first().values.map { it.legend }
    var hiddenSeries by remember(legends) { mutableStateOf(emptySet<Int>()) }
    val chartMax = groupedBarChartMax(data, hiddenSeries)
    val textMeasurer = rememberTextMeasurer()
    val currentOnGroupClick by rememberUpdatedState(onGroupClick)
    val selectionShade = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)

    Column(modifier = modifier) {
        // Legend: each entry toggles its series.
        if (showLegend && data.first().values.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md, Alignment.CenterHorizontally)
            ) {
                data.first().values.forEachIndexed { seriesIndex, barValue ->
                    val visible = seriesIndex !in hiddenSeries
                    val onlyVisible = visible && hiddenSeries.size == data.first().values.size - 1
                    ChartLegendItem(
                        label = barValue.legend,
                        color = barValue.color,
                        value = null,
                        modifier = Modifier
                            .toggleable(
                                value = visible,
                                enabled = !onlyVisible,
                                role = Role.Checkbox,
                                onValueChange = { show ->
                                    hiddenSeries = if (show) hiddenSeries - seriesIndex else hiddenSeries + seriesIndex
                                }
                            )
                            .alpha(if (visible) 1f else 0.4f)
                            .padding(horizontal = Spacing.xs)
                    )
                }
            }
        }

        val tapModifier = if (onGroupClick != null) {
            Modifier.pointerInput(data.size) {
                detectTapGestures { offset ->
                    groupedBarGroupAt(offset.x, size.width.toFloat(), data.size)?.let { currentOnGroupClick?.invoke(it) }
                }
            }
        } else Modifier

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .testTag(GROUPED_BAR_PLOT_TAG)
                .then(tapModifier) // before the padding: only x matters, and the whole column takes taps
                .padding(vertical = Spacing.md)
        ) {
            val groupWidth = size.width / (data.size + 1)
            val barsPerGroup = data.firstOrNull()?.values?.size ?: 1
            val barWidth = groupWidth / (barsPerGroup + 1)
            val chartHeight = size.height * 0.85f

            // Shade the selected group's column (its tap target).
            if (selectedGroupIndex != null && selectedGroupIndex in data.indices) {
                drawRect(
                    color = selectionShade,
                    topLeft = Offset(groupWidth * selectedGroupIndex, 0f),
                    size = Size(groupWidth, chartHeight)
                )
            }

            // Draw grid lines
            if (showGrid) {
                val gridLines = 5
                for (i in 0..gridLines) {
                    val y = chartHeight * (i.toFloat() / gridLines)
                    drawLine(
                        color = Color.LightGray.copy(alpha = 0.3f),
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1.dp.toPx()
                    )
                }
            }

            // Draw grouped bars
            data.forEachIndexed { groupIndex, group ->
                val groupX = groupWidth * (groupIndex + 0.5f)

                group.values.forEachIndexed { barIndex, barValue ->
                    if (barIndex in hiddenSeries) return@forEachIndexed
                    val x = groupX + barWidth * (barIndex - barsPerGroup / 2f)
                    // A negative value (e.g. a month whose refunds exceed its spending) draws no bar
                    // rather than a bar hanging down over the labels (0.21).
                    val barHeight = (barValue.value.coerceAtLeast(0f) / chartMax) * chartHeight

                    // Bar
                    drawRect(
                        color = barValue.color,
                        topLeft = Offset(x, chartHeight - barHeight),
                        size = Size(barWidth, barHeight)
                    )
                }

                // Group label
                if (showLabels) {
                    drawText(
                        textMeasurer = textMeasurer,
                        text = group.label,
                        topLeft = Offset(
                            groupX - 20.dp.toPx(),
                            chartHeight + 8.dp.toPx()
                        ),
                        style = TextStyle(
                            fontSize = 10.sp,
                            color = Color.Gray
                        )
                    )
                }
            }
        }
    }
}

/**
 * Horizontal bar chart variant
 */
@Composable
fun HorizontalBarChart(
    data: List<BarChartData>,
    modifier: Modifier = Modifier,
    showGrid: Boolean = true,
    maxValue: Float? = null
) {
    if (data.isEmpty()) {
        EmptyChartState(
            message = "No data to display",
            modifier = modifier
        )
        return
    }

    val chartMax = maxValue ?: data.maxOf { it.value } * 1.1f

    Column(
        modifier = modifier.padding(Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        data.forEach { bar ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Label
                Text(
                    text = bar.label,
                    modifier = Modifier.width(100.dp),
                    style = MaterialTheme.typography.bodySmall
                )

                Spacer(modifier = Modifier.width(Spacing.sm))

                // Bar
                Box(
                    modifier = Modifier.weight(1f)
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(24.dp)
                    ) {
                        val barWidth = (bar.value / chartMax) * size.width

                        // Background
                        if (showGrid) {
                            drawRect(
                                color = Color.LightGray.copy(alpha = 0.1f),
                                size = Size(size.width, size.height)
                            )
                        }

                        // Bar
                        drawRect(
                            color = bar.color,
                            size = Size(barWidth, size.height)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(Spacing.sm))

                // Value
                Text(
                    text = String.format(Locale.ROOT, "%.0f", bar.value),
                    modifier = Modifier.width(60.dp),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
