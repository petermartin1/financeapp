package com.financeapp.ui.forecast

import com.financeapp.domain.model.Account
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.DetectedSubscription
import com.financeapp.domain.model.ScheduledTransactionWithDetails
import com.financeapp.domain.model.SubscriptionStatus
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.recurrence.nextRecurrenceDate
import com.financeapp.ui.scheduled.DueOccurrence
import com.financeapp.ui.scheduled.SCHEDULED_IMPORT_ID_PREFIX
import com.financeapp.ui.scheduled.occurrencesNotYetRecorded
import com.financeapp.ui.scheduled.scheduledOccurrenceImportId
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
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
    /** First day the balance is below zero (today when it already is); always null for credit cards, whose balances are normally negative. */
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
 * - every occurrence of each active scheduled transaction up to its end date. Occurrences that were
 *   due before today and haven't been entered (or already recorded by an import, same matching as
 *   "Enter due") are counted today and flagged overdue;
 * - each active, confirmed subscription that isn't already covered by a schedule, as an outflow of
 *   its median amount on the account its payee was most recently charged to. A stale expected date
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
    transactions: List<Transaction>
): CashFlowForecast {
    val endDate = today.plus(horizonDays, DateTimeUnit.DAY)
    val events = mutableListOf<ForecastEvent>()
    val byAccount = transactions.groupBy { it.accountId }

    for (item in scheduled) {
        val s = item.scheduled
        if (!s.isActive) continue
        val anchorDay = s.dayOfMonth ?: s.nextDate.dayOfMonth
        val description = item.payeeName ?: s.memo ?: "Scheduled transaction"
        val overdue = mutableListOf<DueOccurrence>()
        var date = s.nextDate
        while (date <= endDate && (s.endDate == null || date <= s.endDate)) {
            if (date < today) {
                val millis = date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
                overdue += DueOccurrence(date, scheduledOccurrenceImportId(s.id, millis))
            } else {
                events += ForecastEvent(date, s.accountId, s.amount, description, ForecastSource.SCHEDULED)
            }
            date = nextRecurrenceDate(date, s.frequency, anchorDay)
        }
        if (overdue.isNotEmpty()) {
            val existing = byAccount[s.accountId].orEmpty()
            val postedIds = existing.mapNotNull { it.importId }
                .filter { it.startsWith(SCHEDULED_IMPORT_ID_PREFIX) }.toSet()
            occurrencesNotYetRecorded(s, overdue.filter { it.importId !in postedIds }, existing).forEach {
                events += ForecastEvent(today, s.accountId, s.amount, description, ForecastSource.SCHEDULED, isOverdue = true)
            }
        }
    }

    val scheduleIds = scheduled.map { it.scheduled.id }.toSet()
    val lastChargeAccount = transactions
        .filter { it.payeeId != null && it.transferId == null }
        .groupBy { it.payeeId!! }
        .mapValues { (_, txns) -> txns.maxWith(compareBy<Transaction>({ it.date }, { it.id })).accountId }
    for (sub in subscriptions) {
        if (sub.status != SubscriptionStatus.CONFIRMED || !sub.isActive) continue
        if (sub.scheduledTransactionId != null && sub.scheduledTransactionId in scheduleIds) continue
        val accountId = sub.payeeId?.let { lastChargeAccount[it] } ?: continue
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
    val tracksNegative = awb.account.type != AccountType.CREDIT_CARD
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
