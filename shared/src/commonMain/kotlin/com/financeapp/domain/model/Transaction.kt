package com.financeapp.domain.model

import kotlin.time.Instant
import kotlinx.datetime.LocalDate

/**
 * Minimal shape needed for spending-by-category math (see
 * com.financeapp.domain.reporting.expandSpendingLines). [Transaction] is the usual implementation;
 * repositories that only load a few columns can supply a lightweight one.
 */
interface SpendingSource {
    val id: Long
    val categoryId: Long?
    val amount: Long
    val transferId: Long?
}

data class Transaction(
    override val id: Long = 0,
    val accountId: Long,
    val date: LocalDate,
    override val amount: Long, // in cents, negative for expenses
    val payeeId: Long? = null,
    override val categoryId: Long? = null,
    val memo: String? = null,
    val checkNumber: String? = null,
    val importedName: String? = null,
    val isCleared: Boolean = false,
    val isReconciled: Boolean = false,
    override val transferId: Long? = null,
    val importId: String? = null,
    val transactionType: String? = null, // CREDIT, DEBIT, CHECK, ATM, TRANSFER, OTHER
    val sic: String? = null, // Standard Industrial Classification code
    val createdAt: Instant,
    val updatedAt: Instant
) : SpendingSource

/**
 * What the edit dialog needs to know before letting a transaction's amount change (TODO 0.44c).
 * [lockedReason] is non-null when the amount can't be edited (e.g. the cash side of an investment
 * trade, whose amount the lots and sales own). [transferAccountName] names the other account of a
 * transfer, whose side follows the new amount; [transferReconciled] says that side is reconciled.
 */
data class AmountEditContext(
    val lockedReason: String? = null,
    val transferAccountName: String? = null,
    val transferReconciled: Boolean = false
)

data class TransactionWithDetails(
    val transaction: Transaction,
    val payeeName: String?,
    val categoryName: String?,
    val accountName: String,
    val runningBalance: Long? = null,
    /** True when the transaction is divided into split lines (its own categoryId is then not the whole story). */
    val isSplit: Boolean = false,
    /** The categories of its split lines, for searching. */
    val splitCategoryNames: List<String> = emptyList(),
    /** True when the transaction has at least one attached file (TODO 5.1); the register shows a paperclip. */
    val hasAttachments: Boolean = false
)
