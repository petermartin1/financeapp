package com.financeapp.domain.repository

import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.CategoryUsage
import kotlinx.coroutines.flow.Flow

interface CategoryRepository {
    fun getAllCategories(): Flow<List<Category>>
    fun getCategoriesByType(type: CategoryType): Flow<List<Category>>
    suspend fun getCategoryById(id: Long): Category?
    suspend fun insertCategory(category: Category): Long
    suspend fun updateCategory(category: Category)
    suspend fun deleteCategory(id: Long)

    /** Counts of everything that references the category, for the delete confirmation. */
    suspend fun getCategoryUsage(id: Long): CategoryUsage = CategoryUsage()

    /**
     * Deletes the category. With [reassignTo] its transactions, splits, schedules, templates, payee
     * defaults and budgets move to that category (budgets in the same month are added together)
     * in one DB transaction; with null they are left uncategorized and its budgets are deleted.
     */
    suspend fun deleteCategory(id: Long, reassignTo: Long?) {
        require(reassignTo == null) { "this repository cannot reassign categories" }
        deleteCategory(id)
    }

    /** Whether the default categories were ever seeded here; survives the user deleting them all. */
    suspend fun defaultsSeeded(): Boolean = false

    /** Records that the defaults were seeded (or weren't needed), so they are never seeded again. */
    suspend fun markDefaultsSeeded() {}

    /**
     * Notify that categories have changed, triggering UI refresh
     */
    fun notifyCategoriesChanged()
}
