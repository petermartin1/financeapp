package com.financeapp.domain.reporting

import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.YearOverYearRow
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** TODO 2.6: a period's income and expenses by category beside the same dates a year earlier. */
class YearOverYearTest {
    private val salary = Category(id = 1, name = "Salary", type = CategoryType.INCOME)
    private val food = Category(id = 2, name = "Food", type = CategoryType.EXPENSE)
    private val groceries = Category(id = 3, name = "Groceries", type = CategoryType.EXPENSE, parentId = 2)
    private val rent = Category(id = 4, name = "Rent", type = CategoryType.EXPENSE)
    private val cardPayment = Category(id = 5, name = "Card payment", type = CategoryType.TRANSFER)
    private val gifts = Category(id = 6, name = "Gifts", type = CategoryType.EXPENSE)
    private val all = listOf(salary, food, groceries, rent, cardPayment, gifts)

    private val current = ReportDateRange(LocalDate(2026, 1, 1), LocalDate(2026, 6, 30))
    private val previous = ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 6, 30))

    @Test
    fun `rows compare each top-level category, netting refunds and leaving out transfers`() {
        val report = buildYearOverYear(
            current, previous,
            currentLines = listOf(
                SpendingLine(1, 6_000_00),
                SpendingLine(2, -100_00), SpendingLine(3, -50_00), // Groceries rolls up into Food
                SpendingLine(2, 30_00), // a refund lowers Food
                SpendingLine(4, -1_200_00),
                SpendingLine(5, -500_00), // transfer-typed: neither income nor expense
                SpendingLine(null, -9_00), SpendingLine(null, 4_00)
            ),
            previousLines = listOf(
                SpendingLine(1, 5_000_00),
                SpendingLine(2, -80_00),
                SpendingLine(6, -40_00) // Gifts: only last year
            ),
            categories = all
        )

        assertEquals(current, report.current)
        assertEquals(previous, report.previous)
        assertEquals(
            listOf(YearOverYearRow(1, "Salary", CategoryType.INCOME, 6_000_00, 5_000_00), YearOverYearRow(0, "Uncategorized", CategoryType.INCOME, 4_00, 0)),
            report.income
        )
        assertEquals(
            listOf(
                YearOverYearRow(4, "Rent", CategoryType.EXPENSE, 1_200_00, 0),
                YearOverYearRow(2, "Food", CategoryType.EXPENSE, 120_00, 80_00),
                YearOverYearRow(6, "Gifts", CategoryType.EXPENSE, 0, 40_00),
                YearOverYearRow(0, "Uncategorized", CategoryType.EXPENSE, 9_00, 0)
            ),
            report.expenses
        )
        assertEquals(6_004_00, report.currentIncome)
        assertEquals(5_000_00, report.previousIncome)
        assertEquals(1_329_00, report.currentExpenses)
        assertEquals(120_00, report.previousExpenses)
        assertEquals(4_675_00, report.currentNet)
        assertEquals(4_880_00, report.previousNet)
    }

    @Test
    fun `change is current minus previous, with a percent only when last year had any`() {
        val row = YearOverYearRow(2, "Food", CategoryType.EXPENSE, 120_00, 80_00)
        assertEquals(40_00, row.change)
        assertEquals(50.0, row.changePercent)
        assertNull(YearOverYearRow(4, "Rent", CategoryType.EXPENSE, 1_00, 0).changePercent)
        assertEquals(-100.0, YearOverYearRow(6, "Gifts", CategoryType.EXPENSE, 0, 40_00).changePercent)
    }

    @Test
    fun `the year before keeps the same days, and Feb 29 falls back to Feb 28`() {
        assertEquals(previous, previousYearRange(current))
        assertEquals(
            ReportDateRange(LocalDate(2023, 2, 28), LocalDate(2023, 3, 31)),
            previousYearRange(ReportDateRange(LocalDate(2024, 2, 29), LocalDate(2024, 3, 31)))
        )
    }

    @Test
    fun `csv lists both periods per category with the change, then the totals`() {
        val report = buildYearOverYear(
            current, previous,
            currentLines = listOf(SpendingLine(1, 6_000_00), SpendingLine(2, -120_00)),
            previousLines = listOf(SpendingLine(1, 5_000_00), SpendingLine(2, -80_00), SpendingLine(6, -40_00)),
            categories = all
        )
        assertEquals(
            """
            Type,Category,2026-01-01 to 2026-06-30,2025-01-01 to 2025-06-30,Change,Change %
            Income,Salary,6000.00,5000.00,1000.00,20.0
            Expense,Food,120.00,80.00,40.00,50.0
            Expense,Gifts,0.00,40.00,-40.00,-100.0
            Total income,,6000.00,5000.00,1000.00,20.0
            Total expenses,,120.00,120.00,0.00,0.0
            Net,,5880.00,4880.00,1000.00,20.5
            """.trimIndent() + "\n",
            yearOverYearCsv(report)
        )
    }

    @Test
    fun `a period ending on the last day of February covers all of February a year earlier`() {
        fun previousEnd(end: LocalDate) = previousYearRange(ReportDateRange(LocalDate(end.year, end.month, 1), end)).end
        assertEquals(LocalDate(2028, 2, 29), previousEnd(LocalDate(2029, 2, 28)))
        assertEquals(LocalDate(2027, 2, 28), previousEnd(LocalDate(2028, 2, 29)))
        assertEquals(LocalDate(2027, 2, 28), previousEnd(LocalDate(2028, 2, 28)))
        assertEquals(LocalDate(2028, 2, 27), previousEnd(LocalDate(2029, 2, 27)))
        assertEquals(LocalDate(2028, 4, 30), previousEnd(LocalDate(2029, 4, 30)))
    }
}
