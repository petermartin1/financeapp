package com.financeapp.ui.search

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.SplitItem
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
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

/** Global search across every account, plus the edit/delete actions offered from its results. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelBehaviorTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var vm: SearchViewModel
    private var checking = 0L
    private var visa = 0L

    private fun runTest(block: suspend TestScope.() -> Unit) =
        kotlinx.coroutines.test.runTest(dispatcher, timeout = 10.seconds, testBody = block)

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        tags = TagRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        runBlocking(dispatcher) {
            checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Joint Checking"))
            visa = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Visa Rewards"))
        }
    }

    @AfterTest
    fun teardown() {
        if (::vm.isInitialized) vm.dispose()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private suspend fun insert(
        amount: Long,
        accountId: Long = checking,
        memo: String? = null,
        payeeId: Long? = null,
        categoryId: Long? = null,
        day: Int = 1
    ) = transactions.insertTransaction(
        TestDataFactory.createTestTransaction(
            accountId = accountId, amount = amount, memo = memo, payeeId = payeeId,
            categoryId = categoryId, date = testDate(2024, 5, day)
        )
    )

    private suspend fun startWith(count: Int): SearchViewModel {
        vm = SearchViewModel(transactions, tags, accounts)
        vm.uiState.first { !it.isLoading && it.allTransactions.size == count }
        return vm
    }

    private fun results() = vm.uiState.value.filteredTransactions.map { it.transaction.amount }

    @Test
    fun `an empty query lists every account's transactions newest first`() = runTest {
        insert(-100, accountId = checking, day = 1)
        insert(-200, accountId = visa, day = 3)
        insert(-300, accountId = checking, day = 2)
        startWith(3)

        assertEquals(listOf(-200L, -300L, -100L), results())
    }

    @Test
    fun `search matches the account name`() = runTest {
        insert(-100, accountId = checking)
        insert(-200, accountId = visa)
        startWith(2)

        vm.updateSearchQuery("rewards")

        assertEquals(listOf(-200L), results())
    }

    @Test
    fun `search matches payee, memo and category case-insensitively`() = runTest {
        val payee = payees.insertPayee(TestDataFactory.createTestPayee(name = "Whole Foods"))
        val cat = categories.insertCategory(TestDataFactory.createTestCategory(name = "Utilities"))
        insert(-1, payeeId = payee)
        insert(-2, memo = "Dentist copay")
        insert(-3, categoryId = cat)
        insert(-4, memo = "unrelated")
        startWith(4)

        vm.updateSearchQuery("WHOLE")
        assertEquals(listOf(-1L), results())
        vm.updateSearchQuery("dentist")
        assertEquals(listOf(-2L), results())
        vm.updateSearchQuery("utilit")
        assertEquals(listOf(-3L), results())
    }

    @Test
    fun `search matches the amount as dollars with two-digit cents`() = runTest {
        insert(-1_005, memo = "a")   // 10.05
        insert(-1_050, memo = "b")   // 10.50
        startWith(2)

        vm.updateSearchQuery("10.05")

        assertEquals(listOf(-1_005L), results())
    }

    @Test
    fun `a blank query shows everything again`() = runTest {
        insert(-1, memo = "rent")
        insert(-2, memo = "food")
        startWith(2)
        vm.updateSearchQuery("rent")

        vm.updateSearchQuery("  ")

        assertEquals(2, vm.uiState.value.filteredTransactions.size)
        assertEquals("  ", vm.searchQuery)
    }

    @Test
    fun `transactions added later are filtered by the query already typed`() = runTest {
        startWith(0)
        vm.updateSearchQuery("coffee")

        insert(-450, memo = "Coffee beans")
        insert(-9_000, memo = "Groceries")
        vm.uiState.first { it.allTransactions.size == 2 }

        assertEquals(listOf(-450L), results())
    }

    @Test
    fun `editing from search saves category, date, cleared and a blank memo as no memo`() = runTest {
        val cat = categories.insertCategory(TestDataFactory.createTestCategory(name = "Travel"))
        val id = insert(-77_700, memo = "old memo")
        startWith(1)

        vm.editTransaction(transactions.getTransactionById(id)!!, cat, "   ", testDate(2024, 2, 29), true, emptyList())

        val row = transactions.getTransactionById(id)!!
        assertEquals(cat, row.categoryId)
        assertNull(row.memo)
        assertEquals(testDate(2024, 2, 29), row.date)
        assertTrue(row.isCleared)
        assertEquals(-77_700L, row.amount)
    }

    @Test
    fun `editing from search can change the amount (0_44c)`() = runTest {
        val id = insert(-77_700)
        startWith(1)

        vm.editTransaction(transactions.getTransactionById(id)!!, null, null, testDate(2024, 2, 29), false, emptyList(), amount = -1_000)

        assertEquals(-1_000L, transactions.getTransactionById(id)!!.amount)
    }

    @Test
    fun `editing from search replaces the tags`() = runTest {
        val a = tags.insertTag(TestDataFactory.createTestTag(name = "A"))
        val b = tags.insertTag(TestDataFactory.createTestTag(name = "B"))
        val id = insert(-1)
        tags.setTransactionTags(id, listOf(a))
        startWith(1)

        vm.editTransaction(transactions.getTransactionById(id)!!, null, null, testDate(2024, 5, 1), false, listOf(b))

        assertEquals(listOf(b), vm.getTagsForTransaction(id))
    }

    @Test
    fun `editing from search with an empty split list removes the split, null keeps it`() = runTest {
        val id = insert(-1_000)
        val lines = listOf(SplitItem(transactionId = id, categoryId = null, amount = -600),
            SplitItem(transactionId = id, categoryId = null, amount = -400))
        tags.setSplitsForTransaction(id, lines)
        startWith(1)
        val txn = transactions.getTransactionById(id)!!

        vm.editTransaction(txn, null, "kept", txn.date, false, emptyList(), splits = null)
        assertEquals(2, tags.getSplitsForTransaction(id).size)

        vm.editTransaction(txn, null, "cleared", txn.date, false, emptyList(), splits = emptyList())
        assertTrue(tags.getSplitsForTransaction(id).isEmpty())
    }

    @Test
    fun `new split lines from search are stored against the edited transaction`() = runTest {
        val id = insert(-1_000)
        startWith(1)
        val txn = transactions.getTransactionById(id)!!

        vm.editTransaction(
            txn, null, null, txn.date, false, emptyList(),
            splits = listOf(SplitItem(transactionId = 0, categoryId = null, amount = -999),
                SplitItem(transactionId = 0, categoryId = null, amount = -1))
        )

        assertEquals(listOf(-999L, -1L), tags.getSplitsForTransaction(id).map { it.amount })
    }

    @Test
    fun `after a search edit adds splits, transaction observers see the row as split`() = runTest {
        val id = insert(-1_000)
        startWith(1)
        val txn = transactions.getTransactionById(id)!!

        vm.editTransaction(
            txn, null, null, txn.date, false, emptyList(),
            splits = listOf(SplitItem(transactionId = id, categoryId = null, amount = -500),
                SplitItem(transactionId = id, categoryId = null, amount = -500))
        )

        // The search list itself observes the transaction flow, as the register does.
        assertTrue(vm.uiState.value.allTransactions.single().isSplit)
    }

    @Test
    fun `deleting from search removes the row and updates the result list`() = runTest {
        val keep = insert(-1)
        val gone = insert(-2)
        startWith(2)

        vm.deleteTransaction(gone)

        vm.uiState.first { it.allTransactions.size == 1 }
        assertNull(transactions.getTransactionById(gone))
        assertEquals(keep, vm.uiState.value.allTransactions.single().transaction.id)
    }

    @Test
    fun `deleting one leg of a transfer from search removes the other leg too`() = runTest {
        val (out, inn) = transactions.createTransfer(checking, visa, 5_000, testDate(2024, 5, 1), null, "Joint Checking", "Visa Rewards")
        startWith(2)

        vm.deleteTransaction(out)

        vm.uiState.first { it.allTransactions.isEmpty() }
        assertNull(transactions.getTransactionById(inn))
        assertEquals(0L, accounts.getAccountBalance(visa))
    }
}
