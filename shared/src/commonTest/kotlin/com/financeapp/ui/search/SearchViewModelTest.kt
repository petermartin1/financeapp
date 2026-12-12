package com.financeapp.ui.search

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
