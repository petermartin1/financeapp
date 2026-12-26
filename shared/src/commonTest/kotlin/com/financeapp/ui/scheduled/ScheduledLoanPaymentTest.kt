package com.financeapp.ui.scheduled

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.LoanRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.ScheduledTransactionRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.LoanTerms
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** TODO 2.9: a scheduled loan payment splits itself into principal/interest(/escrow) when entered. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScheduledLoanPaymentTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var loans: LoanRepositoryImpl
    private var loan = 0L
    private var checking = 0L

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        loans = LoanRepositoryImpl(database, dispatcher)
        runBlocking {
            loan = accounts.insertAccountWithOpeningBalance(
                TestDataFactory.createTestAccount(name = "Car loan", type = AccountType.LOAN), -300_000L, LocalDate(2023, 12, 1)
            )
            checking = accounts.insertAccountWithOpeningBalance(
                TestDataFactory.createTestAccount(name = "Checking", type = AccountType.CHECKING), 1_000_000L, LocalDate(2023, 12, 1)
            )
            loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1, escrowCents = 5_000L))
        }
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun vm(withLoans: Boolean = true) = ScheduledViewModel(
        scheduled, transactions, accounts, PayeeRepositoryImpl(database, dispatcher), if (withLoans) loans else null
    )

    @Test
    fun `entering a due loan payment splits each month by the amortization until the loan is paid off`() = runBlocking<Unit> {
        val id = loans.schedulePayment(loan, checking, LocalDate(2024, 1, 1))
        val vm = vm()

        vm.enterDueTransactions().join()

        // Jan: 1,500 interest + 118,410 principal (owed 181,590); Feb: 908 + 119,002 (owed 62,588);
        // Mar: 313 interest + the last 62,588. Each month also moves 50.00 escrow.
        assertEquals(0L, accounts.getAccountBalance(loan), "paid off exactly, never overpaid")
        val loanRows = transactions.getTransactionsByAccount(loan).first()
        assertEquals(listOf(-1_500L, -908L, -313L), loanRows.filter { it.memo == "Interest" }.sortedBy { it.date }.map { it.amount })
        assertEquals(3, loanRows.count { it.memo == "Escrow" && it.amount == -5_000L })
        assertEquals(1_000_000L - (124_910L + 124_910L + 67_901L), accounts.getAccountBalance(checking))
        assertEquals(3, vm.uiState.value.lastEnteredCount)
        assertFalse(assertNotNull(scheduled.getScheduledTransactionById(id)).isActive, "a paid-off loan's schedule stops")
        vm.cleanup()
    }

    @Test
    fun `entering twice never pays a loan twice`() = runBlocking<Unit> {
        loans.saveTerms(LoanTerms(loan, 6_000, 2_000L, 1)) // small payment: many months due, not paid off yet
        val id = loans.schedulePayment(loan, checking, LocalDate(2024, 1, 1))
        val vm = vm()
        vm.enterDueTransactions().join()
        assertTrue(vm.uiState.value.lastEnteredCount!! > 30)
        val after = accounts.getAccountBalance(checking)
        val count = transactions.getTransactionsByAccount(checking).first().size

        // Simulate a crash before the schedule advanced: rewind it, then enter again.
        scheduled.updateScheduledTransactionNextDate(id, LocalDate(2024, 1, 1).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds())
        vm.enterDueTransactions().join()

        assertEquals(after, accounts.getAccountBalance(checking))
        assertEquals(count, transactions.getTransactionsByAccount(checking).first().size)
        vm.cleanup()
    }

    @Test
    fun `without the loan repository a loan schedule is left alone rather than posted unsplit`() = runBlocking<Unit> {
        val id = loans.schedulePayment(loan, checking, LocalDate(2024, 1, 1))
        val vm = vm(withLoans = false)
        vm.enterDueTransactions().join()
        assertEquals(1_000_000L, accounts.getAccountBalance(checking))
        assertEquals(LocalDate(2024, 1, 1), scheduled.getScheduledTransactionById(id)!!.nextDate)
        assertTrue(scheduled.getScheduledTransactionById(id)!!.isActive)
        vm.cleanup()
    }

    @Test
    fun `a payment due before the loan started is passed over, not taken as paid off`() = runBlocking<Unit> {
        val newLoan = accounts.insertAccountWithOpeningBalance(
            TestDataFactory.createTestAccount(name = "New loan", type = AccountType.LOAN), -300_000L, LocalDate(2024, 1, 10)
        )
        loans.saveTerms(LoanTerms(newLoan, 6_000, 2_000L, 1))
        val id = loans.schedulePayment(newLoan, checking, LocalDate(2024, 1, 1))
        val vm = vm()

        vm.enterDueTransactions().join()

        assertTrue(scheduled.getScheduledTransactionById(id)!!.isActive, "the loan is owed, so its schedule goes on")
        val payments = transactions.getTransactionsByAccount(checking).first().filter { it.amount == -2_000L }.map { it.date }
        assertEquals(LocalDate(2024, 2, 1), payments.min(), "the first payment is after the loan started")
        vm.cleanup()
    }

    @Test
    fun `a loan with no opening balance yet keeps its schedule`() = runBlocking<Unit> {
        val empty = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Empty loan", type = AccountType.LOAN))
        loans.saveTerms(LoanTerms(empty, 6_000, 2_000L, 1))
        val id = loans.schedulePayment(empty, checking, LocalDate(2024, 1, 1))
        val vm = vm()
        vm.enterDueTransactions().join()
        assertTrue(scheduled.getScheduledTransactionById(id)!!.isActive)
        assertEquals(1_000_000L, accounts.getAccountBalance(checking))
        vm.cleanup()
    }

    private suspend fun checkingRow(amount: Long, date: LocalDate, importId: String? = "FIT1") = transactions.insertTransaction(
        TestDataFactory.createTestTransaction(accountId = checking, amount = amount, date = date, importId = importId)
    )

    @Test
    fun `a loan payment the bank import already brought in becomes the payment instead of a second one`() = runBlocking<Unit> {
        loans.schedulePayment(loan, checking, LocalDate(2024, 1, 1))
        val bankRow = checkingRow(-124_910L, LocalDate(2024, 1, 3))
        val vm = vm()

        vm.enterDueTransactions().join()

        assertEquals(1_000_000L - (124_910L + 124_910L + 67_901L), accounts.getAccountBalance(checking), "January is paid once")
        assertEquals(0L, accounts.getAccountBalance(loan), "and still pays the loan down")
        val row = transactions.getTransactionById(bankRow)!!
        assertNotNull(row.transferId, "the bank's row is the paying side")
        assertEquals("FIT1", row.importId)
        assertEquals(LocalDate(2024, 1, 3), row.date)
        val interest = transactions.getTransactionsByAccount(loan).first().filter { it.memo == "Interest" }
        assertEquals(listOf(-1_500L, -908L, -313L), interest.sortedBy { it.date }.map { it.amount })
        vm.cleanup()
    }

    @Test
    fun `an imported loan payment the user already split is left as it is`() = runBlocking<Unit> {
        loans.saveTerms(LoanTerms(loan, 6_000, 2_000L, 1))
        loans.schedulePayment(loan, checking, LocalDate(2024, 1, 1))
        val bankRow = checkingRow(-2_000L, LocalDate(2024, 1, 3))
        com.financeapp.data.repository.TagRepositoryImpl(database, dispatcher).setSplitsForTransaction(
            bankRow, listOf(
                com.financeapp.domain.model.SplitItem(transactionId = bankRow, categoryId = null, amount = -1_500L, memo = null),
                com.financeapp.domain.model.SplitItem(transactionId = bankRow, categoryId = null, amount = -500L, memo = null)
            )
        )
        val vm = vm()
        vm.enterDueTransactions().join()

        val january = transactions.getTransactionsByAccount(checking).first().filter { it.date.year == 2024 && it.date.monthNumber == 1 }
        assertEquals(listOf(bankRow), january.map { it.id })
        assertEquals(null, january.single().transferId)
        vm.cleanup()
    }

    @Test
    fun `a transfer of the same amount to another account is not the loan payment`() = runBlocking<Unit> {
        val savings = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Savings", type = AccountType.SAVINGS))
        loans.schedulePayment(loan, checking, LocalDate(2024, 1, 1))
        transactions.createTransfer(checking, savings, 124_910L, LocalDate(2024, 1, 1), null, "Checking", "Savings")
        val vm = vm()
        vm.enterDueTransactions().join()
        assertEquals(0L, accounts.getAccountBalance(loan))
        assertEquals(1_000_000L - 124_910L - (124_910L + 124_910L + 67_901L), accounts.getAccountBalance(checking))
        vm.cleanup()
    }

    @Test
    fun `a payment recorded by hand counts as the scheduled one`() = runBlocking<Unit> {
        loans.saveTerms(LoanTerms(loan, 6_000, 2_000L, 1))
        loans.schedulePayment(loan, checking, LocalDate(2024, 1, 1))
        loans.recordPayment(loan, checking, LocalDate(2023, 12, 30), 2_000L, 1_500L)
        val vm = vm()
        vm.enterDueTransactions().join()
        val payments = transactions.getTransactionsByAccount(checking).first().filter { it.amount == -2_000L }.map { it.date }.sorted()
        assertEquals(listOf(LocalDate(2023, 12, 30), LocalDate(2024, 2, 1)), payments.take(2))
        vm.cleanup()
    }
}
