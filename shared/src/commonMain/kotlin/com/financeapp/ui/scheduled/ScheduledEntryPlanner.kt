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
 * Drops occurrences that a real transaction already records, so a schedule doesn't double-count a
 * charge that was also imported from the bank (e.g. a schedule created from a detected
 * subscription — H12). A real transaction records an occurrence when it is in the same account,
 * for the same payee, in the same direction with an amount within [MATCH_AMOUNT_TOLERANCE], and
 * dated within [MATCH_WINDOW_DAYS] days. A charge only ever records the occurrence of the schedule it
 * is nearest (ties go to the later one), so a charge that belongs to an occurrence handled in an
 * earlier run can't also suppress the next one (TODO 0.27). Each real transaction records at most one occurrence, and
 * entries posted by schedules themselves never count. Schedules without a payee can't be matched
 * reliably, so they are never skipped.
 */
internal fun occurrencesNotYetRecorded(
    scheduled: ScheduledTransaction,
    occurrences: List<DueOccurrence>,
    existing: List<Transaction>
): List<DueOccurrence> {
    val payeeId = scheduled.payeeId ?: return occurrences
    val candidates = existing.filter { txn ->
        txn.accountId == scheduled.accountId &&
            txn.payeeId == payeeId &&
            txn.importId?.startsWith(SCHEDULED_IMPORT_ID_PREFIX) != true &&
            (txn.amount < 0) == (scheduled.amount < 0) &&
            abs(abs(txn.amount) - abs(scheduled.amount)) <= abs(scheduled.amount) * MATCH_AMOUNT_TOLERANCE
    }.toMutableList()
    val anchorDay = scheduled.dayOfMonth ?: scheduled.nextDate.dayOfMonth

    return occurrences.filter { occurrence ->
        val previous = previousRecurrenceDate(occurrence.date, scheduled.frequency, anchorDay)
        val next = nextScheduledDate(occurrence.date, scheduled.frequency, anchorDay)
        fun distance(a: LocalDate, b: LocalDate) = abs(a.toEpochDays() - b.toEpochDays())
        val match = candidates
            .filter {
                val d = distance(it.date, occurrence.date)
                d <= MATCH_WINDOW_DAYS && d < distance(it.date, previous) && d <= distance(it.date, next)
            }
            .minByOrNull { abs(it.date.toEpochDays() - occurrence.date.toEpochDays()) }
        if (match != null) candidates.remove(match)
        match == null
    }
}
