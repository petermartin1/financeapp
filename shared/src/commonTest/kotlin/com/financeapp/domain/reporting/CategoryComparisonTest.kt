package com.financeapp.domain.reporting

import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryComparisonReport
import com.financeapp.domain.model.CategoryComparisonSeries
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.SplitItem
import com.financeapp.test.TestDataFactory
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TODO 2.7: two or more categories' monthly totals side by side. */
class CategoryComparisonTest {
    private val salary = Category(id = 1, name = "Salary", type = CategoryType.INCOME)
    private val food = Category(id = 2, name = "Food", type = CategoryType.EXPENSE)
    private val groceries = Category(id = 3, name = "Groceries", type = CategoryType.EXPENSE, parentId = 2)
    private val dining = Category(id = 4, name = "Dining", type = CategoryType.EXPENSE)
    private val cardPayment = Category(id = 5, name = "Card payment", type = CategoryType.TRANSFER, parentId = 2)
    private val all = listOf(salary, food, groceries, dining, cardPayment)

    private val q1 = ReportDateRange(LocalDate(2026, 1, 1), LocalDate(2026, 3, 31))
    private var nextId = 1L

    private fun txn(amount: Long, date: LocalDate, categoryId: Long?, transferId: Long? = null) =
        TestDataFactory.createTestTransaction(
            id = nextId++, amount = amount, date = date, categoryId = categoryId, transferId = transferId
        )

    @Test
    fun `each picked category gets a total per month, subcategories rolled up and refunds netted`() {
        val txns = listOf(
            txn(-100_00, LocalDate(2026, 1, 5), food.id),
            txn(-40_00, LocalDate(2026, 1, 20), groceries.id), // rolls up into Food
            txn(15_00, LocalDate(2026, 1, 21), groceries.id), // a refund lowers Food
            txn(-30_00, LocalDate(2026, 1, 9), dining.id),
            txn(-25_00, LocalDate(2026, 3, 2), dining.id),
            txn(-500_00, LocalDate(2026, 2, 1), cardPayment.id), // transfer-typed: left out
            txn(-60_00, LocalDate(2026, 2, 3), food.id, transferId = 99), // a linked transfer: left out
            txn(-9_00, LocalDate(2026, 2, 4), null)
        )

        val report = buildCategoryComparison(q1, txns, emptyMap(), all, listOf(food.id, dining.id))

        assertEquals(listOf(YearMonth(2026, 1), YearMonth(2026, 2), YearMonth(2026, 3)), report.months)
        assertEquals(
            listOf(
                CategoryComparisonSeries(food.id, "Food", CategoryType.EXPENSE, listOf(125_00, 0, 0)),
                CategoryComparisonSeries(dining.id, "Dining", CategoryType.EXPENSE, listOf(30_00, 0, 25_00))
            ),
            report.series
        )
        assertEquals(125_00, report.series[0].totalCents)
        assertEquals(55_00, report.series[1].totalCents)
    }

    @Test
    fun `a split purchase counts each split line under its own category`() {
        val split = txn(-100_00, LocalDate(2026, 2, 10), food.id)
        val splits = mapOf(
            split.id to listOf(
                SplitItem(transactionId = split.id, categoryId = groceries.id, amount = -70_00),
                SplitItem(transactionId = split.id, categoryId = dining.id, amount = -30_00)
            )
        )

        val report = buildCategoryComparison(q1, listOf(split), splits, all, listOf(food.id, dining.id))

        assertEquals(listOf(0L, 70_00L, 0L), report.series[0].monthlyCents)
        assertEquals(listOf(0L, 30_00L, 0L), report.series[1].monthlyCents)
    }

    @Test
    fun `income shows money received and a subcategory is named under its parent`() {
        val txns = listOf(
            txn(5_000_00, LocalDate(2026, 3, 31), salary.id),
            txn(-12_00, LocalDate(2026, 3, 1), groceries.id)
        )

        val report = buildCategoryComparison(q1, txns, emptyMap(), all, listOf(salary.id, groceries.id))

        assertEquals(
            listOf(
                CategoryComparisonSeries(salary.id, "Salary", CategoryType.INCOME, listOf(0, 0, 5_000_00)),
                CategoryComparisonSeries(groceries.id, "Food: Groceries", CategoryType.EXPENSE, listOf(0, 0, 12_00))
            ),
            report.series
        )
    }

    @Test
    fun `unknown or transfer categories are not compared, and nothing picked is empty`() {
        val txns = listOf(txn(-10_00, LocalDate(2026, 1, 1), food.id))

        assertTrue(buildCategoryComparison(q1, txns, emptyMap(), all, emptyList()).isEmpty)
        val report = buildCategoryComparison(q1, txns, emptyMap(), all, listOf(42L, cardPayment.id, food.id, food.id))
        assertEquals(listOf(food.id), report.series.map { it.categoryId })
    }

    @Test
    fun `months run from the range's first month to its last, even across a year end`() {
        val range = ReportDateRange(LocalDate(2025, 11, 15), LocalDate(2026, 1, 10))
        val txns = listOf(
            txn(-1_00, LocalDate(2025, 11, 1), food.id), // before the range: ignored
            txn(-2_00, LocalDate(2025, 12, 31), food.id)
        )

        val report = buildCategoryComparison(range, txns, emptyMap(), all, listOf(food.id))

        assertEquals(listOf(YearMonth(2025, 11), YearMonth(2025, 12), YearMonth(2026, 1)), report.months)
        assertEquals(listOf(0L, 2_00L, 0L), report.series.single().monthlyCents)
    }

    @Test
    fun `csv lists each month with a column per category, then the totals`() {
        val report = CategoryComparisonReport(
            months = listOf(YearMonth(2026, 1), YearMonth(2026, 2)),
            series = listOf(
                CategoryComparisonSeries(2, "Food", CategoryType.EXPENSE, listOf(125_00, -5_00)),
                CategoryComparisonSeries(4, "=Dining, out", CategoryType.EXPENSE, listOf(0, 30_00))
            )
        )

        assertEquals(
            "Month,Food,\"'=Dining, out\"\n" +
                "2026-01,125.00,0.00\n" +
                "2026-02,-5.00,30.00\n" +
                "Total,120.00,30.00\n",
            categoryComparisonCsv(report)
        )
    }
}
