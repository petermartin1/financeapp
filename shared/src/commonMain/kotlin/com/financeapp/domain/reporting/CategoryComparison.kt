package com.financeapp.domain.reporting

import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryComparisonReport
import com.financeapp.domain.model.CategoryComparisonSeries
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.Transaction
import kotlinx.datetime.YearMonth

/**
 * Compares [selectedCategoryIds] month by month over [range] (TODO 2.7). Lines come from
 * [expandSpendingLines] (splits counted by their split lines, linked transfers left out), and a
 * line counts toward a picked category when it is filed under that category or any subcategory of
 * it, as the spending report rolls subcategories up. Lines in transfer-typed categories are left
 * out. Amounts follow Income vs Expenses: an expense category shows money spent net of refunds, an
 * income category money received. Ids that are unknown, transfer-typed or repeated are skipped.
 */
fun buildCategoryComparison(
    range: ReportDateRange,
    transactions: List<Transaction>,
    splitsByTransactionId: Map<Long, List<SplitItem>>,
    categories: List<Category>,
    selectedCategoryIds: List<Long>
): CategoryComparisonReport {
    val byId = categories.associateBy { it.id }
    val picked = selectedCategoryIds.distinct()
        .mapNotNull { byId[it] }
        .filter { it.type != CategoryType.TRANSFER }
    if (picked.isEmpty()) return CategoryComparisonReport()

    val months = monthsBetween(YearMonth(range.start.year, range.start.month), YearMonth(range.end.year, range.end.month))
    val monthIndex = months.withIndex().associate { (i, m) -> m to i }
    val pickedIds = picked.map { it.id }.toSet()
    // Each picked category, by position, with a running total per month.
    val sums = picked.associate { it.id to LongArray(months.size) }

    // The picked categories a category's lines count toward: itself and its ancestors, when picked.
    val ancestorsCache = mutableMapOf<Long, List<Long>>()
    fun pickedAncestors(categoryId: Long): List<Long> = ancestorsCache.getOrPut(categoryId) {
        val seen = mutableSetOf<Long>()
        var current: Long? = categoryId
        while (current != null && seen.add(current)) current = byId[current]?.parentId
        seen.filter { it in pickedIds }
    }

    for (txn in transactions) {
        if (txn.date < range.start || txn.date > range.end) continue
        val index = monthIndex[YearMonth(txn.date.year, txn.date.month)] ?: continue
        for (line in expandSpendingLines(listOf(txn), splitsByTransactionId)) {
            val categoryId = line.categoryId ?: continue
            if (byId[categoryId]?.type == CategoryType.TRANSFER) continue
            for (target in pickedAncestors(categoryId)) {
                sums.getValue(target)[index] += line.amount
            }
        }
    }

    return CategoryComparisonReport(
        months = months,
        series = picked.map { category ->
            val sign = if (category.type == CategoryType.INCOME) 1 else -1
            CategoryComparisonSeries(
                categoryId = category.id,
                name = categoryPathName(category, byId),
                type = category.type,
                monthlyCents = sums.getValue(category.id).map { it * sign }
            )
        }
    )
}

/** "Parent: Child" for a subcategory (its full path, joined by [separator]), the plain name otherwise. */
fun categoryPathName(category: Category, byId: Map<Long, Category>, separator: String = ": "): String {
    val names = mutableListOf(category.name)
    val seen = mutableSetOf(category.id)
    var parent = category.parentId?.let { byId[it] }
    while (parent != null && seen.add(parent.id)) {
        names.add(0, parent.name)
        parent = parent.parentId?.let { byId[it] }
    }
    return names.joinToString(separator)
}

/** Every calendar month from [first] to [last], inclusive. */
internal fun monthsBetween(first: YearMonth, last: YearMonth): List<YearMonth> {
    val months = mutableListOf<YearMonth>()
    var year = first.year
    var month = first.month.ordinal + 1
    while (year < last.year || (year == last.year && month <= last.month.ordinal + 1)) {
        months += YearMonth(year, month)
        if (month == 12) { year++; month = 1 } else month++
    }
    return months
}

/** The comparison as CSV: one row per month with a column per category, then the totals. */
fun categoryComparisonCsv(report: CategoryComparisonReport): String = buildString {
    appendLine((listOf("Month") + report.series.map { csvField(it.name) }).joinToString(","))
    report.months.forEachIndexed { i, month ->
        val label = "${month.year}-${(month.month.ordinal + 1).toString().padStart(2, '0')}"
        appendLine((listOf(label) + report.series.map { csvAmount(it.monthlyCents[i]) }).joinToString(","))
    }
    appendLine((listOf("Total") + report.series.map { csvAmount(it.totalCents) }).joinToString(","))
}
