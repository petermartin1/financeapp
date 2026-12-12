package com.financeapp.ui.reports

import com.financeapp.SaveOutcome
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.ReportPeriod
import com.financeapp.domain.model.ReportType
import com.financeapp.domain.model.SplitItem
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** TODO 2.4: the Tax Summary report in [ReportsViewModel]. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportsViewModelTaxSummaryTest {
    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private var viewModel: ReportsViewModel? = null
    private val dispatcher = StandardTestDispatcher()
    private var checking = 0L
    private val today = LocalDate(2026, 12, 12)

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(dispatcher)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        tags = TagRepositoryImpl(database, dispatcher)
    }

    @AfterTest
    fun teardown() {
        viewModel?.cleanup()
        dispatcher.scheduler.advanceUntilIdle()
        database.clearAllTables()
        Dispatchers.resetMain()
    }

    private fun newViewModel() =
        ReportsViewModel(transactions, accounts, categories, tags, today = { today }).also { viewModel = it }

    private suspend fun category(name: String, type: CategoryType = CategoryType.EXPENSE, tax: Boolean = false, parentId: Long? = null) =
        categories.insertCategory(Category(name = name, type = type, isTaxRelated = tax, parentId = parentId))

    private suspend fun txn(amount: Long, date: LocalDate, categoryId: Long?) =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = checking, amount = amount, categoryId = categoryId, date = date)
        )

    private fun settle() = dispatcher.scheduler.advanceUntilIdle()

    @Test
    fun `last year's tax summary totals only tax-flagged categories, with split lines`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val salary = category("Salary", CategoryType.INCOME, tax = true)
        val charity = category("Charity", tax = true)
        val food = category("Food")
        txn(+5_000_00, LocalDate(2025, 1, 31), salary)
        txn(-50_00, LocalDate(2025, 6, 1), charity)
        txn(-80_00, LocalDate(2025, 7, 1), food)
        txn(-10_00, LocalDate(2026, 1, 2), charity) // this year: outside
        val split = txn(-100_00, LocalDate(2025, 8, 1), food)
        tags.setSplitsForTransaction(split, listOf(
            SplitItem(transactionId = split, categoryId = food, amount = -70_00),
            SplitItem(transactionId = split, categoryId = charity, amount = -30_00)
        ))

        val vm = newViewModel()
        vm.setReportType(ReportType.TAX_SUMMARY)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        val report = vm.uiState.value.taxSummaryReport
        assertEquals(ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)), report.range)
        assertEquals(listOf("Salary" to 5_000_00L, "Charity" to -80_00L), report.categories.map { it.categoryName to it.totalCents })
        assertEquals(5_000_00L, report.totalIncome)
        assertEquals(80_00L, report.totalExpenses)
        assertTrue(!vm.uiState.value.isLoading)
    }

    @Test
    fun `flagging a category refreshes the open tax summary`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val charity = category("Charity")
        txn(-50_00, LocalDate(2025, 6, 1), charity)

        val vm = newViewModel()
        vm.setReportType(ReportType.TAX_SUMMARY)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()
        assertTrue(vm.uiState.value.taxSummaryReport.categories.isEmpty())

        categories.updateCategory(categories.getCategoryById(charity)!!.copy(isTaxRelated = true))
        settle()

        assertEquals(listOf("Charity"), vm.uiState.value.taxSummaryReport.categories.map { it.categoryName })
    }

    @Test
    fun `exporting saves the CSV under the year's file name and reports the outcome`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val charity = category("Charity", tax = true)
        txn(-50_00, LocalDate(2025, 6, 1), charity)
        val vm = newViewModel()
        vm.setReportType(ReportType.TAX_SUMMARY)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        var saved: Pair<String, String>? = null
        vm.exportTaxSummary { content, name -> saved = content to name; SaveOutcome.SAVED }

        assertEquals("tax-summary-2025.csv", saved?.second)
        assertTrue(saved!!.first.contains("Charity,Expense,2025-06-01"))
        assertEquals("Saved tax-summary-2025.csv", vm.uiState.value.exportMessage)

        vm.exportTaxSummary { _, _ -> SaveOutcome.FAILED }
        assertEquals("Couldn't save the tax summary.", vm.uiState.value.exportMessage)

        vm.exportTaxSummary { _, _ -> SaveOutcome.CANCELLED }
        assertNull(vm.uiState.value.exportMessage)
    }
}
