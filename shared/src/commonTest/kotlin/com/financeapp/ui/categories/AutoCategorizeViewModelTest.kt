package com.financeapp.ui.categories

import com.financeapp.data.categorize.ColdStartKnowledge
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BulkCategoryRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.categorize.CategoryModelStore
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.categorize.TrainingSample
import com.financeapp.domain.model.Payee
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TODO 5.1: review-then-apply bulk auto-categorize. */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoCategorizeViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var vm: AutoCategorizeViewModel
    private var accountId = 0L
    private var gas = 0L
    private var coffee = 0L

    private val coldStart = ColdStartKnowledge(
        sicCsv = "sicCode,categoryName\n",
        keywordCsv = "keyword,categoryName\nstarbucks,Coffee"
    )

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
        runBlocking {
            accountId = AccountRepositoryImpl(database, dispatcher).insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
            gas = categories.insertCategory(TestDataFactory.createTestCategory(name = "Gas"))
            coffee = categories.insertCategory(TestDataFactory.createTestCategory(name = "Coffee"))
        }
        // Trains from categorized history, like the app's Koin wiring.
        val store = CategoryModelStore(trainingData = {
            transactions.getAllTransactionsWithDetails().first()
                .filter { it.transaction.categoryId != null }
                .map { TrainingSample(it.payeeName ?: "", it.transaction.sic, it.transaction.amount, it.transaction.categoryId!!) }
        })
        vm = AutoCategorizeViewModel(
            transactions, categories, CategoryPredictionService(store, coldStart),
            BulkCategoryRepositoryImpl(database, transactions, dispatcher)
        )
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private suspend fun txn(payee: String, amount: Long, categoryId: Long? = null): Long {
        val payeeId = payees.getPayeeByName(payee)?.id ?: payees.insertPayee(Payee(name = payee))
        return transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, payeeId = payeeId, amount = amount, categoryId = categoryId)
        )
    }

    private suspend fun categoryOf(id: Long) = transactions.getTransactionById(id)?.categoryId

    /** Categorized gas and grocery purchases teach the model; returns an uncategorized gas and coffee row. */
    private suspend fun history(): Pair<Long, Long> {
        val groceries = categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries"))
        repeat(12) { txn("Shell Gas", -5000, gas) }
        repeat(12) { txn("Safeway Market", -8000, groceries) }
        return txn("Shell Gas", -5000) to txn("Starbucks", -650)
    }

    @Test
    fun `start lists suggestions with confident ones preselected and writes nothing`() = runTest(dispatcher) {
        val (shell, starbucks) = history()

        vm.start()

        val state = vm.uiState.value
        assertTrue(state.isOpen)
        assertFalse(state.isScanning)
        assertEquals(setOf(shell, starbucks), state.suggestions.map { it.transactionId }.toSet())
        assertEquals(setOf(shell), state.selected, "only the confident learned suggestion starts ticked")
        assertNull(categoryOf(shell), "nothing is written before the user applies")
        assertNull(categoryOf(starbucks))
    }

    @Test
    fun `apply writes only the selected suggestions and closes the review`() = runTest(dispatcher) {
        val (shell, starbucks) = history()
        vm.start()

        vm.apply()

        assertEquals(gas, categoryOf(shell))
        assertNull(categoryOf(starbucks), "an unticked suggestion is not applied")
        val state = vm.uiState.value
        assertFalse(state.isOpen)
        assertEquals(1, state.appliedCount)
    }

    @Test
    fun `the user can tick a weaker suggestion and untick a confident one`() = runTest(dispatcher) {
        val (shell, starbucks) = history()
        vm.start()

        vm.toggle(starbucks)
        vm.toggle(shell)
        vm.apply()

        assertNull(categoryOf(shell))
        assertEquals(coffee, categoryOf(starbucks))
    }

    @Test
    fun `select all and select none`() = runTest(dispatcher) {
        val (shell, starbucks) = history()
        vm.start()

        vm.selectAll()
        assertEquals(setOf(shell, starbucks), vm.uiState.value.selected)
        vm.selectNone()
        assertTrue(vm.uiState.value.selected.isEmpty())
        vm.apply()
        assertTrue(vm.uiState.value.isOpen, "nothing selected: apply does nothing")
    }

    @Test
    fun `dismiss closes the review without writing`() = runTest(dispatcher) {
        val (shell, _) = history()
        vm.start()

        vm.dismiss()

        assertFalse(vm.uiState.value.isOpen)
        assertNull(categoryOf(shell))
    }

    @Test
    fun `applied rows feed the model, so the next scan has nothing left for them`() = runTest(dispatcher) {
        val (shell, starbucks) = history()
        vm.start()
        vm.selectAll()
        vm.apply()
        vm.clearResult()

        vm.start()

        assertTrue(vm.uiState.value.suggestions.isEmpty())
        assertEquals(gas, categoryOf(shell))
        assertEquals(coffee, categoryOf(starbucks))
    }
}
