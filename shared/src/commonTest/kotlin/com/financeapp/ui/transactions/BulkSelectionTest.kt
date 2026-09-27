package com.financeapp.ui.transactions

import kotlin.test.Test
import kotlin.test.assertEquals

class BulkSelectionTest {
    @Test
    fun `selection is pruned to rows still visible after a filter change`() {
        // Select all, then narrow the search: hidden rows must drop out of the selection so a bulk
        // delete can't remove transactions the user can no longer see.
        assertEquals(setOf(2L), visibleSelection(selected = setOf(1L, 2L, 3L), visibleIds = listOf(2L, 4L)))
    }

    @Test
    fun `selection is unchanged when every selected row is visible`() {
        assertEquals(setOf(1L, 2L), visibleSelection(selected = setOf(1L, 2L), visibleIds = listOf(1L, 2L, 3L)))
    }
}
