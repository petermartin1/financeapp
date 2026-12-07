package com.financeapp.ui.performance

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class StableKeysTest {
    @Test
    fun `keys for different kinds of rows with the same id never collide`() {
        assertEquals("transaction_7", StableKeys.forTransaction(7))
        assertNotEquals(StableKeys.forTransaction(7), StableKeys.forAccount(7))
        assertNotEquals(StableKeys.forCategory(7), StableKeys.forPayee(7))
        assertEquals("budget_7", StableKeys.forBudget(7))
        assertEquals("date_2026-01-31", StableKeys.forDate("2026-01-31"))
        assertEquals("section_Pending", StableKeys.forSection("Pending"))
    }
}
