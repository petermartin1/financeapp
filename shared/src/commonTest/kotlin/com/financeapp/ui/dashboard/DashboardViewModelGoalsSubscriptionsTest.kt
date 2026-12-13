package com.financeapp.ui.dashboard

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.DashboardConfig
import com.financeapp.domain.model.DashboardWidget
import com.financeapp.domain.model.DashboardWidgetType
import com.financeapp.domain.model.DetectedSubscription
import com.financeapp.domain.model.GoalProgress
import com.financeapp.domain.model.GoalWithProgress
import com.financeapp.domain.model.SavingsGoal
import com.financeapp.domain.model.SubscriptionStatus
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.repository.GoalRepository
import com.financeapp.domain.repository.PreferencesRepository
import com.financeapp.domain.repository.SubscriptionRepository
import com.financeapp.test.FakeGoalRepository
import com.financeapp.test.FakeSubscriptionRepository
import com.financeapp.test.testGoal as goal
import com.financeapp.test.testSubscription as sub
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** The dashboard's goals tile and subscriptions card data (TODO 2.8). */
@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelGoalsSubscriptionsTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var database: Database
    private val viewModels = mutableListOf<DashboardViewModel>()
    private val goals = FakeGoalRepository()
    private val subscriptions = FakeSubscriptionRepository()
    private val prefs = Prefs()

    private class Prefs : PreferencesRepository {
        var dashboard: String? = null
        override suspend fun getThemeMode(): String? = null
        override suspend fun setThemeMode(mode: String) = Unit
        override suspend fun getDashboardConfig(): String? = dashboard
        override suspend fun setDashboardConfig(config: String) { dashboard = config }
        override suspend fun isSubscriptionInitialScanDone() = false
        override suspend fun markSubscriptionInitialScanDone() = Unit
        override suspend fun isOnboardingDone() = true
        override suspend fun markOnboardingDone() = Unit
    }

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
    }

    @AfterTest
    fun teardown() {
        viewModels.forEach { it.cleanup() }
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun dashTest(body: suspend TestScope.() -> Unit) = runTest(dispatcher, timeout = 10.seconds) {
        try { body() } finally { viewModels.forEach { it.cleanup() } }
    }

    private fun TestScope.newViewModel(): DashboardViewModel =
        DashboardViewModel(
            AccountRepositoryImpl(database, dispatcher),
            TransactionRepositoryImpl(database, dispatcher),
            prefs,
            BudgetRepositoryImpl(database, dispatcher),
            goalRepository = goals,
            subscriptionRepository = subscriptions,
            today = { LocalDate(2026, 6, 15) }
        ).also { viewModels += it; testScheduler.runCurrent() }

    @Test
    fun `the goals tile lists unarchived goals, unfinished ones first`() = dashTest {
        goals.flow.value = listOf(goal(1, 100), goal(2, 40), goal(3, 70, archived = true), goal(4, 10))

        val vm = newViewModel()
        testScheduler.runCurrent()

        assertEquals(listOf(2L, 4L, 1L), vm.uiState.value.goals.map { it.goal.id })
    }

    @Test
    fun `the goals tile follows goal changes`() = dashTest {
        val vm = newViewModel()
        testScheduler.runCurrent()
        assertEquals(emptyList(), vm.uiState.value.goals)

        goals.flow.value = listOf(goal(5, 20))
        testScheduler.runCurrent()

        assertEquals(listOf(5L), vm.uiState.value.goals.map { it.goal.id })
    }

    @Test
    fun `the subscriptions card lists active ones by next charge with a monthly total`() = dashTest {
        subscriptions.flow.value = listOf(
            sub("Music", 10_99, next = LocalDate(2026, 6, 28)),
            sub("Cloud", 120_00, cadence = TransactionFrequency.YEARLY, next = LocalDate(2026, 6, 17)),
            sub("Gym", 10_00, cadence = TransactionFrequency.WEEKLY, next = LocalDate(2026, 6, 16)),
            sub("Old", 5_00, active = false),
            sub("Nope", 7_00, status = SubscriptionStatus.DISMISSED)
        )

        val vm = newViewModel()
        testScheduler.runCurrent()

        val state = vm.uiState.value
        assertEquals(listOf("Gym", "Cloud", "Music"), state.subscriptions.map { it.displayName })
        // 10.99 + 120.00/12 + 10.00*52/12 = 10.99 + 10.00 + 43.33
        assertEquals(64_32L, state.subscriptionsMonthlyCents)
    }

    // TODO 4.4: an unconfirmed "possible" subscription is not counted on the dashboard.
    @Test
    fun `the subscriptions card leaves out unconfirmed possible subscriptions`() = dashTest {
        subscriptions.flow.value = listOf(
            sub("Music", 10_99),
            sub("Maybe", 30_00, status = SubscriptionStatus.CANDIDATE).copy(isPossible = true),
            sub("Kept", 5_00, status = SubscriptionStatus.CONFIRMED).copy(isPossible = true)
        )

        val vm = newViewModel()
        testScheduler.runCurrent()

        assertEquals(listOf("Music", "Kept"), vm.uiState.value.subscriptions.map { it.displayName }.sortedDescending())
        assertEquals(15_99L, vm.uiState.value.subscriptionsMonthlyCents)
    }

    @Test
    fun `a layout saved before 2_8 shows the new tiles`() = dashTest {
        prefs.dashboard = Json.encodeToString(
            DashboardConfig.serializer(),
            DashboardConfig(listOf(DashboardWidget("net_worth", DashboardWidgetType.NET_WORTH, true, 0)))
        )

        val vm = newViewModel()
        testScheduler.runCurrent()

        val enabled = vm.uiState.value.dashboardConfig.widgets.filter { it.enabled }.map { it.id }
        assertEquals(listOf("net_worth", "accounts", "recent", "budget", "spending", "goals", "subscriptions"), enabled)
    }
}
