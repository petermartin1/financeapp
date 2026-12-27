package com.financeapp.ui.forecast

import com.financeapp.domain.loans.Amortization
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.LoanRepository
import com.financeapp.domain.repository.ScheduledTransactionRepository
import com.financeapp.domain.repository.SubscriptionRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.ui.currentDayFlow
import com.financeapp.ui.supervisedViewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/** The forecast lengths offered, in days. */
val FORECAST_HORIZONS = listOf(30, 60, 90)

data class ForecastUiState(
    val horizonDays: Int = FORECAST_HORIZONS.first(),
    val forecast: CashFlowForecast? = null,
    val isLoading: Boolean = true
)

/**
 * Cash-flow forecast (TODO 2.2): projects account balances forward from scheduled transactions and
 * confirmed subscriptions, recomputing whenever balances, schedules, subscriptions, transactions or
 * the chosen horizon change, and when the day does. See [forecastCashFlow] for the projection rules.
 */
class ForecastViewModel(
    accountRepository: AccountRepository,
    scheduledTransactionRepository: ScheduledTransactionRepository,
    subscriptionRepository: SubscriptionRepository,
    transactionRepository: TransactionRepository,
    loanRepository: LoanRepository? = null,
    /** The user's local date; injectable so tests can pin "today". */
    private val today: () -> LocalDate = { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date }
) {
    private val scope = supervisedViewModelScope()
    private val horizon = MutableStateFlow(FORECAST_HORIZONS.first())

    private val _uiState = MutableStateFlow(ForecastUiState())
    val uiState: StateFlow<ForecastUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            combine(
                accountRepository.getAccountsWithBalances(),
                scheduledTransactionRepository.getAllScheduledTransactions(),
                subscriptionRepository.getSubscriptions(),
                transactionRepository.getAllTransactionsWithDetails().map { list -> list.map { it.transaction } },
                combine(horizon, currentDayFlow(today)) { days, day -> days to day }
            ) { accounts, scheduled, subscriptions, transactions, (days, day) ->
                // Read here, not as a flow: changing a loan's terms or rates also notifies the schedules.
                val loans = scheduled.mapNotNull { it.scheduled.loanAccountId }.distinct().mapNotNull { loanId ->
                    val terms = loanRepository?.getTerms(loanId) ?: return@mapNotNull null
                    val changes = loanRepository.getRateChanges(loanId).map { it.toRateChange() }
                    loanId to { date: LocalDate -> Amortization.paymentOn(date, terms.monthlyPaymentCents, changes) }
                }.toMap()
                ForecastUiState(
                    horizonDays = days,
                    forecast = forecastCashFlow(day, days, accounts, scheduled, subscriptions, transactions, loans),
                    isLoading = false
                )
            }.collect { _uiState.value = it }
        }
    }

    fun setHorizon(days: Int) {
        require(days > 0) { "Forecast horizon must be positive" }
        horizon.value = days
    }

    fun cleanup() {
        scope.cancel()
    }
}
