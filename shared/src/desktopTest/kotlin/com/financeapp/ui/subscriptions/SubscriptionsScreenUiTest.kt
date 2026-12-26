package com.financeapp.ui.subscriptions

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
import com.financeapp.db.schema.DetectedSubscriptions
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.SubscriptionStatus
import com.financeapp.domain.subscriptions.SubscriptionDetector
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

@OptIn(ExperimentalCoroutinesApi::class)
class SubscriptionsScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var repo: SubscriptionRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var vm: SubscriptionViewModel

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
        scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
        repo = SubscriptionRepositoryImpl(database, transactions, scheduled, SubscriptionDetector(), dispatcher)
    }

    @After
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun show() {
        vm = SubscriptionViewModel(repo, payees)
        compose.setContent { MaterialTheme { SubscriptionsScreen(viewModel = vm, onBack = {}) } }
    }

    private var seq = 0
    private fun seed(
        median: Long,
        cadence: String = "MONTHLY",
        status: SubscriptionStatus = SubscriptionStatus.CANDIDATE,
        isActive: Boolean = true,
        payeeId: Long? = null,
        name: String = "Sub${++seq}",
        min: Long = median,
        max: Long = median,
        variable: Boolean = false,
        possible: Boolean = false
    ): Long = transaction(database) {
        DetectedSubscriptions.insert {
            it[matchKey] = payeeId?.let { p -> "payee:$p" } ?: "name:$name"
            it[DetectedSubscriptions.payeeId] = payeeId?.toInt()
            it[DetectedSubscriptions.cadence] = cadence; it[DetectedSubscriptions.status] = status.name
            it[medianAmount] = median; it[minAmount] = min; it[maxAmount] = max
            it[isVariable] = variable; it[occurrenceCount] = 4
            it[firstSeen] = 0L; it[lastSeen] = 0L
            it[nextExpectedDate] = LocalDate(2026, 1, 15).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
            it[confidence] = 80; it[DetectedSubscriptions.isActive] = isActive
            it[DetectedSubscriptions.isPossible] = possible
            it[createdAt] = 0L; it[updatedAt] = 0L
        }[DetectedSubscriptions.id].value.toLong()
    }

    private fun subs() = runBlocking { repo.getSubscriptions().first() }

    @Test
    fun `nothing detected shows the empty state`() {
        show()

        compose.onNodeWithText("No subscriptions detected yet").assertExists()
    }

    @Test
    fun `the header counts subscriptions and totals the monthly equivalent`() {
        seed(1_599, name = "Netflix")
        seed(11_988, cadence = "YEARLY", name = "Cloud")
        show()

        compose.onNodeWithText("2 subscriptions").assertExists()
        // $15.99 + $119.88/12 = $15.99 + $9.99
        compose.onNodeWithText("$25.98").assertExists()
    }

    @Test
    fun `a row shows the cadence, next date and median amount`() {
        seed(1_599, name = "Netflix")
        show()

        compose.onNodeWithText("Netflix").assertExists()
        compose.onNodeWithText("Monthly · next 2026-01-15").assertExists()
        compose.onAllNodesWithText("$15.99").assertCountEquals(2) // header total and row
    }

    @Test
    fun `a variable subscription shows its range`() {
        seed(6_000, name = "Power", min = 4_250, max = 9_875, variable = true)
        show()

        compose.onNodeWithText("$42.50").assertExists()
        compose.onNodeWithText("$98.75").assertExists()
    }

    // TODO 4.4: near-misses get their own "Possible" section and join the list once confirmed.
    @Test
    fun `a possible subscription is shown in its own section and confirming moves it into the list`() {
        seed(1_599, name = "Netflix", status = SubscriptionStatus.CONFIRMED)
        val maybe = seed(3_000, name = "Gym", possible = true)
        show()

        compose.onNodeWithText("Possible subscriptions").assertExists()
        compose.onNodeWithText("1 subscriptions").assertExists()
        compose.onNodeWithText("Gym").assertExists()

        compose.onNodeWithText("Confirm").performClick()
        compose.waitForIdle()

        assertEquals(SubscriptionStatus.CONFIRMED, subs().single { it.id == maybe }.status)
        compose.onNodeWithText("Possible subscriptions").assertDoesNotExist()
        compose.onNodeWithText("2 subscriptions").assertExists()
        compose.onNodeWithText("$45.99").assertExists()
    }

    @Test
    fun `only possible subscriptions still shows the list, not the empty state`() {
        seed(3_000, name = "Gym", possible = true)
        show()

        compose.onNodeWithText("No subscriptions detected yet").assertDoesNotExist()
        compose.onNodeWithText("Possible subscriptions").assertExists()
        compose.onNodeWithText("0 subscriptions").assertExists()
    }

    @Test
    fun `an inactive subscription is labelled as looking cancelled`() {
        seed(1_000, name = "Gym", isActive = false)
        show()

        compose.onNodeWithText("Gym (looks cancelled)").assertExists()
    }

    @Test
    fun `Confirm marks a candidate confirmed and removes its buttons`() {
        val id = seed(1_599, name = "Netflix")
        show()

        compose.onNodeWithText("Confirm").performClick()
        compose.waitForIdle()

        assertEquals(SubscriptionStatus.CONFIRMED, subs().single { it.id == id }.status)
        compose.onNodeWithText("Confirm").assertDoesNotExist()
    }

    @Test
    fun `Dismiss hides the row until dismissed ones are shown`() {
        seed(1_599, name = "Netflix")
        show()

        compose.onNodeWithText("Dismiss").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Netflix").assertDoesNotExist()

        compose.onNodeWithText("Show dismissed").performClick()
        compose.onNodeWithText("Netflix").assertExists()
        compose.onNodeWithText("Hide dismissed").assertExists()
        compose.onNodeWithText("0 subscriptions").assertExists()
    }

    @Test
    fun `confirming a payee-linked candidate offers to track it and Add creates the schedule`() {
        val payeeId = runBlocking { payees.insertPayee(Payee(name = "Netflix")) }
        val accountId = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount()) }
        runBlocking {
            transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, payeeId = payeeId, amount = -1_599))
        }
        seed(1_599, payeeId = payeeId)
        show()

        compose.onNodeWithText("Confirm").performClick()
        compose.onNodeWithText("Track as a scheduled transaction?").assertExists()
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()

        val schedule = runBlocking { scheduled.getAllScheduledTransactions().first() }.single().scheduled
        assertEquals(-1_599L, schedule.amount)
        assertEquals(accountId, schedule.accountId)
        compose.onNodeWithText("Tracked").assertExists()
    }

    @Test
    fun `Skip on the tracking offer creates no schedule`() {
        val payeeId = runBlocking { payees.insertPayee(Payee(name = "Netflix")) }
        seed(1_599, payeeId = payeeId)
        show()

        compose.onNodeWithText("Confirm").performClick()
        compose.onNodeWithText("Skip").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Track as a scheduled transaction?").assertDoesNotExist()
        assertTrue(runBlocking { scheduled.getAllScheduledTransactions().first() }.isEmpty())
    }

    @Test
    fun `Mark payee lists payees and picking one adds a confirmed subscription`() {
        runBlocking { payees.insertPayee(Payee(name = "Spotify")) }
        show()

        compose.onNodeWithText("Mark payee").performClick()
        compose.onNodeWithText("Mark a payee as a subscription").assertExists()
        compose.onNodeWithText("Spotify").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Mark a payee as a subscription").assertDoesNotExist()
        assertEquals(SubscriptionStatus.CONFIRMED, subs().single().status)
    }

    @Test
    fun `the payee picker says when there are no payees and Cancel closes it`() {
        show()

        compose.onNodeWithText("Mark payee").performClick()
        compose.onNodeWithText("No payees available yet.").assertExists()
        compose.onNodeWithText("Cancel").performClick()

        compose.onNodeWithText("Mark a payee as a subscription").assertDoesNotExist()
    }

    @Test
    fun `an inactive subscription is not offered as a schedule`() {
        val payeeId = runBlocking { payees.insertPayee(Payee(name = "Gym")) }
        seed(4_000, payeeId = payeeId, isActive = false)
        show()

        compose.onNodeWithText("Confirm").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Track as a scheduled transaction?").assertDoesNotExist()
    }

    @Test
    fun `a subscription confirmed by mistake can be dismissed, and a dismissed one restored`() {
        val id = seed(1_599, name = "Grocer", status = SubscriptionStatus.CONFIRMED)
        show()

        compose.onNodeWithText("Dismiss").performClick()
        compose.waitForIdle()
        assertEquals(SubscriptionStatus.DISMISSED, subs().single { it.id == id }.status)
        compose.onNodeWithText("Grocer").assertDoesNotExist()

        compose.onNodeWithText("Show dismissed").performClick()
        compose.onNodeWithText("0 subscriptions").assertExists()
        compose.onNodeWithText("Dismiss").assertDoesNotExist()
        compose.onNodeWithText("Restore").performClick()
        compose.waitForIdle()
        assertEquals(SubscriptionStatus.CANDIDATE, subs().single { it.id == id }.status)
        compose.onNodeWithText("Confirm").assertExists()
    }
}
