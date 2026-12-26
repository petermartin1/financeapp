package com.financeapp.ui.accounts

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.LoanRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import com.financeapp.ui.UI_WAIT_MS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals

/** TODO 2.3: loan/mortgage accounts from the Accounts screen, headless. */
@OptIn(ExperimentalCoroutinesApi::class)
class LoanDetailsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var loans: LoanRepositoryImpl
    private lateinit var vm: AccountsViewModel

    @Before
    fun setup() {
        Dispatchers.setTestMain(Dispatchers.Unconfined)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, Dispatchers.Unconfined)
        accounts = AccountRepositoryImpl(database, Dispatchers.Unconfined)
        loans = LoanRepositoryImpl(database, Dispatchers.Unconfined, onChanged = { accounts.notifyBalancesChanged() })
        vm = AccountsViewModel(accounts)
        stopKoin()
        startKoin {
            modules(module {
                single { vm }
                factory { LoanViewModel(loans, accounts, today = { LocalDate(2026, 12, 12) }) }
            })
        }
    }

    @After
    fun teardown() {
        stopKoin()
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun show() = compose.setContent { MaterialTheme { AccountsScreen(onAccountClick = {}) } }
    private fun waitForText(text: String, substring: Boolean = false) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))

    @Test
    fun `adding a loan records the amount owed as a negative balance against net worth`() {
        show()
        compose.onNodeWithContentDescription("Add Account").performClick()
        field("Account Name").performTextInput("Mortgage")
        compose.onNodeWithText("Checking").performClick()
        compose.onNodeWithText("Loan / Mortgage").performClick()
        field("Amount Owed (opening balance)").performTextInput("250,000")
        compose.onNode(hasClickAction() and hasText("Add")).performClick()

        compose.waitUntil(UI_WAIT_MS) { runBlocking { accounts.getAllAccounts().first() }.any { it.name == "Mortgage" } }
        val loan = runBlocking { accounts.getAllAccounts().first() }.single()
        assertEquals(AccountType.LOAN, loan.type)
        compose.waitUntil(UI_WAIT_MS) { runBlocking { accounts.getAccountBalance(loan.id) } == -25_000_000L }
        waitForText("Loans")
        compose.onAllNodesWithText("-$250,000.00").assertCountEquals(2) // the card and net worth
    }

    @Test
    fun `entering loan terms shows the payment split and payoff, and a payment can be recorded`() {
        val loan = runBlocking {
            accounts.insertAccountWithOpeningBalance(
                TestDataFactory.createTestAccount(name = "Mortgage", type = AccountType.LOAN), -20_000_000L, LocalDate(2026, 1, 1)
            )
        }
        val checking = runBlocking {
            accounts.insertAccountWithOpeningBalance(
                TestDataFactory.createTestAccount(name = "Everyday", type = AccountType.CHECKING), 500_000L, LocalDate(2026, 1, 1)
            )
        }
        show()
        waitForText("Mortgage")
        compose.onAllNodesWithContentDescription("Loan details").assertCountEquals(1) // only on the loan
        compose.onNodeWithContentDescription("Loan details").performClick()

        waitForText("Owed: $200,000.00")
        field("Interest rate (%)").performTextInput("6")
        field("Monthly payment (principal + interest)").performTextInput("1,199.10")
        compose.onNodeWithText("Save terms").performClick()

        waitForText("Interest: $1,000.00")
        compose.onNodeWithText("Principal: $199.10").assertExists()
        compose.onNodeWithText("Next payment Jan 1, 2027: $1,199.10").assertExists()
        compose.onNodeWithText("Payoff: Jan 1, 2057 (361 payments)").assertExists()
        compose.onNodeWithText("1. Jan 1, 2027").assertExists()

        field("Extra principal each month").performTextInput("200")
        waitForText("With extra: payoff", substring = true)

        compose.onNodeWithText("Record payment").performClick()
        compose.waitUntil(UI_WAIT_MS) { runBlocking { accounts.getAccountBalance(loan) } == -20_000_000L + 19_910L }
        assertEquals(500_000L - 119_910L, runBlocking { accounts.getAccountBalance(checking) })
        waitForText("Owed: $199,800.90")
    }

    @Test
    fun `a payment that doesn't cover the interest is refused with an explanation`() {
        runBlocking {
            accounts.insertAccountWithOpeningBalance(
                TestDataFactory.createTestAccount(name = "Mortgage", type = AccountType.LOAN), -20_000_000L, LocalDate(2026, 1, 1)
            )
        }
        show()
        waitForText("Mortgage")
        compose.onNodeWithContentDescription("Loan details").performClick()
        waitForText("Owed: $200,000.00")
        field("Interest rate (%)").performTextInput("6")
        field("Monthly payment (principal + interest)").performTextInput("900")
        compose.onNodeWithText("Save terms").performClick()
        waitForText("never be paid off", substring = true)
        compose.onNodeWithText("Save terms").assertExists()
    }

    // --- TODO 2.9 ---

    private fun loanAndChecking(): Pair<Long, Long> = runBlocking {
        accounts.insertAccountWithOpeningBalance(
            TestDataFactory.createTestAccount(name = "Mortgage", type = AccountType.LOAN), -20_000_000L, LocalDate(2026, 1, 1)
        ) to accounts.insertAccountWithOpeningBalance(
            TestDataFactory.createTestAccount(name = "Everyday", type = AccountType.CHECKING), 500_000L, LocalDate(2026, 1, 1)
        )
    }

    @Test
    fun `escrow is entered with the terms and included in the payment`() {
        val (loan, checking) = loanAndChecking()
        show()
        waitForText("Mortgage")
        compose.onNodeWithContentDescription("Loan details").performClick()
        waitForText("Owed: $200,000.00")
        field("Interest rate (%)").performTextInput("6")
        field("Monthly payment (principal + interest)").performTextInput("1,199.10")
        field("Escrow each month (taxes, insurance)").performTextInput("450")
        compose.onNodeWithText("Save terms").performClick()

        waitForText("Escrow: $450.00")
        compose.onNodeWithText("Next payment Jan 1, 2027: $1,649.10").assertExists()
        compose.onNodeWithText("Record payment").performClick()
        compose.waitUntil(UI_WAIT_MS) { runBlocking { accounts.getAccountBalance(checking) } == 500_000L - 164_910L }
        assertEquals(-20_000_000L + 19_910L, runBlocking { accounts.getAccountBalance(loan) })
    }

    @Test
    fun `a rate change is added, listed and changes the schedule`() {
        val (loan, _) = loanAndChecking()
        runBlocking { loans.saveTerms(com.financeapp.domain.model.LoanTerms(loan, 6_000, 119_910L, 1)) }
        show()
        waitForText("Mortgage")
        compose.onNodeWithContentDescription("Loan details").performClick()
        waitForText("Interest: $1,000.00")

        field("Rate change date (YYYY-MM-DD)").performTextInput("2027-03-01")
        field("New rate (%)").performTextInput("7.2")
        compose.onNodeWithText("Add rate change").performScrollTo().performClick()

        waitForText("From Mar 1, 2027: 7.2%")
        compose.waitUntil(UI_WAIT_MS) { runBlocking { loans.getRateChanges(loan) }.size == 1 }
        compose.onNodeWithContentDescription("Remove rate change from Mar 1, 2027").performScrollTo().performClick()
        compose.waitUntil(UI_WAIT_MS) { runBlocking { loans.getRateChanges(loan) }.isEmpty() }
    }

    @Test
    fun `the payment can be scheduled from the dialog and stopped`() {
        val (loan, checking) = loanAndChecking()
        runBlocking { loans.saveTerms(com.financeapp.domain.model.LoanTerms(loan, 6_000, 119_910L, 1)) }
        show()
        waitForText("Mortgage")
        compose.onNodeWithContentDescription("Loan details").performClick()
        waitForText("Interest: $1,000.00")

        compose.onNodeWithText("Schedule monthly payment").performClick()
        waitForText("Scheduled from Everyday, next Jan 1, 2027", substring = true)
        assertEquals(checking, runBlocking { loans.getScheduledPayment(loan) }?.fromAccountId)

        compose.onNodeWithText("Stop schedule").performClick()
        compose.waitUntil(UI_WAIT_MS) { runBlocking { loans.getScheduledPayment(loan) } == null }
    }

    @Test
    fun `the open loan dialog holds off the idle auto-lock`() {
        loanAndChecking()
        val busy = mutableListOf<Boolean>()
        compose.setContent { MaterialTheme { AccountsScreen(onAccountClick = {}, onBusyChange = { busy += it }) } }
        waitForText("Mortgage")
        compose.onNodeWithContentDescription("Loan details").performClick()
        waitForText("Owed: $200,000.00")
        assertEquals(listOf(true), busy)
        compose.onNodeWithText("Close").performClick()
        compose.waitUntil(UI_WAIT_MS) { busy == listOf(true, false) }
    }

    @Test
    fun `typing the months left while editing clears the old payment and recalculates it`() {
        val (loan, _) = loanAndChecking()
        runBlocking { loans.saveTerms(com.financeapp.domain.model.LoanTerms(loan, 6_000, 119_910L, 1)) }
        show()
        waitForText("Mortgage")
        compose.onNodeWithContentDescription("Loan details").performClick()
        waitForText("Edit terms")
        compose.onNodeWithText("Edit terms").performClick()

        field("Or months left (calculates the payment)").performTextInput("120")
        compose.onNodeWithText("1199.10").assertDoesNotExist()
        compose.onNodeWithText("Save terms").performClick()

        compose.waitUntil(UI_WAIT_MS) { runBlocking { loans.getTerms(loan) }?.monthlyPaymentCents != 119_910L }
        waitForText("(120 payments)", substring = true)
    }
}
