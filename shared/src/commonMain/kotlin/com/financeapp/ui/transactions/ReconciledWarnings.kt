package com.financeapp.ui.transactions

import com.financeapp.domain.model.Transaction

/**
 * Warning shown in delete confirmations when reconciled transactions are involved: deleting one
 * silently shifts the reconciled balance the next reconciliation starts from (M13). Null when
 * none of [transactions] is reconciled.
 */
internal fun reconciledDeleteWarning(transactions: List<Transaction>): String? {
    val reconciled = transactions.count { it.isReconciled }
    return when {
        reconciled == 0 -> null
        transactions.size == 1 -> "This transaction is reconciled. Deleting it will change your reconciled balance."
        else -> "$reconciled of these transactions are reconciled. Deleting them will change your reconciled balance."
    }
}

/**
 * Warning shown before bulk "Mark Uncleared" when reconciled transactions are involved: un-clearing
 * one also un-reconciles it and changes the reconciled balance (0.33). Null when none of
 * [transactions] is reconciled, so the action can run without asking.
 */
internal fun reconciledUnclearWarning(transactions: List<Transaction>): String? {
    val reconciled = transactions.count { it.isReconciled }
    return when {
        reconciled == 0 -> null
        transactions.size == 1 -> "This transaction is reconciled. Marking it uncleared also un-reconciles it and changes your reconciled balance."
        else -> "$reconciled of these transactions are reconciled. Marking them uncleared also un-reconciles them and changes your reconciled balance."
    }
}
