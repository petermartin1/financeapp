package com.financeapp.domain.reporting

import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.MonthlyTrend
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.Transaction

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
                when (line.categoryId?.let { categoryTypes[it] }) {
                    CategoryType.INCOME -> income += line.amount
                    CategoryType.EXPENSE -> expenses -= line.amount
                    CategoryType.TRANSFER -> Unit
                    null -> if (line.amount >= 0) income += line.amount else expenses -= line.amount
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
