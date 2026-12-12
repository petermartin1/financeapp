package com.financeapp.ui.transactions

import com.financeapp.domain.model.SplitItem
import com.financeapp.ui.components.formatCentsToDecimal
import com.financeapp.ui.components.formatCurrency
import com.financeapp.ui.components.parseDecimalToCents

/**
 * One line of the split editor as typed. Amounts are entered in the transaction's own direction,
 * like the main amount field: "60" on a purchase is $60 spent. A line can be negative to go the
 * other way (0.31), e.g. a paycheck of salary 2000 and taxes -400, or a purchase with a -10 return.
 */
data class SplitLineDraft(
    val categoryId: Long? = null,
    val amountText: String = "",
    val memo: String = ""
)

/**
 * The split editor's verdict. [splits] is non-null only when the draft can be saved: at least two
 * lines, every amount valid and non-zero (either sign), and the lines summing exactly to the
 * transaction (stored splits must account for the whole amount, R5). [remainingCents] is what's
 * still unassigned (negative when over-assigned), in "entered" terms.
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
    val parsed = lines.map { parseDecimalToCents(it.amountText)?.takeIf { cents -> cents != 0L } }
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

/**
 * Stored splits as editable lines, in entered terms: lines going the transaction's way show
 * positive, opposite-sign lines negative. Stored splits sum to the transaction (R5), so that sum
 * is the default [parentAmountCents].
 */
fun splitDraftsFrom(
    splits: List<SplitItem>,
    parentAmountCents: Long = splits.sumOf { it.amount }
): List<SplitLineDraft> {
    val sign = if (parentAmountCents < 0) -1 else 1
    return splits.map {
        SplitLineDraft(it.categoryId, formatCentsToDecimal(sign * it.amount), it.memo.orEmpty())
    }
}
