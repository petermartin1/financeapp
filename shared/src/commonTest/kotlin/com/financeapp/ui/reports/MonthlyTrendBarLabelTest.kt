package com.financeapp.ui.reports

import com.financeapp.domain.model.MonthlyTrend
import kotlin.test.Test
import kotlin.test.assertEquals

class MonthlyTrendBarLabelTest {
    private val names = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    private fun trend(year: Int, month: Int) = MonthlyTrend(year, month, 0, 0, 0)

    @Test
    fun `bars within one year show just the month`() {
        val trends = listOf(trend(2026, 11), trend(2026, 12))
        assertEquals(listOf("Nov", "Dec"), trends.map { monthlyTrendBarLabel(it, trends, names) })
    }

    @Test
    fun `bars spanning years carry the year so two Decembers are distinguishable`() {
        val trends = listOf(trend(2025, 12), trend(2026, 1), trend(2026, 12))
        assertEquals(
            listOf("Dec '25", "Jan '26", "Dec '26"),
            trends.map { monthlyTrendBarLabel(it, trends, names) }
        )
    }
}
