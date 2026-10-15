package com.financeapp.ui.goals

import com.financeapp.domain.model.GoalProgress
import com.financeapp.domain.model.GoalWithProgress
import com.financeapp.domain.model.SavingsGoal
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
}
