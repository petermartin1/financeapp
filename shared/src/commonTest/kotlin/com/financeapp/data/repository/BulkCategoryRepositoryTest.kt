package com.financeapp.data.repository

import com.financeapp.domain.model.SplitItem
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.testDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TODO 5.1: applying many auto-categorize suggestions at once. */
class BulkCategoryRepositoryTest {
    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var bulk: BulkCategoryRepositoryImpl
    private var accountId = 0L

    @BeforeTest
    fun setup() = runTest {
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, Dispatchers.Unconfined)
        categories = CategoryRepositoryImpl(database, Dispatchers.Unconfined)
        bulk = BulkCategoryRepositoryImpl(database, transactions, Dispatchers.Unconfined)
        accountId = AccountRepositoryImpl(database, Dispatchers.Unconfined).insertAccount(TestDataFactory.createTestAccount())
    }

    @AfterTest
    fun teardown() = database.clearAllTables()

    private suspend fun txn(categoryId: Long? = null) =
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, categoryId = categoryId))

    private suspend fun categoryOf(id: Long) = transactions.getTransactionById(id)?.categoryId

    @Test
    fun `sets every assigned category and reports the count`() = runTest {
        val coffee = categories.insertCategory(TestDataFactory.createTestCategory(name = "Coffee"))
        val gas = categories.insertCategory(TestDataFactory.createTestCategory(name = "Gas"))
        val a = txn(); val b = txn(); val untouched = txn()

        val changed = bulk.applyCategories(mapOf(a to coffee, b to gas))

        assertEquals(2, changed)
        assertEquals(coffee, categoryOf(a))
        assertEquals(gas, categoryOf(b))
        assertNull(categoryOf(untouched))
    }

    @Test
    fun `a row categorized since the preview keeps the user's category`() = runTest {
        val coffee = categories.insertCategory(TestDataFactory.createTestCategory(name = "Coffee"))
        val mine = categories.insertCategory(TestDataFactory.createTestCategory(name = "Mine"))
        val id = txn(categoryId = mine)

        assertEquals(0, bulk.applyCategories(mapOf(id to coffee)))
        assertEquals(mine, categoryOf(id))
    }

    @Test
    fun `split transactions and transfers are left alone`() = runTest {
        val coffee = categories.insertCategory(TestDataFactory.createTestCategory(name = "Coffee"))
        val split = transactions.insertTransactionWithDetails(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = -5000), emptyList(),
            listOf(SplitItem(transactionId = 0, categoryId = coffee, amount = -2000), SplitItem(transactionId = 0, categoryId = null, amount = -3000))
        )
        val other = AccountRepositoryImpl(database, Dispatchers.Unconfined).insertAccount(TestDataFactory.createTestAccount(name = "Savings"))
        val (out, inc) = transactions.createTransfer(accountId, other, 1000, testDate(), null, "Checking", "Savings")

        assertEquals(0, bulk.applyCategories(mapOf(split to coffee, out to coffee, inc to coffee)))
        assertNull(categoryOf(split))
        assertNull(categoryOf(out))
        assertNull(categoryOf(inc))
    }

    @Test
    fun `a deleted category or transaction is skipped without failing the rest`() = runTest {
        val coffee = categories.insertCategory(TestDataFactory.createTestCategory(name = "Coffee"))
        val gone = categories.insertCategory(TestDataFactory.createTestCategory(name = "Gone"))
        categories.deleteCategory(gone)
        val a = txn(); val b = txn()

        assertEquals(1, bulk.applyCategories(mapOf(a to coffee, b to gone, 999_999L to coffee)))
        assertEquals(coffee, categoryOf(a))
        assertNull(categoryOf(b))
    }

    @Test
    fun `observers are told the transactions changed`() = runTest {
        val coffee = categories.insertCategory(TestDataFactory.createTestCategory(name = "Coffee"))
        val a = txn()
        val before = transactions.transactionChanges.first()

        bulk.applyCategories(mapOf(a to coffee))

        assertTrue(transactions.transactionChanges.first() > before)
    }
}
