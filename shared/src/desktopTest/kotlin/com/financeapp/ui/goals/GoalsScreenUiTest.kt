package com.financeapp.ui.goals

import com.financeapp.ui.UI_WAIT_MS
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import com.financeapp.domain.model.AccountType
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

@OptIn(ExperimentalCoroutinesApi::class)
class GoalsScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private val tz = TimeZone.currentSystemDefault()
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var goals: GoalRepositoryImpl
    private lateinit var vm: GoalsViewModel
    private var savingsId = 0L
    private var nowMs = ms(LocalDate(2025, 1, 1))

    /** Waits for asynchronously loaded content (repositories that hop to Dispatchers.IO). */
    private fun waitForText(text: String, substring: Boolean = false) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }

    private fun ms(date: LocalDate) = date.atStartOfDayIn(tz).toEpochMilliseconds()
    /** Deadlines are calendar dates, stored as UTC midnight (TODO 0.10). */
    private fun deadlineMs(date: LocalDate) = date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        goals = GoalRepositoryImpl(database, accounts, dispatcher, nowMs = { nowMs })
        savingsId = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = "Rainy Day", type = AccountType.SAVINGS)) }
        vm = GoalsViewModel(goals, accounts)
    }

    @After
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun show() = compose.setContent { MaterialTheme { GoalsScreen(viewModel = vm, onBack = {}) } }
    private fun deposit(cents: Long) = runBlocking {
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = savingsId, amount = cents))
        accounts.notifyBalancesChanged()
    }
    private fun goal(name: String, targetCents: Long, deadline: LocalDate? = null, accountId: Long = savingsId) =
        runBlocking { goals.createGoal(name, targetCents, accountId, deadline?.let { deadlineMs(it) }) }
    private fun saved() = runBlocking { goals.getGoalsWithProgress().first() }

    @Test
    fun `no goals shows the empty state`() {
        show()

        compose.onNodeWithText("No savings goals yet").assertExists()
    }

    @Test
    fun `a goal card shows its balance against the target and the percent`() {
        deposit(250_000)
        goal("House", 1_000_000)
        show()

        waitForText("House")
        compose.onNodeWithText("Rainy Day").assertExists()
        compose.onNodeWithText("$2,500.00").assertExists()
        compose.onNodeWithText("of $10,000.00", substring = true).assertExists()
        compose.onNodeWithText("25%", substring = true).assertExists()
    }

    @Test
    fun `a goal with a deadline shows the monthly amount still needed, rounded up`() {
        deposit(30_000)
        // $1,200 target, $300 saved, 6 months left: $900 / 6 = $150.00 a month.
        goal("Trip", 120_000, deadline = LocalDate(2025, 7, 1))
        show()

        waitForText("Trip")
        compose.onNodeWithText("need $150.00/mo", substring = true).assertExists()
        compose.onNodeWithText("by Jul 1, 2025", substring = true).assertExists()
        compose.onNodeWithText("On track").assertExists()
    }

    @Test
    fun `a goal card projects when the target is reached at the last 3 months' savings rate (TODO 4_3)`() {
        // Today is Jan 1, 2025; the window is (Oct 1, Jan 1] = 92 days. $460 saved in it, $460 to go.
        runBlocking {
            transactions.insertTransaction(
                TestDataFactory.createTestTransaction(accountId = savingsId, date = LocalDate(2024, 11, 15), amount = 46_000)
            )
            // An older deposit, so the pace is over the whole window.
            transactions.insertTransaction(
                TestDataFactory.createTestTransaction(accountId = savingsId, date = LocalDate(2024, 1, 1), amount = 10_000)
            )
            accounts.notifyBalancesChanged()
        }
        goal("Bike", 102_000)
        show()

        waitForText("Bike")
        waitForText("reached around", substring = true)
        compose.onNodeWithText("saving $153.33/mo · reached around Apr 3, 2025", substring = true).assertExists()
    }

    @Test
    fun `a goal with no recent savings says so instead of projecting`() {
        deposit(10_000)   // dated Jan 1, 2024: outside the 3-month window
        goal("Bike", 92_000)
        show()

        waitForText("Bike")
        waitForText("no net savings in the last 3 months")
    }

    @Test
    fun `a goal behind its straight-line pace is flagged Behind`() {
        nowMs = ms(LocalDate(2024, 7, 1))
        goal("Trip", 120_000, deadline = LocalDate(2025, 7, 1))
        nowMs = ms(LocalDate(2025, 1, 1))
        deposit(10_000)
        show()

        waitForText("Trip")
        compose.onNodeWithText("Behind").assertExists()
    }

    @Test
    fun `a funded goal is marked complete and shows no pace chip`() {
        deposit(500_000)
        goal("Laptop", 200_000, deadline = LocalDate(2025, 6, 1))
        show()

        waitForText("Laptop")
        compose.onNodeWithContentDescription("Complete").assertExists()
        compose.onNodeWithText("100%", substring = true).assertExists()
        compose.onNodeWithText("On track").assertDoesNotExist()
        compose.onNodeWithText("/mo", substring = true).assertDoesNotExist()
    }

    @Test
    fun `a goal whose account was deleted asks to be relinked`() {
        val other = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = "Old")) }
        goal("Orphan", 100_000, accountId = other)
        runBlocking { accounts.deleteAccount(other) }
        show()

        waitForText("Orphan")
        compose.onNodeWithText("Needs an account — edit to relink").assertExists()
    }

    @Test
    fun `adding a goal requires a name, a valid amount and an account`() {
        show()
        waitForText("Add Goal")
        compose.onNodeWithText("Add Goal").performClick()

        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Name").performTextInput("Car")
        compose.onNodeWithText("Target amount").performTextInput("1,500")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Pick the account this goal tracks").assertExists()

        compose.onNodeWithText("Account").performClick()
        compose.onNodeWithText("Rainy Day (savings)").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()

        val g = saved().single().goal
        assertEquals("Car", g.name)
        assertEquals(150_000L, g.targetAmountCents)
        assertEquals(savingsId, g.accountId)
        assertNull(g.deadlineMs)
    }

    @Test
    fun `an invalid amount shows an error and blocks saving`() {
        show()
        compose.onNodeWithText("Add Goal").performClick()
        compose.onNodeWithText("Name").performTextInput("Car")

        compose.onNodeWithText("Target amount").performTextInput("12.345")

        compose.onNodeWithText("Enter a positive dollar amount").assertExists()
        compose.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun `checking Target date saves today's date as the deadline`() {
        show()
        compose.onNodeWithText("Add Goal").performClick()
        compose.onNodeWithText("Name").performTextInput("Car")
        compose.onNodeWithText("Target amount").performTextInput("100")
        compose.onNodeWithText("Account").performClick()
        compose.onNodeWithText("Rainy Day (savings)").performClick()

        compose.onNodeWithText("Target date").assertExists()
        compose.onNode(isToggleable()).performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()

        val today = Clock.System.now().toLocalDateTime(tz).date
        assertEquals(deadlineMs(today), saved().single().goal.deadlineMs)
    }

    @Test
    fun `editing keeps the target exact and saves a new name`() {
        goal("Car", 1_234_567)
        show()
        waitForText("Car")

        compose.onNodeWithContentDescription("Edit goal").performClick()
        compose.onNodeWithText("Edit Goal").assertExists()
        compose.onNodeWithText("Name").performTextReplacement("Truck")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()

        val g = saved().single().goal
        assertEquals("Truck", g.name)
        assertEquals(1_234_567L, g.targetAmountCents)
    }

    @Test
    fun `editing a ten-million-dollar goal shows a parseable amount`() {
        goal("Endowment", 1_000_000_000)
        show()
        waitForText("Endowment")

        compose.onNodeWithContentDescription("Edit goal").performClick()

        compose.onNodeWithText("Save").assertIsEnabled()
        compose.onNodeWithText("E7", substring = true).assertDoesNotExist()
    }

    @Test
    fun `archiving hides a goal until archived goals are shown`() {
        goal("Old plan", 10_000)
        show()
        waitForText("Old plan")

        compose.onNodeWithText("Archive").performClick()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Old plan").fetchSemanticsNodes().isEmpty() }

        compose.onNodeWithText("Show archived").performClick()
        waitForText("Old plan")
        compose.onNodeWithText("Archived").assertExists()
        compose.onNodeWithText("Unarchive").assertExists()
        compose.onNodeWithText("Hide archived").assertExists()
    }

    @Test
    fun `deleting asks first and cancel keeps the goal`() {
        goal("Keep me", 10_000)
        show()
        waitForText("Keep me")

        compose.onNodeWithContentDescription("Delete goal").performClick()
        compose.onNodeWithText("Delete goal?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertEquals(1, saved().size)
    }

    @Test
    fun `confirming the delete removes the goal`() {
        goal("Bye", 10_000)
        show()
        waitForText("Bye")

        compose.onNodeWithContentDescription("Delete goal").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()

        assertTrue(saved().isEmpty())
    }
}
