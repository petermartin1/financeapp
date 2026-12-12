package com.financeapp.domain.model

import kotlin.test.Test
import kotlin.test.assertEquals

/** Saved dashboard layouts gain widgets added in later versions (TODO 2.8). */
class DashboardConfigTest {

    @Test
    fun `the default layout includes the goals and subscriptions tiles`() {
        val types = defaultWidgets().map { it.type }
        assertEquals(DashboardWidgetType.entries.toList(), types)
    }

    @Test
    fun `a layout saved before the goals and subscriptions tiles existed gains them at the end`() {
        val saved = DashboardConfig(
            listOf(
                DashboardWidget("spending", DashboardWidgetType.SPENDING_BY_CATEGORY, true, 0),
                DashboardWidget("net_worth", DashboardWidgetType.NET_WORTH, false, 1)
            )
        )

        val merged = saved.withMissingDefaults()

        assertEquals(
            listOf(
                DashboardWidget("spending", DashboardWidgetType.SPENDING_BY_CATEGORY, true, 0),
                DashboardWidget("net_worth", DashboardWidgetType.NET_WORTH, false, 1),
                DashboardWidget("accounts", DashboardWidgetType.ACCOUNTS_SUMMARY, true, 2),
                DashboardWidget("recent", DashboardWidgetType.RECENT_TRANSACTIONS, true, 3),
                DashboardWidget("budget", DashboardWidgetType.BUDGET_PROGRESS, true, 4),
                DashboardWidget("goals", DashboardWidgetType.GOALS, true, 5),
                DashboardWidget("subscriptions", DashboardWidgetType.SUBSCRIPTIONS, true, 6)
            ),
            merged.widgets
        )
    }

    @Test
    fun `a complete layout is left exactly as saved`() {
        val saved = DashboardConfig(defaultWidgets().map { it.copy(enabled = it.order % 2 == 0) })
        assertEquals(saved, saved.withMissingDefaults())
    }
}
