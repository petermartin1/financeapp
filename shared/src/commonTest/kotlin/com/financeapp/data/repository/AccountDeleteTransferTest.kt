package com.financeapp.data.repository

import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.testDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.CategoryType
import kotlin.test.Ignore

/** Deleting one side of a transfer must not corrupt the surviving account. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountDeleteTransferTest {
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    /** Checking -> Savings transfer of $500.00; returns (checkingId, savingsId, savingsLegId). */
    private suspend fun transfer(): Triple<Long, Long, Long> {
        val checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val savings = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Savings", type = AccountType.SAVINGS))
        val out = transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = checking, amount = -50_000)
        )
        val inn = transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = savings, amount = 50_000, transferId = out)
        )
        transactions.updateTransaction(assertNotNull(transactions.getTransactionById(out)).copy(transferId = inn))
        return Triple(checking, savings, inn)
    }

    @Test
    fun `deleting one side keeps the other account's leg and balance`() = runBlocking<Unit> {
        val (checking, savings, savingsLeg) = transfer()

        accounts.deleteAccount(checking)

        assertNull(accounts.getAccountById(checking))
        assertNotNull(transactions.getTransactionById(savingsLeg))
        assertEquals(50_000L, accounts.getAccountBalance(savings))
    }

    @Test
    fun `the surviving leg no longer points at a deleted transaction`() = runBlocking<Unit> {
        val (checking, _, savingsLeg) = transfer()

        accounts.deleteAccount(checking)

        // A dangling transferId would break every later lookup of the counterpart.
        assertNull(transactions.getTransactionById(savingsLeg)?.transferId)
    }

    @Ignore("BUG TODO 0.9: the surviving leg loses all transfer marking and is reported as income/expense")
    @Test
    fun `the surviving leg is still classified as a transfer`() = runBlocking<Unit> {
        val (checking, _, savingsLeg) = transfer()

        accounts.deleteAccount(checking)

        val leg = assertNotNull(transactions.getTransactionById(savingsLeg))
        val categoryType = leg.categoryId?.let { categories.getCategoryById(it)?.type }
        assertTrue(
            // Reports (SpendingLines, IncomeExpense) treat a line as a transfer only via transferId or a
            // TRANSFER-type category; transactionType is ignored.
            leg.transferId != null || categoryType == CategoryType.TRANSFER,
            "a +$500 transfer into savings must not turn into $500 of income"
        )
    }
}
