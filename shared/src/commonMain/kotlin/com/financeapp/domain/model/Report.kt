package com.financeapp.domain.model

import com.financeapp.domain.reporting.SpendingDetailLine
import kotlinx.datetime.LocalDate

data class CategorySpending(
    val categoryId: Long,
    val categoryName: String,
    val amount: Long,  // in cents (positive)
    val percentage: Float
)

data class MonthlyTrend(
    val year: Int,
    val month: Int,
    val income: Long,
    val expenses: Long,
    val net: Long
)

data class NetWorthPoint(
    val year: Int,
    val month: Int,
    val netWorth: Long
)

data class SpendingReport(
    val categorySpending: List<CategorySpending>,
    val totalSpent: Long,
    /** Drill-down lines per category, keyed by `categoryId ?: 0L` (0L = Uncategorized). */
    val detailLinesByCategory: Map<Long, List<SpendingDetailLine>> = emptyMap(),
    /** Names of every category, so drill-down lines can show the subcategory they rolled up from. */
    val categoryNames: Map<Long, String> = emptyMap()
)

data class IncomeExpenseReport(
    val monthlyTrends: List<MonthlyTrend>,
    val totalIncome: Long,
    val totalExpenses: Long
)

data class NetWorthReport(
    val history: List<NetWorthPoint>,
    val currentNetWorth: Long
)

enum class ReportType(val displayName: String) {
    SPENDING_BY_CATEGORY("Spending by Category"),
    INCOME_VS_EXPENSES("Income vs Expenses"),
    NET_WORTH("Net Worth Trend"),
    TAX_SUMMARY("Tax Summary")
}

/**
 * One tax-related category's lines in a [TaxSummaryReport] (TODO 2.4). [totalCents] keeps the sign:
 * income is positive, expenses negative, and a refund nets against its category.
 */
data class TaxCategoryTotal(
    val categoryId: Long,
    val categoryName: String,
    val type: CategoryType,
    val totalCents: Long,
    /** Oldest first; a subcategory's lines count under its tax-flagged parent. */
    val lines: List<SpendingDetailLine>
)

/** Totals of the tax-flagged categories over [range]; income categories first, then the rest by name. */
data class TaxSummaryReport(
    val range: ReportDateRange? = null,
    val categories: List<TaxCategoryTotal> = emptyList()
) {
    /** Sum of the income categories (positive when money came in). */
    val totalIncome: Long get() = categories.filter { it.type == CategoryType.INCOME }.sumOf { it.totalCents }

    /** Sum of the other categories as a positive amount spent (refunds subtracted). */
    val totalExpenses: Long get() = -categories.filter { it.type != CategoryType.INCOME }.sumOf { it.totalCents }
}

/** A report window. [months] is the rolling length; the others (-1) are computed from dates. */
enum class ReportPeriod(val displayName: String, val months: Int) {
    ONE_MONTH("1 Month", 1),
    THREE_MONTHS("3 Months", 3),
    SIX_MONTHS("6 Months", 6),
    ONE_YEAR("1 Year", 12),
    /** The previous calendar year, Jan 1 to Dec 31 (e.g. for taxes). */
    LAST_YEAR("Last Year", -1),
    ALL_TIME("All Time", -1),
    /** The user's own from/to dates ([ReportDateRange]). */
    CUSTOM("Custom", -1)
}

/** An inclusive report date range; [start] is never after [end]. */
data class ReportDateRange(val start: LocalDate, val end: LocalDate) {
    init {
        require(start <= end) { "start $start is after end $end" }
    }
}
