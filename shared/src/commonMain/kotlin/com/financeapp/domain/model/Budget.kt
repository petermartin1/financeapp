package com.financeapp.domain.model

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus

data class Budget(
    val id: Long = 0,
    val categoryId: Long,
    val amount: Long,  // Monthly budget in cents
    val year: Int,
    val month: Int,
    /** When true, this month's leftover (or overspend) carries into next month's budget for the category. */
    val rollover: Boolean = false
)

data class BudgetWithSpending(
    val budget: Budget,
    val categoryName: String,
    val spent: Long,      // Amount spent (positive = expenses)
    val remaining: Long,  // Amount remaining
    val percentUsed: Int,  // 0-100+
    /**
     * True when an ancestor category also has a budget this month. That budget already includes
     * this one's spending (budgets roll up subcategories), so month totals must skip this row.
     */
    val rolledIntoParentBudget: Boolean = false,
    /**
     * Carried in from last month's budget for this category when that budget rolls over (TODO 4.1):
     * positive = unspent money, negative = overspending. [remaining] already includes it.
     */
    val carryover: Long = 0
) {
    /** What can be spent this month: the budgeted amount plus anything carried over. */
    val available: Long get() = budget.amount + carryover
}

/** Budgeted, carried over and spent for a month, counting each dollar once. */
data class BudgetTotals(val budgeted: Long, val spent: Long, val carryover: Long = 0) {
    val remaining: Long get() = budgeted + carryover - spent
}

/**
 * Month totals over these budgets. A budget whose parent category is also budgeted is skipped:
 * the parent's budget already contains it (budgets roll up subcategories).
 */
fun List<BudgetWithSpending>.monthTotals(): BudgetTotals {
    val counted = filterNot { it.rolledIntoParentBudget }
    return BudgetTotals(
        budgeted = counted.sumOf { it.budget.amount },
        spent = counted.sumOf { it.spent },
        carryover = counted.sumOf { it.carryover }
    )
}

data class BudgetSummary(
    val totalBudgeted: Long,
    val totalSpent: Long,
    val totalRemaining: Long,
    val budgets: List<BudgetWithSpending>,
    val totalCarryover: Long = 0
)

/**
 * A yearly amount for a category instead of monthly budgets (TODO 4.6). A category has either an
 * annual budget or monthly budgets in a given year, never both (see [BudgetPeriodConflictException]).
 * Annual budgets don't roll over.
 */
data class AnnualBudget(
    val id: Long = 0,
    val categoryId: Long,
    val year: Int,
    val amount: Long // cents for the whole year
)

/** An annual budget with what was spent from January 1 through the end of [throughMonth]. */
data class AnnualBudgetWithSpending(
    val budget: AnnualBudget,
    val categoryName: String,
    /** Net outflow year to date (positive = spending); refunds anywhere in the span reduce it. */
    val spent: Long,
    /** The last month counted (1-12): the month being viewed. */
    val throughMonth: Int,
    /** True when an ancestor category also has an annual budget this year, which already includes this spending. */
    val rolledIntoParentBudget: Boolean = false
) {
    val remaining: Long get() = budget.amount - spent

    /** Spent as a percent of the annual amount; 0 for a zero budget. */
    val percentUsed: Int get() = usedPercentOf(spent, budget.amount)

    /** The annual amount spread evenly over twelve months (rounded down to the cent). */
    val monthlyPace: Long get() = budget.amount / 12
}

/** An annual budget with how much an even pace would have spent by now ([paceToDate], see [annualBudgetPaceToDate]). */
data class AnnualBudgetProgress(val item: AnnualBudgetWithSpending, val paceToDate: Long) {
    /** Spending beyond the even pace while still within the annual amount; 0 when on or under pace, or already over budget. */
    val aheadOfPaceBy: Long get() =
        if (item.spent > paceToDate && item.spent <= item.budget.amount) item.spent - paceToDate else 0
}

/** Thrown when a category would get both an annual budget and monthly budgets in the same year. */
class BudgetPeriodConflictException(message: String) : IllegalStateException(message)

/** Annual totals over these budgets, skipping budgets already counted by a parent's annual budget. */
fun List<AnnualBudgetWithSpending>.annualTotals(): BudgetTotals {
    val counted = filterNot { it.rolledIntoParentBudget }
    return BudgetTotals(budgeted = counted.sumOf { it.budget.amount }, spent = counted.sumOf { it.spent })
}

/**
 * What an even pace through [year] would have spent of [amount] by the point being viewed: today when
 * [today] is in [year]/[throughMonth], otherwise the last day of [throughMonth]. Pro-rated by day of
 * the year (leap years have 366), rounded down to the cent, without overflowing for any amount.
 */
fun annualBudgetPaceToDate(amount: Long, year: Int, throughMonth: Int, today: LocalDate): Long {
    val daysInYear = LocalDate(year, 1, 1).daysUntil(LocalDate(year + 1, 1, 1)).toLong()
    val point = if (today.year == year && today.monthNumber == throughMonth) today
        else LocalDate(year, throughMonth, 1).plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
    val elapsed = point.dayOfYear.toLong()
    // floor(amount * elapsed / daysInYear) without forming amount * elapsed.
    return (amount / daysInYear) * elapsed + (amount % daysInYear) * elapsed / daysInYear
}

/** Spent as a percent of [available], clamped to Int; 0 when nothing is available. */
private fun usedPercentOf(spent: Long, available: Long): Int =
    if (available <= 0) 0 else (spent * 100 / available).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
