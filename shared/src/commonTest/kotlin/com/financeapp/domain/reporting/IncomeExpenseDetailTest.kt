package com.financeapp.domain.reporting

import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionWithDetails
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** TODO 2.7: the lines behind each month's income and expense bars. */
class IncomeExpenseDetailTest {
    private val salary = 1L
    private val groceries = 2L
    private val ccPayment = 3L
    private val types = mapOf(
        salary to CategoryType.INCOME,
        groceries to CategoryType.EXPENSE,
        ccPayment to CategoryType.TRANSFER
    )

    private var nextId = 1L
    private fun txn(amount: Long, categoryId: Long?, day: Int = 10, month: Int = 3, transferId: Long? = null) =
        TransactionWithDetails(
            transaction = Transaction(
                id = nextId++, accountId = 1, date = LocalDate(2026, month, day), amount = amount,
                categoryId = categoryId, transferId = transferId,
                createdAt = Instant.DISTANT_PAST, updatedAt = Instant.DISTANT_PAST
            ),
            payeeName = null, categoryName = null, accountName = "Checking"
        )

    @Test
    fun `each month's lines are split into income and expenses like its bars`() {
        val pay = txn(500_000, salary, day = 1)
        val food = txn(-80_000, groceries, day = 5)
        val refund = txn(2_500, groceries, day = 7)
        val card = txn(-120_000, ccPayment, day = 8)
        val gift = txn(1_000, null, day = 9)
        val atm = txn(-400, null, day = 11)
        val linked = txn(-50_000, null, day = 12, transferId = 99)

        val detail = incomeExpenseDetailByMonth(listOf(pay, food, refund, card, gift, atm, linked), emptyMap(), types)

        val march = detail.getValue(YearMonth(2026, 3))
        // Newest first, like the spending drill-down.
        assertEquals(listOf(gift, pay), march.income.map { it.source })
        assertEquals(listOf(atm, refund, food), march.expenses.map { it.source })
    }

    @Test
    fun `a month's lines add up to its income and expense totals`() {
        val paycheck = txn(300_000, null, month = 4)
        val splits = mapOf(
            paycheck.transaction.id to listOf(
                SplitItem(id = 1, transactionId = paycheck.transaction.id, categoryId = salary, amount = 310_000),
                SplitItem(id = 2, transactionId = paycheck.transaction.id, categoryId = groceries, amount = -10_000)
            )
        )
        val txns = listOf(paycheck, txn(-5_000, groceries, month = 4), txn(1_000, groceries, month = 4), txn(-7_00, groceries, month = 5))

        val detail = incomeExpenseDetailByMonth(txns, splits, types)
        val trends = incomeExpenseByMonth(txns.map { it.transaction }, splits, types)

        assertEquals(trends.map { YearMonth(it.year, it.month) }.toSet(), detail.keys)
        trends.forEach { trend ->
            val month = detail.getValue(YearMonth(trend.year, trend.month))
            assertEquals(trend.income, month.incomeTotal)
            assertEquals(trend.expenses, month.expenseTotal)
        }
        assertEquals(310_000L, detail.getValue(YearMonth(2026, 4)).incomeTotal)
        assertEquals(14_000L, detail.getValue(YearMonth(2026, 4)).expenseTotal)
    }

    @Test
    fun `a month with only transfer-category lines has empty sides`() {
        val detail = incomeExpenseDetailByMonth(listOf(txn(-120_000, ccPayment)), emptyMap(), types)

        val march = detail.getValue(YearMonth(2026, 3))
        assertEquals(emptyList(), march.income)
        assertEquals(emptyList(), march.expenses)
    }
}
