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

/**
 * Warning shown before saving a new amount on a reconciled transaction, or on a transfer whose
 * other side is reconciled (TODO 0.44c): the new amount no longer matches that statement, so the
 * row is saved as cleared but not reconciled and the next reconcile picks it up. Null when neither
 * side is reconciled, so the save goes ahead without asking.
 */
internal fun reconciledAmountChangeWarning(
    thisReconciled: Boolean,
    otherReconciled: Boolean,
    otherAccountName: String?
): String? {
    val otherSide = "the other side of this transfer" + (otherAccountName?.let { " (in $it)" } ?: "")
    val then = "so your next reconcile picks up the change."
    return when {
        thisReconciled && otherReconciled ->
            "This transaction and $otherSide are both reconciled. Changing the amount changes both reconciled " +
                "statements. Both will be marked cleared but not reconciled, $then"
        thisReconciled ->
            "This transaction is reconciled. Changing its amount changes a reconciled statement. It will be " +
                "marked cleared but not reconciled, $then"
        otherReconciled ->
            "${otherSide.replaceFirstChar { it.uppercase() }} is reconciled. Changing the amount changes that " +
                "account's reconciled statement. That side will be marked cleared but not reconciled, $then"
        else -> null
    }
}
