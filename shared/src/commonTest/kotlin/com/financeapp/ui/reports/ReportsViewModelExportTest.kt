package com.financeapp.ui.reports

import com.financeapp.SaveOutcome
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.ReportPeriod
import com.financeapp.domain.model.ReportType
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

/** TODO 2.5: exporting the shown report as CSV from [ReportsViewModel]. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportsViewModelExportTest {
    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private var viewModel: ReportsViewModel? = null
    private val dispatcher = StandardTestDispatcher()
    private var checking = 0L
    private val today = LocalDate(2026, 6, 10)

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

    private suspend fun category(name: String, type: CategoryType = CategoryType.EXPENSE) =
        categories.insertCategory(Category(name = name, type = type))

    private suspend fun txn(amount: Long, date: LocalDate, categoryId: Long?) =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = checking, amount = amount, categoryId = categoryId, date = date)
        )

    private fun settle() = dispatcher.scheduler.advanceUntilIdle()

    private suspend fun seed() {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = category("Food")
        val salary = category("Salary", CategoryType.INCOME)
        txn(-20_00, LocalDate(2026, 6, 1), food)
        txn(+1_000_00, LocalDate(2026, 5, 15), salary)
    }

    private fun ReportsViewModel.export(): Pair<String, String>? {
        var saved: Pair<String, String>? = null
        exportReport { content, name -> saved = content to name; SaveOutcome.SAVED }
        return saved
    }

    @Test
    fun `spending exports its lines under the period's file name`() = runTest(dispatcher, timeout = 10.seconds) {
        seed()
        val vm = newViewModel()
        settle()

        val saved = vm.export()

        assertEquals("spending-2026-05-10-to-2026-06-10.csv", saved?.second)
        assertTrue(saved!!.first.contains("Food,,2026-06-01,"))
        assertTrue(saved.first.contains("Total spending,,,,,,20.00"))
        assertEquals("Saved spending-2026-05-10-to-2026-06-10.csv", vm.uiState.value.exportMessage)
    }

    @Test
    fun `income vs expenses exports whole months, last year under the year's name`() = runTest(dispatcher, timeout = 10.seconds) {
        seed()
        val vm = newViewModel()
        vm.setReportType(ReportType.INCOME_VS_EXPENSES)
        settle()

        val saved = vm.export()

        assertEquals("income-vs-expenses-2026-05-01-to-2026-06-10.csv", saved?.second)
        assertTrue(saved!!.first.contains("2026-05,1000.00,0.00,1000.00"))
        assertTrue(saved.first.contains("Total,1000.00,20.00,980.00"))

        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()
        assertNull(vm.uiState.value.exportMessage, "a new report clears the old export message")
        // No data last year: nothing to export, the save dialog is not opened.
        assertNull(vm.export())
    }

    @Test
    fun `all time and net worth name their files by what they cover`() = runTest(dispatcher, timeout = 10.seconds) {
        seed()
        val vm = newViewModel()
        vm.setPeriod(ReportPeriod.ALL_TIME)
        settle()
        assertEquals("spending-all-time.csv", vm.export()?.second)

        vm.setReportType(ReportType.NET_WORTH)
        settle()
        val saved = vm.export()
        assertEquals("net-worth-2026-05-to-2026-06.csv", saved?.second)
        assertTrue(saved!!.first.contains("2026-06,980.00"))
    }

    @Test
    fun `a failed or cancelled save is reported`() = runTest(dispatcher, timeout = 10.seconds) {
        seed()
        val vm = newViewModel()
        settle()

        vm.exportReport { _, _ -> SaveOutcome.FAILED }
        assertEquals("Couldn't save the report.", vm.uiState.value.exportMessage)
        vm.exportReport { _, _ -> throw IllegalStateException("disk full") }
        assertEquals("Couldn't save the report.", vm.uiState.value.exportMessage)
        vm.exportReport { _, _ -> SaveOutcome.CANCELLED }
        assertNull(vm.uiState.value.exportMessage)
    }

    @Test
    fun `the tax summary tab exports the tax summary`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val charity = categories.insertCategory(Category(name = "Charity", type = CategoryType.EXPENSE, isTaxRelated = true))
        txn(-50_00, LocalDate(2025, 6, 1), charity)
        val vm = newViewModel()
        vm.setReportType(ReportType.TAX_SUMMARY)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        assertEquals("tax-summary-2025.csv", vm.export()?.second)
    }
}
