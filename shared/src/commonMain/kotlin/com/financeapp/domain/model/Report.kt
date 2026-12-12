package com.financeapp.domain.model

import com.financeapp.domain.reporting.SpendingDetailLine
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth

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
    val totalExpenses: Long,
    /** Drill-down lines behind each month's bars (TODO 2.7). */
    val detailByMonth: Map<YearMonth, IncomeExpenseMonthDetail> = emptyMap(),
    /** Names of every category, so drill-down lines can say where they were filed. */
    val categoryNames: Map<Long, String> = emptyMap()
)

/**
 * One month's lines behind its income and expense bars (TODO 2.7), newest first, signs kept: a
 * clawback is a negative income line and a refund a positive expense line.
 */
data class IncomeExpenseMonthDetail(
    val income: List<SpendingDetailLine> = emptyList(),
    val expenses: List<SpendingDetailLine> = emptyList()
) {
    /** Equals the month's income bar. */
    val incomeTotal: Long get() = income.sumOf { it.lineAmountCents }

    /** Equals the month's expense bar (money spent, net of refunds). */
    val expenseTotal: Long get() = -expenses.sumOf { it.lineAmountCents }
}

data class NetWorthReport(
    val history: List<NetWorthPoint>,
    val currentNetWorth: Long
)

enum class ReportType(val displayName: String) {
    SPENDING_BY_CATEGORY("Spending by Category"),
    INCOME_VS_EXPENSES("Income vs Expenses"),
    NET_WORTH("Net Worth Trend"),
    TAX_SUMMARY("Tax Summary"),
    CAPITAL_GAINS("Capital Gains"),
    YEAR_OVER_YEAR("Year over Year")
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

/** Whether a sale's gain is taxed as short-term or long-term (held more than one year). */
enum class GainTerm(val label: String) {
    SHORT("Short-term"),
    LONG("Long-term")
}

/** One recorded lot sale in a [CapitalGainsReport], with its calendar dates and holding term. */
data class RealizedGain(
    val sale: LotSale,
    val accountName: String,
    val acquired: LocalDate,
    val sold: LocalDate,
    val term: GainTerm
) {
    /** Proceeds minus cost basis, in cents (negative for a loss). */
    val gainLoss: Long get() = sale.gainLoss
}

/** The sales of one tax year (the sale's calendar year), oldest first. */
data class CapitalGainsYear(
    val year: Int,
    val sales: List<RealizedGain>
) {
    val shortTermGain: Long get() = sales.filter { it.term == GainTerm.SHORT }.sumOf { it.gainLoss }
    val longTermGain: Long get() = sales.filter { it.term == GainTerm.LONG }.sumOf { it.gainLoss }
    val totalGain: Long get() = sales.sumOf { it.gainLoss }
    val proceeds: Long get() = sales.sumOf { it.sale.proceeds }
    val costBasis: Long get() = sales.sumOf { it.sale.costBasis }
}

/** Realized gains and losses of the sales made in [range], newest tax year first (TODO 3.2). */
data class CapitalGainsReport(
    val range: ReportDateRange? = null,
    val years: List<CapitalGainsYear> = emptyList()
) {
    val shortTermGain: Long get() = years.sumOf { it.shortTermGain }
    val longTermGain: Long get() = years.sumOf { it.longTermGain }
    val totalGain: Long get() = years.sumOf { it.totalGain }
}

/**
 * One category in a [YearOverYearReport] (TODO 2.6): income received or money spent (refunds netted,
 * so positive normally) in the current period and in the same dates a year earlier.
 * [categoryId] 0 is Uncategorized.
 */
data class YearOverYearRow(
    val categoryId: Long,
    val categoryName: String,
    val type: CategoryType,
    val currentCents: Long,
    val previousCents: Long
) {
    val change: Long get() = currentCents - previousCents
    val changePercent: Double? get() = percentChange(currentCents, previousCents)
}

/**
 * The period's income and expenses by top-level category beside the same dates one year earlier
 * (TODO 2.6). [current] is null when there is nothing to compare (All Time).
 */
data class YearOverYearReport(
    val current: ReportDateRange? = null,
    val previous: ReportDateRange? = null,
    val income: List<YearOverYearRow> = emptyList(),
    val expenses: List<YearOverYearRow> = emptyList()
) {
    val currentIncome: Long get() = income.sumOf { it.currentCents }
    val previousIncome: Long get() = income.sumOf { it.previousCents }
    val currentExpenses: Long get() = expenses.sumOf { it.currentCents }
    val previousExpenses: Long get() = expenses.sumOf { it.previousCents }
    val currentNet: Long get() = currentIncome - currentExpenses
    val previousNet: Long get() = previousIncome - previousExpenses
    val isEmpty: Boolean get() = income.isEmpty() && expenses.isEmpty()
}

/** The change from [previous] to [current] in percent of |previous|; null when [previous] is 0. */
fun percentChange(current: Long, previous: Long): Double? =
    if (previous == 0L) null else (current - previous) * 100.0 / kotlin.math.abs(previous)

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
