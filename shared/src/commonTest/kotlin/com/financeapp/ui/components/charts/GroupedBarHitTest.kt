package com.financeapp.ui.components.charts

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GroupedBarHitTest {
    @Test
    fun `a tap anywhere in a group's column picks that group`() {
        // 3 groups over 400px: each column is 400 / (3 + 1) = 100px wide, starting at 0.
        assertEquals(0, groupedBarGroupAt(x = 0f, width = 400f, groupCount = 3))
        assertEquals(0, groupedBarGroupAt(x = 99.9f, width = 400f, groupCount = 3))
        assertEquals(1, groupedBarGroupAt(x = 100f, width = 400f, groupCount = 3))
        assertEquals(2, groupedBarGroupAt(x = 250f, width = 400f, groupCount = 3))
    }

    @Test
    fun `taps past the last group, off the left edge, or on an empty chart pick nothing`() {
        assertNull(groupedBarGroupAt(x = 300f, width = 400f, groupCount = 3))
        assertNull(groupedBarGroupAt(x = -1f, width = 400f, groupCount = 3))
        assertNull(groupedBarGroupAt(x = 10f, width = 400f, groupCount = 0))
        assertNull(groupedBarGroupAt(x = 10f, width = 0f, groupCount = 3))
    }

    @Test
    fun `hidden series do not set the scale, so the visible bars fill the chart`() {
        val data = listOf(GroupedBarData("m", listOf(BarValue(1000f, Color.Green, "Income"), BarValue(100f, Color.Red, "Expenses"))))
        assertEquals(1100f, groupedBarChartMax(data), 0.001f)
        assertEquals(110f, groupedBarChartMax(data, hiddenSeries = setOf(0)), 0.001f)
        assertEquals(1f, groupedBarChartMax(data, hiddenSeries = setOf(0, 1)))
    }
}
