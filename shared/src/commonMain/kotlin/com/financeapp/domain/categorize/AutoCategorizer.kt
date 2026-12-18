package com.financeapp.domain.categorize

import com.financeapp.domain.model.Category
import com.financeapp.domain.model.TransactionWithDetails
import kotlinx.datetime.LocalDate

/**
 * A predicted category for one existing, uncategorized transaction, shown in the bulk
 * auto-categorize preview so the user can review it before anything is written.
 */
data class CategorySuggestion(
    val transactionId: Long,
    val date: LocalDate,
    val accountName: String,
    /** The payee, or the bank's raw name when the transaction has no payee. */
    val payeeName: String,
    val amount: Long,
    val categoryId: Long,
    val categoryName: String,
    val confidence: Double,
    val reason: String,
    val source: PredictionSource
) {
    /** Confident enough that the import flow would apply it without review; preselected in the preview. */
    val autoApply: Boolean get() = confidence >= CategorizationThresholds.AUTO_APPLY
}

/**
 * Runs the category predictor over existing history (TODO 5.1). Import only predicts for new rows,
 * so older transactions stay uncategorized; this suggests a category for each of them.
 *
 * Only plain, uncategorized rows are candidates: split transactions (categorized per line),
 * transfers (no category by design) and rows with no payee or bank name are skipped. The
 * amount-sign fallback ("Miscellaneous"/"Other Income") is a placeholder, not a real guess, so it
 * is never suggested - the same rule the import review uses.
 */
class AutoCategorizer(private val predictionService: CategoryPredictionService) {

    suspend fun suggest(
        transactions: List<TransactionWithDetails>,
        categories: List<Category>
    ): List<CategorySuggestion> {
        val candidates = transactions.filter { isCandidate(it) }
        if (candidates.isEmpty()) return emptyList()
        val predictor = predictionService.newBatch(categories)
        val names = categories.associate { it.id to it.name }
        return candidates.mapNotNull { details ->
            val txn = details.transaction
            val merchant = merchantOf(details) ?: return@mapNotNull null
            val text = predictionText(details) ?: return@mapNotNull null
            val prediction = predictor.predict(PredictionInput(text, txn.sic, txn.amount))
                ?: return@mapNotNull null
            if (prediction.source == PredictionSource.AMOUNT_SIGN) return@mapNotNull null
            CategorySuggestion(
                transactionId = txn.id,
                date = txn.date,
                accountName = details.accountName,
                payeeName = merchant,
                amount = txn.amount,
                categoryId = prediction.categoryId,
                categoryName = names[prediction.categoryId] ?: return@mapNotNull null,
                confidence = prediction.confidence,
                reason = prediction.reason,
                source = prediction.source
            )
        }.sortedWith(compareByDescending<CategorySuggestion> { it.confidence }.thenByDescending { it.date })
    }

    private fun isCandidate(details: TransactionWithDetails): Boolean =
        details.transaction.categoryId == null &&
            !details.isSplit &&
            details.transaction.transferId == null &&
            merchantOf(details) != null

    private fun merchantOf(details: TransactionWithDetails): String? =
        details.payeeName?.takeIf { it.isNotBlank() }
            ?: details.transaction.importedName?.takeIf { it.isNotBlank() }
}
