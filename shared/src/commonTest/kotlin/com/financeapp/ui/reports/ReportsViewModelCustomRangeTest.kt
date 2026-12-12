package com.financeapp.ui.reports

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.ReportDateRange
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
import kotlin.time.Duration.Companion.seconds

/** TODO 2.1: the "Last Year" preset and custom from/to report ranges of [ReportsViewModel]. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportsViewModelCustomRangeTest {
    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private var viewModel: ReportsViewModel? = null
    private val dispatcher = StandardTestDispatcher()
    private var checking = 0L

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

    private val today = LocalDate(2026, 12, 12)

    private fun newViewModel(): ReportsViewModel =
        ReportsViewModel(transactions, accounts, categories, tags, today = { today }).also { viewModel = it }

    private suspend fun category(name: String, type: CategoryType = CategoryType.EXPENSE) =
        categories.insertCategory(TestDataFactory.createTestCategory(name = name, type = type))

    private suspend fun txn(amount: Long, date: LocalDate, categoryId: Long?) =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = checking, amount = amount, categoryId = categoryId, date = date)
        )

    private fun settle() = dispatcher.scheduler.advanceUntilIdle()

    @Test
    fun `last year covers exactly the previous calendar year`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = category("Food")
        txn(-1_00, LocalDate(2024, 12, 31), food) // outside
        txn(-20_00, LocalDate(2025, 1, 1), food)
        txn(-300_00, LocalDate(2025, 12, 31), food)
        txn(-4_000_00, LocalDate(2026, 1, 1), food) // outside

        val vm = newViewModel()
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        assertEquals(320_00L, vm.uiState.value.spendingReport.totalSpent)
    }

    @Test
    fun `a custom range includes both end days and nothing outside`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = category("Food")
        txn(-1_00, LocalDate(2023, 3, 14), food)
        txn(-20_00, LocalDate(2023, 3, 15), food)
        txn(-300_00, LocalDate(2023, 4, 15), food)
        txn(-4_000_00, LocalDate(2023, 4, 16), food)

        val vm = newViewModel()
        vm.setCustomRange(LocalDate(2023, 3, 15), LocalDate(2023, 4, 15))
        settle()

        val state = vm.uiState.value
        assertEquals(ReportPeriod.CUSTOM, state.selectedPeriod)
        assertEquals(ReportDateRange(LocalDate(2023, 3, 15), LocalDate(2023, 4, 15)), state.customRange)
        assertEquals(320_00L, state.spendingReport.totalSpent)
    }

    @Test
    fun `a reversed custom range is put in order`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = category("Food")
        txn(-20_00, LocalDate(2023, 3, 20), food)

        val vm = newViewModel()
        vm.setCustomRange(LocalDate(2023, 4, 15), LocalDate(2023, 3, 15))
        settle()

        assertEquals(ReportDateRange(LocalDate(2023, 3, 15), LocalDate(2023, 4, 15)), vm.uiState.value.customRange)
        assertEquals(20_00L, vm.uiState.value.spendingReport.totalSpent)
    }

    @Test
    fun `choosing custom without a range starts at January 1st of this year through today`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = category("Food")
        txn(-1_00, LocalDate(2025, 12, 31), food)
        txn(-20_00, LocalDate(2026, 1, 1), food)
        txn(-300_00, LocalDate(2026, 12, 12), food)
        txn(-4_000_00, LocalDate(2026, 12, 13), food)

        val vm = newViewModel()
        assertNull(vm.uiState.value.customRange)
        vm.setPeriod(ReportPeriod.CUSTOM)
        settle()

        assertEquals(ReportDateRange(LocalDate(2026, 1, 1), today), vm.uiState.value.customRange)
        assertEquals(320_00L, vm.uiState.value.spendingReport.totalSpent)
    }

    @Test
    fun `custom income vs expenses starts on the chosen day, not the 1st of its month`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val salary = category("Salary", CategoryType.INCOME)
        txn(+100_00, LocalDate(2023, 3, 10), salary) // before the chosen start
        txn(+400_00, LocalDate(2023, 3, 20), salary)

        val vm = newViewModel()
        vm.setReportType(ReportType.INCOME_VS_EXPENSES)
        vm.setCustomRange(LocalDate(2023, 3, 15), LocalDate(2023, 4, 15))
        settle()

        assertEquals(400_00L, vm.uiState.value.incomeExpenseReport.totalIncome)
    }

    @Test
    fun `a past custom range ends the net worth trend at its last month`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        txn(+1_000_00, LocalDate(2025, 3, 10), null)
        txn(+500_00, LocalDate(2025, 12, 20), null)
        txn(+200_00, LocalDate(2026, 2, 1), null)

        val vm = newViewModel()
        vm.setReportType(ReportType.NET_WORTH)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        val history = vm.uiState.value.netWorthReport.history
        assertEquals((3..12).map { 2025 to it }, history.map { it.year to it.month })
        assertEquals(1_500_00L, history.last().netWorth)
        assertEquals(1_700_00L, vm.uiState.value.netWorthReport.currentNetWorth)
    }
}
