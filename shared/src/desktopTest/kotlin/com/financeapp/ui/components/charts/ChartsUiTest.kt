package com.financeapp.ui.components.charts

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PieChartUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val quarters = listOf(
        PieChartData("Rent", 1f, Color.Red),
        PieChartData("Food", 1f, Color.Green),
        PieChartData("Fun", 1f, Color.Blue),
        PieChartData("Gas", 1f, Color.Yellow)
    )

    // 300dp box, no legend: the canvas is the 268dp square inset 16dp, centered at (150, 150).
    private fun tapAt(xDp: Int, yDp: Int) {
        compose.onNodeWithTag("pie").performTouchInput { click(Offset(xDp.dp.toPx(), yDp.dp.toPx())) }
        compose.waitForIdle()
    }

    @Test
    fun `legend shows each slice's share of the total to one decimal`() {
        compose.setContent {
            MaterialTheme {
                PieChart(
                    data = listOf(PieChartData("Rent", 2f, Color.Red), PieChartData("Food", 1f, Color.Green)),
                    animationEnabled = false
                )
            }
        }
        compose.onNodeWithText("66.7%").assertExists()
        compose.onNodeWithText("33.3%").assertExists()
        compose.onNodeWithText("Rent").assertExists()
    }

    @Test
    fun `tapping a slice reports that slice, clockwise from twelve o'clock`() {
        val taps = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                PieChart(quarters, Modifier.size(300.dp).testTag("pie"), showLegend = false, onSliceClick = { taps += it })
            }
        }
        tapAt(150, 60)   // straight up
        tapAt(240, 160)  // right, just below 3 o'clock
        tapAt(140, 240)  // bottom, just left of 6 o'clock
        tapAt(60, 140)   // left, just above 9 o'clock
        assertEquals(listOf(0, 1, 2, 3), taps)
    }

    @Test
    fun `taps outside the pie or in the donut hole are ignored`() {
        val taps = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                DonutChart(quarters, Modifier.size(300.dp).testTag("pie"), showLegend = false, totalLabel = "$400.00", onSliceClick = { taps += it })
            }
        }
        compose.onNodeWithText("$400.00").assertExists()
        tapAt(150, 150) // the hole
        tapAt(5, 5)     // corner, outside the circle
        tapAt(150, 60)  // on the ring: slice 0
        assertEquals(listOf(0), taps)
    }

    // Regression (TODO 1.7): the tap handler outlives recompositions, so it must call the newest callback.
    @Test
    fun `taps go to the latest callback after recomposition`() {
        val calls = mutableListOf<String>()
        var owner by mutableStateOf("first")
        compose.setContent {
            MaterialTheme {
                val current = owner
                PieChart(quarters, Modifier.size(300.dp).testTag("pie"), showLegend = false, onSliceClick = { calls += current })
            }
        }
        owner = "second"
        compose.waitForIdle()
        tapAt(150, 60)
        assertEquals(listOf("second"), calls)
    }

    @Test
    fun `animated pie maps taps the same way and shows its legend`() {
        val taps = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                Box {
                    AnimatedDonutChart(quarters, Modifier.size(300.dp).testTag("pie"), showLegend = false, totalLabel = "Total", onSliceClick = { taps += it }, selectedIndex = 2)
                }
            }
        }
        compose.onNodeWithText("Total").assertExists()
        tapAt(240, 160)
        assertEquals(listOf(1), taps)
    }

    @Test
    fun `animated pie legend shows percentages`() {
        compose.setContent { MaterialTheme { AnimatedPieChart(quarters, selectedIndex = 0) } }
        listOf("Rent", "Food", "Fun", "Gas").forEach { compose.onNodeWithText(it).assertExists() }
        assertEquals(4, compose.onAllNodes(androidx.compose.ui.test.hasText("25.0%")).fetchSemanticsNodes().size)
    }

    @Test
    fun `charts with no data say so instead of drawing`() {
        compose.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column {
                    PieChart(emptyList())
                }
            }
        }
        compose.onNodeWithText("No data to display").assertExists()
    }
}

class BarAndLineChartUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `every chart type shows the empty message for no data`() {
        val count = 5
        compose.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column {
                    BarChart(emptyList())
                    GroupedBarChart(emptyList())
                    HorizontalBarChart(emptyList())
                    LineChart(labels = emptyList(), series = listOf(LineSeriesData("a", listOf(1f), Color.Red)))
                    AnimatedPieChart(emptyList())
                }
            }
        }
        assertEquals(count, compose.onAllNodes(androidx.compose.ui.test.hasText("No data to display")).fetchSemanticsNodes().size)
    }

    @Test
    fun `grouped bars show one legend entry per series`() {
        compose.setContent {
            MaterialTheme {
                GroupedBarChart(
                    listOf(
                        GroupedBarData("Jan", listOf(BarValue(100f, Color.Green, "Income"), BarValue(40f, Color.Red, "Expenses"))),
                        GroupedBarData("Feb", listOf(BarValue(90f, Color.Green, "Income"), BarValue(120f, Color.Red, "Expenses")))
                    )
                )
            }
        }
        compose.onNodeWithText("Income").assertExists()
        compose.onNodeWithText("Expenses").assertExists()
    }

    private val twoMonths = listOf(
        GroupedBarData("Jan", listOf(BarValue(100f, Color.Green, "Income"), BarValue(40f, Color.Red, "Expenses"))),
        GroupedBarData("Feb", listOf(BarValue(90f, Color.Green, "Income"), BarValue(120f, Color.Red, "Expenses")))
    )

    // TODO 2.7: a tap on a month's bars reports that month.
    @Test
    fun `tapping a group of bars reports its index, and taps past the last group are ignored`() {
        val taps = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                GroupedBarChart(twoMonths, Modifier.size(300.dp), showLegend = false, onGroupClick = { taps += it })
            }
        }
        // 300dp wide, 2 groups: columns are 100dp wide (Jan 0-100, Feb 100-200, nothing after).
        val plot = compose.onNodeWithTag(GROUPED_BAR_PLOT_TAG)
        plot.performTouchInput { click(Offset(50.dp.toPx(), height - 5f)) }
        plot.performTouchInput { click(Offset(150.dp.toPx(), 10f)) }
        plot.performTouchInput { click(Offset(250.dp.toPx(), height - 5f)) }
        compose.waitForIdle()
        assertEquals(listOf(0, 1), taps)
    }

    @Test
    fun `bar taps go to the latest callback after recomposition`() {
        val calls = mutableListOf<String>()
        var owner by mutableStateOf("first")
        compose.setContent {
            MaterialTheme {
                val current = owner
                GroupedBarChart(twoMonths, Modifier.size(300.dp), showLegend = false, onGroupClick = { calls += current })
            }
        }
        owner = "second"
        compose.waitForIdle()
        compose.onNodeWithTag(GROUPED_BAR_PLOT_TAG).performTouchInput { click(Offset(50.dp.toPx(), height - 5f)) }
        compose.waitForIdle()
        assertEquals(listOf("second"), calls)
    }

    // TODO 2.7: clicking a legend entry hides or shows its series.
    @Test
    fun `clicking a legend entry hides its series and clicking again shows it`() {
        compose.setContent {
            MaterialTheme { GroupedBarChart(twoMonths, Modifier.size(300.dp)) }
        }
        assertTrue(countPixels(GROUPED_BAR_PLOT_TAG, Color.Red) > 100, "expense bars start visible")
        compose.onNodeWithText("Expenses").assertIsOn()

        compose.onNodeWithText("Expenses").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Expenses").assertIsOff()
        assertEquals(0, countPixels(GROUPED_BAR_PLOT_TAG, Color.Red), "hidden series draws no bars")
        assertTrue(countPixels(GROUPED_BAR_PLOT_TAG, Color.Green) > 100, "the other series still draws")

        compose.onNodeWithText("Expenses").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Expenses").assertIsOn()
        assertTrue(countPixels(GROUPED_BAR_PLOT_TAG, Color.Red) > 100, "shown again")
    }

    @Test
    fun `the last visible series cannot be hidden`() {
        compose.setContent {
            MaterialTheme { GroupedBarChart(twoMonths, Modifier.size(300.dp)) }
        }
        compose.onNodeWithText("Income").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Expenses").assertIsNotEnabled()
        compose.onNodeWithText("Expenses").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Expenses").assertIsOn()
        assertTrue(countPixels(GROUPED_BAR_PLOT_TAG, Color.Red) > 100, "the chart never goes blank")
    }

    @Test
    fun `a period with no income and no expenses still draws`() {
        // All-zero values make the scale 0: bars must not be drawn with NaN sizes.
        compose.setContent {
            MaterialTheme {
                GroupedBarChart(listOf(GroupedBarData("Jan", listOf(BarValue(0f, Color.Green, "Income"), BarValue(0f, Color.Red, "Expenses")))))
            }
        }
        compose.onNodeWithText("Income").assertExists()
    }

    @Test
    fun `horizontal bars label each bar with its rounded value`() {
        compose.setContent {
            MaterialTheme {
                HorizontalBarChart(listOf(BarChartData("Rent", 1234.6f, Color.Red), BarChartData("Food", 0.4f, Color.Green)))
            }
        }
        compose.onNodeWithText("Rent").assertExists()
        compose.onNodeWithText("1235").assertExists()
        compose.onNodeWithText("0").assertExists()
    }

    @Test
    fun `a vertical bar chart draws its bars in their colors`() {
        compose.setContent {
            MaterialTheme {
                BarChart(
                    listOf(BarChartData("A", 10f, Color.Red), BarChartData("B", 5f, Color.Red)),
                    Modifier.testTag("bars").size(300.dp),
                    showLabels = true
                )
            }
        }
        assertTrue(countPixels("bars", Color.Red) > 100, "expected red bars to be drawn")
    }

    @Test
    fun `line chart legends name each series and a flat series is still drawn`() {
        compose.setContent {
            MaterialTheme {
                LineChart(
                    labels = listOf("Jan", "Feb", "Mar"),
                    series = listOf(
                        LineSeriesData("Portfolio", listOf(5f, 5f, 5f), Color.Red, fillArea = true),
                        LineSeriesData("Empty", emptyList(), Color.Blue)
                    ),
                    modifier = Modifier.testTag("line")
                )
            }
        }
        compose.onNodeWithText("Portfolio").assertExists()
        assertTrue(countPixels("line", Color.Red) > 50, "a flat series must still be drawn")
    }

    @Test
    fun `simple line chart has no legend`() {
        compose.setContent {
            MaterialTheme {
                SimpleLineChart(labels = listOf("Only"), values = listOf(1f, 2f), color = Color.Red, modifier = Modifier.testTag("line"))
            }
        }
        assertTrue(countPixels("line", Color.Red) > 20)
    }

    @Test
    fun `chart card shows its title above the chart`() {
        compose.setContent { MaterialTheme { ChartCard(title = "Allocation") { Text("chart body") } } }
        compose.onNodeWithText("Allocation").assertExists()
        compose.onNodeWithText("chart body").assertExists()
    }

    private fun countPixels(tag: String, color: Color): Int {
        val pixels = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
        var n = 0
        for (x in 0 until pixels.width) for (y in 0 until pixels.height) if (pixels[x, y] == color) n++
        return n
    }
}
