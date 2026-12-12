package com.financeapp.ui.alerts

import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.BudgetRepository
import com.financeapp.domain.repository.ScheduledTransactionRepository
import com.financeapp.domain.repository.SubscriptionRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.ui.supervisedViewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

data class AlertsUiState(
    val alerts: List<Alert> = emptyList(),
    val isLoading: Boolean = true
)

/**
 * Dashboard alerts (TODO 4.2): bills coming due, budget overspend, low balances and subscription
 * price increases, recomputed whenever the underlying data changes. They are in-app only (shown
 * while the app is open), not OS notifications. See [computeAlerts] for the rules.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AlertsViewModel(
    accountRepository: AccountRepository,
    scheduledTransactionRepository: ScheduledTransactionRepository,
    subscriptionRepository: SubscriptionRepository,
    transactionRepository: TransactionRepository,
    budgetRepository: BudgetRepository,
    /** The user's local date; injectable so tests can pin "today". */
    private val today: () -> LocalDate = { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date }
) {
    private val scope = supervisedViewModelScope()

    private val _uiState = MutableStateFlow(AlertsUiState())
    val uiState: StateFlow<AlertsUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            // Re-check the date periodically so an app left open overnight moves bills into (or out
            // of) the due window and switches budgets to the new month.
            val currentDay = flow {
                while (true) {
                    emit(today())
                    delay(DAY_CHECK_INTERVAL_MS)
                }
            }.distinctUntilChanged()
            currentDay.flatMapLatest { day ->
                combine(
                    accountRepository.getAccountsWithBalances(),
                    scheduledTransactionRepository.getAllScheduledTransactions(),
                    budgetRepository.getBudgetsWithSpendingByMonth(day.year, day.monthNumber),
                    subscriptionRepository.getSubscriptions(),
                    transactionRepository.getAllTransactionsWithDetails().map { list -> list.map { it.transaction } }
                ) { accounts, scheduled, budgets, subscriptions, transactions ->
                    AlertsUiState(computeAlerts(day, accounts, scheduled, budgets, subscriptions, transactions), isLoading = false)
                }
            }.collect { _uiState.value = it }
        }
    }

    fun cleanup() {
        scope.cancel()
    }

    private companion object {
        const val DAY_CHECK_INTERVAL_MS = 60_000L
    }
}
