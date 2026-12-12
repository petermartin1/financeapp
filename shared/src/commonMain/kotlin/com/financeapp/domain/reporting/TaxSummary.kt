package com.financeapp.domain.reporting

import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.TaxCategoryTotal
import com.financeapp.domain.model.TaxSummaryReport

/**
 * The tax summary for [range] (TODO 2.4): every line whose category, or the nearest ancestor of it,
 * is tax-related, grouped under that tax-related category. Uncategorized and unflagged lines are
 * left out. [lines] should already be limited to [range] with splits expanded and transfers
 * removed (see [expandSpendingDetailLines]).
 */
fun buildTaxSummary(range: ReportDateRange, lines: List<SpendingDetailLine>, categories: List<Category>): TaxSummaryReport {
    val byId = categories.associateBy { it.id }

    // The category itself if flagged, else its nearest flagged ancestor (a parent cycle stops the walk).
    fun taxCategoryOf(id: Long): Category? {
        val seen = mutableSetOf<Long>()
        var current = byId[id]
        while (current != null && seen.add(current.id)) {
            if (current.isTaxRelated) return current
            current = current.parentId?.let { byId[it] }
        }
        return null
    }

    val totals = lines
        .mapNotNull { line -> line.categoryId?.let(::taxCategoryOf)?.let { it to line } }
        .groupBy({ it.first }, { it.second })
        .map { (category, categoryLines) ->
            TaxCategoryTotal(
                categoryId = category.id,
                categoryName = category.name,
                type = category.type,
                totalCents = categoryLines.sumOf { it.lineAmountCents },
                lines = categoryLines.sortedBy { it.source.transaction.date }
            )
        }
        .sortedWith(compareBy<TaxCategoryTotal>({ it.type != CategoryType.INCOME }, { it.categoryName.lowercase() }))

    return TaxSummaryReport(range = range, categories = totals)
}

private fun CategoryType.label(): String = when (this) {
    CategoryType.INCOME -> "Income"
    CategoryType.EXPENSE -> "Expense"
    CategoryType.TRANSFER -> "Transfer"
}

/**
 * The tax summary as CSV: one row per line (signed amount), a "Total" row after each category,
 * then the overall tax-related income and expenses.
 */
fun taxSummaryCsv(report: TaxSummaryReport): String = buildString {
    appendLine("Category,Type,Date,Account,Payee,Memo,Amount")
    report.categories.forEach { category ->
        val name = csvField(category.categoryName)
        val type = category.type.label()
        category.lines.forEach { line ->
            val txn = line.source.transaction
            val payee = line.source.payeeName ?: txn.importedName ?: ""
            appendLine(
                listOf(
                    name, type, txn.date.toString(), csvField(line.source.accountName),
                    csvField(payee), csvField(txn.memo ?: ""), csvAmount(line.lineAmountCents)
                ).joinToString(",")
            )
        }
        appendLine("$name,$type,Total,,,,${csvAmount(category.totalCents)}")
    }
    appendLine()
    appendLine("Total tax-related income,,,,,,${csvAmount(report.totalIncome)}")
    appendLine("Total tax-related expenses,,,,,,${csvAmount(report.totalExpenses)}")
}

/** "tax-summary-2025.csv" for a whole calendar year, else "tax-summary-<start>-to-<end>.csv". */
fun taxSummaryFileName(range: ReportDateRange): String {
    val wholeYear = range.start.year == range.end.year &&
        range.start.monthNumber == 1 && range.start.day == 1 &&
        range.end.monthNumber == 12 && range.end.day == 31
    return if (wholeYear) "tax-summary-${range.start.year}.csv" else "tax-summary-${range.start}-to-${range.end}.csv"
}
