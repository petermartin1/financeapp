package com.financeapp.data.repository

import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.SplitItem
import com.financeapp.test.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.*

/**
 * TODO 7.1: split lines for a long list of transactions (a report over decades) are read with one
 * scan of the split table instead of a huge IN list; both paths must return the same lines.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SplitItemLoaderTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private val splitIds = mutableListOf<Long>()
    private val plainIds = mutableListOf<Long>()

    @BeforeTest
    fun setup() = runBlocking {
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        val account = AccountRepositoryImpl(database, dispatcher).insertAccount(TestDataFactory.createTestAccount())
        val categories = CategoryRepositoryImpl(database, dispatcher)
        val food = categories.insertCategory(TestDataFactory.createTestCategory(name = "Food", type = CategoryType.EXPENSE))
        val fun_ = categories.insertCategory(TestDataFactory.createTestCategory(name = "Fun", type = CategoryType.EXPENSE))
        repeat(700) { i ->
            val txn = TestDataFactory.createTestTransaction(accountId = account, categoryId = food, amount = -1_000L - i)
            if (i % 3 == 0) {
                splitIds += transactions.insertTransactionWithDetails(txn, emptyList(), listOf(
                    SplitItem(0, 0, food, -600L, "a"),
                    SplitItem(0, 0, fun_, -400L - i, "b")
                ))
            } else {
                plainIds += transactions.insertTransaction(txn)
            }
        }
    }

    @AfterTest
    fun teardown() {
        database.clearAllTables()
    }

    private fun load(ids: Collection<Long>) = transaction(database) { loadSplitItems(ids) }

    @Test
    fun `a short id list returns only those transactions' splits`() {
        val wanted = splitIds.take(5) + plainIds.take(5)
        val result = load(wanted)
        assertEquals(splitIds.take(5).toSet(), result.keys)
        assertTrue(result.values.all { it.size == 2 })
    }

    @Test
    fun `a long id list returns the same splits, and none for ids not asked for`() {
        val wanted = splitIds.drop(10) + plainIds
        assertTrue(wanted.size > 500)
        val result = load(wanted)
        assertEquals(splitIds.drop(10).toSet(), result.keys)
        val first = splitIds[10]
        assertEquals(listOf(-600L to "a", -400L - 30 to "b"), result.getValue(first).map { it.amount to it.memo })
    }

    @Test
    fun `no ids loads nothing`() {
        assertEquals(emptyMap(), load(emptyList()))
    }
}
