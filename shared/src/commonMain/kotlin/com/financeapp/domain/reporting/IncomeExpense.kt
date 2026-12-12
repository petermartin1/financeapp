package com.financeapp.domain.reporting

import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.IncomeExpenseMonthDetail
import com.financeapp.domain.model.MonthlyTrend
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionWithDetails
import kotlinx.datetime.YearMonth

/** Which side of the income-vs-expenses report a line counts on. */
private enum class IncomeExpenseSide { INCOME, EXPENSE }

/** The side a line counts on, or null for neither (a transfer-type category). See [incomeExpenseByMonth]. */
private fun incomeExpenseSide(categoryId: Long?, amount: Long, categoryTypes: Map<Long, CategoryType>): IncomeExpenseSide? =
    when (categoryId?.let { categoryTypes[it] }) {
        CategoryType.INCOME -> IncomeExpenseSide.INCOME
        CategoryType.EXPENSE -> IncomeExpenseSide.EXPENSE
        CategoryType.TRANSFER -> null
        null -> if (amount >= 0) IncomeExpenseSide.INCOME else IncomeExpenseSide.EXPENSE
    }

/**
 * Income vs expenses per calendar month, classifying each money movement by its category type
 * (splits expanded, linked transfers excluded — see [expandSpendingLines]):
 * - INCOME-category lines are income (signed, so a clawback reduces income),
 * - EXPENSE-category lines are expenses, net of refunds (a refund reduces expenses — it is not income),
 * - TRANSFER-category lines are neither (e.g. an imported credit-card payment whose two sides were
 *   never linked as a transfer),
 * - uncategorized lines are classified by sign.
 *
 * Note: the Spending-by-category report deliberately shows gross outflows per category; this report
 * nets refunds so that `net` is the true change in the user's money.
 */
fun incomeExpenseByMonth(
    transactions: List<Transaction>,
    splitsByTransactionId: Map<Long, List<SplitItem>>,
    categoryTypes: Map<Long, CategoryType>
): List<MonthlyTrend> =
    transactions
        .groupBy { it.date.year to it.date.monthNumber }
        .map { (yearMonth, monthTxns) ->
            var income = 0L
            var expenses = 0L
            for (line in expandSpendingLines(monthTxns, splitsByTransactionId)) {
                when (incomeExpenseSide(line.categoryId, line.amount, categoryTypes)) {
                    IncomeExpenseSide.INCOME -> income += line.amount
                    IncomeExpenseSide.EXPENSE -> expenses -= line.amount
                    null -> Unit
                }
            }
            MonthlyTrend(
                year = yearMonth.first,
                month = yearMonth.second,
                income = income,
                expenses = expenses,
                net = income - expenses
            )
        }
        .sortedWith(compareBy({ it.year }, { it.month }))

/**
 * The lines behind each month of [incomeExpenseByMonth] (TODO 2.7), classified the same way, so a
 * month's [IncomeExpenseMonthDetail.incomeTotal] and [IncomeExpenseMonthDetail.expenseTotal] equal
 * its bars. Every month with a transaction has an entry; lines are newest first.
 */
fun incomeExpenseDetailByMonth(
    transactions: List<TransactionWithDetails>,
    splitsByTransactionId: Map<Long, List<SplitItem>>,
    categoryTypes: Map<Long, CategoryType>
): Map<YearMonth, IncomeExpenseMonthDetail> =
    transactions
        .groupBy { YearMonth(it.transaction.date.year, it.transaction.date.month) }
        .mapValues { (_, monthTxns) ->
            val lines = expandSpendingDetailLines(monthTxns, splitsByTransactionId)
                .sortedWith(compareByDescending<SpendingDetailLine> { it.source.transaction.date }.thenByDescending { it.source.transaction.id })
                .groupBy { incomeExpenseSide(it.categoryId, it.lineAmountCents, categoryTypes) }
            IncomeExpenseMonthDetail(
                income = lines[IncomeExpenseSide.INCOME].orEmpty(),
                expenses = lines[IncomeExpenseSide.EXPENSE].orEmpty()
            )
        }
