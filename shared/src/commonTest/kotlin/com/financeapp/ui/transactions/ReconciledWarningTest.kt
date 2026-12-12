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

    @Test
    fun `bulk mark-uncleared needs no confirmation when nothing is reconciled`() {
        assertNull(reconciledUnclearWarning(listOf(txn(false), txn(false))))
    }

    @Test
    fun `bulk mark-uncleared warns that reconciled transactions get un-reconciled`() {
        assertEquals(
            "2 of these transactions are reconciled. Marking them uncleared also un-reconciles them and changes your reconciled balance.",
            reconciledUnclearWarning(listOf(txn(true), txn(false), txn(true)))
        )
        assertEquals(
            "This transaction is reconciled. Marking it uncleared also un-reconciles it and changes your reconciled balance.",
            reconciledUnclearWarning(listOf(txn(true)))
        )
    }
}
