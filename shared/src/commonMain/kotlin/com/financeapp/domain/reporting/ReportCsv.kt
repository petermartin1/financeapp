package com.financeapp.domain.reporting

import com.financeapp.domain.model.IncomeExpenseReport
import com.financeapp.domain.model.NetWorthReport
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.SpendingReport

// CSV exports of the Reports screen (TODO 2.5). Text goes through csvField (formula-safe); amounts are csvAmount.

private fun monthLabel(year: Int, month: Int) = "$year-${month.toString().padStart(2, '0')}"

/**
 * The spending report as CSV: each line under its top-level category (oldest first), naming the
 * subcategory it came from, then a "Total" row per category and the overall total. Amounts are
 * what was spent (positive), as on screen.
 */
fun spendingReportCsv(report: SpendingReport): String = buildString {
    appendLine("Category,Subcategory,Date,Account,Payee,Memo,Spent")
    report.categorySpending.forEach { category ->
        val name = csvField(category.categoryName)
        report.detailLinesByCategory[category.categoryId].orEmpty()
            .sortedBy { it.source.transaction.date }
            .forEach { line ->
                val txn = line.source.transaction
                val subcategory = line.categoryId
                    ?.takeIf { it != category.categoryId }
                    ?.let { report.categoryNames[it] }
                    .orEmpty()
                val payee = line.source.payeeName ?: txn.importedName ?: ""
                appendLine(
                    listOf(
                        name, csvField(subcategory), txn.date.toString(), csvField(line.source.accountName),
                        csvField(payee), csvField(txn.memo ?: ""), csvAmount(-line.lineAmountCents)
                    ).joinToString(",")
                )
            }
        appendLine("$name,,Total,,,,${csvAmount(category.amount)}")
    }
    appendLine()
    appendLine("Total spending,,,,,,${csvAmount(report.totalSpent)}")
}

/** Income vs expenses as CSV: one row per calendar month, then the totals. */
fun incomeExpenseCsv(report: IncomeExpenseReport): String = buildString {
    appendLine("Month,Income,Expenses,Net")
    report.monthlyTrends.forEach {
        appendLine("${monthLabel(it.year, it.month)},${csvAmount(it.income)},${csvAmount(it.expenses)},${csvAmount(it.net)}")
    }
    appendLine(
        "Total,${csvAmount(report.totalIncome)},${csvAmount(report.totalExpenses)}," +
            csvAmount(report.totalIncome - report.totalExpenses)
    )
}

/** The net-worth trend as CSV: month-end net worth per month (the current month is today's). */
fun netWorthCsv(report: NetWorthReport): String = buildString {
    appendLine("Month,Net worth")
    report.history.forEach { appendLine("${monthLabel(it.year, it.month)},${csvAmount(it.netWorth)}") }
}

/**
 * "<prefix>-2025.csv" for a whole calendar year, "<prefix>-<start>-to-<end>.csv" otherwise, and
 * "<prefix>-all-time.csv" when [range] is null.
 */
fun reportFileName(prefix: String, range: ReportDateRange?): String {
    if (range == null) return "$prefix-all-time.csv"
    val wholeYear = range.start.year == range.end.year &&
        range.start.monthNumber == 1 && range.start.day == 1 &&
        range.end.monthNumber == 12 && range.end.day == 31
    return if (wholeYear) "$prefix-${range.start.year}.csv" else "$prefix-${range.start}-to-${range.end}.csv"
}

/** "net-worth-2025-07-to-2026-06.csv": the months the trend covers. */
fun netWorthFileName(report: NetWorthReport): String {
    val first = report.history.firstOrNull() ?: return "net-worth.csv"
    val last = report.history.last()
    return "net-worth-${monthLabel(first.year, first.month)}-to-${monthLabel(last.year, last.month)}.csv"
}
