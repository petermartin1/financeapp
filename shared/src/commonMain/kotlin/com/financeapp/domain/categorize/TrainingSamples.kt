package com.financeapp.domain.categorize

import com.financeapp.domain.model.TransactionWithDetails

/**
 * The text to predict a category from: the bank's own description when there is one (what import
 * predicts from), otherwise the payee name (manually entered transactions).
 */
fun predictionText(details: TransactionWithDetails): String? =
    details.transaction.importedName?.takeIf { it.isNotBlank() }
        ?: details.payeeName?.takeIf { it.isNotBlank() }

/**
 * Training samples from the user's categorized transactions. Each one is learned from the bank's
 * text, which is what import later predicts from, and from the payee name when that differs, so a
 * renamed or hand-entered payee is still recognised. Rows with neither are skipped.
 */
fun trainingSamples(rows: List<TransactionWithDetails>): List<TrainingSample> = rows.flatMap { details ->
    val categoryId = details.transaction.categoryId ?: return@flatMap emptyList()
    listOfNotNull(details.transaction.importedName, details.payeeName)
        .filter { it.isNotBlank() }
        .distinct()
        .map { TrainingSample(it, details.transaction.sic, details.transaction.amount, categoryId) }
}
