package com.financeapp.ui.reports

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.quotes.HistoricalPrice
import com.financeapp.data.quotes.StockQuote
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.PerformanceRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.PortfolioSnapshot
import com.financeapp.domain.model.ReportPeriod
import com.financeapp.domain.model.ReportType
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.Tag
import com.financeapp.domain.model.TransactionWithDetails
import com.financeapp.domain.repository.PerformanceRepository
import com.financeapp.domain.repository.QuoteRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.ui.error.CrashLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Report windows, totals and edit/delete flows of [ReportsViewModel], run against a real in-memory
 * H2 database with a fixed "today" so period boundaries are deterministic.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportsViewModelPeriodTest {
    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private var viewModel: ReportsViewModel? = null
    private val dispatcher = StandardTestDispatcher()
    private val crashEntries = mutableListOf<String>()
    private val originalSink = CrashLog.sink
    private var checking = 0L

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        CrashLog.sink = { crashEntries += it }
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
        CrashLog.sink = originalSink
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun newViewModel(today: LocalDate, repo: TransactionRepository = transactions): ReportsViewModel =
        ReportsViewModel(repo, accounts, categories, tags, today = { today }).also { viewModel = it }

    private suspend fun expense(name: String) =
        categories.insertCategory(TestDataFactory.createTestCategory(name = name, type = CategoryType.EXPENSE))

    private suspend fun spend(amount: Long, date: LocalDate, categoryId: Long?, account: Long = checking) =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = account, amount = amount, categoryId = categoryId, date = date)
        )

    private fun settle() = dispatcher.scheduler.advanceUntilIdle()

    @Test
    fun `one-month window includes the day exactly one month ago and today, and nothing outside`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = expense("Food")
        spend(-1_00, LocalDate(2026, 2, 14), food) // one day too early
        spend(-20_00, LocalDate(2026, 2, 15), food) // first day of the window
        spend(-300_00, LocalDate(2026, 3, 15), food) // today
        spend(-4_000_00, LocalDate(2026, 3, 16), food) // future-dated: after the window

        newViewModel(LocalDate(2026, 3, 15))
        settle()

        assertEquals(320_00L, viewModel!!.uiState.value.spendingReport.totalSpent)
    }

    @Test
    fun `one-month window on the 31st starts on the last day of February`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = expense("Food")
        spend(-7_00, LocalDate(2026, 2, 27), food) // outside
        spend(-11_00, LocalDate(2026, 2, 28), food) // inside: Mar 31 minus one month clamps to Feb 28

        newViewModel(LocalDate(2026, 3, 31))
        settle()

        assertEquals(11_00L, viewModel!!.uiState.value.spendingReport.totalSpent)
    }

    @Test
    fun `three-month window reaches back three calendar months`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = expense("Food")
        spend(-5_00, LocalDate(2026, 3, 9), food) // outside
        spend(-6_00, LocalDate(2026, 3, 10), food) // inside
        spend(-8_00, LocalDate(2026, 5, 1), food) // inside

        val vm = newViewModel(LocalDate(2026, 6, 10))
        vm.setPeriod(ReportPeriod.THREE_MONTHS)
        settle()

        assertEquals(14_00L, vm.uiState.value.spendingReport.totalSpent)
    }

    @Test
    fun `all time covers pre-2000 history and future-dated entries`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = expense("Food")
        spend(-1_00, LocalDate(1985, 7, 4), food)
        spend(-2_00, LocalDate(2030, 1, 1), food)

        val vm = newViewModel(LocalDate(2026, 6, 10))
        vm.setPeriod(ReportPeriod.ALL_TIME)
        settle()

        assertEquals(3_00L, vm.uiState.value.spendingReport.totalSpent)
    }

    @Test
    fun `categories are ranked by amount with percentages of the total`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val rent = expense("Rent")
        val food = expense("Food")
        spend(-25_00, LocalDate(2026, 6, 1), food)
        spend(-60_00, LocalDate(2026, 6, 2), rent)
        spend(-15_00, LocalDate(2026, 6, 3), null)

        newViewModel(LocalDate(2026, 6, 10))
        settle()

        val rows = viewModel!!.uiState.value.spendingReport.categorySpending
        assertEquals(listOf("Rent", "Food", "Uncategorized"), rows.map { it.categoryName })
        assertEquals(listOf(60_00L, 25_00L, 15_00L), rows.map { it.amount })
        assertEquals(60f, rows[0].percentage, 0.001f)
        assertEquals(25f, rows[1].percentage, 0.001f)
        assertEquals(15f, rows[2].percentage, 0.001f)
        assertEquals(0L, rows.last().categoryId)
    }

    @Test
    fun `deposits are not spending`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = expense("Food")
        spend(+50_00, LocalDate(2026, 6, 1), null)
        spend(-20_00, LocalDate(2026, 6, 2), food)

        newViewModel(LocalDate(2026, 6, 10))
        settle()

        assertEquals(20_00L, viewModel!!.uiState.value.spendingReport.totalSpent)
    }

    @Test
    fun `refunds reduce their category's spending, and the total equals the income vs expenses total`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val clothing = expense("Clothing")
        val shoes = categories.insertCategory(TestDataFactory.createTestCategory(name = "Shoes", parentId = clothing))
        val travel = expense("Travel")
        val food = expense("Food")
        spend(-200_00, LocalDate(2026, 6, 1), clothing)
        spend(+150_00, LocalDate(2026, 6, 3), shoes) // rolls up into Clothing
        spend(+30_00, LocalDate(2026, 6, 4), travel) // last month's trip refunded: more back than spent
        spend(-150_00, LocalDate(2026, 6, 5), food)

        val vm = newViewModel(LocalDate(2026, 6, 10))
        settle()

        val report = vm.uiState.value.spendingReport
        assertEquals(listOf("Food" to 150_00L, "Clothing" to 50_00L, "Travel" to -30_00L), report.categorySpending.map { it.categoryName to it.amount })
        assertEquals(listOf(75f, 25f, 0f), report.categorySpending.map { it.percentage }, "shares are of the money spent, without the credit")
        assertEquals(170_00L, report.totalSpent)
        assertEquals(2, report.detailLinesByCategory.getValue(clothing).size, "the refund is listed in the drill-down")

        vm.setReportType(ReportType.INCOME_VS_EXPENSES)
        settle()
        assertEquals(170_00L, vm.uiState.value.incomeExpenseReport.totalExpenses)
    }

    @Test
    fun `the net worth report follows holdings and prices`() = runTest(dispatcher, timeout = 10.seconds) {
        val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
        val investments = InvestmentRepositoryImpl(database, dispatcher)
        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, today = { LocalDate(2026, 6, 10) }).also { viewModel = it }
        vm.setReportType(ReportType.NET_WORTH)
        settle()
        assertEquals(0L, vm.uiState.value.netWorthReport.currentNetWorth)

        investments.insertHolding(Holding(accountId = brokerage, symbol = "VTI", name = null, shares = 10.0, costBasis = 1_000_000))
        settle()
        assertEquals(1_000_000L, vm.uiState.value.netWorthReport.currentNetWorth)

        investments.updatePrice("VTI", 110_000, date = 1L)
        settle()
        assertEquals(1_100_000L, vm.uiState.value.netWorthReport.currentNetWorth)
    }

    @Test
    fun `income vs expenses gives per-month income, expenses and net plus period totals`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val salary = categories.insertCategory(TestDataFactory.createTestCategory(name = "Salary", type = CategoryType.INCOME))
        val food = expense("Food")
        spend(+3_000_00, LocalDate(2026, 5, 1), salary)
        spend(-1_200_00, LocalDate(2026, 5, 20), food)
        spend(-50_00, LocalDate(2026, 6, 2), food)

        val vm = newViewModel(LocalDate(2026, 6, 10))
        vm.setPeriod(ReportPeriod.THREE_MONTHS)
        vm.setReportType(ReportType.INCOME_VS_EXPENSES)
        settle()

        val report = vm.uiState.value.incomeExpenseReport
        val may = report.monthlyTrends.single { it.year == 2026 && it.month == 5 }
        val june = report.monthlyTrends.single { it.year == 2026 && it.month == 6 }
        assertEquals(3_000_00L, may.income)
        assertEquals(1_200_00L, may.expenses)
        assertEquals(1_800_00L, may.net)
        assertEquals(0L, june.income)
        assertEquals(50_00L, june.expenses)
        assertEquals(-50_00L, june.net)
        assertEquals(3_000_00L, report.totalIncome)
        assertEquals(1_250_00L, report.totalExpenses)
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test
    fun `a month shown as a bar covers the whole calendar month`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val salary = categories.insertCategory(TestDataFactory.createTestCategory(name = "Salary", type = CategoryType.INCOME))
        spend(+1_000_00, LocalDate(2026, 11, 2), salary)
        spend(+2_000_00, LocalDate(2026, 11, 20), salary)

        val vm = newViewModel(LocalDate(2026, 12, 6))
        vm.setReportType(ReportType.INCOME_VS_EXPENSES)
        settle()

        val november = vm.uiState.value.incomeExpenseReport.monthlyTrends.single { it.month == 11 }
        assertEquals(3_000_00L, november.income, "a November bar must include all of November")
        assertEquals(3_000_00L, vm.uiState.value.incomeExpenseReport.totalIncome)
    }

    @Test
    fun `one-year income vs expenses starts on the 1st so its first month is whole`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val salary = categories.insertCategory(TestDataFactory.createTestCategory(name = "Salary", type = CategoryType.INCOME))
        spend(+100_00, LocalDate(2025, 11, 30), salary) // before the first month: outside
        spend(+400_00, LocalDate(2025, 12, 1), salary)
        spend(+500_00, LocalDate(2025, 12, 5), salary)

        val vm = newViewModel(LocalDate(2026, 12, 6))
        vm.setPeriod(ReportPeriod.ONE_YEAR)
        vm.setReportType(ReportType.INCOME_VS_EXPENSES)
        settle()

        val report = vm.uiState.value.incomeExpenseReport
        assertEquals(9_00_00L, report.monthlyTrends.single { it.year == 2025 && it.month == 12 }.income)
        assertEquals(9_00_00L, report.totalIncome)
    }

    @Test
    fun `net worth report sums every account and stamps the current month`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val card = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Visa", type = AccountType.CREDIT_CARD))
        spend(+5_000_00, LocalDate(2026, 1, 5), null)
        spend(-1_234_56, LocalDate(2026, 1, 6), null, account = card)

        val vm = newViewModel(LocalDate(2026, 2, 28))
        vm.setReportType(ReportType.NET_WORTH)
        settle()

        val report = vm.uiState.value.netWorthReport
        assertEquals(3_765_44L, report.currentNetWorth)
        assertEquals(2026, report.history.last().year)
        assertEquals(2, report.history.last().month)
        assertEquals(3_765_44L, report.history.last().netWorth)
    }

    @Test
    fun `net worth trend includes earlier month-end balances`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        spend(+1_000_00, LocalDate(2026, 1, 10), null)
        spend(+500_00, LocalDate(2026, 3, 10), null)

        val vm = newViewModel(LocalDate(2026, 3, 15))
        vm.setReportType(ReportType.NET_WORTH)
        settle()

        val january = vm.uiState.value.netWorthReport.history.firstOrNull { it.year == 2026 && it.month == 1 }
        assertEquals(1_000_00L, january?.netWorth)
    }

    @Test
    fun `past month-ends value holdings at that month's portfolio snapshot`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage", type = AccountType.INVESTMENT))
        spend(+1_000_00, LocalDate(2026, 1, 10), null)
        val investments = InvestmentRepositoryImpl(database, dispatcher)
        investments.insertHolding(Holding(accountId = brokerage, symbol = "VTI", name = null, shares = 10.0, costBasis = 2_000_00))
        investments.updatePrice("VTI", 250_00, date = 1L)
        val janSnapshot = PortfolioSnapshot(
            date = LocalDate(2026, 1, 20).atStartOfDayIn(TimeZone.currentSystemDefault()).toEpochMilliseconds(),
            totalValue = 1_800_00, totalCostBasis = 2_000_00, totalGainLoss = -200_00
        )
        val performance = object : PerformanceRepository by PerformanceRepositoryImpl(database, investments, NoQuotes()) {
            override fun getPortfolioSnapshots(startDate: Long, endDate: Long): Flow<List<PortfolioSnapshot>> =
                flowOf(listOf(janSnapshot).filter { it.date in startDate..endDate })
        }

        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, performance, today = { LocalDate(2026, 3, 15) })
            .also { viewModel = it }
        vm.setReportType(ReportType.NET_WORTH)
        settle()

        val history = vm.uiState.value.netWorthReport.history
        assertEquals(listOf(1, 2, 3), history.map { it.month }, "no empty months before the first transaction")
        assertEquals(listOf(2_800_00L, 2_800_00L, 3_500_00L), history.map { it.netWorth })
    }

    @Test
    fun `without snapshots past month-ends hold the holdings at today's value`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage", type = AccountType.INVESTMENT))
        spend(+1_000_00, LocalDate(2025, 11, 10), null)
        spend(-200_00, LocalDate(2026, 2, 1), null)
        val investments = InvestmentRepositoryImpl(database, dispatcher)
        investments.insertHolding(Holding(accountId = brokerage, symbol = "VTI", name = null, shares = 10.0, costBasis = 2_000_00))
        investments.updatePrice("VTI", 250_00, date = 1L)

        val vm = ReportsViewModel(transactions, accounts, categories, tags, investments, today = { LocalDate(2026, 3, 15) })
            .also { viewModel = it }
        vm.setReportType(ReportType.NET_WORTH)
        settle()

        val history = vm.uiState.value.netWorthReport.history
        assertEquals(listOf(11 to 3_500_00L, 12 to 3_500_00L, 1 to 3_500_00L, 2 to 3_300_00L, 3 to 3_300_00L), history.map { it.month to it.netWorth })
    }

    private class NoQuotes : QuoteRepository {
        override suspend fun refreshAllPrices(): Map<String, Result<StockQuote>> = emptyMap()
        override suspend fun refreshPrice(symbol: String): Result<StockQuote> = Result.failure(UnsupportedOperationException())
        override suspend fun fetchPriceHistory(symbol: String, days: Int): Result<List<HistoricalPrice>> =
            Result.failure(UnsupportedOperationException())
        override suspend fun getLastRefreshTime(): Long? = null
        override suspend fun setLastRefreshTime(timestamp: Long) {}
    }

    @Test
    fun `switching report type clears the drill-down selection`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = expense("Food")
        spend(-10_00, LocalDate(2026, 6, 1), food)
        val vm = newViewModel(LocalDate(2026, 6, 10))
        settle()
        vm.selectSpendingCategory(food)
        assertEquals(food, vm.uiState.value.selectedSpendingCategoryId)

        vm.setReportType(ReportType.INCOME_VS_EXPENSES)

        assertNull(vm.uiState.value.selectedSpendingCategoryId)
        assertEquals(ReportType.INCOME_VS_EXPENSES, vm.uiState.value.selectedType)
    }

    @Test
    fun `clearSpendingSelection deselects the slice`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = expense("Food")
        spend(-10_00, LocalDate(2026, 6, 1), food)
        val vm = newViewModel(LocalDate(2026, 6, 10))
        settle()
        vm.selectSpendingCategory(food)

        vm.clearSpendingSelection()

        assertNull(vm.uiState.value.selectedSpendingCategoryId)
    }

    @Test
    fun `deleting a transaction removes it from the report`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = expense("Food")
        val gone = spend(-40_00, LocalDate(2026, 6, 1), food)
        spend(-2_50, LocalDate(2026, 6, 2), food)
        val vm = newViewModel(LocalDate(2026, 6, 10))
        settle()
        assertEquals(42_50L, vm.uiState.value.spendingReport.totalSpent)

        vm.deleteTransaction(gone)
        settle()

        assertNull(transactions.getTransactionById(gone))
        assertEquals(2_50L, vm.uiState.value.spendingReport.totalSpent)
        assertEquals(1, vm.uiState.value.spendingReport.detailLinesByCategory.getValue(food).size)
    }

    @Test
    fun `editing into splits saves the lines, tags and blank memo and re-buckets the report`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = expense("Food")
        val home = expense("Home")
        val txnId = spend(-100_00, LocalDate(2026, 6, 1), food)
        val tagId = tags.insertTag(Tag(name = "Vacation"))
        val vm = newViewModel(LocalDate(2026, 6, 10))
        settle()
        val original = transactions.getTransactionById(txnId)!!

        vm.editTransaction(
            txn = original,
            categoryId = food,
            memo = "   ",
            date = LocalDate(2026, 6, 3),
            isCleared = true,
            tagIds = listOf(tagId),
            // transactionId 999 is wrong on purpose: the VM must re-point lines at the edited row.
            splits = listOf(
                SplitItem(transactionId = 999, categoryId = food, amount = -70_00),
                SplitItem(transactionId = 999, categoryId = home, amount = -30_00)
            )
        )
        settle()

        val saved = transactions.getTransactionById(txnId)!!
        assertNull(saved.memo, "a blank memo is stored as no memo")
        assertEquals(LocalDate(2026, 6, 3), saved.date)
        assertTrue(saved.isCleared)
        assertEquals(listOf(tagId), vm.getTagsForTransaction(txnId))
        val savedSplits = tags.getSplitsForTransaction(txnId)
        assertEquals(setOf(food to -70_00L, home to -30_00L), savedSplits.map { it.categoryId to it.amount }.toSet())
        assertTrue(savedSplits.all { it.transactionId == txnId })
        val byName = vm.uiState.value.spendingReport.categorySpending.associate { it.categoryName to it.amount }
        assertEquals(mapOf("Food" to 70_00L, "Home" to 30_00L), byName)
    }

    @Test
    fun `editing without splits leaves existing split lines untouched`() = runTest(dispatcher, timeout = 10.seconds) {
        checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val food = expense("Food")
        val home = expense("Home")
        val txnId = spend(-100_00, LocalDate(2026, 6, 1), food)
        tags.setSplitsForTransaction(
            txnId,
            listOf(
                SplitItem(transactionId = txnId, categoryId = food, amount = -60_00),
                SplitItem(transactionId = txnId, categoryId = home, amount = -40_00)
            )
        )
        val vm = newViewModel(LocalDate(2026, 6, 10))
        settle()

        vm.editTransaction(transactions.getTransactionById(txnId)!!, food, "memo", LocalDate(2026, 6, 1), false, emptyList(), splits = null)
        settle()

        assertEquals(2, tags.getSplitsForTransaction(txnId).size)
        assertEquals("memo", transactions.getTransactionById(txnId)!!.memo)
    }

    private class FailingRepository(real: TransactionRepository) : TransactionRepository by real {
        override fun getTransactionsWithDetailsByDateRange(startDate: LocalDate, endDate: LocalDate): Flow<List<TransactionWithDetails>> =
            flow { throw IllegalStateException("disk unplugged") }
    }

    @Test
    fun `a failed load stops the spinner and reports the error`() = runTest(dispatcher, timeout = 10.seconds) {
        newViewModel(LocalDate(2026, 6, 10), FailingRepository(transactions))
        settle()

        assertFalse(viewModel!!.uiState.value.isLoading)
        assertTrue(
            crashEntries.any { "Couldn't load the report. disk unplugged" in it },
            "expected the load failure to be reported, got $crashEntries"
        )
    }
}
