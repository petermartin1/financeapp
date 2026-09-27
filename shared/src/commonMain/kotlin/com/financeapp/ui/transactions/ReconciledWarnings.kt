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
