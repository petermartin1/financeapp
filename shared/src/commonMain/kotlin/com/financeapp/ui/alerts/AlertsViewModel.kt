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
import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.AnnualBudgetWithSpending
import com.financeapp.domain.model.BudgetWithSpending
import com.financeapp.domain.model.DetectedSubscription
import com.financeapp.domain.model.ScheduledTransactionWithDetails
import com.financeapp.domain.model.Transaction
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/** A cash account whose low-balance threshold the user can change; [thresholdCents] is the effective value. */
data class AccountThreshold(val accountId: Long, val name: String, val thresholdCents: Long, val isCustom: Boolean)

data class AlertsUiState(
    val alerts: List<Alert> = emptyList(),
    val thresholds: List<AccountThreshold> = emptyList(),
    /** Days ahead a bill coming due is alerted (TODO 4.7). */
    val billWindowDays: Int = BILL_DUE_WINDOW_DAYS,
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
    private val settingsRepository: AlertSettingsRepository = AlertSettingsRepository(),
    /** The user's local date; injectable so tests can pin "today". */
    private val today: () -> LocalDate = { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date }
) {
    private val scope = supervisedViewModelScope()

    private val _uiState = MutableStateFlow(AlertsUiState())
    val uiState: StateFlow<AlertsUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            settingsRepository.load()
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
                    transactionRepository.getAllTransactionsWithDetails().map { list -> list.map { it.transaction } },
                    settingsRepository.settings,
                    budgetRepository.getAnnualBudgetsWithSpending(day.year, day.monthNumber)
                ) { values ->
                    @Suppress("UNCHECKED_CAST")
                    val accounts = values[0] as List<AccountWithBalance>
                    val settings = values[5] as AlertSettings
                    AlertsUiState(
                        alerts = computeAlerts(
                            day, accounts, values[1] as List<ScheduledTransactionWithDetails>,
                            values[2] as List<BudgetWithSpending>, values[3] as List<DetectedSubscription>,
                            values[4] as List<Transaction>, settings,
                            annualBudgets = values[6] as List<AnnualBudgetWithSpending>
                        ),
                        thresholds = accounts
                            .filter { it.account.isActive && it.account.type in LOW_BALANCE_ACCOUNT_TYPES }
                            .map { AccountThreshold(it.account.id, it.account.name, settings.thresholdFor(it.account.id), it.account.id in settings.lowBalanceThresholds) },
                        billWindowDays = settings.billWindowDays,
                        isLoading = false
                    )
                }
            }.collect { _uiState.value = it }
        }
    }

    /** Hides [alert] for good (until its next occurrence, which has a different key). */
    fun dismiss(alert: Alert) {
        scope.launch { settingsRepository.dismiss(alertKey(alert, today())) }
    }

    /** Hides [alert] for [days] days. */
    fun snooze(alert: Alert, days: Int = DEFAULT_SNOOZE_DAYS) {
        scope.launch {
            val now = today()
            settingsRepository.snooze(alertKey(alert, now), now.plus(days, DateTimeUnit.DAY), now)
        }
    }

    /** Sets an account's low-balance threshold in cents; null restores the default. */
    fun setLowBalanceThreshold(accountId: Long, cents: Long?) {
        scope.launch { settingsRepository.setThreshold(accountId, cents) }
    }

    /** Sets how many days ahead bills coming due are alerted; a value outside 1–60 is ignored. */
    fun setBillWindowDays(days: Int) {
        scope.launch { settingsRepository.setBillWindowDays(days) }
    }

    fun cleanup() {
        scope.cancel()
    }

    private companion object {
        const val DAY_CHECK_INTERVAL_MS = 60_000L
        const val DEFAULT_SNOOZE_DAYS = 7
    }
}
