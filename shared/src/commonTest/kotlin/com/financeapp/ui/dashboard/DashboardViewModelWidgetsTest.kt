package com.financeapp.ui.dashboard

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.domain.repository.PreferencesRepository
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.DashboardWidget
import com.financeapp.domain.model.DashboardWidgetType
import com.financeapp.domain.model.NetWorthPoint
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.ui.error.CrashLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Widget configuration persistence and the data the dashboard widgets show. */
@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelWidgetsTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var budgets: BudgetRepositoryImpl
    // A same-thread fake: the real repository hops to Dispatchers.IO, which the test scheduler
    // can't wait for, so saves could still be in flight when the next "session" starts.
    private val store = InMemoryPrefs()
    private val prefs = store
    private val viewModels = mutableListOf<DashboardViewModel>()

    private class InMemoryPrefs : PreferencesRepository {
        var dashboard: String? = null
        var writes = 0
        override suspend fun getThemeMode(): String? = null
        override suspend fun setThemeMode(mode: String) = Unit
        override suspend fun getDashboardConfig(): String? = dashboard
        override suspend fun setDashboardConfig(config: String) { writes++; dashboard = config }
        override suspend fun isSubscriptionInitialScanDone() = false
        override suspend fun markSubscriptionInitialScanDone() = Unit
        override suspend fun isOnboardingDone() = true
        override suspend fun markOnboardingDone() = Unit
    }

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        budgets = BudgetRepositoryImpl(database, dispatcher)
    }

    @AfterTest
    fun teardown() {
        // The VM re-checks the month on a timer; it must be stopped or runTest never goes idle.
        viewModels.forEach { it.cleanup() }
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    /** runTest that always stops every VM it created, so the month timer can't keep runTest busy forever. */
    private fun dashTest(body: suspend TestScope.() -> Unit) = runTest(dispatcher, timeout = 10.seconds) {
        try { body() } finally { viewModels.forEach { it.cleanup() } }
    }

    private fun TestScope.newViewModel(): DashboardViewModel =
        DashboardViewModel(accounts, transactions, prefs, budgets, today = { LocalDate(2026, 6, 15) })
            .also { viewModels += it; testScheduler.runCurrent() }

    private fun DashboardViewModel.enabledIds() =
        uiState.value.dashboardConfig.widgets.filter { it.enabled }.map { it.id }

    @Test
    fun `a corrupt saved layout falls back to the default widgets`() = dashTest {
        store.dashboard = "{not json"

        val vm = newViewModel()

        assertEquals(listOf("net_worth", "accounts", "recent", "budget", "spending", "goals", "subscriptions"), vm.enabledIds())
    }

    @Test
    fun `a hidden widget stays hidden for the next session`() = dashTest {
        val first = newViewModel()
        first.toggleWidget("recent", enabled = false)
        testScheduler.runCurrent()
        first.cleanup()

        val second = newViewModel()

        assertEquals(listOf("net_worth", "accounts", "budget", "spending", "goals", "subscriptions"), second.enabledIds())
    }

    @Test
    fun `toggling an unknown widget id changes and saves nothing`() = dashTest {
        val vm = newViewModel()
        val before = vm.uiState.value.dashboardConfig

        vm.toggleWidget("no-such-widget", enabled = false)
        testScheduler.runCurrent()

        assertEquals(before, vm.uiState.value.dashboardConfig)
    }

    @Test
    fun `a new widget order is saved`() = dashTest {
        val vm = newViewModel()
        val reordered = listOf(
            DashboardWidget("spending", DashboardWidgetType.SPENDING_BY_CATEGORY, true, 0),
            DashboardWidget("net_worth", DashboardWidgetType.NET_WORTH, true, 1)
        )

        vm.updateWidgetOrder(reordered)
        testScheduler.runCurrent()
        vm.cleanup()

        // Widgets missing from a saved layout are appended after it (TODO 2.8), so the saved order leads.
        assertEquals(reordered, newViewModel().uiState.value.dashboardConfig.widgets.take(2))
    }

    @Test
    fun `reset restores every default widget and saves it`() = dashTest {
        val vm = newViewModel()
        vm.toggleWidget("net_worth", false)
        vm.toggleWidget("spending", false)
        testScheduler.runCurrent()

        assertEquals(listOf("accounts", "recent", "budget", "goals", "subscriptions"), vm.enabledIds())

        vm.resetToDefaults()
        testScheduler.runCurrent()

        assertEquals(listOf("net_worth", "accounts", "recent", "budget", "spending", "goals", "subscriptions"), vm.enabledIds())
    }

    @Test
    fun `toggling a widget saves the layout without reporting an error`() = dashTest {
        val reported = mutableListOf<String>()
        val originalSink = CrashLog.sink
        CrashLog.sink = { reported += it }
        try {
            val vm = newViewModel()
            vm.toggleWidget("budget", enabled = false)
            testScheduler.runCurrent()

            assertTrue(reported.isEmpty(), "unexpected error: $reported")
            assertTrue(store.dashboard.orEmpty().contains("budget"), "layout was not saved: ${store.dashboard}")
        } finally {
            CrashLog.sink = originalSink
        }
    }

    @Test
    fun `recent transactions are the five newest, newest first`() = dashTest {
        val checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val days = listOf(3, 9, 1, 7, 5, 2, 8)
        days.forEach { day ->
            transactions.insertTransaction(
                TestDataFactory.createTestTransaction(accountId = checking, amount = -day * 100L, date = LocalDate(2026, 6, day))
            )
        }

        val vm = newViewModel()
        testScheduler.advanceTimeBy(1)
        testScheduler.runCurrent()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals(listOf(9, 8, 7, 5, 3), vm.uiState.value.recentTransactions.map { it.transaction.date.dayOfMonth })
    }

    @Test
    fun `net worth nets credit card debt against cash`() = dashTest {
        val checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val card = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Visa", type = AccountType.CREDIT_CARD))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, amount = 2_500_00))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = card, amount = -3_000_01))

        val vm = newViewModel()
        testScheduler.runCurrent()

        assertEquals(-500_01L, vm.uiState.value.totalBalance)
        assertEquals(setOf("Checking" to 2_500_00L, "Visa" to -3_000_01L), vm.uiState.value.accounts.map { it.account.name to it.balance }.toSet())
    }

    @Test
    fun `the net worth sparkline history runs month-end by month-end to today and follows new transactions`() = dashTest {
        val checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, amount = 1_000_00, date = LocalDate(2026, 4, 3)))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, amount = -200_00, date = LocalDate(2026, 6, 2)))

        val vm = newViewModel()
        testScheduler.runCurrent()

        assertEquals(
            listOf(NetWorthPoint(2026, 4, 1_000_00), NetWorthPoint(2026, 5, 1_000_00), NetWorthPoint(2026, 6, 800_00)),
            vm.uiState.value.netWorthHistory
        )

        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, amount = 50_00, date = LocalDate(2026, 5, 20)))
        accounts.notifyBalancesChanged() // the app wires this to every transaction change
        testScheduler.runCurrent()

        assertEquals(
            listOf(NetWorthPoint(2026, 4, 1_000_00), NetWorthPoint(2026, 5, 1_050_00), NetWorthPoint(2026, 6, 850_00)),
            vm.uiState.value.netWorthHistory
        )
    }

    @Test
    fun `a long ledger keeps only the last twelve points for the sparkline`() = dashTest {
        val checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, amount = 10_00, date = LocalDate(2020, 1, 1)))

        val vm = newViewModel()
        testScheduler.runCurrent()

        val history = vm.uiState.value.netWorthHistory
        assertEquals(12, history.size)
        assertEquals(NetWorthPoint(2025, 7, 10_00), history.first())
        assertEquals(NetWorthPoint(2026, 6, 10_00), history.last())
    }

    @Test
    fun `no budgets means a zero budget total`() = dashTest {
        val vm = newViewModel()
        testScheduler.runCurrent()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals(0L, vm.uiState.value.monthlyBudgetTotal)
        assertEquals(0L, vm.uiState.value.monthlyBudgetSpent)
        assertTrue(vm.uiState.value.recentTransactions.isEmpty())
    }
}
