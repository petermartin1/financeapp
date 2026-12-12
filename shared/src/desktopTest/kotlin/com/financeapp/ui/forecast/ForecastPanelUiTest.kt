package com.financeapp.ui.forecast

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.data.repository.*
import com.financeapp.domain.model.Account
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.subscriptions.SubscriptionDetector
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.ui.scheduled.ScheduledScreen
import com.financeapp.ui.scheduled.ScheduledViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Test
import kotlin.time.Clock

/** The cash-flow forecast tab on the Scheduled screen (TODO 2.2). */
@OptIn(ExperimentalCoroutinesApi::class)
class ForecastPanelUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private val today = LocalDate(2031, 1, 1)
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var scheduledVm: ScheduledViewModel
    private lateinit var forecastVm: ForecastViewModel
    private lateinit var checking: Account

    private fun waitForText(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
        val transactions = TransactionRepositoryImpl(database, dispatcher)
        val subscriptions = SubscriptionRepositoryImpl(database, transactions, scheduled, SubscriptionDetector(), dispatcher) { today }
        runBlocking {
            checking = TestDataFactory.createTestAccount(name = "Checking").let { it.copy(id = accounts.insertAccount(it)) }
            val now = Clock.System.now()
            transactions.insertTransaction(
                Transaction(accountId = checking.id, date = LocalDate(2030, 12, 1), amount = 50_000, createdAt = now, updatedAt = now)
            )
        }
        scheduledVm = ScheduledViewModel(scheduled, transactions, accounts, payees)
        forecastVm = ForecastViewModel(accounts, scheduled, subscriptions, transactions) { today }
    }

    @After
    fun teardown() {
        scheduledVm.cleanup()
        forecastVm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetMain()
    }

    private fun show() = compose.setContent {
        MaterialTheme {
            ScheduledScreen(
                viewModel = scheduledVm, accounts = listOf(checking), categories = emptyList(), onBack = {},
                forecastViewModel = forecastVm
            )
        }
    }

    private fun schedule(payee: String, amount: Long, next: LocalDate) = runBlocking {
        val payeeId = payees.insertPayee(Payee(name = payee))
        scheduled.insertScheduledTransaction(
            ScheduledTransaction(
                accountId = checking.id, payeeId = payeeId, categoryId = null, amount = amount, memo = null,
                frequency = TransactionFrequency.MONTHLY, nextDate = next, endDate = null
            )
        )
    }

    @Test
    fun `the forecast tab warns the day an account goes below zero and lists projected balances`() {
        schedule("Rent", -80_000, LocalDate(2031, 1, 14))
        show()

        compose.onNodeWithText("Forecast").performClick()

        waitForText("Goes below zero on Jan 14, 2031")
        compose.onNodeWithText("Checking").assertExists()
        compose.onNodeWithText("Rent").assertExists()
        compose.onNodeWithText("Projected -\$300.00", substring = true).assertExists()
    }

    @Test
    fun `choosing a longer horizon adds later occurrences`() {
        schedule("Gym", -1_000, LocalDate(2031, 1, 10))
        show()
        compose.onNodeWithText("Forecast").performClick()
        waitForText("Jan 10, 2031")
        compose.onAllNodesWithText("Feb 10, 2031").assertCountEquals(0)

        compose.onNodeWithText("60 days").performClick()

        waitForText("Feb 10, 2031")
    }

    @Test
    fun `with nothing scheduled the forecast says so`() {
        show()
        compose.onNodeWithText("Forecast").performClick()

        waitForText("Nothing scheduled in the next 30 days")
    }

    @Test
    fun `the schedule tab is still the default view`() {
        show()

        compose.onNodeWithText("No scheduled transactions").assertExists()
    }
}
