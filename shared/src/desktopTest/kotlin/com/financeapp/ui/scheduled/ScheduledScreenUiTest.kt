package com.financeapp.ui.scheduled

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
import com.financeapp.domain.model.Account
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.TransactionFrequency
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduledScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var vm: ScheduledViewModel
    private lateinit var checking: Account
    private lateinit var savings: Account

    /** Waits for asynchronously loaded content (repositories that hop to Dispatchers.IO). */
    private fun waitForText(text: String, substring: Boolean = false) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        runBlocking {
            checking = TestDataFactory.createTestAccount(name = "Checking").let { it.copy(id = accounts.insertAccount(it)) }
            savings = TestDataFactory.createTestAccount(name = "Savings").let { it.copy(id = accounts.insertAccount(it)) }
            val categories = CategoryRepositoryImpl(database, dispatcher)
            utilities = Category(name = "Utilities", type = CategoryType.EXPENSE).let { it.copy(id = categories.insertCategory(it)) }
            salary = Category(name = "Salary", type = CategoryType.INCOME).let { it.copy(id = categories.insertCategory(it)) }
        }
        vm = ScheduledViewModel(scheduled, transactions, accounts, PayeeRepositoryImpl(database, dispatcher))
    }

    @After
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private lateinit var utilities: Category
    private lateinit var salary: Category

    private fun show(
        accountList: List<Account> = listOf(checking, savings),
        categoryList: List<Category> = emptyList()
    ) = compose.setContent {
        MaterialTheme { ScheduledScreen(viewModel = vm, accounts = accountList, categories = categoryList, onBack = {}) }
    }

    private fun schedule(nextDate: LocalDate, amount: Long, payeeId: Long? = null, endDate: LocalDate? = null) = runBlocking {
        scheduled.insertScheduledTransaction(
            ScheduledTransaction(
                accountId = checking.id, payeeId = payeeId, categoryId = null, amount = amount, memo = null,
                frequency = TransactionFrequency.MONTHLY, nextDate = nextDate, endDate = endDate
            )
        )
    }

    private fun saved() = runBlocking { scheduled.getAllScheduledTransactions().first() }
    private fun today() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

    @Test
    fun `a loan payment schedule names the loan and says it splits itself`() {
        val loan = runBlocking {
            accounts.insertAccount(TestDataFactory.createTestAccount(name = "Mortgage", type = com.financeapp.domain.model.AccountType.LOAN))
        }
        runBlocking {
            scheduled.insertScheduledTransaction(
                ScheduledTransaction(
                    accountId = checking.id, payeeId = null, categoryId = null, amount = -164_910, memo = "Loan payment to Mortgage",
                    frequency = TransactionFrequency.MONTHLY, nextDate = LocalDate(2031, 1, 1), endDate = null, loanAccountId = loan
                )
            )
        }
        show()

        waitForText("Loan payment to Mortgage")
        compose.onNodeWithText("Splits into principal and interest", substring = true).assertExists()
        compose.onNodeWithText("No Payee").assertDoesNotExist()
    }

    @Test
    fun `no schedules shows the empty state`() {
        show()

        compose.onNodeWithText("No scheduled transactions").assertExists()
    }

    @Test
    fun `a card shows payee, account, signed amount, next date and frequency`() {
        val payeeId = runBlocking { PayeeRepositoryImpl(database, dispatcher).insertPayee(Payee(name = "Netflix")) }
        schedule(LocalDate(2031, 1, 31), -8_999, payeeId = payeeId)
        show()

        waitForText("Netflix")
        compose.onNodeWithText("Checking").assertExists()
        compose.onNodeWithText("-$89.99").assertExists()
        compose.onNodeWithText("Next: 2031-01-31").assertExists()
        compose.onNodeWithText("Monthly").assertExists()
    }

    @Test
    fun `income has no minus sign and a schedule without payee says so`() {
        schedule(LocalDate(2031, 1, 1), 75_000)
        show()

        waitForText("No Payee")
        compose.onNodeWithText("$750.00").assertExists()
    }

    @Test
    fun `Enter Due posts due occurrences and reports how many`() {
        schedule(LocalDate(2024, 1, 10), -1_000, endDate = LocalDate(2024, 2, 10))
        show()

        compose.onNodeWithContentDescription("Enter Due").performClick()

        waitForText("2 transaction(s) entered")
        assertEquals(listOf(-1_000L, -1_000L), runBlocking { transactions.getTransactionsByAccount(checking.id).first() }.map { it.amount })

        compose.onNodeWithContentDescription("Dismiss").performClick()
        compose.onNodeWithText("transaction(s) entered", substring = true).assertDoesNotExist()
    }

    @Test
    fun `Skip advances the card to the following month`() {
        schedule(LocalDate(2031, 1, 31), -1_000)
        show()
        waitForText("Next: 2031-01-31")

        compose.onNodeWithContentDescription("Skip").performClick()

        waitForText("Next: 2031-02-28")
    }

    @Test
    fun `Delete removes the schedule`() {
        schedule(LocalDate(2031, 1, 1), -1_000)
        show()
        waitForText("Next: 2031-01-01")

        compose.onNodeWithContentDescription("Delete").performClick()
        waitForText("Delete this schedule?")
        assertEquals(1, saved().size, "asks first")
        compose.onNodeWithText("Delete").performClick()

        waitForText("No scheduled transactions")
        assertTrue(saved().isEmpty())
    }

    @Test
    fun `adding an expense stores a negative amount starting today in the first account`() {
        show()
        compose.onNodeWithContentDescription("Add").performClick()

        compose.onNodeWithText("Amount").performTextInput("89.99")
        compose.onNodeWithText("Memo (optional)").performTextInput("Streaming")
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { saved().isNotEmpty() }
        val s = saved().single().scheduled
        assertEquals(-8_999L, s.amount)
        assertEquals(checking.id, s.accountId)
        assertEquals(TransactionFrequency.MONTHLY, s.frequency)
        assertEquals(today(), s.nextDate)
        assertEquals("Streaming", s.memo)
        assertNull(s.endDate)
    }

    @Test
    fun `toggling to Income stores a positive amount`() {
        show()
        compose.onNodeWithContentDescription("Add").performClick()

        compose.onNodeWithText("Amount").performTextInput("2000")
        compose.onNodeWithText("Expense").performClick()
        compose.onNodeWithText("Income").assertExists()
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { saved().isNotEmpty() }
        assertEquals(200_000L, saved().single().scheduled.amount)
    }

    @Test
    fun `the chosen account and frequency are saved and a blank memo is null`() {
        show()
        compose.onNodeWithContentDescription("Add").performClick()

        compose.onNodeWithText("Account").performClick()
        compose.onNodeWithText("Savings").performClick()
        compose.onNodeWithText("Frequency").performClick()
        compose.onNodeWithText("Every 2 Weeks").performClick()
        compose.onNodeWithText("Amount").performTextInput("10")
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { saved().isNotEmpty() }
        val s = saved().single().scheduled
        assertEquals(savings.id, s.accountId)
        assertEquals(TransactionFrequency.BIWEEKLY, s.frequency)
        assertNull(s.memo)
    }

    @Test
    fun `Add is disabled without a positive amount`() {
        show()
        compose.onNodeWithContentDescription("Add").performClick()

        compose.onNodeWithText("Add").assertIsNotEnabled()
        compose.onNodeWithText("Amount").performTextInput("0")
        compose.onNodeWithText("Add").assertIsNotEnabled()
    }

    @Test
    fun `Add is disabled when there is no account to post into`() {
        show(accountList = emptyList())
        compose.onNodeWithContentDescription("Add").performClick()

        compose.onNodeWithText("Amount").performTextInput("10")

        compose.onNodeWithText("Add").assertIsNotEnabled()
    }

    @Test
    fun `the add dialog lets the user choose a category and a payee`() {
        show()
        compose.onNodeWithContentDescription("Add").performClick()

        compose.onNodeWithText("Category").assertExists()
        compose.onNodeWithText("Payee").assertExists()
    }

    @Test
    fun `the chosen category, payee, start date and end date are saved`() {
        show(categoryList = listOf(utilities, salary))
        compose.onNodeWithContentDescription("Add").performClick()

        compose.onNodeWithText("Amount").performTextInput("120")
        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Salary").assertDoesNotExist() // only expense categories for an expense
        compose.onNodeWithText("Utilities").performClick()
        compose.onNodeWithText("Payee").performTextInput("Power Co")

        val start = LocalDate(2031, 3, 15)
        val end = LocalDate(2032, 3, 15)
        compose.onNodeWithText("Start date (YYYY-MM-DD)").performTextReplacement(start.toString())
        compose.onNodeWithText("Ends on a date").performClick()
        compose.onNodeWithText("End date (YYYY-MM-DD)").performTextReplacement(end.toString())
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { saved().isNotEmpty() }
        val s = saved().single()
        assertEquals(utilities.id, s.scheduled.categoryId)
        assertEquals("Power Co", s.payeeName)
        assertEquals(start, s.scheduled.nextDate)
        assertEquals(end, s.scheduled.endDate)
    }

    @Test
    fun `Add is disabled when the end date is before the start date or malformed`() {
        show()
        compose.onNodeWithContentDescription("Add").performClick()
        compose.onNodeWithText("Amount").performTextInput("10")

        compose.onNodeWithText("Start date (YYYY-MM-DD)").performTextReplacement("2031-03-15")
        compose.onNodeWithText("Ends on a date").performClick()
        compose.onNodeWithText("End date (YYYY-MM-DD)").performTextReplacement("2031-03-14")
        compose.onNodeWithText("Add").assertIsNotEnabled()

        compose.onNodeWithText("End date (YYYY-MM-DD)").performTextReplacement("2031-03-15")
        compose.onNodeWithText("Add").assertIsEnabled()

        compose.onNodeWithText("Start date (YYYY-MM-DD)").performTextReplacement("2031-02-30")
        compose.onNodeWithText("Add").assertIsNotEnabled()
    }

    @Test
    fun `a transfer category such as Credit Card Payment can be scheduled`() {
        val payment = runBlocking {
            Category(name = "Credit Card Payment", type = CategoryType.TRANSFER)
                .let { it.copy(id = CategoryRepositoryImpl(database, dispatcher).insertCategory(it)) }
        }
        show(categoryList = listOf(utilities, salary, payment))
        compose.onNodeWithContentDescription("Add").performClick()

        compose.onNodeWithText("Amount").performTextInput("120")
        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Credit Card Payment").performClick()
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { saved().isNotEmpty() }
        assertEquals(payment.id, saved().single().scheduled.categoryId)
    }
}
