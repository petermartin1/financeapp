package com.financeapp.ui.reports

import com.financeapp.domain.reporting.SpendingDetailLine
import com.financeapp.test.TestDataFactory
import kotlin.test.Test
import kotlin.test.assertEquals

class DrillDownSummaryTest {
    private fun line(transactionId: Long, cents: Long, split: Boolean = false) = SpendingDetailLine(
        source = TestDataFactory.createTestTransactionWithDetails(
            transaction = TestDataFactory.createTestTransaction(id = transactionId)
        ),
        categoryId = 7,
        lineAmountCents = cents,
        isSplitPortion = split
    )

    @Test
    fun `two split lines of one transaction count as one transaction`() {
        val lines = listOf(line(1, 3_000, split = true), line(1, 2_000, split = true))
        assertEquals("$50.00 · 1 transaction", drillDownSummary(5_000, lines))
    }

    @Test
    fun `distinct transactions are counted once each`() {
        val lines = listOf(line(1, 3_000, split = true), line(1, 2_000, split = true), line(2, 1_000))
        assertEquals("$60.00 · 2 transactions", drillDownSummary(6_000, lines))
    }
}
