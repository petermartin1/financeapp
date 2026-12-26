package com.financeapp.ui.dashboard

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.repository.PreferencesRepository
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.ui.components.textColor
import com.financeapp.ui.theme.FinanceAppTheme
import com.financeapp.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import androidx.compose.ui.graphics.Color
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock

/** DashboardScreen driven by the real view model over an in-memory H2 database. */
class DashboardScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var budgets: BudgetRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private val viewModels = mutableListOf<DashboardViewModel>()
    // getSpendingByCategory and the budget month follow the real clock, so data is dated today.
    private val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

    private class Prefs : PreferencesRepository {
        override suspend fun getThemeMode(): String? = null
        override suspend fun setThemeMode(mode: String) = Unit
        override suspend fun getDashboardConfig(): String? = null
        override suspend fun setDashboardConfig(config: String) = Unit
        override suspend fun isSubscriptionInitialScanDone() = false
        override suspend fun markSubscriptionInitialScanDone() = Unit
        override suspend fun isOnboardingDone() = true
        override suspend fun markOnboardingDone() = Unit
    }

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        budgets = BudgetRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
    }

    @After
    fun teardown() {
        viewModels.forEach { it.cleanup() }
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun account(name: String, type: AccountType = AccountType.CHECKING) =
        runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = name, type = type)) }

    private fun txn(accountId: Long, amount: Long, categoryId: Long? = null, payeeId: Long? = null, date: LocalDate = today) =
        runBlocking { transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, amount = amount, categoryId = categoryId, payeeId = payeeId, date = date)) }

    private fun expense(name: String, parentId: Long? = null) =
        runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = name, type = CategoryType.EXPENSE, parentId = parentId)) }

    private val goalRepo = com.financeapp.test.FakeGoalRepository()
    private val subscriptionRepo = com.financeapp.test.FakeSubscriptionRepository()

    private fun show(onAccountClick: (Long) -> Unit = {}, customize: Boolean = false): DashboardViewModel {
        val vm = DashboardViewModel(
            accounts, transactions, Prefs(), budgets,
            goalRepository = goalRepo, subscriptionRepository = subscriptionRepo
        ).also { viewModels += it }
        compose.setContent {
            FinanceAppTheme(ThemeMode.LIGHT) {
                DashboardScreen(viewModel = vm, onAccountClick = onAccountClick, onCustomize = {})
                if (customize) DashboardCustomizeDialog(viewModel = vm, onDismiss = { dismissed++ })
            }
        }
        compose.waitForIdle()
        return vm
    }

    private var dismissed = 0

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text, substring = true))
    }

    @Test
    fun `net worth settles on the exact total of all accounts`() {
        val checking = account("Checking")
        val card = account("Visa", AccountType.CREDIT_CARD)
        txn(checking, 1_234_600_00)
        txn(card, -32_11)
        show()
        compose.onNodeWithText("Net Worth").assertExists()
        compose.onNodeWithText("$1,234,567.89").assertExists()
    }

    @Test
    fun `the net worth card draws a trend sparkline once there is a past month-end`() {
        val checking = account("Checking")
        txn(checking, 1_000_00, date = today.minus(1, DateTimeUnit.MONTH))
        txn(checking, -100_00)
        val vm = show()
        compose.onNodeWithContentDescription("Net worth trend").assertExists()
        assertEquals(2, vm.uiState.value.netWorthHistory.size)
    }

    @Test
    fun `with no history yet the net worth card shows no sparkline`() {
        val checking = account("Checking")
        txn(checking, 100_00)
        show()
        compose.onNodeWithText("Net Worth").assertExists()
        compose.onNodeWithContentDescription("Net worth trend").assertDoesNotExist()
    }

    @Test
    fun `a negative account balance shows a minus sign in the error color`() {
        val card = account("Visa", AccountType.CREDIT_CARD)
        txn(card, -250_00)
        show()
        // Net worth, the account row and the recent transaction all read -$250.00, all in red.
        val nodes = compose.onAllNodesWithText("-$250.00", useUnmergedTree = true)
        assertEquals(3, nodes.fetchSemanticsNodes().size)
        (0 until 3).forEach { assertEquals(Color(0xFFD32F2F), nodes[it].textColor()) }
    }

    @Test
    fun `clicking an account row opens that account, and extra accounts are summarized`() {
        val ids = (1..7).map { account("Acct $it") }
        val clicked = mutableListOf<Long>()
        show(onAccountClick = { clicked += it })

        compose.onAllNodes(hasText("Acct 2") and hasClickAction())[0].performClick()
        assertEquals(listOf(ids[1]), clicked)
        compose.onNodeWithText("+2 more").assertExists()
    }

    @Test
    fun `recent transactions name unknown payees, missing categories and splits`() {
        val checking = account("Checking")
        val food = expense("Food")
        val payee = runBlocking { PayeeRepositoryImpl(database, dispatcher).insertPayee(Payee(name = "Grocer")) }
        txn(checking, -10_00, categoryId = food, payeeId = payee)
        txn(checking, -20_00)
        val split = txn(checking, -30_00, categoryId = food)
        runBlocking {
            TagRepositoryImpl(database, dispatcher).setSplitsForTransaction(split, listOf(
                SplitItem(transactionId = split, categoryId = food, amount = -15_00),
                SplitItem(transactionId = split, categoryId = null, amount = -15_00)
            ))
        }
        show()
        scrollTo("Recent Transactions")
        compose.onNodeWithText("Grocer").assertExists()
        compose.onNodeWithText("Uncategorized").assertExists()
        compose.onNodeWithText("Split").assertExists()
        // No payee: the memo stands in, as in the register.
        assertEquals(2, compose.onAllNodesWithText("Test transaction").fetchSemanticsNodes().size)
        compose.onNodeWithText("Unknown").assertDoesNotExist()
    }

    @Test
    fun `empty widgets say there is nothing yet`() {
        show()
        scrollTo("No recent transactions")
        scrollTo("No budget set")
        scrollTo("No spending this month")
    }

    // TODO 4.6: annual budgets on the budget tile
    @Test
    fun `budget widget shows this year's annual budgets year to date with the even pace`() {
        val checking = account("Checking")
        val gifts = expense("Gifts")
        runBlocking { budgets.insertOrUpdateAnnualBudget(com.financeapp.domain.model.AnnualBudget(categoryId = gifts, year = today.year, amount = 1_000_00)) }
        txn(checking, -50_00, categoryId = gifts)
        show()
        scrollTo("Annual budgets")
        compose.onNodeWithText("Annual budgets: $50.00 of $1,000.00 this year").assertExists()
        val pace = com.financeapp.domain.model.annualBudgetPaceToDate(1_000_00, today.year, today.monthNumber, today)
        compose.onNodeWithText("Even pace by today: ${com.financeapp.ui.components.formatCurrency(pace)}").assertExists()
        compose.onNodeWithText("No budget set").assertDoesNotExist()
    }

    @Test
    fun `budget widget shows spent of budgeted for this month`() {
        val checking = account("Checking")
        val food = expense("Food")
        runBlocking { budgets.insertOrUpdateBudget(Budget(0, food, 200_00, today.year, today.monthNumber)) }
        txn(checking, -50_00, categoryId = food)
        show()
        scrollTo("Monthly Budget")
        compose.onNodeWithText("$50.00 of $200.00").assertExists()
    }

    @Test
    fun `budget widget amounts use thousands separators`() {
        val checking = account("Checking")
        val food = expense("Food")
        runBlocking { budgets.insertOrUpdateBudget(Budget(0, food, 2_000_00, today.year, today.monthNumber)) }
        txn(checking, -1_234_56, categoryId = food)
        show()
        scrollTo("Monthly Budget")
        compose.onNodeWithText("$1,234.56 of $2,000.00").assertExists()
    }

    @Test
    fun `spending widget lists the five biggest categories this month`() {
        val checking = account("Checking")
        listOf("A" to 10_00L, "B" to 60_00L, "C" to 30_00L, "D" to 50_00L, "E" to 40_00L, "F" to 20_00L).forEach { (name, cents) ->
            txn(checking, -cents, categoryId = expense("Cat $name"))
        }
        show()
        scrollTo("Spending This Month")
        scrollTo("$60.00")
        // Spending rows show unsigned amounts (recent transactions show "-$..."), so exact matches
        // pick out the widget: the five largest are listed and the sixth ($10.00) is not.
        listOf("$60.00", "$50.00", "$40.00", "$30.00", "$20.00").forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithText("$10.00").assertDoesNotExist()
    }

    @Test
    fun `same-named categories under different parents are not merged`() {
        val checking = account("Checking")
        val auto = expense("Auto")
        val home = expense("Home")
        txn(checking, -100_00, categoryId = expense("Insurance", parentId = auto))
        txn(checking, -250_00, categoryId = expense("Insurance", parentId = home))
        show()
        scrollTo("Spending This Month")
        scrollTo("Insurance")
        compose.onNodeWithText("$100.00").assertExists()
        compose.onNodeWithText("$250.00").assertExists()
    }

    @Test
    fun `unchecking a widget in the customize dialog hides it, and reset brings it back`() {
        show(customize = true)
        compose.onNodeWithText("Customize Dashboard").assertExists()
        // The dashboard's Net Worth label and the dialog's checkbox label share the text.
        assertEquals(2, compose.onAllNodesWithText("Net Worth").fetchSemanticsNodes().size)

        compose.onAllNodes(androidx.compose.ui.test.isToggleable())[0].performClick()
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithText("Net Worth").fetchSemanticsNodes().size)

        compose.onNodeWithText("Reset").performClick()
        compose.waitForIdle()
        assertEquals(2, compose.onAllNodesWithText("Net Worth").fetchSemanticsNodes().size)

        compose.onNodeWithText("Done").performClick()
        assertEquals(1, dismissed)
    }

    @Test
    fun `the goals tile shows each goal's progress and how many more there are`() {
        goalRepo.flow.value = listOf(
            com.financeapp.test.testGoal(1, 40), com.financeapp.test.testGoal(2, 100),
            com.financeapp.test.testGoal(3, 5), com.financeapp.test.testGoal(4, 75), com.financeapp.test.testGoal(5, 60)
        )
        show()
        scrollTo("Savings Goals")
        scrollTo("Goal 1")
        compose.onNodeWithText("40%").assertExists()
        compose.onNodeWithText("$400.00 of $1,000.00").assertExists()
        compose.onNodeWithContentDescription("Goal 1 progress").assertExists()
        // Unfinished goals come first, so the completed one is beyond the three shown.
        compose.onNodeWithText("Goal 2").assertDoesNotExist()
        compose.onNodeWithText("+2 more").assertExists()
    }

    @Test
    fun `the subscriptions card shows the monthly total and the next charges`() {
        subscriptionRepo.flow.value = listOf(
            com.financeapp.test.testSubscription("Music", 10_99, next = LocalDate(2026, 6, 28)),
            com.financeapp.test.testSubscription("Cloud", 120_00, cadence = com.financeapp.domain.model.TransactionFrequency.YEARLY, next = LocalDate(2026, 6, 17))
        )
        show()
        scrollTo("a month")
        compose.onNodeWithText("About $20.99 a month · 2 active").assertExists()
        scrollTo("Cloud")
        compose.onNodeWithText("next 2026-06-17").assertExists()
        compose.onNodeWithText("$120.00").assertExists()
    }

    @Test
    fun `empty goals and subscriptions tiles say so`() {
        show()
        scrollTo("No savings goals yet")
        scrollTo("No subscriptions found")
    }

    @Test
    fun `spending rows carry a bar sized to the category`() {
        val checking = account("Checking")
        txn(checking, -80_00, categoryId = expense("Rent"))
        show()
        scrollTo("Spending This Month")
        compose.onNodeWithContentDescription("Rent share of spending").assertExists()
    }

    @Test
    fun `budget widget warns when last month's overspend leaves less than nothing`() {
        val checking = account("Checking")
        val food = expense("Food")
        val last = LocalDate(today.year, today.monthNumber, 1).minus(1, DateTimeUnit.MONTH)
        runBlocking {
            budgets.insertOrUpdateBudget(Budget(0, food, 300_00, last.year, last.monthNumber, rollover = true))
            budgets.insertOrUpdateBudget(Budget(0, food, 300_00, today.year, today.monthNumber, rollover = true))
        }
        txn(checking, -700_00, categoryId = food, date = last)
        show()
        scrollTo("Monthly Budget")
        compose.onNodeWithText("Overspent by $100.00").assertExists()
        compose.onNodeWithText("No budget set").assertDoesNotExist()
    }
}
