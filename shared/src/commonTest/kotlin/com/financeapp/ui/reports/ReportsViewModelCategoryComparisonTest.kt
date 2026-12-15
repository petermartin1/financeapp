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
import kotlinx.datetime.YearMonth
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** TODO 2.7: the Compare Categories report in [ReportsViewModel]. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportsViewModelCategoryComparisonTest {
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

    private suspend fun category(name: String, type: CategoryType = CategoryType.EXPENSE, parentId: Long? = null) =
        categories.insertCategory(Category(name = name, type = type, parentId = parentId))

    private suspend fun txn(amount: Long, date: LocalDate, categoryId: Long?) =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = checking, amount = amount, categoryId = categoryId, date = date)
        )

    private fun settle() = dispatcher.scheduler.advanceUntilIdle()

    @Test
    fun `picked categories are compared month by month over last year, splits expanded`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = category("Food")
        val groceries = category("Groceries", parentId = food)
        val dining = category("Dining")
        category("Card payment", CategoryType.TRANSFER)
        txn(-40_00, LocalDate(2025, 1, 10), groceries)
        txn(-15_00, LocalDate(2025, 12, 31), dining)
        txn(-99_00, LocalDate(2026, 1, 2), dining) // this year: outside Last Year
        val split = txn(-100_00, LocalDate(2025, 6, 1), food)
        tags.setSplitsForTransaction(split, listOf(
            SplitItem(transactionId = split, categoryId = groceries, amount = -70_00),
            SplitItem(transactionId = split, categoryId = dining, amount = -30_00)
        ))

        val vm = newViewModel()
        vm.setReportType(ReportType.CATEGORY_COMPARISON)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()
        // Transfer-typed categories can't be picked; subcategories are named under their parent.
        assertEquals(listOf("Dining", "Food", "Food: Groceries"), vm.uiState.value.comparisonCategoryOptions.map { it.name })
        assertTrue(vm.uiState.value.categoryComparisonReport.isEmpty)

        vm.addComparisonCategory(food)
        vm.addComparisonCategory(dining)
        settle()

        val report = vm.uiState.value.categoryComparisonReport
        assertEquals((1..12).map { YearMonth(2025, it) }, report.months)
        assertEquals(listOf("Food", "Dining"), report.series.map { it.name })
        assertEquals(40_00L, report.series[0].monthlyCents[0])
        assertEquals(70_00L, report.series[0].monthlyCents[5])
        assertEquals(110_00L, report.series[0].totalCents)
        assertEquals(45_00L, report.series[1].totalCents)
        assertEquals(listOf(food, dining), vm.uiState.value.comparisonCategoryIds)

        vm.removeComparisonCategory(food)
        settle()
        assertEquals(listOf("Dining"), vm.uiState.value.categoryComparisonReport.series.map { it.name })
    }

    @Test
    fun `a rolling period's months start on the 1st, and all time spans the transactions`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = category("Food")
        txn(-10_00, LocalDate(2026, 9, 3), food) // before the 3-month window's start (Sep 12)...
        txn(-20_00, LocalDate(2024, 3, 3), food)
        val vm = newViewModel()
        vm.setReportType(ReportType.CATEGORY_COMPARISON)
        vm.addComparisonCategory(food)
        vm.setPeriod(ReportPeriod.THREE_MONTHS)
        settle()

        // ...but in its first calendar month, which is counted whole, as Income vs Expenses does.
        var report = vm.uiState.value.categoryComparisonReport
        assertEquals((9..12).map { YearMonth(2026, it) }, report.months)
        assertEquals(listOf(10_00L, 0L, 0L, 0L), report.series.single().monthlyCents)

        vm.setPeriod(ReportPeriod.ALL_TIME)
        settle()
        report = vm.uiState.value.categoryComparisonReport
        assertEquals(YearMonth(2024, 3), report.months.first())
        assertEquals(YearMonth(2026, 9), report.months.last())
        assertEquals(30_00L, report.series.single().totalCents)
    }

    @Test
    fun `a deleted category drops out of the comparison`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = category("Food")
        val dining = category("Dining")
        val vm = newViewModel()
        vm.setReportType(ReportType.CATEGORY_COMPARISON)
        vm.addComparisonCategory(food)
        vm.addComparisonCategory(dining)
        settle()

        categories.deleteCategory(dining)
        settle()

        assertEquals(listOf(food), vm.uiState.value.comparisonCategoryIds)
        assertEquals(listOf("Food"), vm.uiState.value.categoryComparisonReport.series.map { it.name })
    }

    @Test
    fun `exporting saves the comparison as CSV named after the period`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = category("Food")
        val dining = category("Dining")
        txn(-50_00, LocalDate(2025, 2, 1), food)
        txn(-20_00, LocalDate(2025, 2, 9), dining)
        val vm = newViewModel()
        vm.setReportType(ReportType.CATEGORY_COMPARISON)
        vm.setPeriod(ReportPeriod.LAST_YEAR)
        settle()

        var saved: Pair<String, String>? = null
        vm.exportReport { content, name -> saved = content to name; SaveOutcome.SAVED }
        assertNull(saved) // nothing picked: nothing to export

        vm.addComparisonCategory(food)
        vm.addComparisonCategory(dining)
        settle()
        vm.exportReport { content, name -> saved = content to name; SaveOutcome.SAVED }

        assertEquals("category-comparison-2025.csv", saved?.second)
        assertTrue(saved!!.first.startsWith("Month,Food,Dining\n"))
        assertTrue(saved!!.first.contains("2025-02,50.00,20.00\n"))
        assertEquals("Saved category-comparison-2025.csv", vm.uiState.value.exportMessage)
    }
}
