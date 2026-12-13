package com.financeapp.domain.repository

import com.financeapp.domain.model.AnnualBudget
import com.financeapp.domain.model.AnnualBudgetWithSpending
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.BudgetWithSpending
import kotlinx.coroutines.flow.Flow

interface BudgetRepository {
    fun getBudgetsByMonth(year: Int, month: Int): Flow<List<Budget>>
    fun getBudgetsWithSpendingByMonth(year: Int, month: Int): Flow<List<BudgetWithSpending>>
    suspend fun getBudgetById(id: Long): Budget?
    suspend fun getBudgetForCategoryAndMonth(categoryId: Long, year: Int, month: Int): Budget?
    /**
     * Saves a monthly budget, replacing the category's budget for that month if there is one.
     * @throws com.financeapp.domain.model.BudgetPeriodConflictException when the category has an
     *   annual budget that year.
     */
    suspend fun insertOrUpdateBudget(budget: Budget): Long
    suspend fun updateBudget(budget: Budget)
    suspend fun deleteBudget(id: Long)

    /**
     * Copies every budget of the source month (amount and rollover flag) into the target month for
     * categories that have no budget there yet. Existing target budgets are never overwritten.
     * Returns how many budgets were created.
     */
    suspend fun copyBudgets(fromYear: Int, fromMonth: Int, toYear: Int, toMonth: Int): Int
    suspend fun getExpenseCategories(): List<Pair<Long, String>>

    /**
     * [year]'s annual budgets (TODO 4.6) with spending from January 1 through the end of
     * [throughMonth], counting subcategories, refunds and splits as monthly budgets do (transfers
     * are not spending). Recomputes on budget and transaction changes.
     */
    fun getAnnualBudgetsWithSpending(year: Int, throughMonth: Int): Flow<List<AnnualBudgetWithSpending>>
    suspend fun getAnnualBudget(categoryId: Long, year: Int): AnnualBudget?

    /**
     * Saves an annual budget, replacing the category's annual amount for that year if there is one.
     * Returns its id.
     * @throws com.financeapp.domain.model.BudgetPeriodConflictException when the category has
     *   monthly budgets that year.
     */
    suspend fun insertOrUpdateAnnualBudget(budget: AnnualBudget): Long
    suspend fun deleteAnnualBudget(id: Long)

    /**
     * Notify that budgets have changed, triggering UI refresh
     */
    fun notifyBudgetsChanged()
}
