package com.financeapp.ui.reports

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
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
import kotlinx.datetime.YearMonth
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

/** TODO 2.7: drilling into one month of the Income vs Expenses report. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportsViewModelIncomeExpenseDrillDownTest {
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
    fun `selecting a month exposes the lines behind its bars`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val salary = category("Salary", CategoryType.INCOME)
        val food = category("Food")
        val pay = txn(+100_00, LocalDate(2026, 5, 15), salary)
        val shop = txn(-30_00, LocalDate(2026, 5, 20), food)
        txn(-99_00, LocalDate(2026, 6, 1), food)

        val vm = newViewModel()
        vm.setReportType(ReportType.INCOME_VS_EXPENSES)
        settle()
        assertNull(vm.uiState.value.selectedIncomeExpenseMonth)

        vm.selectIncomeExpenseMonth(YearMonth(2026, 5))
        val state = vm.uiState.value
        assertEquals(YearMonth(2026, 5), state.selectedIncomeExpenseMonth)
        val may = state.incomeExpenseReport.detailByMonth.getValue(YearMonth(2026, 5))
        assertEquals(listOf(pay), may.income.map { it.source.transaction.id })
        assertEquals(listOf(shop), may.expenses.map { it.source.transaction.id })
        assertEquals(state.incomeExpenseReport.monthlyTrends.first { it.month == 5 }.expenses, may.expenseTotal)
        assertEquals("Food", state.incomeExpenseReport.categoryNames[food])
    }

    @Test
    fun `selecting the same month again closes it, as does clearing`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        txn(-30_00, LocalDate(2026, 5, 20), category("Food"))
        val vm = newViewModel()
        vm.setReportType(ReportType.INCOME_VS_EXPENSES)
        settle()

        vm.selectIncomeExpenseMonth(YearMonth(2026, 5))
        vm.selectIncomeExpenseMonth(YearMonth(2026, 5))
        assertNull(vm.uiState.value.selectedIncomeExpenseMonth)

        vm.selectIncomeExpenseMonth(YearMonth(2026, 5))
        vm.clearIncomeExpenseSelection()
        assertNull(vm.uiState.value.selectedIncomeExpenseMonth)
    }

    @Test
    fun `changing the period closes the drill-down`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        txn(-30_00, LocalDate(2026, 5, 20), category("Food"))
        val vm = newViewModel()
        vm.setReportType(ReportType.INCOME_VS_EXPENSES)
        settle()
        vm.selectIncomeExpenseMonth(YearMonth(2026, 5))

        vm.setPeriod(ReportPeriod.ONE_YEAR)
        settle()

        assertNull(vm.uiState.value.selectedIncomeExpenseMonth)
    }

    @Test
    fun `the open month stays open after an edit, and closes once it has no transactions`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = category("Food")
        txn(-30_00, LocalDate(2026, 5, 20), food)
        val second = txn(-5_00, LocalDate(2026, 5, 21), food)
        val vm = newViewModel()
        vm.setReportType(ReportType.INCOME_VS_EXPENSES)
        settle()
        vm.selectIncomeExpenseMonth(YearMonth(2026, 5))

        vm.deleteTransaction(second)
        settle()
        assertEquals(YearMonth(2026, 5), vm.uiState.value.selectedIncomeExpenseMonth)
        assertEquals(30_00L, vm.uiState.value.incomeExpenseReport.detailByMonth.getValue(YearMonth(2026, 5)).expenseTotal)

        val first = vm.uiState.value.incomeExpenseReport.detailByMonth.getValue(YearMonth(2026, 5)).expenses.single()
        vm.deleteTransaction(first.source.transaction.id)
        settle()
        assertNull(vm.uiState.value.selectedIncomeExpenseMonth)
    }
}
