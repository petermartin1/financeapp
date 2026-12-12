package com.financeapp.domain.model

import kotlinx.datetime.LocalDate

/** Static goal config; progress is always derived from the linked account's balance. */
data class SavingsGoal(
    val id: Long,
    val name: String,
    val targetAmountCents: Long,
    val accountId: Long?,      // null only after the linked account was deleted
    val deadlineMs: Long?,
    val createdAtMs: Long,
    val archived: Boolean
)

data class GoalProgress(
    val currentCents: Long,          // clamped >= 0
    val percent: Int,                // 0..100
    val remainingCents: Long,        // >= 0
    val isComplete: Boolean,
    val neededPerMonthCents: Long?,  // null when no deadline or unlinked
    val onTrack: Boolean?,           // null when no deadline or unlinked
    val isPastDeadline: Boolean = false, // deadline passed with money still to save
    // Trailing 3-month contribution rate (net deposits to the linked account, per month); null
    // when unlinked. Drives [projectedCompletionDate], which is null when complete, when not
    // saving (rate <= 0), or when the date would be over 100 years away (TODO 4.3).
    val monthlyContributionCents: Long? = null,
    val projectedCompletionDate: LocalDate? = null
)

data class GoalWithProgress(
    val goal: SavingsGoal,
    val progress: GoalProgress,
    val accountName: String?,        // null => "needs an account"
    val accountClosed: Boolean = false  // linked account is closed (inactive)
)
