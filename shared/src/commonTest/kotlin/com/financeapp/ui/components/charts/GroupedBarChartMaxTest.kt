package com.financeapp.ui.components.charts

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals

class GroupedBarChartMaxTest {
    private fun group(vararg values: Float) =
        GroupedBarData("m", values.map { BarValue(it, Color.Black, "x") })

    @Test
    fun `top of the chart is 10 percent above the largest bar`() {
        assertEquals(110f, groupedBarChartMax(listOf(group(50f, 100f), group(-30f, 20f))), 0.001f)
    }

    @Test
    fun `all-negative or all-zero data still gives a positive scale`() {
        assertEquals(1f, groupedBarChartMax(listOf(group(-40f, 0f))))
        assertEquals(1f, groupedBarChartMax(listOf(group(0f, 0f))))
        assertEquals(1f, groupedBarChartMax(emptyList()))
    }
}
