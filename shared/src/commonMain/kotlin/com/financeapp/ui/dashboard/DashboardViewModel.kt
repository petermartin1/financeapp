package com.financeapp.ui.dashboard

import com.financeapp.domain.model.monthTotals
import com.financeapp.domain.model.annualBudgetPaceToDate
import com.financeapp.domain.model.annualTotals
import com.financeapp.ui.supervisedViewModelScope

import com.financeapp.domain.model.DashboardConfig
import com.financeapp.domain.model.DashboardWidget
import com.financeapp.domain.model.DashboardWidgetType
import com.financeapp.domain.model.defaultWidgets
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.BudgetRepository
import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.domain.reporting.computeNetWorth
import com.financeapp.domain.reporting.recentNetWorthHistory
import com.financeapp.domain.model.NetWorthPoint
import com.financeapp.domain.repository.PerformanceRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import com.financeapp.domain.model.DetectedSubscription
import com.financeapp.domain.model.GoalWithProgress
import com.financeapp.domain.model.isCurrent
import com.financeapp.domain.model.monthlyEquivalentCents
import com.financeapp.domain.repository.GoalRepository
import com.financeapp.domain.repository.SubscriptionRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.domain.repository.PreferencesRepository
import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.Positions
import com.financeapp.domain.model.TransactionWithDetails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

data class DashboardUiState(
    val isLoading: Boolean = true,
    val accounts: List<AccountWithBalance> = emptyList(),
    val totalBalance: Long = 0,
    val recentTransactions: List<TransactionWithDetails> = emptyList(),
    val dashboardConfig: DashboardConfig = DashboardConfig(),
    val monthlyBudgetSpent: Long = 0,
    val monthlyBudgetTotal: Long = 0,
    /** Whether this month has budgets at all; overspending carried over can make the total zero or less. */
    val hasMonthlyBudgets: Boolean = false,
    /** This year's annual budgets (TODO 4.6): their total, spending year to date and an even pace's spending by today. */
    val annualBudgetTotal: Long = 0,
    val annualBudgetSpent: Long = 0,
    val annualBudgetPaceToDate: Long = 0,
    val spendingByCategory: Map<String, Long> = emptyMap(),
    /** Unarchived savings goals, unfinished first (TODO 2.8). */
    val goals: List<GoalWithProgress> = emptyList(),
    /** Subscriptions still being charged, soonest next charge first (TODO 2.8). */
    val subscriptions: List<DetectedSubscription> = emptyList(),
    val subscriptionsMonthlyCents: Long = 0,
    /** Net worth at the last 11 month-ends plus today, oldest first: the Net Worth sparkline (TODO 2.8). */
    val netWorthHistory: List<NetWorthPoint> = emptyList()
)

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModel(
    private val accountRepository: AccountRepository,
    private val transactionRepository: TransactionRepository,
    private val preferencesRepository: PreferencesRepository,
    private val budgetRepository: BudgetRepository,
    private val investmentRepository: InvestmentRepository? = null,
    private val goalRepository: GoalRepository? = null,
    private val subscriptionRepository: SubscriptionRepository? = null,
    /** Portfolio snapshots value past month-ends' holdings in the sparkline; without them, today's value. */
    private val performanceRepository: PerformanceRepository? = null,
    private val today: () -> LocalDate = {
        Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    }
) {
    private val scope = supervisedViewModelScope()
    private val json = Json { ignoreUnknownKeys = true }
    private var observeJob: Job? = null

    private val _uiState = MutableStateFlow(DashboardUiState())
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    init {
        loadDashboard()
    }

    fun loadDashboard() {
        // Load dashboard config (one-time preference read)
        scope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true)
            val configJson = preferencesRepository.getDashboardConfig()
            val config = if (configJson != null) {
                try {
                    json.decodeFromString<DashboardConfig>(configJson)
                } catch (e: Exception) {
                    DashboardConfig()
                }
            } else {
                DashboardConfig()
            }
            _uiState.update { it.copy(dashboardConfig = config.withMissingDefaults()) }
        }

        // Start reactive observation of data (cancel any previous)
        observeJob?.cancel()
        observeJob = scope.launch {
            goalRepository?.let { repo ->
                launch {
                    repo.getGoalsWithProgress().collect { all ->
                        val goals = all.filterNot { it.goal.archived }.sortedBy { it.progress.isComplete }
                        _uiState.update { it.copy(goals = goals) }
                    }
                }
            }
            subscriptionRepository?.let { repo ->
                launch {
                    repo.getSubscriptions().collect { all ->
                        val current = all.filter { it.isCurrent }.sortedBy { it.nextExpectedDate }
                        _uiState.update {
                            it.copy(
                                subscriptions = current,
                                subscriptionsMonthlyCents = current.sumOf { s -> s.monthlyEquivalentCents() }
                            )
                        }
                    }
                }
            }
            // The budget widget shows the *current* month; re-check it periodically so an app left
            // open across midnight at month end doesn't keep showing last month (M18).
            val currentMonth = flow {
                while (true) {
                    val date = today()
                    emit(date.year to date.monthNumber)
                    delay(MONTH_CHECK_INTERVAL_MS)
                }
            }.distinctUntilChanged()
            launch {
                currentMonth.flatMapLatest { (year, month) ->
                    budgetRepository.getAnnualBudgetsWithSpending(year, month)
                }.collect { annuals ->
                    val day = today()
                    val counted = annuals.filterNot { it.rolledIntoParentBudget }
                    val totals = annuals.annualTotals()
                    _uiState.update {
                        it.copy(
                            annualBudgetTotal = totals.budgeted,
                            annualBudgetSpent = totals.spent,
                            annualBudgetPaceToDate = counted.sumOf { a ->
                                annualBudgetPaceToDate(a.budget.amount, a.budget.year, a.throughMonth, day)
                            }
                        )
                    }
                }
            }
            combine(
                accountRepository.getAccountsWithBalances(),
                transactionRepository.getAllTransactionsWithDetails(),
                currentMonth.flatMapLatest { (year, month) -> budgetRepository.getBudgetsWithSpendingByMonth(year, month) },
                investmentRepository?.getPositions() ?: flowOf(Positions(emptyList())),
                performanceRepository?.getPortfolioSnapshots(0L, Long.MAX_VALUE) ?: flowOf(emptyList())
            ) { accounts, allTransactions, budgetsWithSpending, (holdings, shorts), snapshots ->
                // Net worth includes investment holdings, not just transaction balances (H8).
                val totalBalance = computeNetWorth(accounts, holdings, shorts)
                val recentTransactions = allTransactions
                    .sortedByDescending { it.transaction.date }
                    .take(5)
                val spending = transactionRepository.getSpendingByCategory()
                val budgetTotals = budgetsWithSpending.monthTotals()
                // What can be spent this month, including money rolled over from last month (TODO 4.1).
                val monthlyBudgetTotal = budgetTotals.budgeted + budgetTotals.carryover
                val monthlyBudgetSpent = budgetTotals.spent
                // Same month-end rebuild as the Reports Net Worth Trend (TODO 0.26).
                val netWorthHistory: List<NetWorthPoint> =
                    recentNetWorthHistory(accounts, holdings, allTransactions.map { it.transaction }, snapshots, today(), shorts = shorts);

                { state: DashboardUiState ->
                    state.copy(
                        isLoading = false,
                        accounts = accounts,
                        totalBalance = totalBalance,
                        recentTransactions = recentTransactions,
                        spendingByCategory = spending,
                        monthlyBudgetSpent = monthlyBudgetSpent,
                        monthlyBudgetTotal = monthlyBudgetTotal,
                        hasMonthlyBudgets = budgetsWithSpending.isNotEmpty(),
                        netWorthHistory = netWorthHistory
                    )
                }
            }.collect { apply ->
                // Applied to the latest state so the goals/subscriptions collectors' updates survive.
                _uiState.update(apply)
            }
        }
    }

    fun updateWidgetOrder(widgets: List<DashboardWidget>) {
        scope.launch {
            val newConfig = DashboardConfig(widgets)
            _uiState.value = _uiState.value.copy(dashboardConfig = newConfig)
            preferencesRepository.setDashboardConfig(json.encodeToString(newConfig))
        }
    }

    fun toggleWidget(widgetId: String, enabled: Boolean) {
        scope.launch {
            val currentWidgets = _uiState.value.dashboardConfig.widgets.toMutableList()
            val index = currentWidgets.indexOfFirst { it.id == widgetId }
            if (index >= 0) {
                currentWidgets[index] = currentWidgets[index].copy(enabled = enabled)
                val newConfig = DashboardConfig(currentWidgets)
                _uiState.value = _uiState.value.copy(dashboardConfig = newConfig)
                preferencesRepository.setDashboardConfig(json.encodeToString(newConfig))
            }
        }
    }

    fun cleanup() {
        observeJob?.cancel()
        scope.cancel()
    }

    private companion object {
        const val MONTH_CHECK_INTERVAL_MS = 60_000L
    }

    fun resetToDefaults() {
        scope.launch {
            val newConfig = DashboardConfig(defaultWidgets())
            _uiState.value = _uiState.value.copy(dashboardConfig = newConfig)
            preferencesRepository.setDashboardConfig(json.encodeToString(newConfig))
        }
    }
}
