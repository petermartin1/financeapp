package com.financeapp.data.repository

import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.LoanRateChanges
import com.financeapp.db.schema.LoanTermsTable
import com.financeapp.db.schema.ScheduledTransactions
import com.financeapp.domain.loans.PaymentSplit
import com.financeapp.domain.model.LoanRateChange
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.LoanTerms
import com.financeapp.domain.reporting.computeNetWorth
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TODO 2.3: loan accounts — terms storage, recording a payment's principal/interest split. */
class LoanRepositoryTest {
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var loans: LoanRepositoryImpl
    private var changes = 0

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, Dispatchers.Unconfined)
        accounts = AccountRepositoryImpl(database, Dispatchers.Unconfined)
        loans = LoanRepositoryImpl(database, Dispatchers.Unconfined, onChanged = { changes++ })
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private suspend fun loanAccount(owedCents: Long = 20_000_000L): Long =
        accounts.insertAccountWithOpeningBalance(
            TestDataFactory.createTestAccount(name = "Mortgage", type = AccountType.LOAN), -owedCents, LocalDate(2026, 1, 1)
        )

    private suspend fun checking(balance: Long = 500_000L): Long =
        accounts.insertAccountWithOpeningBalance(
            TestDataFactory.createTestAccount(name = "Checking", type = AccountType.CHECKING), balance, LocalDate(2026, 1, 1)
        )

    @Test
    fun `a loan account owed balance counts against net worth`() = runTest {
        loanAccount(20_000_000L)
        checking(500_000L)
        val withBalances = accounts.getAccountsWithBalances().first()
        assertEquals(500_000L - 20_000_000L, computeNetWorth(withBalances, emptyList()))
        assertTrue(AccountType.LOAN.isLiability)
        assertTrue(AccountType.CREDIT_CARD.isLiability)
        assertTrue(!AccountType.CHECKING.isLiability)
    }

    @Test
    fun `terms are absent until saved, then round-trip and can be updated`() = runTest {
        val loan = loanAccount()
        assertNull(loans.getTerms(loan))

        loans.saveTerms(LoanTerms(accountId = loan, annualRateMilliPercent = 6_125, monthlyPaymentCents = 119_910L, paymentDayOfMonth = 1))
        assertEquals(LoanTerms(loan, 6_125, 119_910L, 1), loans.getTerms(loan))

        loans.saveTerms(LoanTerms(accountId = loan, annualRateMilliPercent = 5_000, monthlyPaymentCents = 150_000L, paymentDayOfMonth = 15))
        assertEquals(LoanTerms(loan, 5_000, 150_000L, 15), loans.getTerms(loan))
        assertEquals(1L, transaction(database) { LoanTermsTable.selectAll().count() })
    }

    @Test
    fun `recording a payment moves the full payment from checking and charges interest to the loan`() = runTest {
        val loan = loanAccount(20_000_000L)
        val chk = checking(500_000L)

        loans.recordPayment(loanAccountId = loan, fromAccountId = chk, date = LocalDate(2027, 1, 1), paymentCents = 119_910L, interestCents = 100_000L)

        assertEquals(500_000L - 119_910L, accounts.getAccountBalance(chk), "checking pays the whole payment once")
        assertEquals(-20_000_000L + 19_910L, accounts.getAccountBalance(loan), "only the principal reduces the loan")

        val loanTxns = transactions.getTransactionsByAccount(loan).first()
        val transferIn = loanTxns.single { it.amount == 119_910L }
        assertNotNull(transferIn.transferId, "the payment is a linked transfer")
        val interest = loanTxns.single { it.amount == -100_000L }
        val catId = assertNotNull(interest.categoryId)
        val cat = transaction(database) { Categories.selectAll().where { Categories.id eq catId.toInt() }.single() }
        assertEquals("Loan Interest", cat[Categories.name])
        assertEquals(CategoryType.EXPENSE.name, cat[Categories.type])
        assertTrue(changes > 0, "listeners are told balances changed")
    }

    @Test
    fun `the interest category is reused, not duplicated, across payments`() = runTest {
        val loan = loanAccount()
        val chk = checking()
        loans.recordPayment(loan, chk, LocalDate(2027, 1, 1), 119_910L, 100_000L)
        loans.recordPayment(loan, chk, LocalDate(2027, 2, 1), 119_910L, 99_900L)
        assertEquals(1L, transaction(database) { Categories.selectAll().where { Categories.name eq "Loan Interest" }.count() })
    }

    @Test
    fun `a zero-interest payment writes no interest charge`() = runTest {
        val loan = loanAccount(100_000L)
        val chk = checking()
        loans.recordPayment(loan, chk, LocalDate(2027, 1, 1), 10_000L, 0L)
        assertEquals(1, transactions.getTransactionsByAccount(loan).first().count { it.amount == 10_000L })
        assertEquals(-90_000L, accounts.getAccountBalance(loan))
    }

    @Test
    fun `invalid payments are rejected`() = runTest {
        val loan = loanAccount()
        val chk = checking()
        assertFailsWith<IllegalArgumentException> { loans.recordPayment(loan, chk, LocalDate(2027, 1, 1), 0L, 0L) }
        assertFailsWith<IllegalArgumentException> { loans.recordPayment(loan, chk, LocalDate(2027, 1, 1), 100L, 101L) }
        assertFailsWith<IllegalArgumentException> { loans.recordPayment(loan, chk, LocalDate(2027, 1, 1), 100L, -1L) }
        assertFailsWith<IllegalArgumentException> { loans.recordPayment(loan, loan, LocalDate(2027, 1, 1), 100L, 0L) }
    }

    @Test
    fun `deleting a loan account removes its terms (FK) `() = runTest {
        val loan = loanAccount()
        loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1))
        accounts.deleteAccount(loan)
        assertEquals(0L, transaction(database) { LoanTermsTable.selectAll().count() })
        assertNull(loans.getTerms(loan))
    }

    // --- TODO 2.9: escrow, ARM rate changes, scheduled payments that split themselves ---

    private suspend fun categoryName(id: Long): Pair<String, String> = transaction(database) {
        Categories.selectAll().where { Categories.id eq id.toInt() }.single().let { it[Categories.name] to it[Categories.type] }
    }

    @Test
    fun `the escrow part of the payment is saved with the terms`() = runTest {
        val loan = loanAccount()
        loans.saveTerms(LoanTerms(loan, 6_125, 119_910L, 1, escrowCents = 45_000L))
        assertEquals(LoanTerms(loan, 6_125, 119_910L, 1, escrowCents = 45_000L), loans.getTerms(loan))
        assertFailsWith<IllegalArgumentException> { loans.saveTerms(LoanTerms(loan, 6_125, 119_910L, 1, escrowCents = -1L)) }
    }

    @Test
    fun `a payment with escrow takes principal, interest and escrow from checking and only principal off the loan`() = runTest {
        val loan = loanAccount(20_000_000L)
        val chk = checking(500_000L)

        loans.recordPayment(loan, chk, LocalDate(2027, 1, 1), paymentCents = 119_910L, interestCents = 100_000L, escrowCents = 45_000L)

        assertEquals(500_000L - 164_910L, accounts.getAccountBalance(chk), "checking pays P+I+escrow in one line")
        assertEquals(1, transactions.getTransactionsByAccount(chk).first().count { it.amount == -164_910L })
        assertEquals(-20_000_000L + 19_910L, accounts.getAccountBalance(loan), "escrow and interest don't reduce the loan")
        val escrow = transactions.getTransactionsByAccount(loan).first().single { it.amount == -45_000L }
        assertEquals("Loan Escrow" to CategoryType.EXPENSE.name, categoryName(assertNotNull(escrow.categoryId)))
        assertFailsWith<IllegalArgumentException> { loans.recordPayment(loan, chk, LocalDate(2027, 1, 1), 100L, 0L, escrowCents = -1L) }
    }

    @Test
    fun `rate changes are stored per loan in date order and can be deleted`() = runTest {
        val loan = loanAccount()
        val later = loans.addRateChange(LoanRateChange(accountId = loan, effectiveDate = LocalDate(2029, 1, 1), annualRateMilliPercent = 7_000))
        loans.addRateChange(LoanRateChange(accountId = loan, effectiveDate = LocalDate(2028, 1, 1), annualRateMilliPercent = 6_500, monthlyPaymentCents = 125_000L))
        assertEquals(
            listOf(LocalDate(2028, 1, 1) to 125_000L, LocalDate(2029, 1, 1) to null),
            loans.getRateChanges(loan).map { it.effectiveDate to it.monthlyPaymentCents }
        )
        loans.deleteRateChange(later)
        assertEquals(listOf(6_500), loans.getRateChanges(loan).map { it.annualRateMilliPercent })
        assertFailsWith<IllegalArgumentException> {
            loans.addRateChange(LoanRateChange(accountId = loan, effectiveDate = LocalDate(2030, 1, 1), annualRateMilliPercent = 100_001))
        }
        assertFailsWith<IllegalArgumentException> {
            loans.addRateChange(LoanRateChange(accountId = loan, effectiveDate = LocalDate(2030, 1, 1), annualRateMilliPercent = 5_000, monthlyPaymentCents = 0L))
        }
        assertFailsWith<IllegalArgumentException>("one change per date") {
            loans.addRateChange(LoanRateChange(accountId = loan, effectiveDate = LocalDate(2028, 1, 1), annualRateMilliPercent = 5_000))
        }
    }

    @Test
    fun `scheduling the payment creates a monthly schedule in the paying account linked to the loan`() = runTest {
        val loan = loanAccount()
        val chk = checking()
        loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 15, escrowCents = 45_000L))

        val id = loans.schedulePayment(loan, chk, LocalDate(2027, 1, 15))

        val s = assertNotNull(ScheduledTransactionRepositoryImpl(database, Dispatchers.Unconfined).getScheduledTransactionById(id))
        assertEquals(chk, s.accountId)
        assertEquals(loan, s.loanAccountId)
        assertEquals(-164_910L, s.amount, "the full payment including escrow, for forecasts")
        assertEquals(TransactionFrequency.MONTHLY, s.frequency)
        assertEquals(LocalDate(2027, 1, 15), s.nextDate)
        assertEquals(15, s.dayOfMonth)
        val info = assertNotNull(loans.getScheduledPayment(loan))
        assertEquals(chk, info.fromAccountId)
        assertEquals("Checking", info.fromAccountName)
        assertEquals(LocalDate(2027, 1, 15), info.nextDate)
        assertFailsWith<IllegalArgumentException>("only one schedule per loan") { loans.schedulePayment(loan, chk, LocalDate(2027, 2, 15)) }

        // Changing the terms keeps the schedule's amount in step.
        loans.saveTerms(LoanTerms(loan, 6_000, 130_000L, 15, escrowCents = 50_000L))
        assertEquals(-180_000L, ScheduledTransactionRepositoryImpl(database, Dispatchers.Unconfined).getScheduledTransactionById(id)!!.amount)

        loans.cancelScheduledPayment(loan)
        assertNull(loans.getScheduledPayment(loan))
    }

    @Test
    fun `a payment can't be scheduled without terms`() = runTest {
        val loan = loanAccount()
        val chk = checking()
        assertFailsWith<IllegalArgumentException> { loans.schedulePayment(loan, chk, LocalDate(2027, 1, 1)) }
    }

    @Test
    fun `a scheduled payment splits itself by the balance and rate on its date`() = runTest {
        val loan = loanAccount(20_000_000L)
        val chk = checking(500_000L)
        loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1, escrowCents = 45_000L))
        loans.addRateChange(LoanRateChange(accountId = loan, effectiveDate = LocalDate(2027, 2, 1), annualRateMilliPercent = 7_200))

        val jan = assertNotNull(loans.recordScheduledPayment(loan, chk, LocalDate(2027, 1, 1), importId = "SCHEDULED_1_x"))
        assertEquals(PaymentSplit(100_000L, 19_910L), jan.split)
        assertEquals(45_000L, jan.escrowCents)
        // February: 19,980,090 owed at the new 7.2% = 119,880.54 -> 119,881 interest, 29 principal.
        val feb = assertNotNull(loans.recordScheduledPayment(loan, chk, LocalDate(2027, 2, 1), importId = "SCHEDULED_1_y"))
        assertEquals(PaymentSplit(119_881L, 29L), feb.split)

        assertEquals(-20_000_000L + 19_910L + 29L, accounts.getAccountBalance(loan))
        assertEquals(500_000L - 2 * 164_910L, accounts.getAccountBalance(chk))
        val fromLegs = transactions.getTransactionsByAccount(chk).first().filter { it.importId != null }
        assertEquals(setOf("SCHEDULED_1_x", "SCHEDULED_1_y"), fromLegs.map { it.importId }.toSet(), "the paying leg carries the occurrence id")
    }

    @Test
    fun `a scheduled payment uses the balance on its own date, ignoring later entries`() = runTest {
        val loan = loanAccount(20_000_000L)
        val chk = checking(500_000L)
        loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1))
        loans.recordPayment(loan, chk, LocalDate(2027, 3, 1), 119_910L, 100_000L) // a later, manual payment

        val jan = assertNotNull(loans.recordScheduledPayment(loan, chk, LocalDate(2027, 1, 1), importId = "SCHEDULED_1_x"))
        assertEquals(PaymentSplit(100_000L, 19_910L), jan.split)
    }

    @Test
    fun `the last scheduled payment is only what is owed, and a paid-off loan posts nothing`() = runTest {
        val loan = loanAccount(50_000L)
        val chk = checking(500_000L)
        loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1, escrowCents = 10_000L))

        val last = assertNotNull(loans.recordScheduledPayment(loan, chk, LocalDate(2027, 1, 1), importId = "SCHEDULED_1_x"))
        assertEquals(PaymentSplit(250L, 50_000L), last.split)
        assertEquals(0L, accounts.getAccountBalance(loan))
        assertEquals(500_000L - 60_250L, accounts.getAccountBalance(chk))

        val count = transactions.getTransactionsByAccount(chk).first().size
        assertNull(loans.recordScheduledPayment(loan, chk, LocalDate(2027, 2, 1), importId = "SCHEDULED_1_y"))
        assertEquals(count, transactions.getTransactionsByAccount(chk).first().size)
    }

    @Test
    fun `deleting a loan removes its rate changes and the schedule paying it (FK)`() = runTest {
        val loan = loanAccount()
        val chk = checking()
        loans.saveTerms(LoanTerms(loan, 6_000, 119_910L, 1))
        loans.addRateChange(LoanRateChange(accountId = loan, effectiveDate = LocalDate(2028, 1, 1), annualRateMilliPercent = 7_000))
        loans.schedulePayment(loan, chk, LocalDate(2027, 1, 1))

        accounts.deleteAccount(loan)

        assertEquals(0L, transaction(database) { LoanRateChanges.selectAll().count() })
        assertEquals(0L, transaction(database) { ScheduledTransactions.selectAll().count() })
        assertNotNull(accounts.getAccountById(chk), "the paying account stays")
    }
}
