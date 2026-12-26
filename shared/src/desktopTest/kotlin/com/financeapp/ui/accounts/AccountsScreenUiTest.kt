package com.financeapp.ui.accounts

import com.financeapp.domain.time.toStoredMillis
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
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

@OptIn(ExperimentalCoroutinesApi::class)
class AccountsScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var vm: AccountsViewModel

    /** Waits for asynchronously loaded content (repositories that hop to Dispatchers.IO). */
    private fun waitForText(text: String, substring: Boolean = false) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        vm = AccountsViewModel(accounts)
        startKoin { modules(module { single { vm } }) }
    }

    @After
    fun teardown() {
        stopKoin()
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private val clicked = mutableListOf<Long>()
    private fun show() = compose.setContent { MaterialTheme { AccountsScreen(onAccountClick = { clicked += it }) } }

    private fun account(name: String, type: AccountType = AccountType.CHECKING, institution: String? = null) =
        runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = name, type = type, institution = institution)) }

    private fun txn(accountId: Long, cents: Long, cleared: Boolean = true) = runBlocking {
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, amount = cents, isCleared = cleared))
    }

    private fun savedAccounts() = runBlocking { accounts.getAllAccounts().first() }

    @Test
    fun `no accounts shows the getting-started prompt`() {
        show()

        waitForText("No accounts yet")
        compose.onNodeWithText("Add Account").performClick()
        compose.onNodeWithText("Account Name").assertExists()
    }

    @Test
    fun `net worth sums positive and negative balances to the cent`() {
        txn(account("Checking"), 123_456_789)
        txn(account("Visa", AccountType.CREDIT_CARD), -50_025)
        show()

        waitForText("Net Worth")
        compose.onNodeWithText("$1,234,067.64").assertExists()
        compose.onNodeWithText("$1,234,567.89").assertExists()
    }

    @Test
    fun `a negative balance shows a minus sign`() {
        txn(account("Visa", AccountType.CREDIT_CARD), -50_025)
        show()

        waitForText("Visa")
        compose.onAllNodesWithText("-$500.25").assertCountEquals(2) // the card and net worth
    }

    @Test
    fun `the cleared balance is shown only when it differs from the balance`() {
        val checking = account("Checking")
        txn(checking, 10_000, cleared = true)
        txn(checking, -2_550, cleared = false)
        val savings = account("Savings", AccountType.SAVINGS)
        txn(savings, 5_000, cleared = true)
        show()

        waitForText("Checking")
        compose.onNodeWithText("Cleared: $100.00").assertExists()
        compose.onAllNodesWithText("Cleared:", substring = true).assertCountEquals(1)
    }

    @Test
    fun `accounts are grouped under their type headers with the institution shown`() {
        account("Everyday", AccountType.CHECKING, institution = "Chase")
        account("Brokerage", AccountType.INVESTMENT)
        show()

        waitForText("Everyday")
        compose.onNodeWithText("Checking").assertExists()
        compose.onNodeWithText("Investments").assertExists()
        compose.onNodeWithText("Chase").assertExists()
        compose.onNodeWithText("Savings").assertDoesNotExist()
    }

    @Test
    fun `clicking an account opens it by id`() {
        val id = account("Everyday")
        show()

        waitForText("Everyday")
        compose.onNodeWithText("Everyday").performClick()

        assertEquals(listOf(id), clicked)
    }

    @Test
    fun `adding an account saves name, type and blank optional fields as null`() {
        show()
        compose.onNodeWithContentDescription("Add Account").performClick()

        compose.onNodeWithText("Account Name").performTextInput("Rainy day")
        compose.onNodeWithText("Checking").performClick()
        compose.onNodeWithText("Savings").performClick()
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { savedAccounts().isNotEmpty() }
        val saved = savedAccounts().single()
        assertEquals("Rainy day", saved.name)
        assertEquals(AccountType.SAVINGS, saved.type)
        assertNull(saved.institution)
        assertNull(saved.accountNumber)
    }

    @Test
    fun `institution and account number are saved when entered`() {
        show()
        compose.onNodeWithContentDescription("Add Account").performClick()

        compose.onNodeWithText("Account Name").performTextInput("Card")
        compose.onNodeWithText("Institution (optional)").performTextInput("Amex")
        compose.onNodeWithText("Account Number (optional)").performTextInput("1009")
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { savedAccounts().isNotEmpty() }
        val saved = savedAccounts().single()
        assertEquals("Amex", saved.institution)
        assertEquals("1009", saved.accountNumber)
        assertEquals(AccountType.CHECKING, saved.type)
    }

    @Test
    fun `the add button is disabled without a name`() {
        show()
        compose.onNodeWithContentDescription("Add Account").performClick()

        compose.onNodeWithText("Add").assertIsNotEnabled()
    }

    @Test
    fun `deleting asks for confirmation and cancel keeps the account`() {
        account("Everyday")
        show()
        waitForText("Everyday")

        compose.onNodeWithContentDescription("Delete account").performClick()
        compose.onNodeWithText("Delete Account").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertEquals(listOf("Everyday"), savedAccounts().map { it.name })
    }

    @Test
    fun `confirming the delete removes the account and its transactions`() {
        val id = account("Everyday")
        txn(id, -1_000)
        show()
        waitForText("Everyday")

        compose.onNodeWithContentDescription("Delete account").performClick()
        compose.onNodeWithText("Delete").performClick()

        compose.waitUntil(UI_WAIT_MS) { savedAccounts().isEmpty() }
        assertEquals(0L, runBlocking { accounts.getAccountBalance(id) })
    }

    @Test
    fun `the add dialog offers an opening balance`() {
        show()
        compose.onNodeWithContentDescription("Add Account").performClick()

        compose.onNodeWithText("opening balance", substring = true, ignoreCase = true).assertExists()
    }

    @Test
    fun `an opening balance entered when adding an account becomes its starting balance`() {
        show()
        compose.onNodeWithContentDescription("Add Account").performClick()
        compose.onNode(hasSetTextAction() and hasText("Account Name")).performTextInput("Savings")
        compose.onNode(hasSetTextAction() and hasText("opening balance", substring = true, ignoreCase = true))
            .performTextInput("1,250.75")
        compose.onNode(hasClickAction() and hasText("Add")).performClick()

        compose.waitUntil(5_000) { savedAccounts().any { it.name == "Savings" } }
        val id = savedAccounts().single { it.name == "Savings" }.id
        compose.waitUntil(5_000) { runBlocking { accounts.getAccountBalance(id) } == 125_075L }
        val opening = runBlocking { transactions.getTransactionsByAccount(id).first() }.single()
        assertEquals("Opening Balance", opening.memo)
        assertTrue(opening.isCleared, "the opening balance counts toward the cleared balance")
    }

    @Test
    fun `an unparseable opening balance blocks Add instead of creating a zero balance`() {
        show()
        compose.onNodeWithContentDescription("Add Account").performClick()
        compose.onNode(hasSetTextAction() and hasText("Account Name")).performTextInput("Savings")
        compose.onNode(hasSetTextAction() and hasText("opening balance", substring = true, ignoreCase = true))
            .performTextInput("12,50")
        compose.onNode(hasClickAction() and hasText("Add")).assertIsNotEnabled()
    }

    // TODO 3.6: tax-advantaged (IRA/401k) investment accounts

    @Test
    fun `an investment account can be added as tax-advantaged, and the choice is offered only for investments`() {
        show()
        compose.onNodeWithContentDescription("Add Account").performClick()
        compose.onNodeWithText("Tax-advantaged (IRA/401k)").assertDoesNotExist()

        compose.onNodeWithText("Account Name").performTextInput("Roth IRA")
        compose.onNodeWithText("Checking").performClick()
        compose.onNodeWithText("Investment").performClick()
        compose.onNodeWithText("Tax-advantaged (IRA/401k)").performClick()
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { savedAccounts().isNotEmpty() }
        val saved = savedAccounts().single()
        assertEquals(AccountType.INVESTMENT, saved.type)
        assertTrue(saved.isTaxAdvantaged)
    }

    @Test
    fun `an investment account is taxable unless marked when added`() {
        show()
        compose.onNodeWithContentDescription("Add Account").performClick()
        compose.onNodeWithText("Account Name").performTextInput("Brokerage")
        compose.onNodeWithText("Checking").performClick()
        compose.onNodeWithText("Investment").performClick()
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { savedAccounts().isNotEmpty() }
        assertFalse(savedAccounts().single().isTaxAdvantaged)
    }

    @Test
    fun `an existing investment account can be marked tax-advantaged and unmarked in its edit dialog`() {
        account("Rollover", AccountType.INVESTMENT)
        show()
        waitForText("Rollover")
        compose.onNodeWithText("Tax-advantaged (IRA/401k)").assertDoesNotExist()

        compose.onNodeWithContentDescription("Edit account").performClick()
        compose.onNodeWithText("Edit Account").assertExists()
        compose.onNodeWithText("Tax-advantaged (IRA/401k)").performClick()
        compose.onNodeWithText("Save").performClick()

        compose.waitUntil(UI_WAIT_MS) { savedAccounts().single().isTaxAdvantaged }
        waitForText("Tax-advantaged (IRA/401k)")

        compose.onNodeWithContentDescription("Edit account").performClick()
        compose.onNode(
            SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Checkbox)
        ).performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(UI_WAIT_MS) { !savedAccounts().single().isTaxAdvantaged }
        assertEquals("Rollover", savedAccounts().single().name)
    }

    @Test
    fun `an account's name can be changed in its edit dialog, and only investment accounts offer the tax choice`() {
        account("Everyday")
        show()
        waitForText("Everyday")

        compose.onNodeWithContentDescription("Edit account").performClick()
        compose.onNodeWithText("Tax-advantaged (IRA/401k)").assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("Everyday")).performTextReplacement("Main checking")
        compose.onNodeWithText("Save").performClick()

        compose.waitUntil(UI_WAIT_MS) { savedAccounts().single().name == "Main checking" }
    }

    @Test
    fun `deleting an account lists everything that goes with it`() {
        val brokerage = account("Brokerage", AccountType.INVESTMENT)
        txn(brokerage, 1_000)
        runBlocking {
            val investments = com.financeapp.data.repository.InvestmentRepositoryImpl(database, dispatcher)
            val holding = investments.addHoldingPurchase(
                brokerage, "VTI", null, 10.0, 100_000, com.financeapp.test.testDate(2023, 1, 5).toStoredMillis(), null, null, paidFromCash = false
            )
            investments.sellShares(holding, 4.0, 50_000, com.financeapp.test.testDate(2024, 3, 1).toStoredMillis(), depositToCash = true)
        }
        val expected = runBlocking { accounts.getDeletionSummary(brokerage) }
        assertEquals(1, expected.holdings)
        assertEquals(1, expected.recordedSales)
        assertEquals(2, expected.transactions) // the one above and the sale's cash
        show()
        waitForText("Brokerage")
        compose.onNodeWithContentDescription("Delete account").performClick()

        waitForText("2 transactions", substring = true)
        compose.onNodeWithText("1 holding", substring = true).assertExists()
        compose.onNodeWithText("1 purchase lot", substring = true).assertExists()
        compose.onNodeWithText("1 recorded sale", substring = true).assertExists()
        compose.onNodeWithText("scheduled", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertTrue(savedAccounts().isEmpty())
    }
}
