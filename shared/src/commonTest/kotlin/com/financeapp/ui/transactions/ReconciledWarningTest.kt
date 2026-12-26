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

    @Test
    fun `a new amount needs no confirmation when neither side is reconciled`() {
        assertNull(reconciledAmountChangeWarning(thisReconciled = false, otherReconciled = false, otherAccountName = "Savings"))
    }

    @Test
    fun `a new amount on a reconciled row says it will be cleared but not reconciled`() {
        assertEquals(
            "This transaction is reconciled. Changing its amount changes a reconciled statement. It will be " +
                "marked cleared but not reconciled, so your next reconcile picks up the change.",
            reconciledAmountChangeWarning(thisReconciled = true, otherReconciled = false, otherAccountName = null)
        )
    }

    @Test
    fun `a reconciled other side of a transfer is named`() {
        assertEquals(
            "The other side of this transfer (in Savings) is reconciled. Changing the amount changes that " +
                "account's reconciled statement. That side will be marked cleared but not reconciled, so your " +
                "next reconcile picks up the change.",
            reconciledAmountChangeWarning(thisReconciled = false, otherReconciled = true, otherAccountName = "Savings")
        )
    }

    @Test
    fun `both reconciled sides are covered by one warning`() {
        assertEquals(
            "This transaction and the other side of this transfer (in Savings) are both reconciled. Changing the " +
                "amount changes both reconciled statements. Both will be marked cleared but not reconciled, so your " +
                "next reconcile picks up the change.",
            reconciledAmountChangeWarning(thisReconciled = true, otherReconciled = true, otherAccountName = "Savings")
        )
    }

    @Test
    fun `a delete warns about reconciled other sides of transfers`() {
        assertEquals(
            "The other side of this transfer is reconciled. Deleting it will change that account's reconciled balance.",
            reconciledDeleteWarning(listOf(txn(false)), reconciledOtherSides = 1)
        )
        assertEquals(
            "This transaction and the other side of its transfer are reconciled. Deleting them will change both accounts' reconciled balances.",
            reconciledDeleteWarning(listOf(txn(true)), reconciledOtherSides = 1)
        )
        assertEquals(
            "1 of these transactions is reconciled. Deleting it will change your reconciled balance.",
            reconciledDeleteWarning(listOf(txn(true), txn(false)))
        )
        assertEquals(
            "2 of these transactions are transfers whose other side is reconciled. Deleting them will change the other accounts' reconciled balances.",
            reconciledDeleteWarning(listOf(txn(false), txn(false)), reconciledOtherSides = 2)
        )
    }
}
