package com.financeapp.domain.reporting

import com.financeapp.domain.model.CategorySpending
import com.financeapp.domain.model.IncomeExpenseReport
import com.financeapp.domain.model.MonthlyTrend
import com.financeapp.domain.model.NetWorthPoint
import com.financeapp.domain.model.NetWorthReport
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.SpendingReport
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionWithDetails
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** TODO 2.5: CSV export of the spending, income/expense and net-worth reports. */
class ReportCsvTest {
    private var nextId = 1L
    private fun line(categoryId: Long?, amount: Long, date: LocalDate, payee: String? = null, memo: String? = null) =
        SpendingDetailLine(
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
            isSplitPortion = false
        )

    @Test
    fun `spending CSV lists each line oldest first under its top-level category, with totals as amounts spent`() {
        // Food (1) with subcategory Groceries (2); Uncategorized is key 0.
        val report = SpendingReport(
            categorySpending = listOf(
                CategorySpending(1, "Food", 70_00, 70f),
                CategorySpending(0, "Uncategorized", 30_00, 30f)
            ),
            totalSpent = 100_00,
            detailLinesByCategory = mapOf(
                1L to listOf(
                    line(2, -50_00, LocalDate(2026, 6, 3), payee = "=HYPERLINK(1)", memo = "weekly, big"),
                    line(1, -20_00, LocalDate(2026, 6, 1), payee = "Cafe")
                ),
                0L to listOf(line(null, -30_00, LocalDate(2026, 6, 2)))
            ),
            categoryNames = mapOf(1L to "Food", 2L to "Groceries")
        )

        assertEquals(
            listOf(
                "Category,Subcategory,Date,Account,Payee,Memo,Spent",
                "Food,,2026-06-01,Checking,Cafe,,20.00",
                "Food,Groceries,2026-06-03,Checking,'=HYPERLINK(1),\"weekly, big\",50.00",
                "Food,,Total,,,,70.00",
                "Uncategorized,,2026-06-02,Checking,,,30.00",
                "Uncategorized,,Total,,,,30.00",
                "",
                "Total spending,,,,,,100.00"
            ),
            spendingReportCsv(report).lines().dropLast(1)
        )
    }

    @Test
    fun `income vs expenses CSV has one row per month and a total row`() {
        val report = IncomeExpenseReport(
            monthlyTrends = listOf(
                MonthlyTrend(2025, 12, income = 3_000_00, expenses = 1_250_50, net = 1_749_50),
                MonthlyTrend(2026, 1, income = 0, expenses = 99_99, net = -99_99)
            ),
            totalIncome = 3_000_00,
            totalExpenses = 1_350_49
        )

        assertEquals(
            listOf(
                "Month,Income,Expenses,Net",
                "2025-12,3000.00,1250.50,1749.50",
                "2026-01,0.00,99.99,-99.99",
                "Total,3000.00,1350.49,1649.51"
            ),
            incomeExpenseCsv(report).lines().dropLast(1)
        )
    }

    @Test
    fun `net worth CSV has one row per month`() {
        val report = NetWorthReport(
            history = listOf(NetWorthPoint(2026, 5, 10_000_00), NetWorthPoint(2026, 6, -12_34)),
            currentNetWorth = -12_34
        )

        assertEquals(
            listOf("Month,Net worth", "2026-05,10000.00", "2026-06,-12.34"),
            netWorthCsv(report).lines().dropLast(1)
        )
    }

    @Test
    fun `file names name the report and its dates`() {
        assertEquals("spending-2025.csv", reportFileName("spending", ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31))))
        assertEquals(
            "income-vs-expenses-2026-05-01-to-2026-06-10.csv",
            reportFileName("income-vs-expenses", ReportDateRange(LocalDate(2026, 5, 1), LocalDate(2026, 6, 10)))
        )
        assertEquals("spending-all-time.csv", reportFileName("spending", null))
        assertEquals(
            "net-worth-2025-07-to-2026-06.csv",
            netWorthFileName(NetWorthReport(listOf(NetWorthPoint(2025, 7, 0), NetWorthPoint(2026, 6, 0)), 0))
        )
        assertEquals("tax-summary-2025.csv", taxSummaryFileName(ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31))))
    }
}
