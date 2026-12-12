package com.financeapp.ui.goals

import com.financeapp.domain.model.GoalProgress
import com.financeapp.domain.model.GoalWithProgress
import com.financeapp.domain.model.SavingsGoal
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GoalLabelsTest {
    private fun progress(needed: Long?, pastDeadline: Boolean = false) = GoalProgress(
        currentCents = 40_000, percent = 40, remainingCents = 60_000, isComplete = false,
        neededPerMonthCents = needed, onTrack = needed?.let { false }, isPastDeadline = pastDeadline
    )

    private fun item(accountId: Long?, accountName: String?, closed: Boolean = false) = GoalWithProgress(
        goal = SavingsGoal(1, "Car", 100_000, accountId, null, 0, false),
        progress = progress(null),
        accountName = accountName,
        accountClosed = closed
    )

    @Test
    fun `before the deadline the pace is a monthly amount`() {
        assertEquals("need $150.00/mo", goalNeededLabel(progress(15_000)))
    }

    @Test
    fun `past the deadline the remainder is not labelled per month`() {
        assertEquals("past deadline · $600.00 to go", goalNeededLabel(progress(60_000, pastDeadline = true)))
    }

    @Test
    fun `no label without pacing or when nothing is needed`() {
        assertNull(goalNeededLabel(progress(null)))
        assertNull(goalNeededLabel(progress(0)))
    }

    @Test
    fun `card shows the linked account name`() {
        assertEquals("Vacation Savings", goalAccountLabel(item(5, "Vacation Savings")))
    }

    @Test
    fun `card names a closed account instead of claiming the goal has none`() {
        assertEquals("Old Savings (closed) — edit to relink", goalAccountLabel(item(5, "Old Savings", closed = true)))
    }

    @Test
    fun `card asks for an account when the linked one was deleted`() {
        assertEquals("Needs an account — edit to relink", goalAccountLabel(item(null, null)))
    }

    @Test
    fun `editor names a closed account rather than calling it deleted`() {
        assertEquals("Old Savings (closed)", goalEditorAccountFallback(item(5, "Old Savings", closed = true)))
        assertEquals("", goalEditorAccountFallback(item(null, null)))
        assertEquals("", goalEditorAccountFallback(null))
    }

    private fun pace(monthly: Long?, projected: LocalDate?, complete: Boolean = false) =
        progress(null).copy(isComplete = complete, monthlyContributionCents = monthly, projectedCompletionDate = projected)

    @Test
    fun `projection shows the trailing rate and the date it reaches the target`() {
        assertEquals(
            "saving $100.00/mo · reached around Sep 30, 2026",
            goalProjectionLabel(pace(10_000, LocalDate(2026, 9, 30)))
        )
    }

    @Test
    fun `no recent savings says so instead of projecting`() {
        assertEquals("no net savings in the last 3 months", goalProjectionLabel(pace(0, null)))
        assertEquals("no net savings in the last 3 months", goalProjectionLabel(pace(-5_000, null)))
    }

    @Test
    fun `a rate too slow to project says it is over a century away`() {
        assertEquals("saving $0.01/mo · over 100 years to go", goalProjectionLabel(pace(1, null)))
    }

    @Test
    fun `no projection label when complete or not measured`() {
        assertNull(goalProjectionLabel(pace(10_000, null, complete = true)))
        assertNull(goalProjectionLabel(pace(null, null)))
    }

    @Test
    fun `goal dates read as short month, day and year`() {
        assertEquals("Jul 1, 2025", formatGoalDate(LocalDate(2025, 7, 1)))
    }
}
