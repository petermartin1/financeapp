package com.financeapp.ui.reports

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import kotlinx.coroutines.flow.first

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.domain.model.ReportType
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.ReportPeriod
import com.financeapp.domain.model.SplitItem
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import app.cash.turbine.test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ReportsViewModelTest {
    private lateinit var database: Database
    private lateinit var transactionRepository: TransactionRepositoryImpl
    private lateinit var categoryRepository: CategoryRepositoryImpl
    private lateinit var accountRepository: AccountRepositoryImpl
    private lateinit var tagRepository: TagRepositoryImpl
    private lateinit var viewModel: ReportsViewModel
    private val testDispatcher = StandardTestDispatcher()
    private var accountId: Long = 0

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(testDispatcher)
        database = createTestDatabase()
        transactionRepository = TransactionRepositoryImpl(database, testDispatcher)
        categoryRepository = CategoryRepositoryImpl(database, testDispatcher)
        accountRepository = AccountRepositoryImpl(database, testDispatcher)
        tagRepository = TagRepositoryImpl(database, testDispatcher)
    }

    @AfterTest
    fun teardown() {
        if (::viewModel.isInitialized) viewModel.cleanup()
        testDispatcher.scheduler.advanceUntilIdle()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    @Test
    fun `spending report excludes negative transactions tagged with an income category`() = runTest(timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        val groceries = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE)
        )
        val salary = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Salary", type = CategoryType.INCOME)
        )

        // A real expense, and a negative amount mis-tagged with an income category (e.g. a
        // payroll clawback). Only the expense should count as spending.
        transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -5000, categoryId = groceries)
        )
        transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -8000, categoryId = salary)
        )

        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository)
        viewModel.setPeriod(ReportPeriod.ALL_TIME)

        var state: ReportsUiState? = null
        viewModel.uiState.test(timeout = 10.seconds) {
            while (true) {
                val s = awaitItem()
                if (!s.isLoading && s.spendingReport.categorySpending.isNotEmpty()) {
                    state = s
                    break
                }
            }
            cancelAndIgnoreRemainingEvents()
        }

        val report = state!!.spendingReport
        val names = report.categorySpending.map { it.categoryName }
        assertTrue(names.contains("Groceries"), "expense category should be counted, got $names")
        assertFalse(names.contains("Salary"), "income-typed category must not be counted as spending, got $names")
        assertEquals(5000L, report.totalSpent)
    }

    @Test
    fun `spending report attributes split amounts to each split category`() = runTest(timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        val groceries = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE)
        )
        val transport = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Transport", type = CategoryType.EXPENSE)
        )

        // A $100 purchase split $60 Groceries / $40 Transport should be reported under both
        // categories, not entirely under the parent's category.
        val txnId = transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -10000, categoryId = groceries)
        )
        tagRepository.setSplitsForTransaction(
            txnId,
            listOf(
                SplitItem(transactionId = txnId, categoryId = groceries, amount = -6000),
                SplitItem(transactionId = txnId, categoryId = transport, amount = -4000)
            )
        )

        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository)
        viewModel.setPeriod(ReportPeriod.ALL_TIME)

        var state: ReportsUiState? = null
        viewModel.uiState.test(timeout = 10.seconds) {
            while (true) {
                val s = awaitItem()
                if (!s.isLoading && s.spendingReport.categorySpending.isNotEmpty()) {
                    state = s
                    break
                }
            }
            cancelAndIgnoreRemainingEvents()
        }

        val report = state!!.spendingReport
        val byName = report.categorySpending.associate { it.categoryName to it.amount }
        assertEquals(6000L, byName["Groceries"])
        assertEquals(4000L, byName["Transport"])
        assertEquals(10000L, report.totalSpent)
    }

    private suspend fun awaitLoadedSpendingState(): ReportsUiState {
        var state: ReportsUiState? = null
        viewModel.uiState.test(timeout = 10.seconds) {
            while (true) {
                val s = awaitItem()
                if (!s.isLoading && s.spendingReport.categorySpending.isNotEmpty()) {
                    state = s
                    break
                }
            }
            cancelAndIgnoreRemainingEvents()
        }
        return state!!
    }

    @Test
    fun `every slice total equals the sum of its drill-down lines, including splits`() = runTest(timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        val groceries = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE)
        )
        val transport = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Transport", type = CategoryType.EXPENSE)
        )
        transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -2500, categoryId = groceries)
        )
        val splitTxnId = transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -10000, categoryId = groceries)
        )
        tagRepository.setSplitsForTransaction(
            splitTxnId,
            listOf(
                SplitItem(transactionId = splitTxnId, categoryId = groceries, amount = -6000),
                SplitItem(transactionId = splitTxnId, categoryId = transport, amount = -4000)
            )
        )

        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository)
        viewModel.setPeriod(ReportPeriod.ALL_TIME)
        val report = awaitLoadedSpendingState().spendingReport

        // The invariant the whole feature protects: pie and panel come from the same lines.
        report.categorySpending.forEach { slice ->
            val lines = report.detailLinesByCategory[slice.categoryId]!!
            assertEquals(slice.amount, lines.sumOf { abs(it.lineAmountCents) }, "slice ${slice.categoryName}")
        }
        val transportLines = report.detailLinesByCategory[transport]!!
        assertEquals(1, transportLines.size)
        assertTrue(transportLines[0].isSplitPortion)
        assertEquals(-4000L, transportLines[0].lineAmountCents)
        assertEquals(splitTxnId, transportLines[0].source.transaction.id)
    }

    @Test
    fun `subcategory spending rolls up into its top-level category`() = runTest(timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        val food = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Food", type = CategoryType.EXPENSE)
        )
        val dining = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Dining", type = CategoryType.EXPENSE, parentId = food)
        )
        val coffee = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Coffee", type = CategoryType.EXPENSE, parentId = dining)
        )
        val rent = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Rent", type = CategoryType.EXPENSE)
        )
        transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -1000, categoryId = food)
        )
        transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -2000, categoryId = dining)
        )
        val splitTxnId = transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -10000, categoryId = rent)
        )
        tagRepository.setSplitsForTransaction(
            splitTxnId,
            listOf(
                SplitItem(transactionId = splitTxnId, categoryId = rent, amount = -9500),
                SplitItem(transactionId = splitTxnId, categoryId = coffee, amount = -500)
            )
        )

        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository)
        viewModel.setPeriod(ReportPeriod.ALL_TIME)
        val report = awaitLoadedSpendingState().spendingReport

        val byName = report.categorySpending.associate { it.categoryName to it.amount }
        assertEquals(mapOf("Rent" to 9500L, "Food" to 3500L), byName)
        assertEquals(13000L, report.totalSpent)
        // Drill-down under the parent lists the child lines, each keeping its own category.
        val foodLines = report.detailLinesByCategory[food]!!
        assertEquals(setOf(food, dining, coffee), foodLines.map { it.categoryId }.toSet())
        assertEquals(3500L, foodLines.sumOf { abs(it.lineAmountCents) })
        assertEquals("Coffee", report.categoryNames[coffee])
    }

    @Test
    fun `uncategorized outflows drill down under the 0 sentinel key`()= runTest(timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -3000, categoryId = null)
        )

        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository)
        viewModel.setPeriod(ReportPeriod.ALL_TIME)
        val report = awaitLoadedSpendingState().spendingReport

        assertEquals(listOf("Uncategorized"), report.categorySpending.map { it.categoryName })
        assertEquals(0L, report.categorySpending[0].categoryId)
        assertEquals(-3000L, report.detailLinesByCategory[0L]!!.single().lineAmountCents)
    }

    @Test
    fun `selection toggles on repeat and clears on period change`() = runTest(timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        val groceries = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE)
        )
        transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -2500, categoryId = groceries)
        )
        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository)
        viewModel.setPeriod(ReportPeriod.ALL_TIME)
        awaitLoadedSpendingState()

        viewModel.selectSpendingCategory(groceries)
        assertEquals(groceries, viewModel.uiState.value.selectedSpendingCategoryId)
        viewModel.selectSpendingCategory(groceries)
        assertNull(viewModel.uiState.value.selectedSpendingCategoryId)

        viewModel.selectSpendingCategory(groceries)
        viewModel.setPeriod(ReportPeriod.ONE_MONTH)
        assertNull(viewModel.uiState.value.selectedSpendingCategoryId)
    }

    @Test
    fun `editing a transaction reloads the report and preserves a still-valid selection`() = runTest(timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        val groceries = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE)
        )
        val dining = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Dining", type = CategoryType.EXPENSE)
        )
        transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -2500, categoryId = groceries)
        )
        val toRecategorizeId = transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -4000, categoryId = groceries)
        )
        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository)
        viewModel.setPeriod(ReportPeriod.ALL_TIME)
        awaitLoadedSpendingState()
        viewModel.selectSpendingCategory(groceries)

        val toRecategorize = transactionRepository.getTransactionById(toRecategorizeId)!!
        viewModel.editTransaction(
            toRecategorize,
            categoryId = dining,
            memo = toRecategorize.memo,
            date = toRecategorize.date,
            isCleared = toRecategorize.isCleared,
            tagIds = emptyList()
        )
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        val byId = state.spendingReport.categorySpending.associate { it.categoryId to it.amount }
        assertEquals(2500L, byId[groceries])
        assertEquals(4000L, byId[dining])
        // Groceries still has lines, so the selection survives the reload.
        assertEquals(groceries, state.selectedSpendingCategoryId)
    }

    @Test
    fun `editing a transaction's amount from the drill-down saves it (0_44c)`() = runTest(timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        val id = transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -2500)
        )
        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository)
        val txn = transactionRepository.getTransactionById(id)!!

        viewModel.editTransaction(txn, null, txn.memo, txn.date, txn.isCleared, emptyList(), amount = -3_000)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(-3_000L, transactionRepository.getTransactionById(id)!!.amount)
    }

    @Test
    fun `selection clears when its last line is recategorized away`() = runTest(timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        val groceries = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE)
        )
        val dining = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Dining", type = CategoryType.EXPENSE)
        )
        val onlyId = transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -2500, categoryId = groceries)
        )
        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository)
        viewModel.setPeriod(ReportPeriod.ALL_TIME)
        awaitLoadedSpendingState()
        viewModel.selectSpendingCategory(groceries)

        val only = transactionRepository.getTransactionById(onlyId)!!
        viewModel.editTransaction(only, dining, only.memo, only.date, only.isCleared, emptyList())
        testDispatcher.scheduler.advanceUntilIdle()

        assertNull(viewModel.uiState.value.selectedSpendingCategoryId)
    }

    @Test
    fun `net worth report includes investment holdings`() = runTest(timeout = 10.seconds) {
        val investments = InvestmentRepositoryImpl(database, testDispatcher)
        val checking = accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val brokerage = accountRepository.insertAccount(
            TestDataFactory.createTestAccount(name = "Brokerage", type = com.financeapp.domain.model.AccountType.INVESTMENT)
        )
        transactionRepository.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, amount = 100_000))
        investments.insertHolding(
            com.financeapp.domain.model.Holding(accountId = brokerage, symbol = "VTI", name = null, shares = 10.0, costBasis = 200_000)
        )
        investments.updatePrice("VTI", 25_000, date = 1L)

        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository, investments)
        viewModel.setReportType(ReportType.NET_WORTH)

        var netWorth: Long? = null
        viewModel.uiState.test(timeout = 10.seconds) {
            while (true) {
                val s = awaitItem()
                if (!s.isLoading && s.selectedType == ReportType.NET_WORTH && s.netWorthReport.history.isNotEmpty()) {
                    netWorth = s.netWorthReport.currentNetWorth
                    break
                }
            }
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(350_000L, netWorth)
    }

    @Test
    fun `income vs expenses excludes transfer-categorized movements`() = runTest(timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        val salary = categoryRepository.insertCategory(TestDataFactory.createTestCategory(name = "Salary", type = CategoryType.INCOME))
        val payment = categoryRepository.insertCategory(TestDataFactory.createTestCategory(name = "CC Payment", type = CategoryType.TRANSFER))
        transactionRepository.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, amount = 500_000, categoryId = salary))
        transactionRepository.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, amount = -120_000, categoryId = payment))
        transactionRepository.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, amount = 120_000, categoryId = payment))

        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository)
        viewModel.setPeriod(ReportPeriod.ALL_TIME)
        viewModel.setReportType(ReportType.INCOME_VS_EXPENSES)

        viewModel.uiState.test(timeout = 10.seconds) {
            var s = awaitItem()
            while (s.isLoading || s.selectedType != ReportType.INCOME_VS_EXPENSES || s.incomeExpenseReport.monthlyTrends.isEmpty()) {
                s = awaitItem()
            }
            assertEquals(500_000L, s.incomeExpenseReport.totalIncome)
            assertEquals(0L, s.incomeExpenseReport.totalExpenses)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** Makes date-range queries that don't start in 1970 (i.e. not ALL_TIME) slow. */
    private class SlowRecentRangeRepository(private val real: TransactionRepositoryImpl) :
        com.financeapp.domain.repository.TransactionRepository by real {
        override fun getTransactionsWithDetailsByDateRange(
            startDate: LocalDate,
            endDate: LocalDate
        ): kotlinx.coroutines.flow.Flow<List<com.financeapp.domain.model.TransactionWithDetails>> =
            kotlinx.coroutines.flow.flow {
                if (startDate.year > 1970) kotlinx.coroutines.delay(5_000)
                emit(real.getTransactionsWithDetailsByDateRange(startDate, endDate).first())
            }
    }

    @Test
    fun `a slow earlier report load cannot overwrite the report for a newer period`() = runTest(testDispatcher, timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        val groceries = categoryRepository.insertCategory(TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE))
        // Only visible in ALL_TIME.
        transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -5000, categoryId = groceries, date = LocalDate(2015, 1, 1))
        )

        // init starts the (slow) default ONE_MONTH load; switch period before it finishes.
        viewModel = ReportsViewModel(SlowRecentRangeRepository(transactionRepository), accountRepository, categoryRepository, tagRepository)
        viewModel.setPeriod(ReportPeriod.ALL_TIME)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(ReportPeriod.ALL_TIME, state.selectedPeriod)
        assertEquals(5000L, state.spendingReport.totalSpent, "the stale ONE_MONTH load must not win")
    }

    @Test
    fun `the report refreshes when transactions change elsewhere`() = runTest(testDispatcher, timeout = 10.seconds) {
        accountId = accountRepository.insertAccount(TestDataFactory.createTestAccount())
        val groceries = categoryRepository.insertCategory(TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE))
        viewModel = ReportsViewModel(transactionRepository, accountRepository, categoryRepository, tagRepository)
        viewModel.setPeriod(ReportPeriod.ALL_TIME)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(0L, viewModel.uiState.value.spendingReport.totalSpent)

        // e.g. a transaction added on the Transactions screen while Reports stays in memory
        transactionRepository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -4_200, categoryId = groceries)
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(4_200L, viewModel.uiState.value.spendingReport.totalSpent)
    }
}

