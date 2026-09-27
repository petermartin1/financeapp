package com.financeapp.ui.transactions

import com.financeapp.test.TestDataFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReconciledWarningTest {
    private fun txn(reconciled: Boolean) = TestDataFactory.createTestTransaction(isReconciled = reconciled, isCleared = reconciled)

    @Test
    fun `no warning when nothing is reconciled`() {
        assertNull(reconciledDeleteWarning(listOf(txn(false), txn(false))))
    }

    @Test
    fun `warns about a single reconciled transaction`() {
        assertEquals(
            "This transaction is reconciled. Deleting it will change your reconciled balance.",
            reconciledDeleteWarning(listOf(txn(true)))
        )
    }

    @Test
    fun `counts reconciled transactions in a multi-delete`() {
        assertEquals(
            "2 of these transactions are reconciled. Deleting them will change your reconciled balance.",
            reconciledDeleteWarning(listOf(txn(true), txn(false), txn(true)))
        )
    }
}
