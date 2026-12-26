package com.financeapp.domain.reporting

import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.MonthlyTrend
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.Transaction
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class IncomeExpenseTest {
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
        Transaction(
            id = nextId++, accountId = 1, date = LocalDate(2026, month, day), amount = amount,
            categoryId = categoryId, transferId = transferId,
            createdAt = Instant.DISTANT_PAST, updatedAt = Instant.DISTANT_PAST
        )

    @Test
    fun `transfer-categorized movements count as neither income nor expense`() {
        // An imported credit-card payment: the checking side and the card side, both unlinked.
        val txns = listOf(
            txn(500_000, salary),
            txn(-80_000, groceries),
            txn(-120_000, ccPayment),
            txn(120_000, ccPayment)
        )

        val trends = incomeExpenseByMonth(txns, emptyMap(), types)

        assertEquals(listOf(MonthlyTrend(2026, 3, income = 500_000, expenses = 80_000, net = 420_000)), trends)
    }

    @Test
    fun `a refund in an expense category reduces expenses instead of counting as income`() {
        val txns = listOf(txn(-10_000, groceries), txn(2_500, groceries))

        val trend = incomeExpenseByMonth(txns, emptyMap(), types).single()

        assertEquals(0L, trend.income)
        assertEquals(7_500L, trend.expenses)
    }

    @Test
    fun `split transactions are classified per split category`() {
        // One paycheck deposit split into salary and a reimbursement of groceries.
        val paycheck = txn(300_000, null)
        val splits = mapOf(
            paycheck.id to listOf(
                SplitItem(id = 1, transactionId = paycheck.id, categoryId = salary, amount = 310_000, memo = null),
                SplitItem(id = 2, transactionId = paycheck.id, categoryId = groceries, amount = -10_000, memo = null)
            )
        )

        val trend = incomeExpenseByMonth(listOf(paycheck), splits, types).single()

        assertEquals(310_000L, trend.income)
        assertEquals(10_000L, trend.expenses)
    }

    @Test
    fun `uncategorized movements are classified by sign and linked transfers are excluded`() {
        val txns = listOf(
            txn(1_000, null),
            txn(-400, null),
            txn(-50_000, null, transferId = 99)
        )

        val trend = incomeExpenseByMonth(txns, emptyMap(), types).single()

        assertEquals(1_000L, trend.income)
        assertEquals(400L, trend.expenses)
    }

    @Test
    fun `months are returned in chronological order`() {
        val txns = listOf(txn(-100, groceries, month = 5), txn(-200, groceries, month = 2))

        assertEquals(listOf(2, 3, 4, 5), incomeExpenseByMonth(txns, emptyMap(), types).map { it.month })
    }

    @Test
    fun `months with no transactions between others are shown as zero`() {
        val txns = listOf(txn(-300, groceries, month = 3), txn(-100, groceries, month = 1))

        val trends = incomeExpenseByMonth(txns, emptyMap(), types)

        assertEquals(
            listOf(MonthlyTrend(2026, 1, 0, 100, -100), MonthlyTrend(2026, 2, 0, 0, 0), MonthlyTrend(2026, 3, 0, 300, -300)),
            trends
        )
        assertEquals(emptyList(), incomeExpenseByMonth(emptyList(), emptyMap(), types))
    }
}
