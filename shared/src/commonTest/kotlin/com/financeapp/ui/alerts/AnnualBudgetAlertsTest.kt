package com.financeapp.ui.alerts

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.ScheduledTransactionRepositoryImpl
import com.financeapp.data.repository.SubscriptionRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AnnualBudget
import com.financeapp.domain.model.AnnualBudgetWithSpending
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
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

/**
 * Annual budgets in the alerts (TODO 4.6): one is overspent when spending year to date is past the
 * annual amount. Running ahead of the even pace is shown on the Budget screen but is not an alert.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AnnualBudgetAlertsTest {
    private val today = LocalDate(2027, 3, 10)

    private fun annual(name: String, amount: Long, spent: Long) = AnnualBudgetWithSpending(
        AnnualBudget(categoryId = 1, year = 2027, amount = amount), name, spent, throughMonth = 3
    )

    private fun compute(vararg annuals: AnnualBudgetWithSpending) =
        computeAlerts(today, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), annualBudgets = annuals.toList())

    @Test
    fun `an annual budget is overspent only once spending this year passes the annual amount`() {
        val alerts = compute(
            annual("Gifts", 1_200_00, 1_200_01),
            annual("Travel", 3_000_00, 3_000_00), // exactly on budget: fine
            annual("Car", 1_200_00, 900_00)        // well ahead of the even pace (300.00 by March 10) but under: no alert
        )
        assertEquals(listOf(Alert.BudgetOverspent(1, "Gifts", spent = 1_200_01, available = 1_200_00, annualYear = 2027)), alerts)
    }

    @Test
    fun `an annual overspend is keyed by year, so dismissing it lasts until next year`() {
        val alert = compute(annual("Gifts", 100_00, 200_00)).single()
        assertEquals("annual-budget:1:2027", alertKey(alert, today))
        assertEquals(alertKey(alert, LocalDate(2027, 11, 30)), alertKey(alert, today))
        val monthly = Alert.BudgetOverspent(1, "Gifts", 200_00, 100_00)
        assertNotEquals(alertKey(monthly, today), alertKey(alert, today))
    }

    @Test
    fun `a dismissed annual alert stays hidden for the rest of the year`() {
        val alert = compute(annual("Gifts", 100_00, 200_00)).single()
        val settings = AlertSettings(hiddenUntil = mapOf(alertKey(alert, today) to AlertSettings.DISMISSED))
        assertTrue(
            computeAlerts(LocalDate(2027, 8, 1), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), settings,
                annualBudgets = listOf(annual("Gifts", 100_00, 200_00))).isEmpty()
        )
    }

    @Test
    fun `the alert says it is the annual budget`() {
        assertEquals(
            "Gifts is over its 2027 annual budget: \$1,200.01 spent of \$1,200.00",
            alertText(Alert.BudgetOverspent(1, "Gifts", 1_200_01, 1_200_00, annualYear = 2027))
        )
    }

    @Test
    fun `the alerts view model reports an overspent annual budget for the current year`() = runBlocking<Unit> {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val database: Database = createTestDatabase()
        val accounts = AccountRepositoryImpl(database, dispatcher)
        val transactions = TransactionRepositoryImpl(database, dispatcher)
        val scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
        val budgets = BudgetRepositoryImpl(database, dispatcher, transactions.transactionChanges)
        val subscriptions = SubscriptionRepositoryImpl(database, transactions, scheduled, SubscriptionDetector(), dispatcher) { today }
        val vm = AlertsViewModel(accounts, scheduled, subscriptions, transactions, budgets, AlertSettingsRepository(database, ioDispatcher = dispatcher)) { today }
        try {
            val checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
            transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, amount = 10_000_00, date = LocalDate(2027, 1, 1)))
            val gifts = CategoryRepositoryImpl(database, dispatcher).insertCategory(TestDataFactory.createTestCategory(name = "Gifts"))
            budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = gifts, year = 2027, amount = 500_00))
            budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = gifts, year = 2026, amount = 1_00)) // last year's
            transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, categoryId = gifts, amount = -300_00, date = LocalDate(2027, 1, 20)))
            transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, categoryId = gifts, amount = -250_00, date = LocalDate(2027, 3, 2)))
            accounts.notifyBalancesChanged()

            val alerts = vm.uiState.await { st -> st.alerts.any { it is Alert.BudgetOverspent } }.alerts
            assertEquals(listOf(Alert.BudgetOverspent(gifts, "Gifts", 550_00, 500_00, annualYear = 2027)), alerts)
        } finally {
            vm.cleanup()
            accounts.cleanup()
            database.clearAllTables()
            Dispatchers.resetMain()
        }
    }

    private suspend fun <T> Flow<T>.await(predicate: (T) -> Boolean): T = withTimeout(5.seconds) { first(predicate) }
}
