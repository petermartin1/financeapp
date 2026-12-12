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

/** TODO 2.6: the Year over Year report in [ReportsViewModel]. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportsViewModelYearOverYearTest {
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

    private suspend fun category(name: String, type: CategoryType = CategoryType.EXPENSE) =
        categories.insertCategory(Category(name = name, type = type))

    private suspend fun txn(amount: Long, date: LocalDate, categoryId: Long?) =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = checking, amount = amount, categoryId = categoryId, date = date)
        )

    private fun settle() = dispatcher.scheduler.advanceUntilIdle()

    @Test
    fun `last year is compared with the year before it, with splits expanded`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val salary = category("Salary", CategoryType.INCOME)
        val food = category("Food")
        val home = category("Home")
        txn(+5_000_00, LocalDate(2025, 1, 31), salary)
        txn(+4_000_00, LocalDate(2024, 1, 31), salary)
        txn(-80_00, LocalDate(2024, 7, 1), food)
        txn(-10_00, LocalDate(2026, 1, 2), food) // this year: in neither period
        val split = txn(-100_00, LocalDate(2025, 8, 1), food)
        tags.setSplitsForTransaction(split, listOf(
            SplitItem(transactionId = split, categoryId = food, amount = -70_00),
            SplitItem(transactionId = split, categoryId = home, amount = -30_00)
        ))

        val vm = newViewModel()
        vm.setReportType(ReportType.YEAR_OVER_YEAR)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        val report = vm.uiState.value.yearOverYearReport
        assertEquals(ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)), report.current)
        assertEquals(ReportDateRange(LocalDate(2024, 1, 1), LocalDate(2024, 12, 31)), report.previous)
        assertEquals(listOf(Triple("Salary", 5_000_00L, 4_000_00L)), report.income.map { Triple(it.categoryName, it.currentCents, it.previousCents) })
        assertEquals(
            listOf(Triple("Food", 70_00L, 80_00L), Triple("Home", 30_00L, 0L)),
            report.expenses.map { Triple(it.categoryName, it.currentCents, it.previousCents) }
        )
        assertTrue(!vm.uiState.value.isLoading)
    }

    @Test
    fun `all time has no year before it to compare with`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        txn(-10_00, LocalDate(2026, 12, 1), category("Food"))
        val vm = newViewModel()
        vm.setReportType(ReportType.YEAR_OVER_YEAR)
        vm.setPeriod(ReportPeriod.ALL_TIME)
        settle()

        assertNull(vm.uiState.value.yearOverYearReport.current)
        assertTrue(vm.uiState.value.yearOverYearReport.isEmpty)
        var saved = false
        vm.exportReport { _, _ -> saved = true; SaveOutcome.SAVED }
        assertTrue(!saved)
    }

    @Test
    fun `exporting saves the comparison as CSV named after the current period`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = category("Food")
        txn(-50_00, LocalDate(2025, 6, 1), food)
        txn(-40_00, LocalDate(2024, 6, 1), food)
        val vm = newViewModel()
        vm.setReportType(ReportType.YEAR_OVER_YEAR)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        var saved: Pair<String, String>? = null
        vm.exportReport { content, name -> saved = content to name; SaveOutcome.SAVED }

        assertEquals("year-over-year-2025.csv", saved?.second)
        assertTrue(saved!!.first.contains("Expense,Food,50.00,40.00,10.00,25.0"))
        assertEquals("Saved year-over-year-2025.csv", vm.uiState.value.exportMessage)
    }
}
