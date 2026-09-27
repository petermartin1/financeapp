package com.financeapp.ui.transactions

import com.financeapp.domain.model.SplitItem
import com.financeapp.ui.components.formatCentsToDecimal
import com.financeapp.ui.components.formatCurrency
import com.financeapp.ui.components.parsePositiveCents

/** One line of the split editor as typed: amounts are entered positive, like the main amount field. */
data class SplitLineDraft(
    val categoryId: Long? = null,
    val amountText: String = "",
    val memo: String = ""
)

/**
 * The split editor's verdict. [splits] is non-null only when the draft can be saved: at least two
 * lines, every amount valid and above zero, and the lines summing exactly to the transaction
 * (stored splits must account for the whole amount, R5). [remainingCents] is what's still
 * unassigned (negative when over-assigned), in positive "entered" terms.
 */
data class SplitDraftCheck(
    val remainingCents: Long,
    val problem: String?,
    val splits: List<SplitItem>?
)

/** Validates split lines against a transaction of [parentAmountCents] (signed), M20. */
fun checkSplitDraft(
    parentAmountCents: Long,
    lines: List<SplitLineDraft>,
    transactionId: Long = 0
): SplitDraftCheck {
    val parsed = lines.map { parsePositiveCents(it.amountText) }
    val remaining = kotlin.math.abs(parentAmountCents) - parsed.sumOf { it ?: 0L }
    val problem = when {
        lines.size < 2 -> "A split needs at least two lines"
        parsed.any { it == null } -> "Enter an amount on every line"
        remaining > 0 -> "${formatCurrency(remaining)} left to assign"
        remaining < 0 -> "${formatCurrency(-remaining)} over the transaction amount"
        else -> null
    }
    val sign = if (parentAmountCents < 0) -1 else 1
    val splits = if (problem != null) null else lines.zip(parsed).map { (line, cents) ->
        SplitItem(
            transactionId = transactionId,
            categoryId = line.categoryId,
            amount = sign * cents!!,
            memo = line.memo.ifBlank { null }
        )
    }
    return SplitDraftCheck(remaining, problem, splits)
}

/** Stored splits as editable lines (amounts shown positive). */
fun splitDraftsFrom(splits: List<SplitItem>): List<SplitLineDraft> =
    splits.map {
        SplitLineDraft(it.categoryId, formatCentsToDecimal(kotlin.math.abs(it.amount)), it.memo.orEmpty())
    }
