package com.financeapp.domain.model

data class Budget(
    val id: Long = 0,
    val categoryId: Long,
    val amount: Long,  // Monthly budget in cents
    val year: Int,
    val month: Int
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
    val rolledIntoParentBudget: Boolean = false
)

/** Budgeted and spent for a month, counting each dollar once. */
data class BudgetTotals(val budgeted: Long, val spent: Long)

/**
 * Month totals over these budgets. A budget whose parent category is also budgeted is skipped:
 * the parent's budget already contains it (budgets roll up subcategories).
 */
fun List<BudgetWithSpending>.monthTotals(): BudgetTotals {
    val counted = filterNot { it.rolledIntoParentBudget }
    return BudgetTotals(budgeted = counted.sumOf { it.budget.amount }, spent = counted.sumOf { it.spent })
}

data class BudgetSummary(
    val totalBudgeted: Long,
    val totalSpent: Long,
    val totalRemaining: Long,
    val budgets: List<BudgetWithSpending>
)
