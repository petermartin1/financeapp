package com.financeapp.domain.goals

import com.financeapp.domain.model.GoalProgress
import com.financeapp.domain.time.toCalendarDate
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.monthsUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * Pure pace/progress math for savings goals. Progress = linked account balance vs target;
 * pacing is a straight line from goal creation to the deadline (full-balance counting, so a
 * pre-funded account simply starts ahead). See the 2026-07-09 savings-goals spec.
 */
object GoalProgressCalculator {

    /** Months of history the contribution rate looks back over (TODO 4.3). */
    const val CONTRIBUTION_WINDOW_MONTHS = 3

    /** Projections further out than this are shown as "too far" rather than as a date. */
    private const val MAX_PROJECTION_DAYS = 100L * 366

    /**
     * First calendar day *after* which transactions count toward the trailing contribution rate:
     * the window is (start, today], exactly [CONTRIBUTION_WINDOW_MONTHS] calendar months long.
     */
    fun contributionWindowStart(today: LocalDate): LocalDate =
        today.minus(CONTRIBUTION_WINDOW_MONTHS, DateTimeUnit.MONTH)

    /**
     * @param trailingNetCents net money added to the linked account in the contribution window
     *   ([contributionWindowStart], today] — null when not measured (no account). Drives the
     *   projected completion date: the remainder at the same daily pace (TODO 4.3).
     * @param firstContribution the day money was first added to the account. When that is inside the
     *   window, the pace is measured from then, but over at least a month so that one new deposit
     *   isn't taken for a daily habit.
     */
    fun calculate(
        targetCents: Long,
        balanceCents: Long?,
        createdAtMs: Long,
        deadlineMs: Long?,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
        trailingNetCents: Long? = null,
        firstContribution: LocalDate? = null
    ): GoalProgress {
        val progress = pace(targetCents, balanceCents, createdAtMs, deadlineMs, nowMs, timeZone)
        if (balanceCents == null || trailingNetCents == null) return progress
        val today = Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(timeZone).date
        val windowStart = contributionWindowStart(today)
        val paceStart = firstContribution?.takeIf { it > windowStart }
            ?.let { minOf(it, today.minus(1, DateTimeUnit.MONTH)) } ?: windowStart
        return progress.copy(
            monthlyContributionCents = perMonth(trailingNetCents, paceStart, today),
            projectedCompletionDate = projectCompletion(progress, trailingNetCents, paceStart, today)
        )
    }

    /** [netCents] added from [start] to [today] as a monthly rate, a part month counting by its days. */
    private fun perMonth(netCents: Long, start: LocalDate, today: LocalDate): Long {
        val months = start.monthsUntil(today).coerceAtLeast(1)
        if (start >= today.minus(months, DateTimeUnit.MONTH)) return netCents / months
        val monthStart = start.plus(months, DateTimeUnit.MONTH)
        val extraDays = monthStart.daysUntil(today)
        val monthDays = monthStart.daysUntil(start.plus(months + 1, DateTimeUnit.MONTH))
        val spanDays = months.toLong() * monthDays + extraDays
        // Whole and remainder apart, so a huge amount can't overflow.
        return netCents / spanDays * monthDays + netCents % spanDays * monthDays / spanDays
    }

    private fun projectCompletion(
        progress: GoalProgress, trailingNetCents: Long, paceStart: LocalDate, today: LocalDate
    ): LocalDate? {
        if (progress.isComplete || progress.remainingCents <= 0 || trailingNetCents <= 0) return null
        val windowDays = paceStart.daysUntil(today)
        // Double is fine here: this is a day count for a projected date, not stored money.
        val days = kotlin.math.ceil(progress.remainingCents.toDouble() * windowDays / trailingNetCents)
        if (days > MAX_PROJECTION_DAYS) return null
        return today.plus(days.toLong(), DateTimeUnit.DAY)
    }

    private fun pace(
        targetCents: Long,
        balanceCents: Long?,
        createdAtMs: Long,
        deadlineMs: Long?,
        nowMs: Long,
        timeZone: TimeZone
    ): GoalProgress {
        if (balanceCents == null) {
            // Unlinked goal: nothing to measure, no pacing.
            return GoalProgress(
                currentCents = 0,
                percent = 0,
                remainingCents = targetCents.coerceAtLeast(0),
                isComplete = false,
                neededPerMonthCents = null,
                onTrack = null
            )
        }
        val current = balanceCents.coerceAtLeast(0)
        if (targetCents <= 0) {
            // Degenerate target (UI forbids it; be safe anyway): already complete.
            return GoalProgress(current, 100, 0, true, deadlineMs?.let { 0L }, deadlineMs?.let { true })
        }

        val percent = ((current * 100) / targetCents).coerceIn(0, 100).toInt()
        val remaining = (targetCents - current).coerceAtLeast(0)
        val isComplete = current >= targetCents

        if (deadlineMs == null) return GoalProgress(current, percent, remaining, isComplete, null, null)
        if (isComplete) return GoalProgress(current, percent, remaining, true, 0, true)
        // The deadline is a calendar date stored as UTC midnight (TODO 0.10). The whole deadline
        // day still counts as on time: the goal is past due only once the user's local date is
        // after it (TODO 0.28), not from local midnight at the start of the day.
        val deadlineDate = deadlineMs.toCalendarDate()
        val deadlineStartMs = deadlineDate.atStartOfDayIn(timeZone).toEpochMilliseconds()
        val nowDate = Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(timeZone).date
        if (nowDate > deadlineDate) {
            // Past deadline with money still to save: the whole remainder is due now.
            return GoalProgress(current, percent, remaining, false, remaining, false, isPastDeadline = true)
        }

        val monthsLeft = nowDate.monthsUntil(deadlineDate).coerceAtLeast(1).toLong()
        val neededPerMonth = (remaining + monthsLeft - 1) / monthsLeft   // ceil: never undershoot

        val totalSpan = deadlineStartMs - createdAtMs
        // Double is fine here: this is a comparison threshold, not stored money.
        val expected = if (totalSpan <= 0) targetCents.toDouble()
        else targetCents.toDouble() * (nowMs - createdAtMs).coerceAtLeast(0) / totalSpan
        return GoalProgress(current, percent, remaining, false, neededPerMonth, current >= expected)
    }
}
