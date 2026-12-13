package com.financeapp.ui.alerts

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.ScheduledTransactionRepositoryImpl
import com.financeapp.data.repository.SubscriptionRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.repository.PreferencesRepository
import com.financeapp.domain.subscriptions.SubscriptionDetector
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import com.financeapp.ui.dashboard.DashboardScreen
import com.financeapp.ui.dashboard.DashboardViewModel
import com.financeapp.ui.theme.FinanceAppTheme
import com.financeapp.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

/** The alerts panel on the dashboard (TODO 4.2), over real view models and an in-memory database. */
class AlertsPanelUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private val today = LocalDate(2031, 3, 10)
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private lateinit var dashboardVm: DashboardViewModel
    private lateinit var alertsVm: AlertsViewModel

    private class Prefs : PreferencesRepository {
        override suspend fun getThemeMode(): String? = null
        override suspend fun setThemeMode(mode: String) = Unit
        override suspend fun getDashboardConfig(): String? = null
        override suspend fun setDashboardConfig(config: String) = Unit
        override suspend fun isSubscriptionInitialScanDone() = false
        override suspend fun markSubscriptionInitialScanDone() = Unit
        override suspend fun isOnboardingDone() = true
        override suspend fun markOnboardingDone() = Unit
    }

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
    }

    @After
    fun teardown() {
        dashboardVm.cleanup()
        alertsVm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun account(name: String, balance: Long): Long = runBlocking {
        val id = accounts.insertAccount(TestDataFactory.createTestAccount(name = name))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = id, amount = balance, date = LocalDate(2031, 3, 1)))
        accounts.notifyBalancesChanged()
        id
    }

    private fun show(onAccountClick: (Long) -> Unit = {}) {
        val budgets = BudgetRepositoryImpl(database, dispatcher)
        val subscriptions = SubscriptionRepositoryImpl(database, transactions, scheduled, SubscriptionDetector(), dispatcher) { today }
        dashboardVm = DashboardViewModel(accounts, transactions, Prefs(), budgets)
        alertsVm = AlertsViewModel(accounts, scheduled, subscriptions, transactions, budgets) { today }
        compose.setContent {
            FinanceAppTheme(ThemeMode.LIGHT) {
                DashboardScreen(viewModel = dashboardVm, onAccountClick = onAccountClick, onCustomize = {}, alertsViewModel = alertsVm)
            }
        }
        compose.waitForIdle()
    }

    private fun waitForText(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun `a bill due this week and a low balance are listed, and the low balance opens its account`() {
        val checking = account("Checking", 40_00)
        runBlocking {
            val payee = PayeeRepositoryImpl(database, dispatcher).insertPayee(Payee(name = "Electric"))
            scheduled.insertScheduledTransaction(
                ScheduledTransaction(
                    accountId = checking, payeeId = payee, categoryId = null, amount = -120_00, memo = null,
                    frequency = TransactionFrequency.MONTHLY, nextDate = LocalDate(2031, 3, 14), endDate = null
                )
            )
        }
        val opened = mutableListOf<Long>()
        show(onAccountClick = { opened += it })

        waitForText("Alerts (2)")
        compose.onNodeWithText("Electric (\$120.00) is due Mar 14, 2031 from Checking").assertExists()
        compose.onNode(hasText("Checking balance is low: \$40.00") and hasClickAction()).performClick()
        assertEquals(listOf(checking), opened)
    }

    @Test
    fun `dismissing an alert removes it from the panel`() {
        account("Checking", 40_00)
        show()
        waitForText("Checking balance is low")
        compose.onNodeWithText("Dismiss").performClick()
        compose.waitUntil(5_000) { alertsVm.uiState.value.alerts.isEmpty() }
        compose.waitForIdle()
        compose.onAllNodesWithText("Checking balance is low", substring = true).fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }

    @Test
    fun `snoozing an alert removes it from the panel`() {
        account("Checking", 40_00)
        show()
        waitForText("Checking balance is low")
        compose.onNodeWithText("Snooze 7d").performClick()
        compose.waitUntil(5_000) { alertsVm.uiState.value.alerts.isEmpty() }
    }

    @Test
    fun `a healthy ledger shows no alerts panel`() {
        account("Checking", 5_000_00)
        show()
        compose.waitUntil(5_000) { !alertsVm.uiState.value.isLoading }
        compose.waitForIdle()
        compose.onAllNodesWithText("Alerts", substring = true).fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }
}
