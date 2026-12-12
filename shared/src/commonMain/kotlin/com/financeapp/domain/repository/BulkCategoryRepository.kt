package com.financeapp.domain.repository

/** Writes many category assignments at once (TODO 5.1 bulk auto-categorize). */
interface BulkCategoryRepository {
    /**
     * Sets each transaction's category from [assignments] (transaction id to category id) in one
     * DB transaction, so either every eligible row is updated or none is. A row is skipped when it
     * is no longer eligible: it gained a category or split lines since the preview, became a
     * transfer, was deleted, or its target category was deleted. Returns how many rows changed.
     */
    suspend fun applyCategories(assignments: Map<Long, Long>): Int
}
