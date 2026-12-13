package com.financeapp.ui.transactions

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.SavedSearchRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.SavedSearch
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import com.financeapp.test.testDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Advanced register search (TODO 5.4): the date range filter and saved searches. */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionsViewModelSearchTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var savedSearches: SavedSearchRepositoryImpl
    private lateinit var vm: TransactionsViewModel
    private var checking = 0L

    private fun runTest(block: suspend TestScope.() -> Unit) =
        kotlinx.coroutines.test.runTest(dispatcher, timeout = 10.seconds, testBody = block)

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        val accounts = AccountRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        savedSearches = SavedSearchRepositoryImpl(database, dispatcher)
        vm = TransactionsViewModel(
            transactions, accounts, categories, PayeeRepositoryImpl(database, dispatcher),
            TagRepositoryImpl(database, dispatcher), savedSearches
        )
        checking = runBlocking(dispatcher) { accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking")) }
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private suspend fun insert(amount: Long, month: Int, day: Int, categoryId: Long? = null): Long =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = checking, amount = amount, categoryId = categoryId, date = testDate(2024, month, day)
            )
        )

    private suspend fun load(count: Int) {
        vm.loadTransactions(checking)
        vm.uiState.first { !it.isLoading && it.transactions.size == count }
    }

    private suspend fun filtered(filter: TransactionFilter): List<Long> {
        vm.updateFilter(filter)
        return vm.uiState.first { it.filter == filter }.filteredTransactions.map { it.transaction.amount }.sorted()
    }

    // ---- date range ---------------------------------------------------------------------------

    @Test
    fun `a date range keeps both end dates and drops the days outside`() = runTest {
        insert(-1, 2, 29)
        insert(-2, 3, 1)
        insert(-3, 3, 31)
        insert(-4, 4, 1)
        load(4)

        assertEquals(
            listOf(-3L, -2L),
            filtered(TransactionFilter(startDate = testDate(2024, 3, 1), endDate = testDate(2024, 3, 31)))
        )
    }

    @Test
    fun `an open-ended range filters on one side only`() = runTest {
        insert(-1, 1, 15)
        insert(-2, 6, 15)
        load(2)

        assertEquals(listOf(-2L), filtered(TransactionFilter(startDate = testDate(2024, 6, 15))))
        assertEquals(listOf(-1L), filtered(TransactionFilter(endDate = testDate(2024, 1, 15))))
    }

    @Test
    fun `a date range combines with the amount range`() = runTest {
        insert(-500, 3, 5)
        insert(-50_000, 3, 6)
        insert(-50_000, 5, 6)
        load(3)

        assertEquals(
            listOf(-50_000L),
            filtered(TransactionFilter(minAmount = 10_000, startDate = testDate(2024, 3, 1), endDate = testDate(2024, 3, 31)))
        )
    }

    @Test
    fun `a date range makes the filter active`() = runTest {
        insert(-1, 3, 1)
        load(1)
        val filter = TransactionFilter(endDate = testDate(2030, 1, 1))
        vm.updateFilter(filter)

        assertTrue(vm.uiState.first { it.filter == filter }.isFilterActive)
    }

    // ---- saved searches -----------------------------------------------------------------------

    @Test
    fun `saving a search stores it, lists it and applies it`() = runTest {
        insert(-100, 3, 1)
        insert(-90_000, 3, 2)
        load(2)
        val filter = TransactionFilter(searchQuery = "", minAmount = 50_000, startDate = testDate(2024, 3, 1))

        vm.saveSearch("Big March", filter)
        val state = vm.uiState.first { it.filter == filter && it.savedSearches.isNotEmpty() }

        assertEquals(listOf(-90_000L), state.filteredTransactions.map { it.transaction.amount })
        val saved = state.savedSearches.single()
        assertEquals("Big March", saved.name)
        assertEquals(filter, saved.toFilter())
        assertEquals(listOf(saved), savedSearches.observeSavedSearches().first())
    }

    @Test
    fun `applying a saved search replaces the current filter`() = runTest {
        insert(-100, 3, 1)
        insert(-200, 4, 1)
        load(2)
        vm.updateFilter(TransactionFilter(searchQuery = "zzz"))
        val id = savedSearches.saveSearch(SavedSearch(name = "April", startDate = testDate(2024, 4, 1), endDate = testDate(2024, 4, 30)))
        val search = vm.uiState.first { it.savedSearches.isNotEmpty() }.savedSearches.single()
        assertEquals(id, search.id)

        vm.applySavedSearch(search)
        val state = vm.uiState.first { it.filter == search.toFilter() }

        assertEquals(listOf(-200L), state.filteredTransactions.map { it.transaction.amount })
    }

    @Test
    fun `a saved search whose category was deleted applies without the category`() = runTest {
        val gone = categories.insertCategory(TestDataFactory.createTestCategory(name = "Gone"))
        val kept = categories.insertCategory(TestDataFactory.createTestCategory(name = "Kept"))
        insert(-100, 3, 1, categoryId = kept)
        load(1)
        categories.deleteCategory(gone)

        vm.applySavedSearch(SavedSearch(id = 1, name = "Old", categoryId = gone, minAmount = 50))
        val state = vm.uiState.first { it.filter.minAmount == 50L }

        assertNull(state.filter.categoryId)
        assertEquals(1, state.filteredTransactions.size)

        vm.applySavedSearch(SavedSearch(id = 2, name = "Still here", categoryId = kept))
        assertEquals(kept, vm.uiState.first { it.filter.categoryId != null }.filter.categoryId)
    }

    @Test
    fun `deleting a saved search removes it from the list`() = runTest {
        load(0)
        val id = savedSearches.saveSearch(SavedSearch(name = "Temp"))
        vm.uiState.first { it.savedSearches.isNotEmpty() }

        vm.deleteSavedSearch(id)

        assertTrue(vm.uiState.first { it.savedSearches.isEmpty() }.savedSearches.isEmpty())
        assertTrue(savedSearches.observeSavedSearches().first().isEmpty())
    }

    @Test
    fun `saved searches are listed even before an account is open`() = runTest {
        savedSearches.saveSearch(SavedSearch(name = "Any"))

        assertFalse(vm.uiState.first { it.savedSearches.isNotEmpty() }.savedSearches.isEmpty())
    }
}
