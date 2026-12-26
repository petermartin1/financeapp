package com.financeapp.ui.budget

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.data.repository.*
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.CategoryType
import kotlinx.datetime.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class BudgetScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var budgets: BudgetRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var vm: BudgetViewModel
    private var accountId = 0L
    private var groceries = 0L

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        budgets = BudgetRepositoryImpl(database, dispatcher, transactions.transactionChanges)
        accounts = AccountRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        runBlocking {
            accountId = accounts.insertAccount(TestDataFactory.createTestAccount())
            groceries = categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE))
        }
        vm = BudgetViewModel(budgets)
        vm.loadBudgets(2024, 12)
    }

    @After
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun show(onBack: () -> Unit = {}) = compose.setContent { MaterialTheme { BudgetScreen(viewModel = vm, onBack = onBack) } }

    private fun budget(categoryId: Long, cents: Long, year: Int = 2024, month: Int = 12, rollover: Boolean = false) =
        runBlocking { budgets.insertOrUpdateBudget(Budget(0, categoryId, cents, year, month, rollover)) }

    private fun spend(categoryId: Long, cents: Long, date: LocalDate = LocalDate(2024, 12, 10)) = runBlocking {
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, categoryId = categoryId, amount = -cents, date = date))
    }

    private fun savedBudget(year: Int = 2024, month: Int = 12) = runBlocking { budgets.getBudgetForCategoryAndMonth(groceries, year, month) }

    @Test
    fun `the header names the viewed month and steps across the year boundary`() {
        show()
        compose.onNodeWithText("December 2024").assertExists()

        compose.onNodeWithContentDescription("Next").performClick()
        compose.onNodeWithText("January 2025").assertExists()

        compose.onNodeWithContentDescription("Previous").performClick()
        compose.onNodeWithContentDescription("Previous").performClick()
        compose.onNodeWithText("November 2024").assertExists()
    }

    @Test
    fun `an empty month says no budgets are set`() {
        show()

        compose.onNodeWithText("No budgets set").assertExists()
    }

    @Test
    fun `the summary and card show budgeted, spent, remaining and percent to the cent`() {
        budget(groceries, 50_000)
        spend(groceries, 12_345)
        show()

        compose.onNodeWithText("$500.00").assertExists()
        compose.onNodeWithText("$123.45").assertExists()
        compose.onNodeWithText("$376.55").assertExists()
        compose.onNodeWithText("$123.45 of $500.00").assertExists()
        compose.onNodeWithText("24%").assertExists()
        compose.onNodeWithText("Over budget", substring = true).assertDoesNotExist()
    }

    @Test
    fun `overspending shows the overage and a negative remaining`() {
        budget(groceries, 10_000)
        spend(groceries, 15_050)
        show()

        compose.onNodeWithText("Over budget by $50.50").assertExists()
        compose.onNodeWithText("-$50.50").assertExists()
        compose.onNodeWithText("150%").assertExists()
    }

    @Test
    fun `a few cents of spending keeps its leading zero`() {
        budget(groceries, 100)
        spend(groceries, 5)
        show()

        compose.onNodeWithText("$0.05 of $1.00").assertExists()
        compose.onNodeWithText("$0.95").assertExists()
    }

    @Test
    fun `spending in another month is not shown`() {
        budget(groceries, 50_000)
        spend(groceries, 7_000, date = LocalDate(2024, 11, 30))
        show()

        compose.onNodeWithText("$0.00 of $500.00").assertExists()
    }

    @Test
    fun `adding a budget saves the typed amount in cents for the viewed month`() {
        show()
        compose.onNodeWithContentDescription("Add Budget").performClick()

        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Groceries").performClick()
        compose.onNodeWithText("Monthly Budget").performTextInput("250.75")
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()

        assertEquals(25_075L, savedBudget()?.amount)
        compose.onNodeWithText("$0.00 of $250.75").assertExists()
    }

    // TODO 4.1: budget rollover
    @Test
    fun `money rolled over from last month is shown and spendable`() {
        budget(groceries, 30_000, month = 11, rollover = true)
        budget(groceries, 50_000)
        spend(groceries, 12_345)
        show()

        compose.onNodeWithText("Carried over: $300.00").assertExists()
        compose.onNodeWithText("$123.45 of $800.00").assertExists()
        compose.onNodeWithText("$676.55").assertExists() // remaining in the summary
    }

    @Test
    fun `last month's overspend shows as a negative carryover`() {
        budget(groceries, 10_000, month = 11, rollover = true)
        spend(groceries, 15_000, date = LocalDate(2024, 11, 5))
        budget(groceries, 50_000)
        show()

        compose.onNodeWithText("Carried over: -$50.00").assertExists()
        compose.onNodeWithText("$0.00 of $450.00").assertExists()
    }

    @Test
    fun `adding a budget can turn on rollover`() {
        show()
        compose.onNodeWithContentDescription("Add Budget").performClick()
        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Groceries").performClick()
        compose.onNodeWithText("Monthly Budget").performTextInput("100")

        compose.onNodeWithText("Roll over to next month").performClick()
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()

        assertEquals(true, savedBudget()?.rollover)
    }

    @Test
    fun `a new budget does not roll over unless asked`() {
        show()
        compose.onNodeWithContentDescription("Add Budget").performClick()
        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Groceries").performClick()
        compose.onNodeWithText("Monthly Budget").performTextInput("100")
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()

        assertEquals(false, savedBudget()?.rollover)
    }

    @Test
    fun `the card's rollover checkbox switches rollover on and off`() {
        budget(groceries, 50_000)
        show()

        compose.onNodeWithText("Roll over to next month").assertIsOff().performClick()
        compose.waitForIdle()
        assertEquals(true, savedBudget()?.rollover)
        compose.onNodeWithText("Roll over to next month").assertIsOn()

        compose.onNodeWithText("Roll over to next month").performClick()
        compose.waitForIdle()
        assertEquals(false, savedBudget()?.rollover)
    }

    @Test
    fun `Add stays disabled for zero, negative or malformed amounts`() {
        show()
        compose.onNodeWithContentDescription("Add Budget").performClick()
        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Groceries").performClick()

        for (bad in listOf("0", "-5", "abc", "1.2.3")) {
            compose.onNodeWithText("Monthly Budget").performTextReplacement(bad)
            compose.onNodeWithText("Add").assertIsNotEnabled()
        }
        compose.onNodeWithText("Monthly Budget").performTextReplacement("0.01")
        compose.onNodeWithText("Add").assertIsEnabled()
    }

    @Test
    fun `Add is disabled until a category is chosen`() {
        show()
        compose.onNodeWithContentDescription("Add Budget").performClick()

        compose.onNodeWithText("Monthly Budget").performTextInput("100")

        compose.onNodeWithText("Add").assertIsNotEnabled()
    }

    @Test
    fun `income categories are not offered`() {
        runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = "Salary", type = CategoryType.INCOME)) }
        show()
        compose.onNodeWithContentDescription("Add Budget").performClick()

        compose.onNodeWithText("Category").performClick()

        compose.onNodeWithText("Groceries").assertExists()
        compose.onNodeWithText("Salary").assertDoesNotExist()
    }

    @Test
    fun `cancel saves nothing`() {
        show()
        compose.onNodeWithContentDescription("Add Budget").performClick()
        compose.onNodeWithText("Monthly Budget").performTextInput("100")

        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertNull(savedBudget())
    }

    @Test
    fun `deleting a budget card removes the budget`() {
        budget(groceries, 50_000)
        show()

        compose.onNodeWithContentDescription("Delete").performClick()
        compose.waitForIdle()
        kotlin.test.assertNotNull(savedBudget(), "asks first")
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()

        assertNull(savedBudget())
        compose.onNodeWithText("No budgets set").assertExists()
    }

    @Test
    fun `a comma decimal amount is never saved as a hundred times larger`() {
        show()
        compose.onNodeWithContentDescription("Add Budget").performClick()
        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Groceries").performClick()

        compose.onNodeWithText("Monthly Budget").performTextInput("12,50")
        val enabled = !compose.onNodeWithText("Add").fetchSemanticsNode().config
            .contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled)
        if (enabled) compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()

        val saved = savedBudget()
        assertTrue(saved == null || saved.amount == 1_250L, "saved ${saved?.amount} cents for '12,50'")
    }

    @Test
    fun `the summary shows how much of the budget is used and, this month, the month pace`() {
        budget(groceries, 50_000)
        spend(groceries, 12_345)
        vm.cleanup()
        vm = BudgetViewModel(budgets, today = { LocalDate(2024, 12, 15) })
        show()

        compose.onNodeWithText("24% of budget used").assertExists()
        compose.onNodeWithText("48% of the month gone").assertExists()   // day 15 of 31
        compose.onNodeWithContentDescription("Groceries: 24% used").assertExists()
        compose.onNodeWithContentDescription("Groceries: month pace").assertExists()
        compose.onNodeWithContentDescription("Whole budget: month pace").assertExists()
    }

    @Test
    fun `a past month has no pace marker`() {
        budget(groceries, 50_000)
        spend(groceries, 12_345)
        vm.cleanup()
        vm = BudgetViewModel(budgets, today = { LocalDate(2025, 3, 1) })
        vm.loadBudgets(2024, 12)
        show()

        compose.onNodeWithText("24% of budget used").assertExists()
        compose.onNodeWithText("of the month gone", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Groceries: month pace").assertDoesNotExist()
    }

    @Test
    fun copyLastMonthsBudgetsButtonCopiesAmountsAndRolloverWithoutOverwriting() {
        val fuel = runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = "Fuel", type = CategoryType.EXPENSE)) }
        budget(groceries, 40_000, year = 2024, month = 11, rollover = true)
        budget(fuel, 15_000, year = 2024, month = 11)
        budget(fuel, 99_000) // already set in December: must survive
        show()
        compose.onNodeWithText("Copy last month's budgets").performClick()
        compose.waitForIdle()
        val dec = savedBudget()
        assertEquals(40_000, dec?.amount)
        assertTrue(dec!!.rollover)
        assertEquals(99_000, runBlocking { budgets.getBudgetForCategoryAndMonth(fuel, 2024, 12) }?.amount)
    }

    @Test
    fun `editing a budget's amount keeps its rollover`() {
        budget(groceries, 50_000, month = 11, rollover = true)
        budget(groceries, 50_000, rollover = true)
        show()
        compose.onNodeWithContentDescription("Edit Groceries budget").performClick()
        compose.onNode(hasSetTextAction() and hasText("500.00")).performTextReplacement("550")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()

        assertEquals(55_000L to true, savedBudget()!!.let { it.amount to it.rollover })
        compose.onNodeWithText("Edit Budget").assertDoesNotExist()
    }

    @Test
    fun `editing an annual budget changes its amount`() {
        runBlocking { budgets.insertOrUpdateAnnualBudget(com.financeapp.domain.model.AnnualBudget(categoryId = groceries, year = 2024, amount = 120_000)) }
        show()
        compose.onNodeWithContentDescription("Edit Groceries annual budget").performClick()
        compose.onNode(hasSetTextAction() and hasText("1200.00")).performTextReplacement("1300.50")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()

        assertEquals(listOf(130_050L), runBlocking { budgets.getAnnualBudgetsWithSpending(2024, 12).first() }.map { it.budget.amount })
    }

    @Test
    fun `adding a budget a category already has starts from it, rollover included`() {
        budget(groceries, 50_000, rollover = true)
        show()
        compose.onNodeWithContentDescription("Add Budget").performClick()
        compose.onNodeWithText("Category").performClick()
        compose.onAllNodesWithText("Groceries").onLast().performClick()
        compose.onNodeWithText("Replaces this month's budget of $500.00.").assertExists()
        compose.onNodeWithText("Monthly Budget").performTextInput("550")
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()

        assertEquals(55_000L to true, savedBudget()!!.let { it.amount to it.rollover })
    }
}
