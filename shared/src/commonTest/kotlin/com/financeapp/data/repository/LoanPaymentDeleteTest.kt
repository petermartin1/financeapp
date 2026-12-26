package com.financeapp.data.repository

import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.Tags
import com.financeapp.db.schema.TransactionTags
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.Transaction
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A recorded loan payment is four rows (two transfer legs, interest, escrow) and is deleted as one. */
class LoanPaymentDeleteTest {
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var loans: LoanRepositoryImpl

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, Dispatchers.Unconfined)
        accounts = AccountRepositoryImpl(database, Dispatchers.Unconfined)
        loans = LoanRepositoryImpl(database, Dispatchers.Unconfined)
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private suspend fun account(name: String, type: AccountType, balance: Long) =
        accounts.insertAccountWithOpeningBalance(TestDataFactory.createTestAccount(name = name, type = type), balance, LocalDate(2026, 1, 1))

    private suspend fun loan() = account("Mortgage", AccountType.LOAN, -20_000_000L)
    private suspend fun checking() = account("Checking", AccountType.CHECKING, 500_000L)
    private suspend fun rows(accountId: Long): List<Transaction> = transactions.getTransactionsByAccount(accountId).first()

    private suspend fun pay(loan: Long, from: Long, month: Int = 1) =
        loans.recordPayment(loan, from, LocalDate(2027, month, 1), paymentCents = 150_000L, interestCents = 90_000L, escrowCents = 45_000L)

    @Test
    fun `deleting a payment from the paying account removes its interest and escrow too`() = runTest {
        val loan = loan()
        val chk = checking()
        pay(loan, chk)

        transactions.deleteTransaction(rows(chk).single { it.amount == -195_000L }.id)

        assertEquals(-20_000_000L, accounts.getAccountBalance(loan))
        assertEquals(500_000L, accounts.getAccountBalance(chk))
        assertEquals(1, rows(loan).size, "only the opening balance is left")
    }

    @Test
    fun `deleting a payment from the loan's side removes the same rows, and no other payment's`() = runTest {
        val loan = loan()
        val chk = checking()
        pay(loan, chk, month = 1)
        pay(loan, chk, month = 2)

        transactions.deleteTransaction(rows(loan).single { it.amount == 195_000L && it.date == LocalDate(2027, 1, 1) }.id)

        assertEquals(-20_000_000L + 60_000L, accounts.getAccountBalance(loan))
        assertEquals(500_000L - 195_000L, accounts.getAccountBalance(chk))
        assertEquals(setOf(LocalDate(2027, 2, 1)), rows(loan).filter { it.memo in setOf("Interest", "Escrow") }.map { it.date }.toSet())
    }

    @Test
    fun `an interest row with a tag and split lines is deleted with its payment`() = runTest {
        val loan = loan()
        val chk = checking()
        pay(loan, chk)
        val interest = rows(loan).single { it.memo == "Interest" }.id
        transaction(database) {
            val tag = Tags.insert { it[name] = "House" }[Tags.id]
            TransactionTags.insert { it[transactionId] = interest.toInt(); it[tagId] = tag }
            SplitItems.insert { it[transactionId] = interest.toInt(); it[amount] = -90_000L }
        }

        transactions.deleteTransaction(rows(chk).single { it.amount == -195_000L }.id)

        assertNull(transactions.getTransactionById(interest))
    }

    @Test
    fun `deleting only the interest row leaves the payment`() = runTest {
        val loan = loan()
        val chk = checking()
        pay(loan, chk)

        transactions.deleteTransaction(rows(loan).single { it.memo == "Interest" }.id)

        assertEquals(500_000L - 195_000L, accounts.getAccountBalance(chk))
        assertEquals(1, rows(loan).count { it.memo == "Escrow" })
    }

    @Test
    fun `deleting the paying account keeps the loan's payment, which can still be deleted whole`() = runTest {
        val loan = loan()
        val chk = checking()
        pay(loan, chk)

        accounts.deleteAccount(chk)
        assertEquals(-20_000_000L + 60_000L, accounts.getAccountBalance(loan))

        transactions.deleteTransaction(rows(loan).single { it.amount == 195_000L }.id)
        assertEquals(-20_000_000L, accounts.getAccountBalance(loan))
    }

    @Test
    fun `deleting the loan works even when an interest row was moved to another account`() = runTest {
        val loan = loan()
        val chk = checking()
        pay(loan, chk)
        val interest = rows(loan).single { it.memo == "Interest" }
        transactions.updateTransaction(interest.copy(accountId = chk))

        accounts.deleteAccount(loan)

        assertNull(accounts.getAccountById(loan))
        assertNotNull(transactions.getTransactionById(interest.id))
    }

    @Test
    fun `moving a payment to another date from either side moves its interest and escrow too`() = runTest {
        val loan = loan()
        val chk = checking()
        pay(loan, chk, month = 1)
        pay(loan, chk, month = 3)

        for ((account, day) in listOf(chk to LocalDate(2027, 1, 9), loan to LocalDate(2027, 1, 20))) {
            val leg = rows(account).single { it.transferId != null && it.date.monthNumber == 1 }
            transactions.updateTransaction(leg.copy(date = day))
            val january = rows(loan).filter { it.date.year == 2027 && it.date.monthNumber == 1 }
            assertEquals(3, january.size)
            assertEquals(setOf(day), january.map { it.date }.toSet())
            assertEquals(3, rows(loan).count { it.date == LocalDate(2027, 3, 1) }, "the other payment stays put")
        }
    }
}
