package com.financeapp.domain.model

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
