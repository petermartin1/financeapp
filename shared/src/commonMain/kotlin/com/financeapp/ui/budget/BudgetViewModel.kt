package com.financeapp.ui.budget

import com.financeapp.domain.model.monthTotals
import com.financeapp.ui.supervisedViewModelScope

import com.financeapp.domain.model.AnnualBudget
import com.financeapp.domain.model.AnnualBudgetProgress
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.BudgetPeriodConflictException
import com.financeapp.domain.model.BudgetSummary
import com.financeapp.domain.model.BudgetTotals
import com.financeapp.domain.model.annualBudgetPaceToDate
import com.financeapp.domain.model.annualTotals
import com.financeapp.domain.repository.BudgetRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlinx.datetime.*

@OptIn(ExperimentalCoroutinesApi::class)
class BudgetViewModel(
    private val budgetRepository: BudgetRepository,
    /** The user's local date; injectable so tests can pin "today". */
    private val today: () -> LocalDate = { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date }
) {
    private val scope = supervisedViewModelScope()

    private val now = today()
    private val _selectedYear = MutableStateFlow(now.year)
    private val _selectedMonth = MutableStateFlow(now.monthNumber)
    private val _message = MutableStateFlow<String?>(null)

    val uiState: StateFlow<BudgetUiState> = combine(
        _selectedYear,
        _selectedMonth
    ) { year, month ->
        year to month
    }.flatMapLatest { (year, month) ->
        combine(
            budgetRepository.getBudgetsWithSpendingByMonth(year, month),
            budgetRepository.getAnnualBudgetsWithSpending(year, month),
            _message
        ) { budgetsWithSpending, annuals, message ->
                val day = today()
                val annualProgress = annuals
                    .map { AnnualBudgetProgress(it, annualBudgetPaceToDate(it.budget.amount, year, month, day)) }
                    .sortedByDescending { it.item.percentUsed }
                val sortedBudgets = budgetsWithSpending.sortedByDescending { it.percentUsed }

                val totals = budgetsWithSpending.monthTotals()
                val totalBudgeted = totals.budgeted
                val totalSpent = totals.spent

                val summary = BudgetSummary(
                    totalBudgeted = totalBudgeted,
                    totalSpent = totalSpent,
                    totalRemaining = totals.remaining,
                    budgets = sortedBudgets,
                    totalCarryover = totals.carryover
                )

                BudgetUiState(
                    selectedYear = year,
                    selectedMonth = month,
                    summary = summary,
                    isLoading = false,
                    monthElapsedPercent = monthElapsedPercent(day, year, month),
                    annualBudgets = annualProgress,
                    annualTotals = annuals.annualTotals(),
                    annualPaceToDate = annualProgress.filterNot { it.item.rolledIntoParentBudget }.sumOf { it.paceToDate },
                    message = message
                )
            }
    }.stateIn(
        scope = scope,
        started = SharingStarted.Lazily,
        initialValue = BudgetUiState()
    )

    fun loadBudgets(year: Int, month: Int) {
        _selectedYear.value = year
        _selectedMonth.value = month
    }

    fun previousMonth() {
        val year = _selectedYear.value
        val month = _selectedMonth.value
        val newMonth = if (month == 1) 12 else month - 1
        val newYear = if (month == 1) year - 1 else year
        loadBudgets(newYear, newMonth)
    }

    fun nextMonth() {
        val year = _selectedYear.value
        val month = _selectedMonth.value
        val newMonth = if (month == 12) 1 else month + 1
        val newYear = if (month == 12) year + 1 else year
        loadBudgets(newYear, newMonth)
    }

    fun addBudget(categoryId: Long, amount: Long, rollover: Boolean = false) {
        val year = _selectedYear.value
        val month = _selectedMonth.value
        scope.launch {
            try {
                budgetRepository.insertOrUpdateBudget(
                    Budget(
                        id = 0,
                        categoryId = categoryId,
                        amount = amount,
                        year = year,
                        month = month,
                        rollover = rollover
                    )
                )
            } catch (e: BudgetPeriodConflictException) {
                _message.value = "${e.message}. Delete it to budget by month."
            }
        }
    }

    /**
     * Sets [categoryId]'s annual budget for the viewed year (TODO 4.6). Refused, with a message, when
     * the category has monthly budgets that year.
     */
    fun addAnnualBudget(categoryId: Long, amount: Long) {
        val year = _selectedYear.value
        scope.launch {
            try {
                budgetRepository.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = categoryId, year = year, amount = amount))
            } catch (e: BudgetPeriodConflictException) {
                _message.value = "${e.message}. Delete them to set an annual budget."
            }
        }
    }

    fun deleteAnnualBudget(id: Long) {
        scope.launch { budgetRepository.deleteAnnualBudget(id) }
    }

    /** Clears the message shown after copying budgets or a refused add. */
    fun dismissMessage() {
        _message.value = null
    }

    /** Turns carrying this budget's leftover (or overspend) into next month on or off (TODO 4.1). */
    fun setRollover(budgetId: Long, enabled: Boolean) {
        scope.launch {
            budgetRepository.getBudgetById(budgetId)?.let {
                budgetRepository.updateBudget(it.copy(rollover = enabled))
            }
        }
    }

    fun updateBudget(budgetId: Long, amount: Long) {
        scope.launch {
            val budget = budgetRepository.getBudgetById(budgetId)
            budget?.let {
                budgetRepository.updateBudget(it.copy(amount = amount))
            }
        }
    }

    /**
     * Copies the previous month's budgets (amounts and rollover flags) into the selected month,
     * skipping categories already budgeted there (by month or by the year). [onResult] gets the number
     * of budgets created, and the screen says how many were copied or that there was nothing to copy (TODO 4.6).
     */
    fun copyLastMonthsBudgets(onResult: (Int) -> Unit = {}) {
        val year = _selectedYear.value
        val month = _selectedMonth.value
        val fromMonth = if (month == 1) 12 else month - 1
        val fromYear = if (month == 1) year - 1 else year
        scope.launch {
            val copied = budgetRepository.copyBudgets(fromYear, fromMonth, year, month)
            val from = "${MONTH_NAMES[fromMonth - 1]} $fromYear"
            _message.value = when (copied) {
                0 -> "Nothing to copy from $from"
                1 -> "Copied 1 budget from $from"
                else -> "Copied $copied budgets from $from"
            }
            onResult(copied)
        }
    }

    fun deleteBudget(budgetId: Long) {
        scope.launch {
            budgetRepository.deleteBudget(budgetId)
        }
    }

    fun getAvailableCategories(onResult: (List<Pair<Long, String>>) -> Unit) {
        scope.launch {
            val categories = budgetRepository.getExpenseCategories()
            onResult(categories)
        }
    }

    /**
     * Cleanup method to cancel all background coroutines.
     * Should be called when the ViewModel is no longer needed (e.g., in tests).
     */
    fun cleanup() {
        scope.cancel()
    }
}

data class BudgetUiState(
    val selectedYear: Int = kotlin.time.Clock.System.now()
        .toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault()).year,
    val selectedMonth: Int = kotlin.time.Clock.System.now()
        .toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault()).monthNumber,
    val summary: BudgetSummary = BudgetSummary(0, 0, 0, emptyList()),
    val isLoading: Boolean = true,
    /** Share of the viewed month's days that have started, for the pace marker; null unless it is this month. */
    val monthElapsedPercent: Int? = null,
    /** The viewed year's annual budgets, spent from January 1 through the viewed month (TODO 4.6). */
    val annualBudgets: List<AnnualBudgetProgress> = emptyList(),
    val annualTotals: BudgetTotals = BudgetTotals(0, 0),
    /** What an even pace would have spent of the annual budgets by now (sum of their pace to date). */
    val annualPaceToDate: Long = 0,
    /** A one-off note for the user, such as how many budgets were copied; cleared by dismissMessage. */
    val message: String? = null
)

internal val MONTH_NAMES = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December"
)

/**
 * How far through [year]/[month] [today] is, as a percent of its days (today counts as started), or
 * null when [today] is in another month. Drawn as a pace marker on the budget bars (TODO 2.8).
 */
fun monthElapsedPercent(today: LocalDate, year: Int, month: Int): Int? {
    if (today.year != year || today.monthNumber != month) return null
    val first = LocalDate(year, month, 1)
    val daysInMonth = first.daysUntil(first.plus(1, DateTimeUnit.MONTH))
    return today.dayOfMonth * 100 / daysInMonth
}

/** Spent as a percent of what can be spent (budget plus carryover); null when nothing is available. */
fun budgetUsedPercent(spent: Long, available: Long): Int? =
    if (available <= 0) null else (spent * 100 / available).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
