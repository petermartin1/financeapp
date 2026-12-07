package com.financeapp.data.repository

import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.SplitItem
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.testDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * TransactionRepositoryImpl paths the older suites don't reach: deleting a transfer leg (FK clean-up
 * of both legs), the per-category query, batch-insert atomicity, extreme amounts and leap days.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionRepositoryGapsTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var repo: TransactionRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private var checking = 0L
    private var savings = 0L

    private fun runTest(block: suspend TestScope.() -> Unit) =
        kotlinx.coroutines.test.runTest(dispatcher, timeout = 10.seconds, testBody = block)

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repo = TransactionRepositoryImpl(database, dispatcher)
        tags = TagRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        runBlocking(dispatcher) {
            checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
            savings = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Savings"))
        }
    }

    @AfterTest
    fun teardown() = database.clearAllTables()

    private suspend fun insert(amount: Long, accountId: Long = checking, categoryId: Long? = null, day: Int = 1, month: Int = 6, year: Int = 2024) =
        repo.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = accountId, amount = amount, categoryId = categoryId, date = testDate(year, month, day)
            )
        )

    // ---- deleting transfers -------------------------------------------------------------------

    @Test
    fun `deleting the incoming leg of a transfer deletes the outgoing leg too`() = runTest {
        val (out, inn) = repo.createTransfer(checking, savings, 12_500, testDate(2024, 6, 1), null, "Checking", "Savings")

        repo.deleteTransaction(inn)

        assertNull(repo.getTransactionById(out))
        assertNull(repo.getTransactionById(inn))
        assertEquals(0L, accounts.getAccountBalance(checking))
        assertEquals(0L, accounts.getAccountBalance(savings))
    }

    @Test
    fun `deleting a transfer leg also removes tags and splits on the counterpart`() = runTest {
        val tag = tags.insertTag(TestDataFactory.createTestTag(name = "Moving"))
        val (out, inn) = repo.createTransfer(checking, savings, 10_000, testDate(2024, 6, 1), null, "Checking", "Savings")
        tags.setTransactionTags(inn, listOf(tag))
        tags.setTransactionTags(out, listOf(tag))
        tags.setSplitsForTransaction(inn, listOf(
            SplitItem(transactionId = inn, categoryId = null, amount = 6_000),
            SplitItem(transactionId = inn, categoryId = null, amount = 4_000)
        ))

        // FK enforcement is on: leftover tag or split rows on either leg would make this throw.
        repo.deleteTransaction(out)

        assertTrue(tags.getTagsForTransaction(inn).isEmpty())
        assertTrue(tags.getSplitsForTransaction(inn).isEmpty())
        assertTrue(repo.getTransactionsByAccount(savings).first().isEmpty())
    }

    @Test
    fun `deleting an id that does not exist changes nothing`() = runTest {
        val id = insert(-100)

        repo.deleteTransaction(id + 999)

        assertEquals(-100L, repo.getTransactionById(id)!!.amount)
    }

    // ---- by category ------------------------------------------------------------------------------

    @Test
    fun `getTransactionsByCategory returns only that category, newest first`() = runTest {
        val food = categories.insertCategory(TestDataFactory.createTestCategory(name = "Food"))
        val rent = categories.insertCategory(TestDataFactory.createTestCategory(name = "Rent"))
        insert(-100, categoryId = food, day = 1)
        insert(-300, categoryId = food, day = 30)
        insert(-200, accountId = savings, categoryId = food, day = 15)
        insert(-150_000, categoryId = rent, day = 2)
        insert(-9)

        assertEquals(listOf(-300L, -200L, -100L), repo.getTransactionsByCategory(food).first().map { it.amount })
    }

    @Test
    fun `getTransactionsByCategory picks up a recategorised transaction`() = runTest {
        val food = categories.insertCategory(TestDataFactory.createTestCategory(name = "Food"))
        val id = insert(-450)
        val flow = repo.getTransactionsByCategory(food)
        assertTrue(flow.first().isEmpty())

        repo.updateTransaction(repo.getTransactionById(id)!!.copy(categoryId = food))

        assertEquals(listOf(id), flow.first().map { it.id })
    }

    // ---- batch insert --------------------------------------------------------------------------------

    @Test
    fun `a batch insert with one bad row inserts nothing`() = runTest {
        val good = TestDataFactory.createTestTransaction(accountId = checking, amount = -100, importId = "A")
        val bad = TestDataFactory.createTestTransaction(accountId = 987_654, amount = -200, importId = "B")

        assertFailsWith<Exception> { repo.batchInsertTransactions(listOf(good, bad)) }

        assertTrue(repo.getTransactionsByAccount(checking).first().isEmpty())
        assertNull(repo.getTransactionByImportId("A"))
    }

    @Test
    fun `a batch insert returns ids in input order`() = runTest {
        val ids = repo.batchInsertTransactions(listOf(
            TestDataFactory.createTestTransaction(accountId = checking, amount = -1),
            TestDataFactory.createTestTransaction(accountId = savings, amount = -2),
            TestDataFactory.createTestTransaction(accountId = checking, amount = -3)
        ))

        assertEquals(listOf(-1L, -2L, -3L), ids.map { repo.getTransactionById(it)!!.amount })
    }

    @Test
    fun `an empty batch inserts nothing and does not refresh observers`() = runTest {
        val before = repo.transactionChanges.first()

        assertTrue(repo.batchInsertTransactions(emptyList()).isEmpty())

        assertEquals(before, repo.transactionChanges.first())
    }

    // ---- amounts and dates ---------------------------------------------------------------------------

    @Test
    fun `amounts far beyond Int range round-trip to the exact cent`() = runTest {
        // $92,233,720,368,547.75 and its negation: within Long, far outside Int and Float precision.
        val huge = 9_223_372_036_854_775L
        val pos = insert(huge)
        val neg = insert(-huge)

        assertEquals(huge, repo.getTransactionById(pos)!!.amount)
        assertEquals(-huge, repo.getTransactionById(neg)!!.amount)
        assertEquals(0L, accounts.getAccountBalance(checking))
    }

    @Test
    fun `a leap-day transaction is found by a range of just that day`() = runTest {
        insert(-100, year = 2024, month = 2, day = 28)
        insert(-229, year = 2024, month = 2, day = 29)
        insert(-301, year = 2024, month = 3, day = 1)

        val rows = repo.getTransactionsByDateRange(testDate(2024, 2, 29), testDate(2024, 2, 29)).first()

        assertEquals(listOf(-229L), rows.map { it.amount })
        assertEquals(testDate(2024, 2, 29), rows.single().date)
    }

    @Test
    fun `a range across the year end includes Dec 31 and Jan 1`() = runTest {
        insert(-1, year = 2023, month = 12, day = 30)
        insert(-2, year = 2023, month = 12, day = 31)
        insert(-3, year = 2024, month = 1, day = 1)
        insert(-4, year = 2024, month = 1, day = 2)

        val rows = repo.getTransactionsByDateRange(testDate(2023, 12, 31), testDate(2024, 1, 1)).first()

        assertEquals(listOf(-3L, -2L), rows.map { it.amount })
    }

    // ---- splits lookup -------------------------------------------------------------------------------

    @Test
    fun `getSplitsByTransactionIds groups lines per transaction and omits unsplit ones`() = runTest {
        val a = insert(-1_000)
        val b = insert(-50)
        val c = insert(-300)
        tags.setSplitsForTransaction(a, listOf(
            SplitItem(transactionId = a, categoryId = null, amount = -700, memo = "x"),
            SplitItem(transactionId = a, categoryId = null, amount = -300)
        ))
        tags.setSplitsForTransaction(c, listOf(
            SplitItem(transactionId = c, categoryId = null, amount = -100),
            SplitItem(transactionId = c, categoryId = null, amount = -200)
        ))

        val map = repo.getSplitsByTransactionIds(listOf(a, b, c))

        assertEquals(setOf(a, c), map.keys)
        assertEquals(listOf(-700L, -300L), map.getValue(a).map { it.amount })
        assertEquals("x", map.getValue(a).first().memo)
        assertTrue(repo.getSplitsByTransactionIds(emptyList()).isEmpty())
    }

    // ---- reconcile ---------------------------------------------------------------------------------------

    @Test
    fun `un-reconciling keeps the transaction cleared`() = runTest {
        val id = insert(-100)
        repo.markTransactionReconciled(id, true)

        repo.markTransactionReconciled(id, false)

        val row = repo.getTransactionById(id)!!
        assertFalse(row.isReconciled)
        assertTrue(row.isCleared)
    }

    // ---- dashboard spending ----------------------------------------------------------------------------

    @Ignore("BUG 0.24: getSpendingByCategory keys by name, so two expense categories both named Insurance merge and one amount is lost")
    @Test
    fun `same-named expense categories under different parents both count toward spending`() = runTest {
        val auto = categories.insertCategory(TestDataFactory.createTestCategory(name = "Auto"))
        val home = categories.insertCategory(TestDataFactory.createTestCategory(name = "Home"))
        val autoIns = categories.insertCategory(TestDataFactory.createTestCategory(name = "Insurance", parentId = auto))
        val homeIns = categories.insertCategory(TestDataFactory.createTestCategory(name = "Insurance", parentId = home, type = CategoryType.EXPENSE))
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        repo.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, amount = -10_000, categoryId = autoIns, date = today))
        repo.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, amount = -20_000, categoryId = homeIns, date = today))

        assertEquals(30_000L, repo.getSpendingByCategory().values.sum())
    }
}
