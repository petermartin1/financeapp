package com.financeapp.domain.goals

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlin.test.*

class GoalProgressCalculatorTest {
    private val tz = TimeZone.UTC
    private fun ms(year: Int, month: Int, day: Int): Long =
        LocalDate(year, month, day).atStartOfDayIn(tz).toEpochMilliseconds()

    @Test
    fun `no deadline gives percent and remaining but no pacing`() {
        val p = GoalProgressCalculator.calculate(
            targetCents = 100_000, balanceCents = 25_000,
            createdAtMs = ms(2026, 1, 1), deadlineMs = null, nowMs = ms(2026, 7, 1), timeZone = tz
        )
        assertEquals(25_000, p.currentCents)
        assertEquals(25, p.percent)
        assertEquals(75_000, p.remainingCents)
        assertFalse(p.isComplete)
        assertNull(p.neededPerMonthCents)
        assertNull(p.onTrack)
    }

    @Test
    fun `over-funded goal is complete at 100 percent with zero remaining`() {
        val p = GoalProgressCalculator.calculate(
            targetCents = 100_000, balanceCents = 150_000,
            createdAtMs = ms(2026, 1, 1), deadlineMs = ms(2027, 1, 1), nowMs = ms(2026, 7, 1), timeZone = tz
        )
        assertEquals(100, p.percent)
        assertEquals(0, p.remainingCents)
        assertTrue(p.isComplete)
        assertEquals(0, p.neededPerMonthCents)
        assertEquals(true, p.onTrack)
    }

    @Test
    fun `negative balance clamps to zero percent`() {
        val p = GoalProgressCalculator.calculate(
            targetCents = 100_000, balanceCents = -5_000,
            createdAtMs = ms(2026, 1, 1), deadlineMs = null, nowMs = ms(2026, 7, 1), timeZone = tz
        )
        assertEquals(0, p.currentCents)
        assertEquals(0, p.percent)
        assertEquals(100_000, p.remainingCents)
    }

    @Test
    fun `unlinked goal has zero progress and no pacing even with a deadline`() {
        val p = GoalProgressCalculator.calculate(
            targetCents = 100_000, balanceCents = null,
            createdAtMs = ms(2026, 1, 1), deadlineMs = ms(2027, 1, 1), nowMs = ms(2026, 7, 1), timeZone = tz
        )
        assertEquals(0, p.currentCents)
        assertEquals(0, p.percent)
        assertEquals(100_000, p.remainingCents)
        assertNull(p.neededPerMonthCents)
        assertNull(p.onTrack)
    }

    @Test
    fun `behind pace at halfway point reports behind and needed per month`() {
        // Jan 1 -> Jan 1 next year, target $1,200. At Jul 1 the straight line expects ~$600.
        val p = GoalProgressCalculator.calculate(
            targetCents = 120_000, balanceCents = 30_000,
            createdAtMs = ms(2026, 1, 1), deadlineMs = ms(2027, 1, 1), nowMs = ms(2026, 7, 1), timeZone = tz
        )
        assertEquals(false, p.onTrack)
        // 6 calendar months left (Jul 1 -> Jan 1), $900 remaining -> $150/month.
        assertEquals(15_000, p.neededPerMonthCents)
    }

    @Test
    fun `ahead of pace at halfway point reports on track`() {
        val p = GoalProgressCalculator.calculate(
            targetCents = 120_000, balanceCents = 70_000,
            createdAtMs = ms(2026, 1, 1), deadlineMs = ms(2027, 1, 1), nowMs = ms(2026, 7, 1), timeZone = tz
        )
        assertEquals(true, p.onTrack)
    }

    @Test
    fun `past deadline with remaining is behind and needs the full remainder`() {
        val p = GoalProgressCalculator.calculate(
            targetCents = 100_000, balanceCents = 40_000,
            createdAtMs = ms(2026, 1, 1), deadlineMs = ms(2026, 6, 1), nowMs = ms(2026, 7, 1), timeZone = tz
        )
        assertEquals(false, p.onTrack)
        assertEquals(60_000, p.neededPerMonthCents)
        assertTrue(p.isPastDeadline)
    }

    @Test
    fun `a goal before its deadline is not past deadline`() {
        val p = GoalProgressCalculator.calculate(
            targetCents = 120_000, balanceCents = 30_000,
            createdAtMs = ms(2026, 1, 1), deadlineMs = ms(2027, 1, 1), nowMs = ms(2026, 7, 1), timeZone = tz
        )
        assertFalse(p.isPastDeadline)
    }

    // TODO 0.28: the whole deadline day is on time, in the user's zone.
    @Test
    fun `a goal is not past deadline during its deadline day`() {
        val la = TimeZone.of("America/Los_Angeles")
        val deadline = LocalDate(2026, 6, 1).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
        val created = LocalDate(2026, 1, 1).atStartOfDayIn(la).toEpochMilliseconds()
        fun at(day: Int, hour: Int) =
            kotlinx.datetime.LocalDateTime(2026, 6, day, hour, 0).toInstant(la).toEpochMilliseconds()

        for (hour in listOf(0, 12, 23)) {
            val p = GoalProgressCalculator.calculate(
                targetCents = 100_000, balanceCents = 40_000,
                createdAtMs = created, deadlineMs = deadline, nowMs = at(1, hour), timeZone = la
            )
            assertFalse(p.isPastDeadline, "deadline day at ${hour}:00 must not be past deadline")
            assertEquals(60_000, p.neededPerMonthCents, "the remainder is due by today")
            assertEquals(false, p.onTrack)
        }

        val nextDay = GoalProgressCalculator.calculate(
            targetCents = 100_000, balanceCents = 40_000,
            createdAtMs = created, deadlineMs = deadline, nowMs = at(2, 0), timeZone = la
        )
        assertTrue(nextDay.isPastDeadline, "the day after the deadline is past deadline")
    }

    @Test
    fun `deadline under one month away clamps to one month`() {
        val p = GoalProgressCalculator.calculate(
            targetCents = 100_000, balanceCents = 90_000,
            createdAtMs = ms(2026, 1, 1), deadlineMs = ms(2026, 7, 15), nowMs = ms(2026, 7, 1), timeZone = tz
        )
        assertEquals(10_000, p.neededPerMonthCents, "monthsLeft must clamp to 1")
    }

    @Test
    fun `needed per month rounds up so the plan never undershoots`() {
        // $1,000 remaining over 3 months -> 33,334 cents, not 33,333.
        val p = GoalProgressCalculator.calculate(
            targetCents = 200_000, balanceCents = 100_000,
            createdAtMs = ms(2026, 1, 1), deadlineMs = ms(2026, 10, 1), nowMs = ms(2026, 7, 1), timeZone = tz
        )
        assertEquals(33_334, p.neededPerMonthCents)
    }

    @Test
    fun `non-positive target is treated as complete`() {
        val p = GoalProgressCalculator.calculate(
            targetCents = 0, balanceCents = 500,
            createdAtMs = ms(2026, 1, 1), deadlineMs = null, nowMs = ms(2026, 7, 1), timeZone = tz
        )
        assertEquals(100, p.percent)
        assertTrue(p.isComplete)
        assertEquals(0, p.remainingCents)
    }

    // --- Projected completion from the trailing 3-month contribution rate (TODO 4.3) ---

    private fun projected(target: Long, balance: Long?, trailing: Long?, deadline: Long? = null) =
        GoalProgressCalculator.calculate(
            targetCents = target, balanceCents = balance,
            createdAtMs = ms(2026, 1, 1), deadlineMs = deadline, nowMs = ms(2026, 7, 1), timeZone = tz,
            trailingNetCents = trailing
        )

    @Test
    fun `the contribution window is the three calendar months before today`() {
        assertEquals(LocalDate(2026, 4, 1), GoalProgressCalculator.contributionWindowStart(LocalDate(2026, 7, 1)))
        assertEquals(LocalDate(2026, 2, 28), GoalProgressCalculator.contributionWindowStart(LocalDate(2026, 5, 31)))
    }

    @Test
    fun `the remainder at the trailing pace projects a completion date`() {
        // Window Apr 1 -> Jul 1 is 91 days. $300 saved in it; $300 to go takes another 91 days.
        val p = projected(target = 100_000, balance = 70_000, trailing = 30_000)
        assertEquals(10_000, p.monthlyContributionCents)
        assertEquals(LocalDate(2026, 9, 30), p.projectedCompletionDate)
    }

    @Test
    fun `a partial day rounds the projection up, never early`() {
        // $910 to go at $300 / 91 days = 276.03 days -> 277 days -> Apr 4, 2027.
        assertEquals(LocalDate(2027, 4, 4), projected(target = 101_000, balance = 10_000, trailing = 30_000).projectedCompletionDate)
    }

    @Test
    fun `projection is independent of the deadline and still given past it`() {
        val p = projected(target = 100_000, balance = 70_000, trailing = 30_000, deadline = ms(2026, 3, 1))
        assertTrue(p.isPastDeadline)
        assertEquals(LocalDate(2026, 9, 30), p.projectedCompletionDate)
    }

    @Test
    fun `no projection when not saving`() {
        val flat = projected(target = 100_000, balance = 70_000, trailing = 0)
        assertEquals(0, flat.monthlyContributionCents)
        assertNull(flat.projectedCompletionDate)
        val shrinking = projected(target = 100_000, balance = 70_000, trailing = -30_000)
        assertEquals(-10_000, shrinking.monthlyContributionCents)
        assertNull(shrinking.projectedCompletionDate)
    }

    @Test
    fun `no projection for a complete goal, but the rate is still reported`() {
        val p = projected(target = 100_000, balance = 120_000, trailing = 30_000)
        assertTrue(p.isComplete)
        assertEquals(10_000, p.monthlyContributionCents)
        assertNull(p.projectedCompletionDate)
    }

    @Test
    fun `no rate or projection for an unlinked goal or when not measured`() {
        val unlinked = projected(target = 100_000, balance = null, trailing = 30_000)
        assertNull(unlinked.monthlyContributionCents)
        assertNull(unlinked.projectedCompletionDate)
        val unmeasured = projected(target = 100_000, balance = 70_000, trailing = null)
        assertNull(unmeasured.monthlyContributionCents)
        assertNull(unmeasured.projectedCompletionDate)
    }

    @Test
    fun `a projection over a century away is not given as a date`() {
        // $1M to go at 3 cents a quarter.
        val p = projected(target = 100_000_000, balance = 0, trailing = 3)
        assertEquals(1, p.monthlyContributionCents)
        assertNull(p.projectedCompletionDate)
    }

    @Test
    fun `a huge remainder does not overflow the projection`() {
        val p = projected(target = Long.MAX_VALUE, balance = 0, trailing = Long.MAX_VALUE / 2)
        // Twice the trailing amount still to go: two more 91-day windows.
        assertEquals(LocalDate(2026, 12, 30), p.projectedCompletionDate)
    }

    private fun paced(trailing: Long, first: LocalDate) = GoalProgressCalculator.calculate(
        targetCents = 1_000_000, balanceCents = 0, createdAtMs = ms(2026, 1, 1), deadlineMs = null,
        nowMs = ms(2026, 7, 1), timeZone = tz, trailingNetCents = trailing, firstContribution = first
    ).monthlyContributionCents

    @Test
    fun `the pace of a young account is measured from its first contribution`() {
        assertEquals(30_000, paced(30_000, LocalDate(2026, 6, 1)))
        assertEquals(15_000, paced(30_000, LocalDate(2026, 5, 1)))
        // A month and 15 of June's 30 days.
        assertEquals(20_000, paced(30_000, LocalDate(2026, 5, 16)))
        assertEquals(10_000, paced(30_000, LocalDate(2026, 4, 1)))
        assertEquals(10_000, paced(30_000, LocalDate(2020, 1, 1)))
    }

    @Test
    fun `a deposit made this week counts as this month's saving, not a daily habit`() {
        assertEquals(30_000, paced(30_000, LocalDate(2026, 6, 30)))
        assertEquals(30_000, paced(30_000, LocalDate(2026, 7, 1)))
    }
}
