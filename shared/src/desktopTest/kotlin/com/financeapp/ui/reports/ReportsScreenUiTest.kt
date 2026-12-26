package com.financeapp.ui.reports

import com.financeapp.ui.UI_WAIT_MS
import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import com.financeapp.ui.components.charts.GROUPED_BAR_PLOT_TAG
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.ui.categories.CategoriesViewModel
import com.financeapp.ui.tags.TagsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ReportsScreen driven by the real view model over an in-memory H2 database. */
class ReportsScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private val viewModels = mutableListOf<ReportsViewModel>()
    private var checking = 0L
    private val today = LocalDate(2026, 6, 10)

    // Desktop tests have no Swing Main dispatcher. An unconfined test dispatcher for Main and the
    // repositories makes every load finish synchronously, so the screen never races the view model.
    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        tags = TagRepositoryImpl(database, dispatcher)
        // EditTransactionDialog (opened from the drill-down) injects these.
        startKoin {
            modules(module {
                single { CategoriesViewModel(categories) }
                single { TagsViewModel(tags) }
                single<TransactionRepository> { transactions }
                factory {
                    com.financeapp.ui.transactions.AttachmentsViewModel(
                        com.financeapp.data.repository.AttachmentRepositoryImpl(database, dispatcher),
                        chooseFile = { null }, chooseSavePath = { null }, ioDispatcher = dispatcher
                    )
                }
            })
        }
        checking = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking")) }
    }

    @After
    fun teardown() {
        viewModels.forEach { it.cleanup() }
        stopKoin()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun category(name: String, type: CategoryType = CategoryType.EXPENSE) =
        runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = name, type = type)) }

    private fun txn(amount: Long, day: Int, categoryId: Long?, month: Int = 6, memo: String? = null, payee: String? = null) = runBlocking {
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = checking, amount = amount, categoryId = categoryId, date = LocalDate(2026, month, day),
                memo = memo, importedName = payee
            )
        )
    }

    private fun show(onBack: () -> Unit = {}): ReportsViewModel {
        val vm = ReportsViewModel(transactions, accounts, categories, tags, today = { today }).also { viewModels += it }
        compose.setContent { MaterialTheme { ReportsScreen(viewModel = vm, onBack = onBack) } }
        return vm
    }

    private fun waitForText(text: String, substring: Boolean = false) {
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun clickableRow(text: String): SemanticsNodeInteraction =
        compose.onAllNodes(hasText(text) and hasClickAction(), useUnmergedTree = false)[0]

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text, substring = true))
    }

    @Test
    fun `spending rows show each category's amount and share, with the period total`() {
        val rent = category("Rent")
        val food = category("Food")
        txn(-50_00, 1, rent)
        txn(-25_00, 2, food)
        show()
        waitForText("Total:", substring = true)

        compose.onNodeWithText("Total: $75.00").assertExists()
        compose.onNodeWithText("$50.00").assertExists()
        compose.onNodeWithText("66%").assertExists()
        compose.onNodeWithText("33%").assertExists()
    }

    @Test
    fun `report amounts use thousands separators like the rest of the app`() {
        txn(-1_234_56, 1, category("Rent"))
        show()
        waitForText("Total:", substring = true)
        compose.onNodeWithText("Total: $1,234.56").assertExists()
    }

    @Test
    fun `an empty period says there is nothing to show`() {
        show()
        waitForText("No spending data for this period")
    }

    @Test
    fun `clicking a category opens its drill-down, and clearing closes it`() {
        val food = category("Food")
        txn(-20_00, 3, food, memo = "weekly shop", payee = "MARKET 42")
        txn(-5_00, 4, food)
        show()
        waitForText("Total:", substring = true)

        clickableRow("Food").performClick()
        waitForText("$25.00 · 2 transactions")
        compose.onNodeWithText("MARKET 42").assertExists()
        compose.onNodeWithText("6/3/2026 · Checking").assertExists()
        compose.onNodeWithText("weekly shop").assertExists()

        compose.onNodeWithContentDescription("Clear selection").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("$25.00 · 2 transactions").assertDoesNotExist()
    }

    @Test
    fun `a split line names its subcategory share of the whole purchase`() {
        val food = category("Food")
        val home = category("Home")
        val id = txn(-100_00, 5, food, payee = "BIG BOX")
        runBlocking {
            tags.setSplitsForTransaction(id, listOf(
                SplitItem(transactionId = id, categoryId = food, amount = -70_00),
                SplitItem(transactionId = id, categoryId = home, amount = -30_00)
            ))
        }
        show()
        waitForText("Total:", substring = true)

        clickableRow("Home").performClick()
        waitForText("of $100.00 split")
        compose.onNodeWithText("$30.00 · 1 transaction").assertExists()
    }

    @Test
    fun `more than ten categories collapse behind a show-all button`() {
        (1..11).forEach { i -> txn(-(100L + i), 1, category("Cat$i")) }
        show()
        waitForText("Total:", substring = true)

        scrollTo("Show all 11 categories")
        compose.onNodeWithText("Cat1").assertDoesNotExist() // the smallest, ranked 11th
        compose.onNodeWithText("Show all 11 categories").performClick()
        scrollTo("Show top 10")
        scrollTo("Cat1")
        compose.onAllNodes(hasText("Cat1") and hasClickAction()).fetchSemanticsNodes().let { assertEquals(1, it.size) }
    }

    @Test
    fun `the period chips change the window`() {
        val food = category("Food")
        txn(-9_00, 1, food, month = 1) // outside 1 month, inside 1 year
        val vm = show()
        waitForText("No spending data for this period")

        compose.onNodeWithText("1 Year").performClick()
        waitForText("Total: $9.00")
        assertEquals(com.financeapp.domain.model.ReportPeriod.ONE_YEAR, vm.uiState.value.selectedPeriod)
    }

    @Test
    fun `the last year chip reports the previous calendar year`() {
        val food = category("Food")
        txn(-9_00, 1, food, month = 1) // this year: outside
        runBlocking {
            transactions.insertTransaction(
                TestDataFactory.createTestTransaction(accountId = checking, amount = -42_00, categoryId = food, date = LocalDate(2025, 12, 31))
            )
        }
        val vm = show()
        waitForText("No spending data for this period")

        compose.onNodeWithText("Last Year").performScrollTo().performClick()
        waitForText("Total: $42.00")
        assertEquals(com.financeapp.domain.model.ReportPeriod.LAST_YEAR, vm.uiState.value.selectedPeriod)
    }

    @Test
    fun `the custom chip shows from and to dates that set the window`() {
        val food = category("Food")
        txn(-1_00, 10, food, month = 1) // before the picked start
        txn(-20_00, 20, food, month = 1)
        val vm = show()
        waitForText("No spending data for this period")

        compose.onNodeWithText("Custom").performScrollTo().performClick()
        compose.onNodeWithText("January 1, 2026").assertExists() // From: this year to date
        compose.onNodeWithText("June 10, 2026").assertExists() // To: today
        waitForText("Total: $21.00")

        compose.onAllNodesWithContentDescription("Select date")[0].performClick()
        compose.onNodeWithText("January 2026").assertExists()
        compose.onNodeWithText("15").performClick()
        compose.onNodeWithText("OK").performClick()

        waitForText("Total: $20.00")
        compose.onNodeWithText("January 15, 2026").assertExists()
        assertEquals(
            com.financeapp.domain.model.ReportDateRange(LocalDate(2026, 1, 15), today),
            vm.uiState.value.customRange
        )
    }

    @Test
    fun `income vs expenses shows totals, a negative net and each month with its year`() {
        val salary = category("Salary", CategoryType.INCOME)
        val food = category("Food")
        txn(+100_00, 1, salary)
        txn(-150_00, 2, food)
        show()
        compose.onNodeWithText("Income vs Expenses").performClick()
        waitForText("Total Income:")

        compose.onNodeWithText("Net:").assertExists()
        compose.onNodeWithText("$100.00").assertExists()
        compose.onNodeWithText("$150.00").assertExists()
        compose.onNodeWithText("-$50.00").assertExists()
        scrollTo("Jun 2026")
        compose.onNodeWithText("Jun 2026").assertExists()
    }

    @Test
    fun `clicking a month in income vs expenses lists its income and expense lines`() {
        val salary = category("Salary", CategoryType.INCOME)
        val food = category("Food")
        txn(+2_000_00, 15, salary, month = 5, payee = "ACME PAYROLL")
        txn(-30_00, 20, food, month = 5, payee = "CORNER SHOP")
        txn(-99_00, 1, food, payee = "JUNE STORE")
        show()
        compose.onNodeWithText("Income vs Expenses").performClick()
        waitForText("Total Income:")

        scrollTo("May 2026")
        clickableRow("May 2026").performClick()
        scrollTo("ACME PAYROLL")
        compose.onNodeWithText("5/15/2026 · Checking · Salary").assertExists()
        scrollTo("CORNER SHOP")
        compose.onNodeWithText("5/20/2026 · Checking · Food").assertExists()
        compose.onNodeWithText("JUNE STORE").assertDoesNotExist()

        clickableRow("CORNER SHOP").performClick()
        waitForText("Edit Transaction")
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        scrollTo("May 2026")
        clickableRow("May 2026").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("CORNER SHOP").assertDoesNotExist()
    }

    // TODO 2.7: a bar in the chart opens the same drill-down as its month row.
    @Test
    fun `clicking a month's bars in the chart lists its income and expense lines`() {
        val salary = category("Salary", CategoryType.INCOME)
        val food = category("Food")
        txn(+2_000_00, 15, salary, month = 5, payee = "ACME PAYROLL")
        txn(-30_00, 20, food, month = 5, payee = "CORNER SHOP")
        txn(-99_00, 1, food, payee = "JUNE STORE")
        show()
        compose.onNodeWithText("Income vs Expenses").performClick()
        waitForText("Total Income:")

        // Two months (May, June): May is the first of the chart's width / 3 columns.
        val plot = compose.onNodeWithTag(GROUPED_BAR_PLOT_TAG)
        plot.performTouchInput { click(Offset(width / 6f, height - 5f)) }
        compose.waitForIdle()
        waitForText("ACME PAYROLL")
        compose.onNodeWithText("5/15/2026 · Checking · Salary").assertIsDisplayed()
        compose.onNodeWithText("JUNE STORE").assertDoesNotExist()

        // Tapping the same month again closes it, as clicking its row does.
        scrollTo("Monthly Breakdown")
        compose.onNodeWithTag(GROUPED_BAR_PLOT_TAG).performTouchInput { click(Offset(width / 6f, height - 5f)) }
        compose.waitForIdle()
        compose.onNodeWithText("ACME PAYROLL").assertDoesNotExist()
    }

    @Test
    fun `income vs expenses with no transactions says so`() {
        show()
        compose.onNodeWithText("Income vs Expenses").performClick()
        waitForText("No transaction data for this period")
    }

    @Test
    fun `net worth tab shows the current net worth with its sign`() {
        txn(-12_34, 1, null)
        show()
        compose.onNodeWithText("Net Worth Trend").performClick()
        waitForText("Current Net Worth")
        compose.onNodeWithText("-$12.34").assertExists()
    }

    @Test
    fun `back calls the navigation callback`() {
        var back = 0
        show(onBack = { back++ })
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, back)
    }

    @Test
    fun `deleting from the drill-down edit dialog removes the transaction`() {
        val food = category("Food")
        val id = txn(-20_00, 3, food, payee = "CAFE")
        show()
        waitForText("Total:", substring = true)
        clickableRow("Food").performClick()
        waitForText("CAFE")

        clickableRow("CAFE").performClick()
        waitForText("Edit Transaction")
        compose.onNodeWithText("Delete Transaction").performClick()
        waitForText("Delete")
        compose.onAllNodes(hasText("Delete") and hasClickAction()).fetchSemanticsNodes().size.let { check(it >= 1) }
        compose.onAllNodes(hasText("Delete") and hasClickAction())[0].performClick()

        waitForText("No spending data for this period")
        assertNull(runBlocking { transactions.getTransactionById(id) })
    }

    @Test
    fun `the tax summary lists tax-flagged categories and exports them as CSV`() {
        val charity = runBlocking {
            categories.insertCategory(com.financeapp.domain.model.Category(name = "Charity", type = CategoryType.EXPENSE, isTaxRelated = true))
        }
        val salary = runBlocking {
            categories.insertCategory(com.financeapp.domain.model.Category(name = "Wages", type = CategoryType.INCOME, isTaxRelated = true))
        }
        val food = category("Food")
        txn(-40_00, 1, charity)
        txn(-15_00, 2, charity)
        txn(+2_000_00, 3, salary)
        txn(-99_00, 4, food)
        var saved: Pair<String, String>? = null
        val vm = ReportsViewModel(transactions, accounts, categories, tags, today = { today }).also { viewModels += it }
        compose.setContent {
            MaterialTheme {
                ReportsScreen(viewModel = vm, onBack = {}, onSaveFile = { content, name ->
                    saved = content to name
                    com.financeapp.SaveOutcome.SAVED
                })
            }
        }

        compose.onNodeWithText("Tax Summary").performClick()
        waitForText("Tax-related income")
        compose.onNodeWithText("Charity").assertExists()
        compose.onNodeWithText("Wages").assertExists()
        compose.onNodeWithText("Food").assertDoesNotExist()
        kotlin.test.assertTrue(compose.onAllNodesWithText("$55.00").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("2 transactions").assertExists()

        compose.onNodeWithText("Export CSV").performClick()
        waitForText("Saved tax-summary-", substring = true)
        assertEquals("tax-summary-2026-05-10-to-2026-06-10.csv", saved?.second)
        kotlin.test.assertTrue(saved!!.first.contains("Charity,Expense,2026-06-01,Checking"))
    }

    @Test
    fun `the spending and income vs expenses reports export as CSV`() {
        val food = category("Food")
        txn(-20_00, 1, food, payee = "CAFE")
        val saved = mutableListOf<Pair<String, String>>()
        val vm = ReportsViewModel(transactions, accounts, categories, tags, today = { today }).also { viewModels += it }
        compose.setContent {
            MaterialTheme {
                ReportsScreen(viewModel = vm, onBack = {}, onSaveFile = { content, name ->
                    saved += content to name
                    com.financeapp.SaveOutcome.SAVED
                })
            }
        }

        waitForText("Total:", substring = true)
        compose.onNodeWithText("Export CSV").performClick()
        waitForText("Saved spending-2026-05-10-to-2026-06-10.csv")
        kotlin.test.assertTrue(saved.single().first.contains("Food,,") && saved.single().first.contains("CAFE"))

        compose.onNodeWithText("Income vs Expenses").performClick()
        waitForText("Export CSV")
        compose.onNodeWithText("Saved spending-", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Export CSV").performClick()
        waitForText("Saved income-vs-expenses-", substring = true)
        assertEquals("income-vs-expenses-2026-05-01-to-2026-06-10.csv", saved.last().second)
    }

    @Test
    fun `an empty report offers no export`() {
        show()
        waitForText("No spending data for this period")
        compose.onNodeWithText("Export CSV").assertDoesNotExist()
    }

    @Test
    fun `the tax summary explains how to flag categories when none are`() {
        txn(-10_00, 1, category("Food"))
        show()
        compose.onNodeWithText("Tax Summary").performClick()
        waitForText("No tax-related transactions", substring = true)
    }

    @Test
    fun `year over year compares the period with the same dates a year earlier and exports it`() {
        val food = category("Food")
        txn(-50_00, 1, food)
        runBlocking {
            transactions.insertTransaction(
                TestDataFactory.createTestTransaction(accountId = checking, amount = -40_00, categoryId = food, date = LocalDate(2025, 6, 1))
            )
        }
        val saved = mutableListOf<Pair<String, String>>()
        val vm = ReportsViewModel(transactions, accounts, categories, tags, today = { today }).also { viewModels += it }
        compose.setContent {
            MaterialTheme {
                ReportsScreen(viewModel = vm, onBack = {}, onSaveFile = { content, name ->
                    saved += content to name
                    com.financeapp.SaveOutcome.SAVED
                })
            }
        }

        compose.onNodeWithText("Year over Year").performClick()
        waitForText("2026-05-10 to 2026-06-10 vs 2025-05-10 to 2025-06-10")
        compose.onNodeWithText("Food").assertExists()
        kotlin.test.assertTrue(compose.onAllNodesWithText("+$10.00").fetchSemanticsNodes().isNotEmpty())
        kotlin.test.assertTrue(compose.onAllNodesWithText("+25%").fetchSemanticsNodes().isNotEmpty())

        compose.onNodeWithText("Export CSV").performClick()
        waitForText("Saved year-over-year-", substring = true)
        assertEquals("year-over-year-2026-05-10-to-2026-06-10.csv", saved.single().second)
        kotlin.test.assertTrue(saved.single().first.contains("Expense,Food,50.00,40.00,10.00,25.0"))

        compose.onNodeWithText("All Time").performClick()
        waitForText("Pick a period to compare", substring = true)
        compose.onNodeWithText("Export CSV").assertDoesNotExist()
    }

    @Test
    fun `compare categories shows picked categories month by month and exports them`() {
        val food = category("Food")
        val dining = category("Dining")
        category("Rent")
        txn(-20_00, 1, food)
        txn(-12_00, 15, food, month = 5)
        txn(-5_00, 2, dining)
        val saved = mutableListOf<Pair<String, String>>()
        val vm = ReportsViewModel(transactions, accounts, categories, tags, today = { today }).also { viewModels += it }
        compose.setContent {
            MaterialTheme {
                ReportsScreen(viewModel = vm, onBack = {}, onSaveFile = { content, name ->
                    saved += content to name
                    com.financeapp.SaveOutcome.SAVED
                })
            }
        }

        compose.onNodeWithText("Compare Categories").performClick()
        waitForText("Pick categories to compare", substring = true)
        compose.onNodeWithText("Export CSV").assertDoesNotExist()

        compose.onNodeWithText("Add category").performClick()
        waitForText("Rent")
        compose.onNodeWithText("Food").performClick()
        compose.onNodeWithText("Add category").performClick()
        waitForText("Dining")
        compose.onNodeWithText("Dining").performClick()

        // Totals (May 12 + Jun 20 for Food), then each month newest first with both categories.
        waitForText("$32.00")
        kotlin.test.assertTrue(compose.onAllNodesWithText("$5.00").fetchSemanticsNodes().isNotEmpty())
        scrollTo("Jun 2026")
        compose.onNodeWithText("Jun 2026").assertExists()
        scrollTo("May 2026")
        compose.onNodeWithText("May 2026").assertExists()
        compose.onNodeWithText("$12.00").assertExists()

        compose.onNodeWithText("Export CSV").performClick()
        waitForText("Saved category-comparison-", substring = true)
        assertEquals("category-comparison-2026-05-01-to-2026-06-10.csv", saved.single().second)
        kotlin.test.assertTrue(saved.single().first.contains("2026-06,20.00,5.00"))

        compose.onNodeWithContentDescription("Remove Dining").performClick()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithContentDescription("Remove Dining").fetchSemanticsNodes().isEmpty() }
        scrollTo("$32.00")
        compose.onNodeWithText("$32.00").assertExists()
        compose.onAllNodesWithText("$5.00").assertCountEquals(0)
    }

    @Test
    fun `a category with more refunds than purchases is listed as a credit`() {
        txn(-50_00, 1, category("Food"))
        val travel = category("Travel")
        txn(20_00, 2, travel, payee = "AIRLINE REFUND")
        show()
        waitForText("Total:", substring = true)
        compose.onNodeWithText("Total: $30.00").assertExists()
        scrollTo("Travel")
        compose.onNodeWithText("-$20.00").assertExists()

        clickableRow("Travel").performClick()
        waitForText("-$20.00 · 1 transaction")
        scrollTo("AIRLINE REFUND")
        compose.onNode(hasText("AIRLINE REFUND") and hasText("-$20.00") and hasClickAction()).assertExists()
    }

    @Test
    fun `only refunds in a period still shows the report`() {
        txn(20_00, 2, category("Travel"))
        show()
        waitForText("Total: -$20.00")
    }

    @Test
    fun `opening the screen again reloads the report`() {
        txn(-12_34, 1, null)
        val vm = ReportsViewModel(transactions, accounts, categories, tags, today = { today }).also { viewModels += it }
        vm.setReportType(com.financeapp.domain.model.ReportType.NET_WORTH)
        // Closing an account isn't a transaction change, so nothing told the view model.
        runBlocking { accounts.updateAccount(accounts.getAccountById(checking)!!.copy(isActive = false)) }

        compose.setContent { MaterialTheme { ReportsScreen(viewModel = vm, onBack = {}) } }
        waitForText("Current Net Worth")
        compose.onNodeWithText("-$12.34").assertDoesNotExist()
    }

    @Test
    fun `the compare categories average leaves out the current, unfinished month`() {
        val food = category("Food")
        txn(-600_00, 15, food, month = 4)
        txn(-600_00, 15, food, month = 5)
        val vm = show()
        vm.setPeriod(com.financeapp.domain.model.ReportPeriod.CUSTOM)
        vm.setCustomRange(LocalDate(2026, 4, 1), today)
        vm.setReportType(com.financeapp.domain.model.ReportType.CATEGORY_COMPARISON)
        vm.addComparisonCategory(food)
        waitForText("avg $600.00/mo")
    }
}
