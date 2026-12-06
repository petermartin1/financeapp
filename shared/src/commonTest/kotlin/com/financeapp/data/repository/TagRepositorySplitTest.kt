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
import com.financeapp.domain.model.SplitItem

/** Split lookups in TagRepositoryImpl that the register uses to hide split parents and to edit splits. */
@OptIn(ExperimentalCoroutinesApi::class)
class TagRepositorySplitTest {
    private lateinit var database: Database
    private lateinit var tags: TagRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private var accountId = 0L
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        tags = TagRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        accountId = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount()) }
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private suspend fun txn(amount: Long) =
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, amount = amount))

    @Test
    fun `getSplitTransactionIds returns only the transactions that have splits`() = runBlocking<Unit> {
        val split = txn(-10_000)
        val plain = txn(-2_000)
        tags.setSplitsForTransaction(
            split,
            listOf(
                SplitItem(transactionId = split, categoryId = null, amount = -6_000, memo = null),
                SplitItem(transactionId = split, categoryId = null, amount = -4_000, memo = null)
            )
        )

        assertEquals(setOf(split), tags.getSplitTransactionIds(listOf(split, plain)))
    }

    @Test
    fun `getSplitTransactionIds ignores split transactions outside the requested ids`() = runBlocking<Unit> {
        val split = txn(-500)
        val other = txn(-700)
        tags.setSplitsForTransaction(split, listOf(SplitItem(transactionId = split, categoryId = null, amount = -500, memo = null)))

        assertTrue(tags.getSplitTransactionIds(listOf(other)).isEmpty())
    }

    @Test
    fun `getSplitTransactionIds of an empty list is empty`() = runBlocking<Unit> {
        assertTrue(tags.getSplitTransactionIds(emptyList()).isEmpty())
    }

    @Test
    fun `setting splits on a missing transaction is rejected`() = runBlocking<Unit> {
        assertFailsWith<IllegalArgumentException> {
            tags.setSplitsForTransaction(9_999, listOf(SplitItem(transactionId = 9_999, categoryId = null, amount = -1, memo = null)))
        }
    }

    @Test
    fun `an uncategorized split line keeps a null category and its memo`() = runBlocking<Unit> {
        val id = txn(-3_000)
        tags.setSplitsForTransaction(
            id,
            listOf(
                SplitItem(transactionId = id, categoryId = null, amount = -1_000, memo = "tip"),
                SplitItem(transactionId = id, categoryId = null, amount = -2_000, memo = null)
            )
        )

        val lines = tags.getSplitsForTransaction(id).sortedBy { it.amount }
        assertEquals(listOf(-2_000L, -1_000L), lines.map { it.amount })
        assertNull(lines[0].categoryId)
        assertEquals("tip", lines[1].memo)
    }

    @Test
    fun `signed split lines that net to the parent are accepted`() = runBlocking<Unit> {
        // Paycheck +1,600.00 split into gross +2,000.00 and taxes -400.00.
        val id = txn(160_000)
        tags.setSplitsForTransaction(
            id,
            listOf(
                SplitItem(transactionId = id, categoryId = null, amount = 200_000, memo = "gross"),
                SplitItem(transactionId = id, categoryId = null, amount = -40_000, memo = "tax")
            )
        )

        assertEquals(160_000L, tags.getSplitsForTransaction(id).sumOf { it.amount })
    }
}
