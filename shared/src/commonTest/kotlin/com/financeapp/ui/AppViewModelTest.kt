package com.financeapp.ui

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.quotes.YahooFinanceClient
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.PerformanceRepositoryImpl
import com.financeapp.data.repository.PreferencesRepositoryImpl
import com.financeapp.data.repository.QuoteRepositoryImpl
import com.financeapp.data.repository.ScheduledTransactionRepositoryImpl
import com.financeapp.data.repository.SubscriptionRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.data.seed.DatabaseSeeder
import com.financeapp.domain.service.PriceRefreshService
import com.financeapp.domain.service.SnapshotScheduler
import com.financeapp.domain.service.SubscriptionScanService
import com.financeapp.domain.subscriptions.SubscriptionDetector
import com.financeapp.test.MapPreferencesStore
import com.financeapp.test.createTestDatabase
import com.financeapp.ui.error.CrashLog
import com.financeapp.ui.theme.ThemeMode
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Post-unlock bootstrap against real repositories on an in-memory database. The repositories and
 * preferences hop to Dispatchers.IO internally, so these tests wait on real time (bounded).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelTest {

    private val db = createTestDatabase()
    private val prefsStore = MapPreferencesStore()
    private val prefs = PreferencesRepositoryImpl(prefsStore)
    private val categories = CategoryRepositoryImpl(db)
    private val investments = InvestmentRepositoryImpl(db)
    private val transactions = TransactionRepositoryImpl(db)
    private val quotes = QuoteRepositoryImpl(YahooFinanceClient(HttpClient()), investments, prefsStore)
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val priceRefresh = PriceRefreshService(quotes, investments, serviceScope)
    private val snapshots = SnapshotScheduler(PerformanceRepositoryImpl(db, investments, quotes), serviceScope)
    private val subscriptionScan = SubscriptionScanService(
        SubscriptionRepositoryImpl(db, transactions, ScheduledTransactionRepositoryImpl(db), SubscriptionDetector()),
        prefs
    )

    private lateinit var vm: AppViewModel

    @BeforeTest fun setUp() {
        Dispatchers.setTestMain(UnconfinedTestDispatcher())
        CrashLog.sink = {}
        vm = AppViewModel(prefs, priceRefresh, DatabaseSeeder(categories), snapshots, subscriptionScan)
    }

    @AfterTest fun tearDown() {
        // The price refresh and snapshot loops run forever; stop them so nothing leaks between tests.
        priceRefresh.stopAutoRefresh()
        snapshots.stopDailySnapshots()
        serviceScope.cancel()
        Dispatchers.resetTestMain()
    }

    private suspend fun eventually(what: String, check: suspend () -> Boolean) {
        withTimeout(10_000) { while (!check()) delay(10) }
        assertTrue(check(), what)
    }

    @Test
    fun `unlocking a fresh database seeds the default categories`() = runBlocking<Unit> {
        vm.startPostUnlock()
        eventually("default categories seeded") {
            categories.getAllCategories().first().any { it.name == "Salary & Wages" }
        }
    }

    @Test
    fun `the saved theme is restored after unlock`() = runBlocking<Unit> {
        prefsStore.values["theme_mode"] = "DARK"
        assertEquals(ThemeMode.SYSTEM, vm.themeMode.value, "nothing is read before unlock")
        vm.startPostUnlock()
        withTimeout(10_000) { vm.themeMode.first { it == ThemeMode.DARK } }
    }

    @Test
    fun `an unknown saved theme falls back to following the system`() = runBlocking<Unit> {
        vm.setThemeMode(ThemeMode.LIGHT)
        withTimeout(10_000) { vm.themeMode.first { it == ThemeMode.LIGHT } }
        prefsStore.values["theme_mode"] = "NEON"
        vm.startPostUnlock()
        withTimeout(10_000) { vm.themeMode.first { it == ThemeMode.SYSTEM } }
    }

    @Test
    fun `choosing a theme saves it for the next launch`() = runBlocking<Unit> {
        vm.setThemeMode(ThemeMode.DARK)
        withTimeout(10_000) { vm.themeMode.first { it == ThemeMode.DARK } }
        assertEquals("DARK", prefsStore.values["theme_mode"])
    }

    @Test
    fun `the one-time subscription scan runs and is remembered`() = runBlocking<Unit> {
        vm.startPostUnlock()
        eventually("initial scan flagged as done") { prefs.isSubscriptionInitialScanDone() }
    }

    @Test
    fun `automatic price refresh is started`() = runBlocking<Unit> {
        vm.startPostUnlock()
        withTimeout(10_000) { priceRefresh.lastRefreshTime.first { it != null } }
    }
}
