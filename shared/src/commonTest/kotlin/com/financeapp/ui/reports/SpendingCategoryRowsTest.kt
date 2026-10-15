package com.financeapp.ui.reports

import com.financeapp.domain.model.CategorySpending
import kotlin.test.Test
import kotlin.test.assertEquals

class SpendingCategoryRowsTest {
    // Largest first, as the report sorts them: category 1 is the biggest, 15 the smallest.
    private val fifteen = (1L..15L).map { CategorySpending(it, "Cat $it", 1600L - it * 100, 0f) }

    @Test
    fun `collapsed list shows the top ten`() {
        val rows = spendingCategoryRows(fifteen, showAll = false, selectedCategoryId = null)
        assertEquals((1L..10L).toList(), rows.map { it.categoryId })
    }

    @Test
    fun `collapsed list keeps a selected category ranked below ten so it has a highlighted row`() {
        val rows = spendingCategoryRows(fifteen, showAll = false, selectedCategoryId = 13L)
        assertEquals((1L..10L).toList() + 13L, rows.map { it.categoryId })
    }

    @Test
    fun `expanded list shows every category`() {
        val rows = spendingCategoryRows(fifteen, showAll = true, selectedCategoryId = null)
        assertEquals((1L..15L).toList(), rows.map { it.categoryId })
    }
}
