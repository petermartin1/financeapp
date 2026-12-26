package com.financeapp.ui.accounts

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CompletableDeferred
import com.financeapp.domain.repository.LoanRepository
import com.financeapp.domain.loans.Amortization
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.LoanRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.LoanRateChange
import com.financeapp.domain.model.LoanTerms
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TODO 2.3: the loan details view model (terms entry, payoff projection, recording payments). */
@OptIn(ExperimentalCoroutinesApi::class)
class LoanViewModelTest {
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var loans: LoanRepositoryImpl
    private lateinit var vm: LoanViewModel
    private val today = LocalDate(2026, 12, 12)

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(Dispatchers.Unconfined)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, Dispatchers.Unconfined)
        accounts = AccountRepositoryImpl(database, Dispatchers.Unconfined)
        loans = LoanRepositoryImpl(database, Dispatchers.Unconfined)
        vm = LoanViewModel(loans, accounts, today = { today })
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun loanAccount(owed: Long = 20_000_000L) = runBlocking {
        accounts.insertAccountWithOpeningBalance(
            TestDataFactory.createTestAccount(name = "Mortgage", type = AccountType.LOAN), -owed, LocalDate(2026, 1, 1)
        )
    }

    private fun checking() = runBlocking {
        accounts.insertAccountWithOpeningBalance(
            TestDataFactory.createTestAccount(name = "Checking", type = AccountType.CHECKING), 500_000L, LocalDate(2026, 1, 1)
        )
    }

    @Test
    fun `loading a loan without terms shows the owed balance and asks for terms`() {
        val loan = loanAccount()
        vm.load(loan)
        val s = vm.uiState.value
        assertFalse(s.isLoading)
        assertEquals("Mortgage", s.accountName)
        assertEquals(20_000_000L, s.owedCents)
        assertNull(s.terms)
        assertNull(s.projection)
    }

    @Test
    fun `saving terms projects the payoff from the next payment date`() {
        val loan = loanAccount()
        vm.load(loan)
        assertTrue(vm.saveTerms(rateText = "6", paymentText = "1,199.10", termMonthsText = "", paymentDayText = "1"))

        val s = vm.uiState.value
        assertEquals(LoanTerms(loan, 6_000, 119_910L, 1), s.terms)
        val p = assertNotNull(s.projection)
        assertEquals(LocalDate(2027, 1, 1), p.rows.first().date)
        assertEquals(100_000L, p.rows.first().interestCents)
        assertEquals(19_910L, p.rows.first().principalCents)
        assertEquals(361, p.paymentCount, "the quoted payment is rounded down, so a $1.05 361st payment remains")
        assertNull(s.error)
    }

    @Test
    fun `a blank payment is calculated from the remaining term`() {
        val loan = loanAccount()
        vm.load(loan)
        assertTrue(vm.saveTerms(rateText = "6", paymentText = "", termMonthsText = "360", paymentDayText = "1"))
        assertEquals(119_911L, vm.uiState.value.terms?.monthlyPaymentCents)
        assertEquals(360, vm.uiState.value.projection?.paymentCount)
    }

    @Test
    fun `invalid terms are rejected with a message and nothing is saved`() {
        val loan = loanAccount()
        vm.load(loan)
        assertFalse(vm.saveTerms("abc", "1199.10", "", "1"))
        assertNotNull(vm.uiState.value.error)
        assertFalse(vm.saveTerms("6", "", "", "1"), "needs a payment or a term")
        assertFalse(vm.saveTerms("6", "1199.10", "", "0"))
        assertFalse(vm.saveTerms("6", "1000.00", "", "1"), "a payment that doesn't cover the interest never pays off")
        assertTrue(vm.uiState.value.error!!.contains("interest", ignoreCase = true))
        assertNull(runBlocking { loans.getTerms(loan) })
    }

    @Test
    fun `extra principal shows an earlier payoff and the interest saved`() {
        val loan = loanAccount()
        runBlocking { loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1)) }
        vm.load(loan)
        vm.setExtraPrincipal("200")
        val s = vm.uiState.value
        val base = assertNotNull(s.projection)
        val extra = assertNotNull(s.extraProjection)
        assertTrue(extra.paymentCount < base.paymentCount)
        assertTrue(s.interestSavedCents > 0)
        assertEquals(base.totalInterestCents - extra.totalInterestCents, s.interestSavedCents)

        vm.setExtraPrincipal("")
        assertNull(vm.uiState.value.extraProjection)
    }

    @Test
    fun `payment accounts exclude the loan itself and other loans`() {
        val loan = loanAccount()
        val chk = checking()
        vm.load(loan)
        assertEquals(listOf(chk), vm.uiState.value.paymentAccounts.map { it.id })
    }

    @Test
    fun `recording the next payment splits it and refreshes the projection`() {
        val loan = loanAccount()
        val chk = checking()
        runBlocking { loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1)) }
        vm.load(loan)

        vm.recordNextPayment(fromAccountId = chk)

        assertEquals(-20_000_000L + 19_910L, runBlocking { accounts.getAccountBalance(loan) })
        assertEquals(500_000L - 119_910L, runBlocking { accounts.getAccountBalance(chk) })
        assertEquals(20_000_000L - 19_910L, vm.uiState.value.owedCents)
        assertNotNull(vm.uiState.value.message)
    }

    @Test
    fun `the final payment is only what is still owed`() {
        val loan = loanAccount(owed = 50_000L)
        val chk = checking()
        runBlocking { loans.saveTerms(LoanTerms(loan, 0, 119_910L, 1)) }
        vm.load(loan)
        vm.recordNextPayment(chk)
        assertEquals(0L, runBlocking { accounts.getAccountBalance(loan) })
        assertEquals(500_000L - 50_000L, runBlocking { accounts.getAccountBalance(chk) })
    }
    // --- TODO 2.9 ---

    @Test
    fun `escrow is saved with the terms and a recorded payment includes it`() {
        val loan = loanAccount()
        val chk = checking()
        vm.load(loan)
        assertTrue(vm.saveTerms("6", "1,199.10", "", "1", escrowText = "450"))
        assertEquals(LoanTerms(loan, 6_000, 119_910L, 1, escrowCents = 45_000L), vm.uiState.value.terms)
        assertEquals(LoanTerms(loan, 6_000, 119_910L, 1, escrowCents = 45_000L), runBlocking { loans.getTerms(loan) })

        vm.recordNextPayment(chk)
        assertEquals(500_000L - 164_910L, runBlocking { accounts.getAccountBalance(chk) })
        assertEquals(-20_000_000L + 19_910L, runBlocking { accounts.getAccountBalance(loan) })
        assertTrue(vm.uiState.value.message!!.contains("$450.00 escrow"), vm.uiState.value.message)
    }

    @Test
    fun `an invalid escrow is refused`() {
        val loan = loanAccount()
        vm.load(loan)
        assertFalse(vm.saveTerms("6", "1,199.10", "", "1", escrowText = "-5"))
        assertFalse(vm.saveTerms("6", "1,199.10", "", "1", escrowText = "abc"))
        assertNull(runBlocking { loans.getTerms(loan) })
    }

    @Test
    fun `a rate change re-projects the schedule from its date and can be removed`() {
        val loan = loanAccount()
        runBlocking { loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1)) }
        vm.load(loan)
        val before = assertNotNull(vm.uiState.value.projection)

        assertTrue(vm.addRateChange(dateText = "2027-03-01", rateText = "7.2", paymentText = ""))
        val s = vm.uiState.value
        assertEquals(listOf(LocalDate(2027, 3, 1)), s.rateChanges.map { it.effectiveDate })
        val after = assertNotNull(s.projection)
        assertEquals(before.rows[1].interestCents, after.rows[1].interestCents, "February is still at 6%")
        assertEquals(119_760L, after.rows[2].interestCents, "March is at 7.2%")
        assertEquals(listOf(7_200), runBlocking { loans.getRateChanges(loan) }.map { it.annualRateMilliPercent })

        vm.deleteRateChange(s.rateChanges.single().id)
        assertTrue(vm.uiState.value.rateChanges.isEmpty())
        assertEquals(before.rows.size, vm.uiState.value.projection?.rows?.size)
    }

    @Test
    fun `a rate change with a new payment uses it, and bad input is refused`() {
        val loan = loanAccount()
        runBlocking { loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1)) }
        vm.load(loan)
        assertTrue(vm.addRateChange("2027-03-01", "7.2", "1,400"))
        assertEquals(140_000L, vm.uiState.value.projection!!.rows[2].paymentCents)

        assertFalse(vm.addRateChange("03/01/2027", "7", ""), "dates are YYYY-MM-DD")
        assertFalse(vm.addRateChange("2027-04-01", "x", ""))
        assertFalse(vm.addRateChange("2027-04-01", "7", "0"))
        assertFalse(vm.addRateChange("2027-03-01", "7", ""), "one change per date")
        assertNotNull(vm.uiState.value.error)
        assertEquals(1, runBlocking { loans.getRateChanges(loan) }.size)
    }

    @Test
    fun `the next payment uses the rate in effect on its date`() {
        val loan = loanAccount()
        runBlocking {
            loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1))
            loans.addRateChange(LoanRateChange(accountId = loan, effectiveDate = LocalDate(2026, 12, 1), annualRateMilliPercent = 3_000))
        }
        vm.load(loan)
        assertEquals(50_000L, vm.uiState.value.projection!!.rows.first().interestCents)
    }

    @Test
    fun `scheduling the payment starts after today and can be stopped`() {
        val loan = loanAccount()
        val chk = checking()
        runBlocking { loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 12)) } // today is Dec 12
        vm.load(loan)
        assertNull(vm.uiState.value.scheduledPayment)

        vm.schedulePayments(chk)
        val scheduled = assertNotNull(vm.uiState.value.scheduledPayment)
        assertEquals(chk, scheduled.fromAccountId)
        assertEquals(LocalDate(2027, 1, 12), scheduled.nextDate, "today's payment may already be recorded by hand")

        vm.cancelScheduledPayments()
        assertNull(vm.uiState.value.scheduledPayment)
        assertNull(runBlocking { loans.getScheduledPayment(loan) })
    }

    @Test
    fun `a second click while a payment is being recorded is ignored`() {
        val loan = loanAccount()
        val chk = checking()
        runBlocking { loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1)) }
        val gate = CompletableDeferred<Unit>()
        val slow = object : LoanRepository by loans {
            override suspend fun recordPayment(
                loanAccountId: Long, fromAccountId: Long, date: LocalDate, paymentCents: Long, interestCents: Long,
                escrowCents: Long, importId: String?
            ) {
                gate.await()
                loans.recordPayment(loanAccountId, fromAccountId, date, paymentCents, interestCents, escrowCents, importId)
            }
        }
        val slowVm = LoanViewModel(slow, accounts, today = { today })
        slowVm.load(loan)

        slowVm.recordNextPayment(chk)
        slowVm.recordNextPayment(chk)
        gate.complete(Unit)

        assertEquals(500_000L - 119_910L, runBlocking { accounts.getAccountBalance(chk) })
        slowVm.cleanup()
    }

    @Test
    fun `the second half of a double-click is ignored even when the first payment is already saved`() {
        val loan = loanAccount()
        val chk = checking()
        runBlocking { loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1)) }
        vm.load(loan)
        vm.recordNextPayment(chk)
        vm.recordNextPayment(chk)
        assertEquals(500_000L - 119_910L, runBlocking { accounts.getAccountBalance(chk) })
    }

    @Test
    fun `months left replace the payment already on file`() {
        val loan = loanAccount()
        vm.load(loan)
        assertTrue(vm.saveTerms("6", "1,199.10", "", "1"))
        assertTrue(vm.saveTerms("6", "1,199.10", "120", "1"))
        assertEquals(Amortization.paymentFor(20_000_000L, 6_000, 120), vm.uiState.value.terms?.monthlyPaymentCents)
        assertEquals(120, vm.uiState.value.projection?.paymentCount)
    }

    @Test
    fun `projected dates return to the payment day after a short month`() {
        val loan = loanAccount()
        runBlocking { loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 31)) }
        val february = LoanViewModel(loans, accounts, today = { LocalDate(2027, 2, 10) })
        february.load(loan)
        assertEquals(
            listOf(LocalDate(2027, 2, 28), LocalDate(2027, 3, 31), LocalDate(2027, 4, 30)),
            february.uiState.value.projection!!.rows.take(3).map { it.date }
        )
        february.cleanup()
    }

    @Test
    fun `another payment can be recorded once the double-click moment has passed`() {
        val loan = loanAccount()
        val chk = checking()
        runBlocking { loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1)) }
        vm.load(loan)
        vm.recordNextPayment(chk)
        assertTrue(vm.uiState.value.isRecordingPayment)
        runBlocking { withTimeout(5_000) { vm.uiState.first { !it.isRecordingPayment } } }
        vm.recordNextPayment(chk)
        assertEquals(500_000L - 2 * 119_910L, runBlocking { accounts.getAccountBalance(chk) })
    }
}
