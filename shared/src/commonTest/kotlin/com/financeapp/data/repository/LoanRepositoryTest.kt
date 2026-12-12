package com.financeapp.data.repository

import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.LoanTermsTable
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
}
