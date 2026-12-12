package com.financeapp.ui.reconcile

import com.financeapp.ui.UI_WAIT_MS
import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

/** Reconcile screen over a real view model and an in-memory database. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReconcileScreenUiTest {

    @get:Rule
    val compose = createComposeRule()

    init { Dispatchers.setTestMain(Dispatchers.Unconfined) }   // headless: no Swing Main dispatcher

    private val database = createTestDatabase()
    private val accounts = AccountRepositoryImpl(database)
    private val transactions = TransactionRepositoryImpl(database)
    private val viewModel = ReconcileViewModel(transactions, accounts)
    private var backs = 0
    private var completes = 0

    @After fun tearDown() {
        viewModel.cleanup()
        Dispatchers.resetTestMain()
    }

    private fun txn(accountId: Long, amount: Long, memo: String, reconciled: Boolean = false) = runBlocking {
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = accountId, amount = amount, memo = memo,
                isCleared = reconciled, isReconciled = reconciled
            )
        )
    }

    /** Opening reconciled balance $100, unreconciled +$500 paycheck and -$25 coffee. */
    private fun startSession(statementBalance: Long): Long {
        val checking = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking")) }
        txn(checking, 10_000, "opening", reconciled = true)
        txn(checking, 50_000, "Paycheck")
        txn(checking, -2_500, "Coffee")
        viewModel.startReconciliation(checking, LocalDate(2026, 11, 30), statementBalance)
        compose.setContent {
            MaterialTheme {
                ReconcileScreen(viewModel, "Checking", onBack = { backs++ }, onComplete = { completes++ })
            }
        }
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Paycheck").fetchSemanticsNodes().isNotEmpty() }
        return checking
    }

    private fun finish() = compose.onNode(hasClickAction() and hasText("Finish"))
    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `the summary shows statement, cleared balance and the signed difference`() {
        startSession(statementBalance = 61_000)
        compose.onNodeWithText("Reconcile: Checking").assertExists()
        compose.onNodeWithText("$610.00").assertExists()          // statement
        compose.onNodeWithText("$100.00").assertExists()          // cleared = reconciled only
        compose.onNodeWithText("$510.00").assertExists()          // difference
        compose.onNodeWithText("$500.00").assertExists()          // the paycheck row
        compose.onNodeWithText("-$25.00").assertExists()          // the coffee row keeps its sign
        compose.onNodeWithText("opening").assertDoesNotExist()    // already reconciled
        finish().assertIsNotEnabled()
    }

    @Test
    fun `ticking the matching transactions zeroes the difference and Finish reconciles them`() {
        val checking = startSession(statementBalance = 60_000)
        compose.onNodeWithText("Paycheck").performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("$0.00") }
        finish().assertIsEnabled().performClick()

        compose.waitUntil(UI_WAIT_MS) { completes == 1 }
        val rows = runBlocking { transactions.getTransactionsByAccount(checking).first() }
        assertTrue(rows.single { it.memo == "Paycheck" }.isReconciled)
        assertTrue(!rows.single { it.memo == "Coffee" }.isReconciled, "unticked rows stay open")
    }

    @Test
    fun `select all and clear all move the cleared balance`() {
        startSession(statementBalance = 57_500)
        compose.onNode(hasClickAction() and hasText("Select All")).performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("$575.00") && shown("$0.00") }   // 100 + 500 - 25
        finish().assertIsEnabled()

        compose.onNode(hasClickAction() and hasText("Clear All")).performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("$475.00") }                     // difference back to 575 - 100
        finish().assertIsNotEnabled()
    }

    @Test
    fun `a zero difference with nothing ticked still can't be finished`() {
        startSession(statementBalance = 10_000)
        compose.onNodeWithText("$0.00").assertExists()
        finish().assertIsNotEnabled()
    }

    @Test
    fun `cancelling leaves the screen and abandons the session`() {
        startSession(statementBalance = 60_000)
        compose.onNodeWithContentDescription("Cancel").performClick()
        assertEquals(1, backs)
        assertEquals(false, viewModel.uiState.value.isActive)
        assertEquals(0, completes)
    }

    @Test
    fun `an account with nothing left to reconcile says so`() {
        val empty = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = "Empty")) }
        viewModel.startReconciliation(empty, LocalDate(2026, 11, 30), 0)
        compose.setContent { MaterialTheme { ReconcileScreen(viewModel, "Empty", {}, {}) } }
        compose.onNodeWithText("No unreconciled transactions").assertExists()
    }

    // --- start dialog ---

    private var started: Pair<LocalDate, Long>? = null
    private var dismissed = false

    private fun showStartDialog() = compose.setContent {
        MaterialTheme { ReconcileStartDialog(onDismiss = { dismissed = true }, onStart = { d, b -> started = d to b }) }
    }

    private fun balanceField() = compose.onNode(hasSetTextAction() and hasText("Statement Ending Balance"))
    private fun start() = compose.onNode(hasClickAction() and hasText("Start"))

    @Test
    fun `the start dialog needs a valid balance`() {
        showStartDialog()
        start().assertIsNotEnabled()
        balanceField().performTextInput("12.3.4")
        start().assertIsNotEnabled()
        balanceField().performTextClearance()
        balanceField().performTextInput("abc")
        start().assertIsNotEnabled()
        assertNull(started)
    }

    @Test
    fun `the start dialog passes today's date and the balance in cents`() {
        showStartDialog()
        balanceField().performTextInput("1,234.56")
        start().assertIsEnabled().performClick()
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        assertEquals(today to 123_456L, started)
    }

    @Test
    fun `a negative statement balance is kept negative`() {
        showStartDialog()
        balanceField().performTextInput("-50.05")
        start().performClick()
        assertEquals(-5_005L, started?.second)
    }

    @Test
    fun `the statement date can be picked instead of always being today`() {
        showStartDialog()
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val lastMonth = today.minus(1, DateTimeUnit.MONTH)
        compose.onNodeWithContentDescription("Select date").performClick()
        compose.onNodeWithText("<").performClick()
        compose.onNodeWithText("15").performClick()
        compose.onNodeWithText("OK").performClick()
        balanceField().performTextInput("10.00")
        start().performClick()
        assertEquals(LocalDate(lastMonth.year, lastMonth.month, 15) to 1_000L, started)
    }

    @Test
    fun `a credit card asks for the amount owed and records it as a negative balance`() {
        compose.setContent {
            MaterialTheme {
                ReconcileStartDialog(onDismiss = {}, onStart = { d, b -> started = d to b }, isCreditCard = true)
            }
        }
        val owed = compose.onNode(hasSetTextAction() and hasText("Statement Balance Owed"))
        owed.performTextInput("250.00")
        start().performClick()
        assertEquals(-25_000L, started?.second, "a card's positive statement balance is money owed")
    }

    @Test
    fun `a credit card statement showing a credit is recorded as a positive balance`() {
        compose.setContent {
            MaterialTheme {
                ReconcileStartDialog(onDismiss = {}, onStart = { d, b -> started = d to b }, isCreditCard = true)
            }
        }
        compose.onNode(hasSetTextAction() and hasText("Statement Balance Owed")).performTextInput("-12.34")
        start().performClick()
        assertEquals(1_234L, started?.second)
    }

    @Test
    fun `cancel closes the start dialog without starting`() {
        showStartDialog()
        compose.onNode(hasClickAction() and hasText("Cancel")).performClick()
        assertTrue(dismissed)
        assertNull(started)
    }
}
