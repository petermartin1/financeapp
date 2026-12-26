package com.financeapp.ui.alerts

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.ScheduledTransactionRepositoryImpl
import com.financeapp.data.repository.SubscriptionRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.subscriptions.SubscriptionDetector
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class AlertsViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val today = LocalDate(2027, 3, 10)
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private lateinit var budgets: BudgetRepositoryImpl
    private lateinit var subscriptions: SubscriptionRepositoryImpl
    private lateinit var vm: AlertsViewModel
    private var checkingId = 0L

    private suspend fun <T> Flow<T>.await(predicate: (T) -> Boolean): T = withTimeout(5.seconds) { first(predicate) }

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(dispatcher)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
        budgets = BudgetRepositoryImpl(database, dispatcher)
        subscriptions = SubscriptionRepositoryImpl(database, transactions, scheduled, SubscriptionDetector(), dispatcher) { today }
        runBlocking {
            checkingId = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
            transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checkingId, amount = 2_000_00, date = LocalDate(2027, 3, 1)))
            accounts.notifyBalancesChanged()
        }
        vm = AlertsViewModel(accounts, scheduled, subscriptions, transactions, budgets) { today }
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetMain()
    }

    @Test
    fun `dismissing, snoozing and a per-account threshold change the alert list`() = runBlocking<Unit> {
        // Low balance setup: drop checking to 50.00.
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checkingId, amount = -1_950_00, date = LocalDate(2027, 3, 5)))
        accounts.notifyBalancesChanged()
        val low = vm.uiState.await { it.alerts.size == 1 }.alerts.single()
        assertEquals(Alert.LowBalance(checkingId, "Checking", 50_00), low)

        vm.setLowBalanceThreshold(checkingId, 10_00)
        val after = vm.uiState.await { it.alerts.isEmpty() }
        assertEquals(listOf(AccountThreshold(checkingId, "Checking", 10_00, true)), after.thresholds)

        vm.setLowBalanceThreshold(checkingId, null)
        vm.uiState.await { it.alerts.size == 1 }
        vm.snooze(low, 3)
        vm.uiState.await { it.alerts.isEmpty() }
        vm.dismiss(low)
        vm.uiState.await { it.alerts.isEmpty() && it.thresholds.single().thresholdCents == 100_00L }
    }

    @Test
    fun `a healthy ledger has no alerts`() = runBlocking<Unit> {
        assertEquals(emptyList(), vm.uiState.await { !it.isLoading }.alerts)
    }

    @Test
    fun `a newly scheduled bill due this week shows up`() = runBlocking<Unit> {
        vm.uiState.await { !it.isLoading }
        val payeeId = PayeeRepositoryImpl(database, dispatcher).insertPayee(Payee(name = "Electric"))
        scheduled.insertScheduledTransaction(
            ScheduledTransaction(
                accountId = checkingId, payeeId = payeeId, categoryId = null, amount = -120_00, memo = null,
                frequency = TransactionFrequency.MONTHLY, nextDate = LocalDate(2027, 3, 15), endDate = null
            )
        )

        val alert = vm.uiState.await { it.alerts.isNotEmpty() }.alerts.single() as Alert.BillDue
        assertEquals("Electric", alert.description)
        assertEquals("Checking", alert.accountName)
        assertEquals(LocalDate(2027, 3, 15), alert.dueDate)
    }

    @Test
    fun `this month's overspent budget and a low balance are reported`() = runBlocking<Unit> {
        val dining = CategoryRepositoryImpl(database, dispatcher).insertCategory(TestDataFactory.createTestCategory(name = "Dining"))
        budgets.insertOrUpdateBudget(Budget(0, dining, 100_00, 2027, 3))
        budgets.insertOrUpdateBudget(Budget(0, dining, 10_00, 2027, 2)) // last month's budget is not this month's
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checkingId, amount = -1_950_00, categoryId = dining, date = LocalDate(2027, 3, 5)))
        accounts.notifyBalancesChanged()
        budgets.notifyBudgetsChanged()

        val alerts = vm.uiState.await { it.alerts.size == 2 }.alerts
        assertEquals(
            listOf(Alert.LowBalance(checkingId, "Checking", 50_00), Alert.BudgetOverspent(dining, "Dining", 1_950_00, 100_00)),
            alerts
        )
    }
}
