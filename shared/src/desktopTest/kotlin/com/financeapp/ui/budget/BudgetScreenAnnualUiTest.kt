package com.financeapp.ui.budget

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.data.repository.*
import com.financeapp.domain.model.AnnualBudget
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.CategoryType
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Budget screen's annual budgets and messages (TODO 4.6), headless over an in-memory database. */
@OptIn(ExperimentalCoroutinesApi::class)
class BudgetScreenAnnualUiTest {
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
    private var gifts = 0L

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
            gifts = categories.insertCategory(TestDataFactory.createTestCategory(name = "Gifts", type = CategoryType.EXPENSE))
        }
        // Viewing June 2024 from 2025: the pace runs through June 30, day 182 of 366.
        vm = BudgetViewModel(budgets) { LocalDate(2025, 1, 10) }
        vm.loadBudgets(2024, 6)
    }

    @After
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun show() = compose.setContent { MaterialTheme { BudgetScreen(viewModel = vm, onBack = {}) } }

    private fun annual(cents: Long, year: Int = 2024) =
        runBlocking { budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = gifts, year = year, amount = cents)) }

    private fun spend(cents: Long, date: LocalDate) = runBlocking {
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, categoryId = gifts, amount = -cents, date = date))
    }

    @Test
    fun `an annual budget shows spent this year, the monthly pace and how far ahead of pace it is`() {
        annual(1_200_00)
        spend(500_00, LocalDate(2024, 2, 14))
        spend(200_00, LocalDate(2024, 6, 30))
        spend(999_00, LocalDate(2024, 7, 1)) // after the viewed month
        show()

        compose.onNodeWithText("Annual budgets").assertExists()
        compose.onNodeWithText("$700.00 of $1,200.00 this year").assertExists()
        compose.onNodeWithText("Monthly pace: $100.00").assertExists()
        // 1,200.00 x 182 / 366 = 596.72 (rounded down to the cent)
        compose.onNodeWithText("Even pace by now: $596.72").assertExists()
        compose.onNodeWithText("Ahead of pace by $103.28").assertExists()
        compose.onNodeWithContentDescription("Gifts (annual): 58% used").assertExists()
        compose.onNodeWithContentDescription("Gifts (annual): year pace").assertExists()
        compose.onNodeWithText("No budgets set").assertDoesNotExist()
        compose.onNodeWithText("Roll over to next month").assertDoesNotExist()
    }

    @Test
    fun `an annual budget spent past its amount says by how much`() {
        annual(100_00)
        spend(150_25, LocalDate(2024, 3, 1))
        show()

        compose.onNodeWithText("Over budget by $50.25").assertExists()
        compose.onNodeWithText("Ahead of pace", substring = true).assertDoesNotExist()
    }

    @Test
    fun `adding an annual budget saves the yearly amount for the viewed year`() {
        show()
        compose.onNodeWithContentDescription("Add Budget").performClick()
        compose.onNodeWithText("Annual").performClick()
        compose.onNodeWithText("Roll over to next month").assertDoesNotExist()
        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Gifts").performClick()
        compose.onNodeWithText("Annual Budget").performTextInput("1500.50")
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()

        assertEquals(1_500_50L, runBlocking { budgets.getAnnualBudget(gifts, 2024) }?.amount)
        assertNull(runBlocking { budgets.getBudgetForCategoryAndMonth(gifts, 2024, 6) })
        compose.onNodeWithText("$0.00 of $1,500.50 this year").assertExists()
    }

    @Test
    fun `deleting an annual budget removes it`() {
        annual(100_00)
        show()
        compose.onNodeWithContentDescription("Delete annual budget").performClick()
        compose.waitForIdle()
        kotlin.test.assertNotNull(runBlocking { budgets.getAnnualBudget(gifts, 2024) }, "asks first")
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()

        assertNull(runBlocking { budgets.getAnnualBudget(gifts, 2024) })
        compose.onNodeWithText("No budgets set").assertExists()
    }

    @Test
    fun `a refused monthly budget for a category budgeted by the year says why`() {
        annual(100_00)
        show()
        compose.onNodeWithContentDescription("Add Budget").performClick()
        compose.onNodeWithText("Category").performClick()
        compose.onAllNodesWithText("Gifts").onLast().performClick() // the menu item, not the annual card's title
        compose.onNodeWithText("Monthly Budget").performTextInput("50")
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Gifts has an annual budget for 2024. Delete it to budget by month.").assertExists()
        assertNull(runBlocking { budgets.getBudgetForCategoryAndMonth(gifts, 2024, 6) })
        compose.onNodeWithContentDescription("Dismiss message").performClick()
        compose.onNodeWithText("Delete it to budget by month", substring = true).assertDoesNotExist()
    }

    @Test
    fun `copying last month's budgets says how many were copied, or that there was nothing to copy`() {
        show()
        compose.onNodeWithText("Copy last month's budgets").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Nothing to copy from May 2024").assertExists()

        runBlocking { budgets.insertOrUpdateBudget(Budget(0, gifts, 40_00, 2023, 5)) } // wrong year: still nothing
        val fuel = runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = "Fuel", type = CategoryType.EXPENSE)) }
        runBlocking { budgets.insertOrUpdateBudget(Budget(0, fuel, 40_00, 2024, 5)) }
        compose.onNodeWithText("Copy last month's budgets").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Copied 1 budget from May 2024").assertExists()
        assertEquals(40_00L, runBlocking { budgets.getBudgetForCategoryAndMonth(fuel, 2024, 6) }?.amount)
    }
}
