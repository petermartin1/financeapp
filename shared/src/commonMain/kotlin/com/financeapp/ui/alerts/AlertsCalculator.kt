package com.financeapp.ui.alerts

import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.AnnualBudgetWithSpending
import com.financeapp.domain.model.BudgetWithSpending
import com.financeapp.domain.model.DetectedSubscription
import com.financeapp.domain.model.ScheduledTransactionWithDetails
import com.financeapp.domain.model.SubscriptionStatus
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.model.isNearUsualAmount
import com.financeapp.domain.recurrence.nextRecurrenceDate
import com.financeapp.ui.scheduled.occurrencesThrough
import com.financeapp.ui.scheduled.unsettledOccurrences
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlin.math.abs

/** Something on the dashboard that needs the user's attention (TODO 4.2). Amounts are cents. */
sealed interface Alert {
    /** A scheduled outflow due within [AlertSettings.billWindowDays], or due earlier and not yet entered ([isOverdue]). */
    data class BillDue(
        val scheduledId: Long,
        val description: String,
        val accountName: String,
        val amount: Long,
        val dueDate: LocalDate,
        val isOverdue: Boolean
    ) : Alert

    /**
     * A budget for the current month whose spending is past what is available (budget plus carryover),
     * or, with [annualYear] set, an annual budget whose spending this year is past the annual amount (TODO 4.6).
     */
    data class BudgetOverspent(
        val categoryId: Long,
        val categoryName: String,
        val spent: Long,
        val available: Long,
        val annualYear: Int? = null
    ) : Alert

    /** An active checking, savings or cash account below [LOW_BALANCE_THRESHOLD_CENTS]. */
    data class LowBalance(val accountId: Long, val accountName: String, val balance: Long) : Alert

    /** A confirmed subscription whose latest charge, within the last cadence period, is higher than the one before. */
    data class SubscriptionPriceIncrease(
        val subscriptionId: Long,
        val name: String,
        val previousAmount: Long,
        val newAmount: Long,
        val chargedOn: LocalDate
    ) : Alert
}

/** Bills due this many days ahead (inclusive) are shown, unless the user picks another window in [AlertSettings]. */
const val BILL_DUE_WINDOW_DAYS = 7

/** Default low-balance threshold; each account can override it in [AlertSettings]. */
const val LOW_BALANCE_THRESHOLD_CENTS = 100_00L

internal val LOW_BALANCE_ACCOUNT_TYPES = setOf(AccountType.CHECKING, AccountType.SAVINGS, AccountType.CASH)

/**
 * Builds the dashboard alert list, most urgent first: overdue bills, low balances, bills due
 * soon (by date), overspent budgets, then subscription price increases.
 *
 * [budgets] should be the current month's and [annualBudgets] the current year's, counted through
 * the current month. An annual budget is overspent once spending this year passes the annual
 * amount; spending ahead of the even pace is shown on the Budget screen, not alerted. Bills use the
 * same "already entered or imported" matching as the Scheduled screen's "Enter due", so a bill the
 * bank import already recorded, even a few days early, is not reported.
 */
fun computeAlerts(
    today: LocalDate,
    accounts: List<AccountWithBalance>,
    scheduled: List<ScheduledTransactionWithDetails>,
    budgets: List<BudgetWithSpending>,
    subscriptions: List<DetectedSubscription>,
    transactions: List<Transaction>,
    settings: AlertSettings = AlertSettings(),
    annualBudgets: List<AnnualBudgetWithSpending> = emptyList()
): List<Alert> {
    val bills = billAlerts(today, scheduled, transactions, settings.billWindowDays)
    val (overdue, upcoming) = bills.partition { it.isOverdue }

    val lowBalances = accounts
        .filter { it.account.isActive && it.account.type in LOW_BALANCE_ACCOUNT_TYPES && it.balance < settings.thresholdFor(it.account.id) }
        .sortedBy { it.balance }
        .map { Alert.LowBalance(it.account.id, it.account.name, it.balance) }

    val overspent = budgets
        .filter { it.spent > it.available }
        .map { Alert.BudgetOverspent(it.budget.categoryId, it.categoryName, it.spent, it.available) } +
        annualBudgets
            .filter { it.spent > it.budget.amount }
            .map { Alert.BudgetOverspent(it.budget.categoryId, it.categoryName, it.spent, it.budget.amount, annualYear = it.budget.year) }

    return (overdue.sortedBy { it.dueDate } +
        lowBalances +
        upcoming.sortedBy { it.dueDate } +
        overspent +
        priceIncreaseAlerts(today, subscriptions, transactions))
        .filterNot { settings.isHidden(alertKey(it, today), today) }
}

/**
 * Identifies one occurrence of an alert for dismiss/snooze (TODO 4.7): a bill by its due date, a
 * budget or low balance by calendar month (an annual budget by its year), a price increase by the charge date. The next occurrence
 * gets a new key, so dismissing this month's alert doesn't silence future ones. Keys use ids, not
 * names, which can repeat or change.
 */
fun alertKey(alert: Alert, today: LocalDate): String = when (alert) {
    is Alert.BillDue -> "bill:${alert.scheduledId}:${alert.dueDate}"
    is Alert.BudgetOverspent -> if (alert.annualYear != null) "annual-budget:${alert.categoryId}:${alert.annualYear}"
        else "budget:${alert.categoryId}:${today.year}-${today.monthNumber}"
    is Alert.LowBalance -> "low:${alert.accountId}:${today.year}-${today.monthNumber}"
    is Alert.SubscriptionPriceIncrease -> "price:${alert.subscriptionId}:${alert.chargedOn}"
}

private fun billAlerts(
    today: LocalDate,
    scheduled: List<ScheduledTransactionWithDetails>,
    transactions: List<Transaction>,
    windowDays: Int
): List<Alert.BillDue> {
    val windowEnd = today.plus(windowDays, DateTimeUnit.DAY)
    val bills = scheduled.filter { it.scheduled.isActive && it.scheduled.amount < 0 }
    val unsettled = unsettledOccurrences(bills.map { it.scheduled to it.scheduled.occurrencesThrough(windowEnd) }, transactions)
    return bills.mapNotNull { item ->
        val s = item.scheduled
        val date = unsettled[s.id]?.minOrNull() ?: return@mapNotNull null
        val description = item.payeeName ?: s.memo ?: "Scheduled transaction"
        Alert.BillDue(s.id, description, item.accountName, s.amount, date, isOverdue = date < today)
    }
}

private fun priceIncreaseAlerts(
    today: LocalDate,
    subscriptions: List<DetectedSubscription>,
    transactions: List<Transaction>
): List<Alert.SubscriptionPriceIncrease> {
    val chargesByPayee = transactions
        .filter { it.payeeId != null && it.amount < 0 && it.transferId == null }
        .groupBy { it.payeeId!! }
    return subscriptions.mapNotNull { sub ->
        if (sub.status != SubscriptionStatus.CONFIRMED || !sub.isActive) return@mapNotNull null
        val charges = sub.payeeId?.let { chargesByPayee[it] }.orEmpty().filter { sub.isNearUsualAmount(-it.amount) }
        val (previous, latest) = latestRenewal(charges, sub.cadence) ?: return@mapNotNull null
        val recent = latest.date >= today.minus(sub.cadence.days, DateTimeUnit.DAY)
        if (recent && -latest.amount > -previous.amount) {
            Alert.SubscriptionPriceIncrease(sub.id, sub.displayName, -previous.amount, -latest.amount, latest.date)
        } else null
    }
}

/**
 * The most recent two of [charges] that are one [cadence] apart, the second being the charge nearest
 * the date the first one's renewal was due. Leaves out other purchases at a store that also sells the
 * subscription.
 */
private fun latestRenewal(charges: List<Transaction>, cadence: TransactionFrequency): Pair<Transaction, Transaction>? {
    val toleranceDays = cadence.days / 4 // as the subscription detector allows
    return charges.mapNotNull { previous ->
        val due = nextRecurrenceDate(previous.date, cadence).toEpochDays()
        fun daysOff(t: Transaction) = abs(t.date.toEpochDays() - due)
        charges.filter { it.date > previous.date && daysOff(it) <= toleranceDays }
            .minWithOrNull(compareBy({ daysOff(it) }, { abs(it.amount - previous.amount) }, { -it.id }))
            ?.let { previous to it }
    }.maxWithOrNull(compareBy({ it.second.date }, { it.first.date }, { it.second.id }))
}
