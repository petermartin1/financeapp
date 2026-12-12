package com.financeapp.ui.goals

import com.financeapp.domain.model.GoalProgress
import com.financeapp.domain.model.GoalWithProgress
import com.financeapp.ui.components.formatCurrency
import kotlinx.datetime.LocalDate

/**
 * Projection line on a goal card from the trailing 3-month savings rate (TODO 4.3): when the
 * goal is reached if saving keeps that pace. Null when complete or unlinked.
 */
internal fun goalProjectionLabel(progress: GoalProgress): String? {
    if (progress.isComplete) return null
    val monthly = progress.monthlyContributionCents ?: return null
    val date = progress.projectedCompletionDate
    return when {
        date != null -> "saving ${formatCurrency(monthly)}/mo · reached around ${formatGoalDate(date)}"
        monthly <= 0 -> "no net savings in the last 3 months"
        else -> "saving ${formatCurrency(monthly)}/mo · over 100 years to go"
    }
}

/** "Jul 1, 2025". */
internal fun formatGoalDate(date: LocalDate): String =
    "${date.month.name.lowercase().replaceFirstChar { it.uppercase() }.take(3)} ${date.dayOfMonth}, ${date.year}"

/** Pace text for a goal card; past the deadline the remainder is due now, not per month. */
internal fun goalNeededLabel(progress: GoalProgress): String? {
    val needed = progress.neededPerMonthCents?.takeIf { it > 0 } ?: return null
    return if (progress.isPastDeadline) "past deadline · ${formatCurrency(needed)} to go"
    else "need ${formatCurrency(needed)}/mo"
}

/** Account line on a goal card. A closed account is still linked, but can't grow the goal. */
internal fun goalAccountLabel(item: GoalWithProgress): String = when {
    item.accountName == null -> "Needs an account — edit to relink"
    item.accountClosed -> "${item.accountName} (closed) — edit to relink"
    else -> item.accountName
}

/**
 * Account field text in the goal editor when the linked account isn't in the (active-only)
 * picker list — i.e. it's closed. A deleted account unlinks the goal, so there's nothing to name.
 */
internal fun goalEditorAccountFallback(initial: GoalWithProgress?): String =
    if (initial?.accountClosed == true && initial.accountName != null) "${initial.accountName} (closed)" else ""
