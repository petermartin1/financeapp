package com.financeapp.ui.reports

import com.financeapp.domain.model.CategorySpending

internal const val COLLAPSED_CATEGORY_ROWS = 10

/**
 * Rows for the spending category list under the pie. Collapsed, it shows the top
 * [COLLAPSED_CATEGORY_ROWS] plus the selected category when that ranks lower, so a thin slice
 * clicked on the pie always has a visible, highlighted row.
 */
internal fun spendingCategoryRows(
    categories: List<CategorySpending>,
    showAll: Boolean,
    selectedCategoryId: Long?
): List<CategorySpending> {
    if (showAll) return categories
    val top = categories.take(COLLAPSED_CATEGORY_ROWS)
    val selectedBelow = categories.drop(COLLAPSED_CATEGORY_ROWS)
        .firstOrNull { it.categoryId == selectedCategoryId }
    return if (selectedBelow != null) top + selectedBelow else top
}
