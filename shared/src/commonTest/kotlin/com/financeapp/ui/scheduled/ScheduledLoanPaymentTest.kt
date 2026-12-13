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
}
