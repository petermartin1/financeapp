package com.financeapp.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class DashboardWidgetType {
    NET_WORTH,
    ACCOUNTS_SUMMARY,
    RECENT_TRANSACTIONS,
    BUDGET_PROGRESS,
    SPENDING_BY_CATEGORY,
    GOALS,
    SUBSCRIPTIONS
}

@Serializable
data class DashboardWidget(
    val id: String,
    val type: DashboardWidgetType,
    val enabled: Boolean = true,
    val order: Int
)

@Serializable
data class DashboardConfig(
    val widgets: List<DashboardWidget> = defaultWidgets()
) {
    /**
     * This layout plus any default widget it lacks, appended (enabled) after the saved ones. A layout
     * saved before a widget type existed would otherwise never show it (TODO 2.8).
     */
    fun withMissingDefaults(): DashboardConfig {
        val savedIds = widgets.map { it.id }.toSet()
        val missing = defaultWidgets().filter { it.id !in savedIds }
        if (missing.isEmpty()) return this
        val nextOrder = (widgets.maxOfOrNull { it.order } ?: -1) + 1
        return DashboardConfig(widgets + missing.mapIndexed { i, w -> w.copy(order = nextOrder + i) })
    }
}

fun defaultWidgets(): List<DashboardWidget> = listOf(
    DashboardWidget("net_worth", DashboardWidgetType.NET_WORTH, true, 0),
    DashboardWidget("accounts", DashboardWidgetType.ACCOUNTS_SUMMARY, true, 1),
    DashboardWidget("recent", DashboardWidgetType.RECENT_TRANSACTIONS, true, 2),
    DashboardWidget("budget", DashboardWidgetType.BUDGET_PROGRESS, true, 3),
    DashboardWidget("spending", DashboardWidgetType.SPENDING_BY_CATEGORY, true, 4),
    DashboardWidget("goals", DashboardWidgetType.GOALS, true, 5),
    DashboardWidget("subscriptions", DashboardWidgetType.SUBSCRIPTIONS, true, 6)
)
