package com.financeapp.ui.reconcile

import org.jetbrains.exposed.v1.jdbc.selectAll
import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Reconcile view model against real repositories on an in-memory database. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReconcileViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var viewModel: ReconcileViewModel

    private val statementDate = LocalDate(2026, 11, 30)

    @BeforeTest
    fun setUp() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        viewModel = ReconcileViewModel(transactions, accounts)
    }

    @AfterTest
    fun tearDown() {
        viewModel.cleanup()
        dispatcher.scheduler.advanceUntilIdle()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private suspend fun account(name: String) =
        accounts.insertAccount(TestDataFactory.createTestAccount(name = name))

    private suspend fun txn(accountId: Long, amount: Long, reconciled: Boolean = false) =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = accountId, amount = amount,
                isCleared = reconciled, isReconciled = reconciled
            )
        )

    @Test
    fun `difference is statement balance minus reconciled balance plus selected items`() = runTest(dispatcher) {
        val checking = account("Checking")
        txn(checking, 10_000, reconciled = true)      // opening reconciled balance $100
        val paycheck = txn(checking, 50_000)          // +$500
        txn(checking, -2_500)                         // -$25, left unselected

        viewModel.startReconciliation(checking, statementDate, statementBalance = 60_000)
        advanceUntilIdle()

        val loaded = viewModel.uiState.value
        assertEquals(10_000, loaded.reconciledBalance)
        assertEquals(listOf(-2_500L, 50_000L).sorted(), loaded.transactions.map { it.amount }.sorted(),
            "only unreconciled transactions are offered")
        assertEquals(50_000, loaded.difference)

        viewModel.toggleTransaction(paycheck)
        assertEquals(60_000, viewModel.uiState.value.clearedBalance)
        assertEquals(0, viewModel.uiState.value.difference)

        viewModel.toggleTransaction(paycheck)
        assertEquals(50_000, viewModel.uiState.value.difference, "toggling again deselects")
    }

    @Test
    fun `select all and select none move the cleared balance`() = runTest(dispatcher) {
        val checking = account("Checking")
        txn(checking, 1_000)
        txn(checking, -300)
        viewModel.startReconciliation(checking, statementDate, statementBalance = 700)
        advanceUntilIdle()

        viewModel.selectAll()
        assertEquals(700, viewModel.uiState.value.clearedBalance)
        assertEquals(0, viewModel.uiState.value.difference)

        viewModel.selectNone()
        assertEquals(0, viewModel.uiState.value.clearedBalance)
        assertEquals(700, viewModel.uiState.value.difference)
    }

    @Test
    fun `finishing marks only the selected transactions reconciled`() = runTest(dispatcher) {
        val checking = account("Checking")
        val picked = txn(checking, 4_000)
        val skipped = txn(checking, -1_000)
        viewModel.startReconciliation(checking, statementDate, statementBalance = 4_000)
        advanceUntilIdle()

        viewModel.toggleTransaction(picked)
        viewModel.completeReconciliation()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isCompleted)
        assertTrue(transactions.getTransactionById(picked)!!.isReconciled)
        assertFalse(transactions.getTransactionById(skipped)!!.isReconciled)
        assertEquals(4_000, accounts.getReconciledBalance(checking))
    }

    @Test
    fun `finishing is refused while the difference is not zero`() = runTest(dispatcher) {
        val checking = account("Checking")
        val item = txn(checking, 4_000)
        viewModel.startReconciliation(checking, statementDate, statementBalance = 9_999)
        advanceUntilIdle()
        viewModel.toggleTransaction(item)

        viewModel.completeReconciliation()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isCompleted)
        assertFalse(transactions.getTransactionById(item)!!.isReconciled)
    }

    // Regression (TODO 0.29): the view model lives for the whole app session, and a finished
    // session used to leak isCompleted=true into the next one, which closed it immediately.
    @Test
    fun `a second reconciliation after finishing one starts fresh`() = runTest(dispatcher) {
        val checking = account("Checking")
        val savings = account("Savings")
        val first = txn(checking, 2_000)
        txn(savings, 7_000)

        viewModel.startReconciliation(checking, statementDate, statementBalance = 2_000)
        advanceUntilIdle()
        viewModel.toggleTransaction(first)
        viewModel.completeReconciliation()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isCompleted)

        viewModel.startReconciliation(savings, statementDate, statementBalance = 7_000)
        val starting = viewModel.uiState.value
        assertFalse(starting.isCompleted, "a new session must not start out completed")
        assertTrue(starting.isActive)
        assertTrue(starting.transactions.isEmpty(), "the previous account's rows must not carry over")

        advanceUntilIdle()
        val loaded = viewModel.uiState.value
        assertEquals(savings, loaded.accountId)
        assertEquals(listOf(7_000L), loaded.transactions.map { it.amount })
        assertEquals(7_000, loaded.difference)
    }

    /** A view model whose load of [slowAccount] takes a while. */
    private fun slowViewModel(slowAccount: Long): ReconcileViewModel {
        val slow = object : com.financeapp.domain.repository.AccountRepository by accounts {
            override suspend fun getReconciledBalance(id: Long): Long {
                if (id == slowAccount) kotlinx.coroutines.delay(1_000)
                return accounts.getReconciledBalance(id)
            }
        }
        return ReconcileViewModel(transactions, slow).also { viewModel = it }
    }

    @Test
    fun `a slow load of a cancelled session can't fill the next one`() = runTest(dispatcher) {
        val checking = account("Checking")
        val savings = account("Savings")
        txn(checking, 2_000)
        txn(savings, 7_000)
        val vm = slowViewModel(slowAccount = checking)

        vm.startReconciliation(checking, statementDate, statementBalance = 2_000)
        vm.cancelReconciliation()
        vm.startReconciliation(savings, statementDate, statementBalance = 7_000)
        advanceUntilIdle()

        assertEquals(listOf(7_000L), vm.uiState.value.transactions.map { it.amount })

        vm.startReconciliation(checking, statementDate, statementBalance = 2_000)
        vm.cancelReconciliation()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.transactions.isEmpty(), "a cancelled session stays cancelled")
    }

    @Test
    fun `the session can't be finished before its transactions are loaded`() = runTest(dispatcher) {
        val checking = account("Checking")
        val vm = slowViewModel(slowAccount = checking)
        vm.startReconciliation(checking, statementDate, statementBalance = 0)
        assertTrue(vm.uiState.value.isLoading)

        vm.completeReconciliation()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertFalse(vm.uiState.value.isCompleted)
    }

    @Test
    fun `finishing twice in a row records one session`() = runTest(dispatcher) {
        val checking = account("Checking")
        val item = txn(checking, 4_000)
        viewModel.startReconciliation(checking, statementDate, statementBalance = 4_000)
        advanceUntilIdle()
        viewModel.toggleTransaction(item)

        viewModel.completeReconciliation()
        viewModel.completeReconciliation()
        assertTrue(viewModel.uiState.value.isSaving)
        viewModel.toggleTransaction(item) // ignored: the save is under way
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isCompleted)
        val sessions = org.jetbrains.exposed.v1.jdbc.transactions.transaction(database) {
            com.financeapp.db.schema.ReconciliationSessions.selectAll().count()
        }
        assertEquals(1, sessions)
    }

    @Test
    fun `an amount edited during the session stops Finish, and the rows reload with their ticks`() = runTest(dispatcher) {
        val checking = account("Checking")
        val picked = txn(checking, 4_000)
        val other = txn(checking, 1_000)
        viewModel.startReconciliation(checking, statementDate, statementBalance = 4_000)
        advanceUntilIdle()
        viewModel.toggleTransaction(picked)
        transactions.updateTransaction(transactions.getTransactionById(picked)!!.copy(amount = 4_500))

        viewModel.completeReconciliation()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isCompleted)
        assertFalse(state.isSaving)
        assertFalse(transactions.getTransactionById(picked)!!.isReconciled)
        assertEquals(mapOf(picked to true, other to false), state.transactions.associate { it.id to it.isSelected })
        assertEquals(-500, state.difference)
    }

    @Test
    fun `rows are titled by payee, bank text or memo`() = runTest(dispatcher) {
        val checking = account("Checking")
        val payee = com.financeapp.data.repository.PayeeRepositoryImpl(database, dispatcher)
            .insertPayee(com.financeapp.domain.model.Payee(name = "Corner Cafe"))
        suspend fun row(payeeId: Long?, importedName: String?, memo: String?) = transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = checking, payeeId = payeeId, importedName = importedName, memo = memo)
        )
        row(payee, "SQ *CAFE", "latte")
        row(null, "CHECK 101", null)
        row(null, null, "cash")
        viewModel.startReconciliation(checking, statementDate, statementBalance = 0)
        advanceUntilIdle()

        assertEquals(setOf("Corner Cafe" to "latte", "CHECK 101" to null, "cash" to null),
            viewModel.uiState.value.transactions.map { it.title to it.memo }.toSet())
    }
}
