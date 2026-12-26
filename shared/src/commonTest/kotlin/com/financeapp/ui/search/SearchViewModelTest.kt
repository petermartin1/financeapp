package com.financeapp.ui.search

import kotlin.test.assertEquals
import com.financeapp.test.TestDataFactory
import com.financeapp.domain.model.SplitItem
import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.ui.error.CrashLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private val originalSink = CrashLog.sink

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(testDispatcher)
        database = createTestDatabase()
    }

    @AfterTest
    fun teardown() {
        CrashLog.sink = originalSink
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private class FailingDeleteRepository(real: TransactionRepository) : TransactionRepository by real {
        override suspend fun deleteTransaction(id: Long) = throw IllegalStateException("db offline")
    }

    @Test
    fun `search finds split-line categories, imported names and amounts typed with commas`() = kotlinx.coroutines.runBlocking {
        val transactions = TransactionRepositoryImpl(database, testDispatcher)
        val accounts = AccountRepositoryImpl(database, testDispatcher)
        val tags = TagRepositoryImpl(database, testDispatcher)
        val account = accounts.insertAccount(TestDataFactory.createTestAccount())
        val groceries = com.financeapp.data.repository.CategoryRepositoryImpl(database, testDispatcher)
            .insertCategory(TestDataFactory.createTestCategory(name = "Groceries"))
        suspend fun txn(amount: Long, memo: String, importedName: String? = null) = transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = account, amount = amount, memo = memo, importedName = importedName)
        )
        val split = txn(-5_000, "one")
        tags.setSplitsForTransaction(split, listOf(
            SplitItem(transactionId = split, categoryId = groceries, amount = -3_000),
            SplitItem(transactionId = split, categoryId = null, amount = -2_000)
        ))
        val large = txn(-1_234_56, "two", importedName = "CHECK 101")
        val vm = SearchViewModel(transactions, tags, accounts)
        fun found(query: String): List<Long> {
            vm.updateSearchQuery(query)
            return vm.uiState.value.filteredTransactions.map { it.transaction.id }
        }

        assertEquals(listOf(split), found("groceries"))
        assertEquals(listOf(large), found("1,234.56"))
        assertEquals(listOf(large), found("$1,234.56"))
        assertEquals(listOf(large), found("1234"))
        assertEquals(listOf(large), found("check 101"))
        assertEquals(emptyList(), found(","))
        vm.dispose()
    }

    @Test
    fun `a failed delete from search is surfaced to the user, not swallowed`() {
        val logged = mutableListOf<String>()
        CrashLog.sink = { logged.add(it) }
        val vm = SearchViewModel(
            FailingDeleteRepository(TransactionRepositoryImpl(database, testDispatcher)),
            TagRepositoryImpl(database, testDispatcher),
            AccountRepositoryImpl(database, testDispatcher)
        )

        vm.deleteTransaction(1)

        assertTrue(logged.any { it.contains("Couldn't delete the transaction. db offline") }, "logged: $logged")
        vm.dispose()
    }
}
