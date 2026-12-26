package com.financeapp.domain.reporting

import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.YearOverYearReport
import com.financeapp.domain.model.YearOverYearRow
import com.financeapp.domain.model.percentChange
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlin.math.round

/** The same dates one year earlier. A range ending on the last day of February still ends there (28th or 29th). */
fun previousYearRange(range: ReportDateRange): ReportDateRange {
    val dayAfter = range.end.plus(1, DateTimeUnit.DAY)
    val end = if (dayAfter.day == 1) dayAfter.minus(1, DateTimeUnit.YEAR).minus(1, DateTimeUnit.DAY)
        else range.end.minus(1, DateTimeUnit.YEAR)
    return ReportDateRange(range.start.minus(1, DateTimeUnit.YEAR), end)
}

/**
 * Year-over-year comparison (TODO 2.6). Lines are classified like Income vs Expenses
 * ([incomeExpenseByMonth]): income categories are income, expense categories are spending net of
 * refunds, transfer categories are left out, and uncategorized lines go by sign. Subcategories roll
 * up into their top-level category. [currentLines] and [previousLines] come from
 * [expandSpendingLines] (splits expanded, linked transfers removed) for [current] and [previous].
 */
fun buildYearOverYear(
    current: ReportDateRange,
    previous: ReportDateRange,
    currentLines: List<SpendingLine>,
    previousLines: List<SpendingLine>,
    categories: List<Category>
): YearOverYearReport {
    val byId = categories.associateBy { it.id }
    val parentIdOf = { id: Long -> byId[id]?.parentId?.takeIf { it in byId } }

    // (top-level category or 0, type) -> amount shown (income received / money spent).
    fun totals(lines: List<SpendingLine>): Map<Pair<Long, CategoryType>, Long> {
        val sums = mutableMapOf<Pair<Long, CategoryType>, Long>()
        for (line in lines) {
            val category = line.categoryId?.let { byId[it] }
            val type = category?.type ?: if (line.amount >= 0) CategoryType.INCOME else CategoryType.EXPENSE
            if (type == CategoryType.TRANSFER) continue
            val key = (category?.let { rootCategoryId(it.id, parentIdOf) } ?: 0L) to type
            val shown = if (type == CategoryType.INCOME) line.amount else -line.amount
            sums[key] = (sums[key] ?: 0L) + shown
        }
        return sums
    }

    val now = totals(currentLines)
    val before = totals(previousLines)
    val rows = (now.keys + before.keys).map { key ->
        YearOverYearRow(
            categoryId = key.first,
            categoryName = if (key.first == 0L) "Uncategorized" else byId[key.first]?.name ?: "Uncategorized",
            type = key.second,
            currentCents = now[key] ?: 0L,
            previousCents = before[key] ?: 0L
        )
    }
        .filter { it.currentCents != 0L || it.previousCents != 0L }
        // Largest first; Uncategorized last.
        .sortedWith(
            compareBy<YearOverYearRow>({ it.categoryId == 0L }, { -maxOf(it.currentCents, it.previousCents) }, { it.categoryName.lowercase() })
        )

    return YearOverYearReport(
        current = current,
        previous = previous,
        income = rows.filter { it.type == CategoryType.INCOME },
        expenses = rows.filter { it.type != CategoryType.INCOME }
    )
}

/** A percent change to one decimal ("20.5", "-100.0"); "" when there is no base to compare with. */
fun formatPercentChange(percent: Double?): String =
    percent?.let { (round(it * 10) / 10 + 0.0).toString() }.orEmpty()

/** The comparison as CSV: one row per category, then total income, total expenses and net. */
fun yearOverYearCsv(report: YearOverYearReport): String = buildString {
    val current = report.current ?: return@buildString
    val previous = report.previous ?: return@buildString
    appendLine("Type,Category,${current.start} to ${current.end},${previous.start} to ${previous.end},Change,Change %")
    fun row(label: String, category: String, now: Long, before: Long) = appendLine(
        listOf(label, category, csvAmount(now), csvAmount(before), csvAmount(now - before), formatPercentChange(percentChange(now, before)))
            .joinToString(",")
    )
    report.income.forEach { row("Income", csvField(it.categoryName), it.currentCents, it.previousCents) }
    report.expenses.forEach { row("Expense", csvField(it.categoryName), it.currentCents, it.previousCents) }
    row("Total income", "", report.currentIncome, report.previousIncome)
    row("Total expenses", "", report.currentExpenses, report.previousExpenses)
    row("Net", "", report.currentNet, report.previousNet)
}
