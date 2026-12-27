package com.financeapp.ui.forecast

import com.financeapp.domain.model.Account
import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.DetectedSubscription
import com.financeapp.domain.model.ScheduledTransactionWithDetails
import com.financeapp.domain.model.SubscriptionStatus
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.isNearUsualAmount
import com.financeapp.domain.recurrence.nextRecurrenceDate
import com.financeapp.ui.scheduled.occurrencesThrough
import com.financeapp.ui.scheduled.unsettledOccurrences
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

enum class ForecastSource { SCHEDULED, SUBSCRIPTION }

/** One projected cash movement. [isOverdue] marks a scheduled occurrence that was due before today and not yet entered; it is counted today. */
data class ForecastEvent(
    val date: LocalDate,
    val accountId: Long,
    val amount: Long,
    val description: String,
    val source: ForecastSource,
    val isOverdue: Boolean = false
)

data class ForecastLine(val event: ForecastEvent, val balanceAfter: Long)

data class AccountForecast(
    val account: Account,
    val startingBalance: Long,
    val endingBalance: Long,
    val lowestBalance: Long,
    val lowestBalanceDate: LocalDate,
    /** First day the balance is below zero (today when it already is); always null for credit cards and loans, whose balances are normally negative. */
    val firstNegativeDate: LocalDate?,
    val lines: List<ForecastLine>
)

data class CashFlowForecast(
    val startDate: LocalDate,
    val endDate: LocalDate,
    val accounts: List<AccountForecast>
)

/**
 * Projects each account's balance forward from [today] through [horizonDays] days, starting from
 * its current ledger balance and applying:
 * - every occurrence of each active scheduled transaction up to its end date, except those already
 *   entered or recorded by an import (same matching as "Enter due"), even a few days early.
 *   Remaining ones due before today are counted today and flagged overdue. A schedule paying a loan
 *   uses the payment in effect on each date, from [loanPaymentOn] by loan account (TODO 1.11);
 * - each active, confirmed subscription that isn't already covered by an active schedule (its linked
 *   one, or one for the same payee, account and similar amount), as an outflow of its median amount
 *   on the account its last charge of about that amount came from. A stale expected date
 *   rolls forward to today or later. Subscriptions with no payee or no charge history are skipped,
 *   since there's no account to put them on.
 *
 * Within a day inflows apply before outflows, so a same-day paycheck covers a bill. Only active
 * accounts with at least one projected event are returned, in the order of [accounts].
 */
fun forecastCashFlow(
    today: LocalDate,
    horizonDays: Int,
    accounts: List<AccountWithBalance>,
    scheduled: List<ScheduledTransactionWithDetails>,
    subscriptions: List<DetectedSubscription>,
    transactions: List<Transaction>,
    loanPaymentOn: Map<Long, (LocalDate) -> Long> = emptyMap()
): CashFlowForecast {
    val endDate = today.plus(horizonDays, DateTimeUnit.DAY)
    val events = mutableListOf<ForecastEvent>()
    val active = scheduled.filter { it.scheduled.isActive }
    val unsettled = unsettledOccurrences(active.map { it.scheduled to it.scheduled.occurrencesThrough(endDate) }, transactions)

    for (item in active) {
        val s = item.scheduled
        val description = item.payeeName ?: s.memo ?: "Scheduled transaction"
        val loanPayment = s.loanAccountId?.let(loanPaymentOn::get)
        for (date in unsettled[s.id].orEmpty()) {
            // The schedule holds the payment due on its next date; a later rate change can raise or lower it.
            val amount = if (loanPayment == null) s.amount else s.amount - (loanPayment(date) - loanPayment(s.nextDate))
            events += ForecastEvent(maxOf(date, today), s.accountId, amount, description, ForecastSource.SCHEDULED, isOverdue = date < today)
        }
    }

    val chargesByPayee = transactions
        .filter { it.payeeId != null && it.amount < 0 && it.transferId == null }
        .groupBy { it.payeeId!! }
    for (sub in subscriptions) {
        if (sub.status != SubscriptionStatus.CONFIRMED || !sub.isActive) continue
        val charges = chargesByPayee[sub.payeeId ?: continue].orEmpty()
        val accountId = charges.filter { sub.isNearUsualAmount(-it.amount) }.ifEmpty { charges }
            .maxWithOrNull(compareBy<Transaction>({ it.date }, { it.id }))?.accountId ?: continue
        val isScheduled = active.any { (s) ->
            s.id == sub.scheduledTransactionId ||
                (s.payeeId == sub.payeeId && s.accountId == accountId && sub.isNearUsualAmount(-s.amount))
        }
        if (isScheduled) continue
        val anchorDay = sub.nextExpectedDate.dayOfMonth
        var date = sub.nextExpectedDate
        while (date < today) date = nextRecurrenceDate(date, sub.cadence, anchorDay)
        while (date <= endDate) {
            events += ForecastEvent(date, accountId, -sub.medianAmountCents, sub.displayName, ForecastSource.SUBSCRIPTION)
            date = nextRecurrenceDate(date, sub.cadence, anchorDay)
        }
    }

    val eventsByAccount = events.groupBy { it.accountId }
    val forecasts = accounts.filter { it.account.isActive }.mapNotNull { awb ->
        val accountEvents = eventsByAccount[awb.account.id] ?: return@mapNotNull null
        projectAccount(awb, today, accountEvents)
    }
    return CashFlowForecast(today, endDate, forecasts)
}

private fun projectAccount(awb: AccountWithBalance, today: LocalDate, events: List<ForecastEvent>): AccountForecast {
    val ordered = events.sortedWith(compareBy<ForecastEvent>({ it.date }, { if (it.amount >= 0) 0 else 1 }))
    val tracksNegative = !awb.account.type.isLiability
    var balance = awb.balance
    var lowest = balance
    var lowestDate = today
    var firstNegative: LocalDate? = if (tracksNegative && balance < 0) today else null
    val lines = ordered.map { event ->
        balance += event.amount
        if (balance < lowest) {
            lowest = balance
            lowestDate = event.date
        }
        if (tracksNegative && firstNegative == null && balance < 0) firstNegative = event.date
        ForecastLine(event, balance)
    }
    return AccountForecast(awb.account, awb.balance, balance, lowest, lowestDate, firstNegative, lines)
}
