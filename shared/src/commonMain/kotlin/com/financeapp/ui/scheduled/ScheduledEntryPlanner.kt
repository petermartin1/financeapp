package com.financeapp.ui.scheduled

import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.recurrence.nextRecurrenceDate
import com.financeapp.domain.recurrence.previousRecurrenceDate
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.math.abs

/** A single occurrence to post when catching up a due scheduled transaction. */
internal data class DueOccurrence(val date: LocalDate, val importId: String)

/**
 * Result of planning the catch-up for one scheduled transaction: the occurrences that still
 * need to be posted, and how the scheduled row should advance afterwards.
 */
internal data class DueEntryPlan(
    val occurrences: List<DueOccurrence>,
    val newNextDateMillis: Long,
    val deactivate: Boolean
)

/**
 * Deterministic import id for a scheduled-transaction occurrence. Because it depends only on the
 * scheduled id and the occurrence date, re-running the catch-up after a crash recognises
 * already-posted occurrences and skips them instead of double-posting (N4).
 */
internal fun scheduledOccurrenceImportId(scheduledId: Long, dateMillis: Long): String =
    "$SCHEDULED_IMPORT_ID_PREFIX${scheduledId}_$dateMillis"

internal const val SCHEDULED_IMPORT_ID_PREFIX = "SCHEDULED_"

/**
 * Plans the missed-occurrence catch-up for [scheduled] up to and including [today]. Occurrences
 * whose import id is already in [existingImportIds] are omitted (idempotency), while [newNextDateMillis]
 * still advances past every occurrence so the schedule moves forward exactly once.
 */
internal fun computeDueEntries(
    scheduled: ScheduledTransaction,
    today: LocalDate,
    existingImportIds: Set<String>
): DueEntryPlan {
    val occurrences = mutableListOf<DueOccurrence>()

    // The day-of-month the schedule should land on. Use the persisted anchor when present,
    // otherwise fall back to the current next date's day (legacy rows). This keeps month-end
    // schedules from drifting to the 28th after they pass a short month.
    val anchorDay = scheduled.dayOfMonth ?: scheduled.nextDate.dayOfMonth

    var currentDate = scheduled.nextDate
    while (currentDate <= today && (scheduled.endDate == null || currentDate <= scheduled.endDate)) {
        val dateMillis = currentDate.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
        val importId = scheduledOccurrenceImportId(scheduled.id, dateMillis)
        if (importId !in existingImportIds) {
            occurrences.add(DueOccurrence(currentDate, importId))
        }
        currentDate = nextScheduledDate(currentDate, scheduled.frequency, anchorDay)
    }

    val newNextDateMillis = currentDate.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
    val endDateMillis = scheduled.endDate?.atStartOfDayIn(TimeZone.UTC)?.toEpochMilliseconds()
    val deactivate = endDateMillis != null && newNextDateMillis > endDateMillis

    return DueEntryPlan(occurrences, newNextDateMillis, deactivate)
}

/**
 * Advances [current] by one period. For MONTHLY/YEARLY the result is anchored on [anchorDay]
 * (the schedule's intended day-of-month), clamped to the target month's length so a "31st"
 * schedule lands on the 28th/29th/30th in short months without losing its anchor for later
 * months. [anchorDay] defaults to [current]'s own day, which preserves day/week behaviour for
 * the other frequencies.
 */
internal fun nextScheduledDate(
    current: LocalDate,
    frequency: TransactionFrequency,
    anchorDay: Int = current.dayOfMonth
): LocalDate = nextRecurrenceDate(current, frequency, anchorDay)

/** How far (days) a real transaction's date may be from an occurrence and still record it. */
internal const val MATCH_WINDOW_DAYS = 5

/** Relative amount difference tolerated when matching (variable bills, small price changes). */
internal const val MATCH_AMOUNT_TOLERANCE = 0.15

/**
 * Pairs due occurrences with the real transactions that already record them, so a schedule doesn't
 * double-count a charge that was also imported from the bank (e.g. a schedule created from a
 * detected subscription — H12). Returns the transaction by occurrence import id. [due] must hold
 * every schedule at once: each transaction records at most one occurrence of one schedule.
 *
 * A transaction records an occurrence when it is in the same account, for the same payee, in the
 * same direction with an amount within [MATCH_AMOUNT_TOLERANCE], and dated within
 * [MATCH_WINDOW_DAYS] days. It only ever records the occurrence of the schedule it is nearest (ties
 * go to the later one), so a charge that belongs to an occurrence handled in an earlier run can't
 * also suppress the next one (TODO 0.27). Equal amounts pair first, then the closest dates. Entries
 * posted by schedules themselves never count.
 *
 * A schedule that pays a loan has no payee, so it needs the exact amount instead; a transfer counts
 * only if it goes to that loan ([existing] must then include the loan's rows). Other schedules
 * without a payee can't be matched reliably, so they are never skipped.
 */
internal fun matchRecordedOccurrences(
    due: List<Pair<ScheduledTransaction, List<DueOccurrence>>>,
    existing: List<Transaction>
): Map<String, Transaction> {
    class Pairing(val importId: String, val index: Int, val byPayee: Boolean, val amountDiff: Long, val days: Long)

    val indexesByAccount = existing.indices.groupBy { existing[it].accountId }
    val accountById by lazy { existing.associate { it.id to it.accountId } }
    fun daysApart(a: LocalDate, b: LocalDate): Long = abs(a.toEpochDays().toLong() - b.toEpochDays().toLong())

    val pairings = due.flatMap { (scheduled, occurrences) ->
        if (occurrences.isEmpty() || (scheduled.payeeId == null && scheduled.loanAccountId == null)) return@flatMap emptyList()
        val candidates = indexesByAccount[scheduled.accountId].orEmpty().filter { i ->
            val txn = existing[i]
            val diff = abs(abs(txn.amount) - abs(scheduled.amount))
            (txn.amount < 0) == (scheduled.amount < 0) &&
                txn.importId?.startsWith(SCHEDULED_IMPORT_ID_PREFIX) != true &&
                if (scheduled.payeeId != null) {
                    txn.payeeId == scheduled.payeeId && diff <= abs(scheduled.amount) * MATCH_AMOUNT_TOLERANCE
                } else {
                    diff == 0L && (txn.transferId == null || accountById[txn.transferId] == scheduled.loanAccountId)
                }
        }
        val anchorDay = scheduled.dayOfMonth ?: scheduled.nextDate.dayOfMonth
        occurrences.flatMap { occurrence ->
            val previous = previousRecurrenceDate(occurrence.date, scheduled.frequency, anchorDay)
            val next = nextScheduledDate(occurrence.date, scheduled.frequency, anchorDay)
            candidates.mapNotNull { i ->
                val date = existing[i].date
                val days = daysApart(date, occurrence.date)
                if (days > MATCH_WINDOW_DAYS || days >= daysApart(date, previous) || days > daysApart(date, next)) null
                else Pairing(occurrence.importId, i, scheduled.payeeId != null, abs(abs(existing[i].amount) - abs(scheduled.amount)), days)
            }
        }
    }.sortedWith(compareBy({ !it.byPayee }, { it.amountDiff != 0L }, { it.days }))

    val matches = LinkedHashMap<String, Transaction>()
    val claimed = mutableSetOf<Int>()
    for (p in pairings) {
        if (p.importId in matches || p.index in claimed) continue
        matches[p.importId] = existing[p.index]
        claimed += p.index
    }
    return matches
}

/** This schedule's occurrence dates from its next date through [end], stopping at its own end date. */
internal fun ScheduledTransaction.occurrencesThrough(end: LocalDate): List<LocalDate> {
    val anchorDay = dayOfMonth ?: nextDate.dayOfMonth
    val last = if (endDate != null && endDate < end) endDate else end
    return generateSequence(nextDate) { nextScheduledDate(it, frequency, anchorDay) }.takeWhile { it <= last }.toList()
}

/**
 * [occurrences] of each schedule that are still to come out of the account: not yet posted, and not
 * recorded by a real transaction (see [matchRecordedOccurrences]). Used by the forecast and bill alerts.
 */
internal fun unsettledOccurrences(
    occurrences: List<Pair<ScheduledTransaction, List<LocalDate>>>,
    transactions: List<Transaction>
): Map<Long, List<LocalDate>> {
    val postedIds = transactions.mapNotNullTo(HashSet()) { t -> t.importId?.takeIf { it.startsWith(SCHEDULED_IMPORT_ID_PREFIX) } }
    val due = occurrences.map { (scheduled, dates) ->
        scheduled to dates
            .map { DueOccurrence(it, scheduledOccurrenceImportId(scheduled.id, it.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds())) }
            .filter { it.importId !in postedIds }
    }
    val recorded = matchRecordedOccurrences(due, transactions)
    return due.associate { (scheduled, open) -> scheduled.id to open.filter { it.importId !in recorded }.map { it.date } }
}

/** [occurrences] of one schedule that no transaction in [existing] records; see [matchRecordedOccurrences]. */
internal fun occurrencesNotYetRecorded(
    scheduled: ScheduledTransaction,
    occurrences: List<DueOccurrence>,
    existing: List<Transaction>
): List<DueOccurrence> {
    val recorded = matchRecordedOccurrences(listOf(scheduled to occurrences), existing)
    return occurrences.filter { it.importId !in recorded }
}
