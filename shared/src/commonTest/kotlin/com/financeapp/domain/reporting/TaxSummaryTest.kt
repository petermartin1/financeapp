package com.financeapp.domain.reporting

import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionWithDetails
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** TODO 2.4: the tax summary built from tax-flagged categories, and its CSV export. */
class TaxSummaryTest {
    private val year2025 = ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31))

    private val salary = Category(id = 1, name = "Salary", type = CategoryType.INCOME, isTaxRelated = true)
    private val charity = Category(id = 2, name = "Charity", type = CategoryType.EXPENSE, isTaxRelated = true)
    private val food = Category(id = 3, name = "Food", type = CategoryType.EXPENSE)
    private val medical = Category(id = 4, name = "Medical", type = CategoryType.EXPENSE, isTaxRelated = true)
    private val dentist = Category(id = 5, name = "Dentist", type = CategoryType.EXPENSE, parentId = 4)
    private val all = listOf(salary, charity, food, medical, dentist)

    private var nextId = 1L
    private fun line(
        categoryId: Long?,
        amount: Long,
        date: LocalDate = LocalDate(2025, 3, 1),
        payee: String? = null,
        memo: String? = null,
        split: Boolean = false
    ) = SpendingDetailLine(
        source = TransactionWithDetails(
            transaction = Transaction(
                id = nextId++, accountId = 1, date = date, amount = amount, categoryId = categoryId, memo = memo,
                createdAt = Instant.fromEpochMilliseconds(0), updatedAt = Instant.fromEpochMilliseconds(0)
            ),
            payeeName = payee,
            categoryName = null,
            accountName = "Checking"
        ),
        categoryId = categoryId,
        lineAmountCents = amount,
        isSplitPortion = split
    )

    @Test
    fun `only tax-flagged categories are reported, income first, with signed totals`() {
        val report = buildTaxSummary(
            year2025,
            listOf(
                line(1, 3_000_00), line(1, 2_000_00),
                line(2, -50_00), line(2, -25_00),
                line(3, -999_00), // Food: not tax-related
                line(null, -7_00) // uncategorized
            ),
            all
        )

        assertEquals(listOf("Salary", "Charity"), report.categories.map { it.categoryName })
        assertEquals(listOf(5_000_00L, -75_00L), report.categories.map { it.totalCents })
        assertEquals(5_000_00L, report.totalIncome)
        assertEquals(75_00L, report.totalExpenses)
        assertEquals(year2025, report.range)
    }

    @Test
    fun `a subcategory counts under its tax-flagged parent`() {
        val report = buildTaxSummary(year2025, listOf(line(5, -120_00), line(4, -30_00)), all)

        assertEquals(1, report.categories.size)
        assertEquals("Medical", report.categories[0].categoryName)
        assertEquals(-150_00L, report.categories[0].totalCents)
    }

    @Test
    fun `a refund in a tax expense category reduces its total`() {
        val report = buildTaxSummary(year2025, listOf(line(2, -100_00), line(2, +40_00)), all)
        assertEquals(-60_00L, report.categories.single().totalCents)
        assertEquals(60_00L, report.totalExpenses)
    }

    @Test
    fun `lines within a category are listed oldest first`() {
        val report = buildTaxSummary(
            year2025,
            listOf(line(2, -1_00, LocalDate(2025, 5, 1)), line(2, -2_00, LocalDate(2025, 2, 1))),
            all
        )
        assertEquals(listOf(LocalDate(2025, 2, 1), LocalDate(2025, 5, 1)), report.categories[0].lines.map { it.source.transaction.date })
    }

    @Test
    fun `the CSV lists every line, each category's total and the overall totals`() {
        val report = buildTaxSummary(
            year2025,
            listOf(
                line(1, 1_234_56, LocalDate(2025, 1, 15), payee = "ACME, Inc."),
                line(2, -50_00, LocalDate(2025, 4, 2), payee = "Red Cross", memo = "=gift")
            ),
            all
        )

        val csv = taxSummaryCsv(report)

        assertEquals(
            listOf(
                "Category,Type,Date,Account,Payee,Memo,Amount",
                "Salary,Income,2025-01-15,Checking,\"ACME, Inc.\",,1234.56",
                "Salary,Income,Total,,,,1234.56",
                "Charity,Expense,2025-04-02,Checking,Red Cross,'=gift,-50.00",
                "Charity,Expense,Total,,,,-50.00",
                "",
                "Total tax-related income,,,,,,1234.56",
                "Total tax-related expenses,,,,,,50.00"
            ),
            csv.trimEnd('\n').lines()
        )
    }

    @Test
    fun `the file is named by year for a whole calendar year, else by its dates`() {
        assertEquals("tax-summary-2025.csv", taxSummaryFileName(year2025))
        assertEquals(
            "tax-summary-2025-03-01-to-2025-06-30.csv",
            taxSummaryFileName(ReportDateRange(LocalDate(2025, 3, 1), LocalDate(2025, 6, 30)))
        )
    }

    @Test
    fun `no tax-flagged lines gives an empty report`() {
        val report = buildTaxSummary(year2025, listOf(line(3, -5_00)), all)
        assertTrue(report.categories.isEmpty())
        assertEquals(0L, report.totalIncome)
        assertEquals(0L, report.totalExpenses)
    }
}
