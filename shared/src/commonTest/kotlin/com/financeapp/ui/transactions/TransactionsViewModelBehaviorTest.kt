package com.financeapp.ui.transactions

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.SavedSearchRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.CategoryType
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
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Behaviour of the register's view model against a real in-memory H2 database: the in-memory
 * filter (search, category, cleared, amount range), and every write path (add, transfer, clear,
 * edit, splits). Expected values are hand-derived.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionsViewModelBehaviorTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private lateinit var savedSearches: SavedSearchRepositoryImpl
    private lateinit var vm: TransactionsViewModel
    private var checking = 0L
    private var savings = 0L

    private fun runTest(block: suspend TestScope.() -> Unit) =
        kotlinx.coroutines.test.runTest(dispatcher, timeout = 10.seconds, testBody = block)

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
        tags = TagRepositoryImpl(database, dispatcher)
        savedSearches = SavedSearchRepositoryImpl(database, dispatcher)
        vm = TransactionsViewModel(transactions, accounts, categories, payees, tags, savedSearches)
        runBlocking(dispatcher) {
            checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
            savings = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Savings"))
        }
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private suspend fun await(predicate: (TransactionsUiState) -> Boolean): TransactionsUiState =
        vm.uiState.first(predicate)

    private suspend fun insert(
        amount: Long,
        accountId: Long = checking,
        payeeId: Long? = null,
        categoryId: Long? = null,
        memo: String? = null,
        cleared: Boolean = false,
        reconciled: Boolean = false,
        day: Int = 10
    ): Long = transactions.insertTransaction(
        TestDataFactory.createTestTransaction(
            accountId = accountId, amount = amount, payeeId = payeeId, categoryId = categoryId,
            memo = memo, isCleared = cleared, isReconciled = reconciled, date = testDate(2024, 3, day)
        )
    )

    private suspend fun loadWith(count: Int): TransactionsUiState {
        vm.loadTransactions(checking)
        return await { !it.isLoading && it.transactions.size == count }
    }

    private suspend fun filtered(filter: TransactionFilter): List<Long> {
        vm.updateFilter(filter)
        return await { it.filter == filter }.filteredTransactions.map { it.transaction.amount }
    }

    // ---- search ------------------------------------------------------------------------------

    @Test
    fun `search matches the payee name regardless of case`() = runTest {
        val starbucks = payees.insertPayee(TestDataFactory.createTestPayee(name = "STARBUCKS #42"))
        insert(-450, payeeId = starbucks)
        insert(-9_900)
        loadWith(2)

        assertEquals(listOf(-450L), filtered(TransactionFilter(searchQuery = "starb")))
    }

    @Test
    fun `search matches the category name`() = runTest {
        val groceries = categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries"))
        insert(-8_812, categoryId = groceries)
        insert(-100)
        loadWith(2)

        assertEquals(listOf(-8_812L), filtered(TransactionFilter(searchQuery = "grocer")))
    }

    @Test
    fun `search matches the memo`() = runTest {
        insert(-2_000, memo = "Birthday gift for Sam")
        insert(-3_000, memo = "Gas")
        loadWith(2)

        assertEquals(listOf(-2_000L), filtered(TransactionFilter(searchQuery = "GIFT")))
    }

    @Test
    fun `search matches the dollar amount with zero-padded cents and ignores the sign`() = runTest {
        insert(-505, memo = null)      // shown as 5.05
        insert(-550, memo = null)      // shown as 5.50
        insert(123_456, memo = null)   // shown as 1234.56
        loadWith(3)

        assertEquals(listOf(-505L), filtered(TransactionFilter(searchQuery = "5.05")))
        assertEquals(listOf(123_456L), filtered(TransactionFilter(searchQuery = "1234.56")))
    }

    @Test
    fun `a whitespace-only search is not an active filter and hides nothing`() = runTest {
        insert(-100)
        insert(-200)
        loadWith(2)

        vm.updateSearchQuery("   ")
        val state = await { it.filter.searchQuery == "   " }

        assertFalse(state.isFilterActive)
        assertEquals(2, state.filteredTransactions.size)
    }

    @Test
    fun `search with no match leaves the full list in transactions but none in filtered`() = runTest {
        insert(-100, memo = "Coffee")
        loadWith(1)

        vm.updateSearchQuery("zzz")
        val state = await { it.filter.searchQuery == "zzz" }

        assertTrue(state.isFilterActive)
        assertEquals(1, state.transactions.size)
        assertTrue(state.filteredTransactions.isEmpty())
    }

    // ---- category, cleared, amount ------------------------------------------------------------

    @Test
    fun `category filter keeps only that category`() = runTest {
        val food = categories.insertCategory(TestDataFactory.createTestCategory(name = "Food"))
        val rent = categories.insertCategory(TestDataFactory.createTestCategory(name = "Rent"))
        insert(-1_000, categoryId = food)
        insert(-150_000, categoryId = rent)
        insert(-7)
        loadWith(3)

        assertEquals(listOf(-150_000L), filtered(TransactionFilter(categoryId = rent)))
    }

    @Test
    fun `category filter includes a split transaction with a line in that category`() = runTest {
        val food = categories.insertCategory(TestDataFactory.createTestCategory(name = "Food"))
        val home = categories.insertCategory(TestDataFactory.createTestCategory(name = "Home"))
        val split = insert(-10_000)
        tags.setSplitsForTransaction(
            split,
            listOf(SplitItem(transactionId = split, categoryId = food, amount = -6_000),
                SplitItem(transactionId = split, categoryId = home, amount = -4_000))
        )
        transactions.notifyTransactionsChanged()
        loadWith(1)

        assertEquals(listOf(-10_000L), filtered(TransactionFilter(categoryId = food)))
    }

    @Test
    fun `showing only uncleared hides cleared rows`() = runTest {
        insert(-100, cleared = true)
        insert(-200, cleared = false)
        loadWith(2)

        assertEquals(listOf(-200L), filtered(TransactionFilter(showCleared = false, showUncleared = true)))
    }

    @Test
    fun `turning off both cleared and uncleared shows everything and is not an active filter`() = runTest {
        insert(-100, cleared = true)
        insert(-200, cleared = false)
        loadWith(2)

        val filter = TransactionFilter(showCleared = false, showUncleared = false)
        vm.updateFilter(filter)
        val state = await { it.filter == filter }

        assertEquals(2, state.filteredTransactions.size)
        assertFalse(state.isFilterActive)
    }

    @Test
    fun `amount range compares absolute amounts with both ends inclusive`() = runTest {
        insert(-1_999, day = 1)
        insert(-2_000, day = 2)  // == min
        insert(3_000, day = 3)   // == max, a deposit
        insert(-3_001, day = 4)
        loadWith(4)

        val kept = filtered(TransactionFilter(minAmount = 2_000, maxAmount = 3_000))

        assertEquals(setOf(-2_000L, 3_000L), kept.toSet())
    }

    @Test
    fun `a min-only amount filter is active and keeps everything at or above it`() = runTest {
        insert(-50_000)
        insert(-49_999)
        loadWith(2)

        val filter = TransactionFilter(minAmount = 50_000)
        vm.updateFilter(filter)
        val state = await { it.filter == filter }

        assertTrue(state.isFilterActive)
        assertEquals(listOf(-50_000L), state.filteredTransactions.map { it.transaction.amount })
    }

    @Test
    fun `clearFilter restores every row`() = runTest {
        insert(-100, memo = "a")
        insert(-200, memo = "b")
        loadWith(2)
        filtered(TransactionFilter(searchQuery = "a"))

        vm.clearFilter()
        val state = await { it.filter == TransactionFilter() }

        assertEquals(2, state.filteredTransactions.size)
        assertFalse(state.isFilterActive)
    }

    // ---- account switching ------------------------------------------------------------------------

    @Test
    fun `switching accounts shows only the new account's rows, name and balance`() = runTest {
        insert(-1_000, accountId = checking)
        insert(250_075, accountId = savings)
        insert(-75, accountId = savings)
        loadWith(1)

        vm.loadTransactions(savings)
        val state = await { it.accountName == "Savings" && it.transactions.size == 2 }

        assertEquals(250_000L, state.accountBalance)
        assertTrue(state.transactions.all { it.transaction.accountId == savings })
        assertEquals(savings, vm.currentAccountId)
    }

    // ---- add ------------------------------------------------------------------------------------------

    @Test
    fun `adding with a new payee name creates the payee with the chosen category as its default`() = runTest {
        val dining = categories.insertCategory(TestDataFactory.createTestCategory(name = "Dining"))
        vm.loadTransactions(checking)

        vm.addTransaction(-1_234, "Chipotle", dining, null, testDate(2024, 3, 1), false)

        val payee = payees.getPayeeByName("Chipotle")!!
        assertEquals(dining, payee.defaultCategoryId)
        val saved = await { it.transactions.size == 1 }.transactions.single()
        assertEquals("Chipotle", saved.payeeName)
        assertEquals(-1_234L, saved.transaction.amount)
    }

    @Test
    fun `adding with an existing payee name reuses that payee instead of creating another`() = runTest {
        val existing = payees.insertPayee(TestDataFactory.createTestPayee(name = "Landlord"))
        vm.loadTransactions(checking)

        vm.addTransaction(-150_000, "Landlord", null, null, testDate(2024, 3, 1), false)
        vm.addTransaction(-150_000, "Landlord", null, null, testDate(2024, 4, 1), false)

        val rows = await { it.transactions.size == 2 }.transactions
        assertTrue(rows.all { it.transaction.payeeId == existing })
        assertEquals(1, payees.getAllPayees().first().size)
    }

    @Test
    fun `adding stores memo, date, cleared flag and tags`() = runTest {
        val tax = tags.insertTag(TestDataFactory.createTestTag(name = "Tax"))
        val work = tags.insertTag(TestDataFactory.createTestTag(name = "Work"))
        vm.loadTransactions(checking)

        vm.addTransaction(9_999, null, null, "Refund", testDate(2024, 2, 29), true, tagIds = listOf(tax, work))

        val row = await { it.transactions.size == 1 }.transactions.single().transaction
        assertEquals("Refund", row.memo)
        assertEquals(testDate(2024, 2, 29), row.date)
        assertTrue(row.isCleared)
        assertNull(row.payeeId)
        assertEquals(setOf(tax, work), tags.getTagsForTransaction(row.id).map { it.id }.toSet())
    }

    @Test
    fun `adding a transaction lowers the account balance by the expense`() = runTest {
        insert(100_000)
        loadWith(1)

        vm.addTransaction(-12_345, null, null, null, testDate(2024, 3, 2), false)

        // Awaits the exact balance: a stale or wrong sum never satisfies it and the test times out.
        await { it.transactions.size == 2 && it.accountBalance == 87_655L }
    }

    // ---- transfer -------------------------------------------------------------------------------------

    @Test
    fun `a transfer debits this account, credits the other and links the two legs`() = runTest {
        vm.loadTransactions(checking)

        vm.addTransfer(50_000, savings, null, testDate(2024, 3, 15))

        val out = transactions.getTransactionsByAccount(checking).first().single()
        val inn = transactions.getTransactionsByAccount(savings).first().single()
        assertEquals(-50_000L, out.amount)
        assertEquals(50_000L, inn.amount)
        assertEquals(inn.id, out.transferId)
        assertEquals(out.id, inn.transferId)
        assertEquals("Transfer to Savings", out.memo)
        assertEquals("Transfer from Checking", inn.memo)
        assertEquals(testDate(2024, 3, 15), inn.date)
    }

    @Test
    fun `a transfer memo prefixes both legs`() = runTest {
        vm.loadTransactions(checking)

        vm.addTransfer(1, savings, "Rent fund", testDate(2024, 3, 15))

        assertEquals("Rent fund to Savings", transactions.getTransactionsByAccount(checking).first().single().memo)
        assertEquals("Rent fund from Checking", transactions.getTransactionsByAccount(savings).first().single().memo)
    }

    @Test
    fun `a transfer updates both account balances`() = runTest {
        insert(100_000, accountId = checking)
        loadWith(1)

        vm.addTransfer(40_001, savings, null, testDate(2024, 3, 15))

        await { it.accountBalance == 59_999L }
        assertEquals(59_999L, accounts.getAccountBalance(checking))
        assertEquals(40_001L, accounts.getAccountBalance(savings))
    }

    // ---- cleared ------------------------------------------------------------------------------------------

    @Test
    fun `setCleared true marks an uncleared transaction cleared`() = runTest {
        val id = insert(-100, cleared = false)

        vm.setCleared(transactions.getTransactionById(id)!!, true)

        assertTrue(transactions.getTransactionById(id)!!.isCleared)
    }

    @Test
    fun `setCleared false on a reconciled transaction clears and un-reconciles it`() = runTest {
        val id = insert(-100, cleared = true, reconciled = true)

        vm.setCleared(transactions.getTransactionById(id)!!, false)

        val row = transactions.getTransactionById(id)!!
        assertFalse(row.isCleared)
        assertFalse(row.isReconciled)
    }

    @Test
    fun `setCleared true leaves a reconciled transaction reconciled`() = runTest {
        val id = insert(-100, cleared = true, reconciled = true)

        vm.setCleared(transactions.getTransactionById(id)!!, true)

        assertTrue(transactions.getTransactionById(id)!!.isReconciled)
    }

    @Test
    fun `toggleCleared flips a cleared transaction back to uncleared`() = runTest {
        val id = insert(-100, cleared = true)

        vm.toggleCleared(transactions.getTransactionById(id)!!)

        assertFalse(transactions.getTransactionById(id)!!.isCleared)
    }

    // ---- edit ------------------------------------------------------------------------------------------------

    @Test
    fun `editing changes category, memo, date and cleared but never the amount or payee`() = runTest {
        val payee = payees.insertPayee(TestDataFactory.createTestPayee(name = "Shell"))
        val fuel = categories.insertCategory(TestDataFactory.createTestCategory(name = "Fuel"))
        val id = insert(-4_321, payeeId = payee, memo = "old")

        vm.editTransaction(
            transactions.getTransactionById(id)!!, fuel, "new", testDate(2024, 12, 31), true, emptyList()
        )

        val row = transactions.getTransactionById(id)!!
        assertEquals(fuel, row.categoryId)
        assertEquals("new", row.memo)
        assertEquals(testDate(2024, 12, 31), row.date)
        assertTrue(row.isCleared)
        assertEquals(-4_321L, row.amount)
        assertEquals(payee, row.payeeId)
    }

    @Test
    fun `editing with a new amount saves it on the same row and un-reconciles it (0_44c)`() = runTest {
        val id = insert(-4_321, cleared = true, reconciled = true)

        vm.editTransaction(
            transactions.getTransactionById(id)!!, null, null, testDate(2024, 3, 10), true, emptyList(), amount = -5_000
        )

        val row = transactions.getTransactionById(id)!!
        assertEquals(-5_000L, row.amount)
        assertTrue(row.isCleared)
        assertFalse(row.isReconciled)
    }

    @Test
    fun `editing replaces the tag set rather than adding to it`() = runTest {
        val a = tags.insertTag(TestDataFactory.createTestTag(name = "A"))
        val b = tags.insertTag(TestDataFactory.createTestTag(name = "B"))
        val id = insert(-100)
        tags.setTransactionTags(id, listOf(a))

        vm.editTransaction(transactions.getTransactionById(id)!!, null, null, testDate(2024, 3, 10), false, listOf(b))

        assertEquals(listOf(b), vm.getTagsForTransaction(id))
    }

    @Test
    fun `getSplitsForTransaction returns the stored lines and nothing for an unsplit row`() = runTest {
        val split = insert(-10_000)
        val plain = insert(-50)
        tags.setSplitsForTransaction(
            split,
            listOf(SplitItem(transactionId = split, categoryId = null, amount = -7_500),
                SplitItem(transactionId = split, categoryId = null, amount = -2_500))
        )

        assertEquals(listOf(-7_500L, -2_500L), vm.getSplitsForTransaction(split).map { it.amount })
        assertTrue(vm.getSplitsForTransaction(plain).isEmpty())
    }

    @Test
    fun `added split lines are stored against the new transaction id`() = runTest {
        vm.loadTransactions(checking)

        vm.addTransaction(
            -10_000, null, null, null, testDate(2024, 3, 1), false,
            splits = listOf(SplitItem(transactionId = 0, categoryId = null, amount = -6_001),
                SplitItem(transactionId = 0, categoryId = null, amount = -3_999))
        )

        val row = await { it.transactions.size == 1 }.transactions.single()
        assertTrue(row.isSplit)
        assertEquals(listOf(-6_001L, -3_999L), vm.getSplitsForTransaction(row.transaction.id).map { it.amount })
    }
}
