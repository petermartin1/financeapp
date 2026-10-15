package com.financeapp.ui.fileimport

import com.financeapp.data.fileimport.ImportedTransaction
import com.financeapp.data.fileimport.resolveImportedSplits
import com.financeapp.domain.model.Category

internal data class SplitPreviewLine(val label: String, val amount: Long)

/**
 * The split lines a previewed transaction will be stored with: same resolution as the import
 * itself (unknown categories become uncategorized, a remainder line keeps the sum whole).
 */
internal fun importSplitPreviewLines(txn: ImportedTransaction, categories: List<Category>): List<SplitPreviewLine> {
    val names = categories.associate { it.id to it.name }
    return resolveImportedSplits(txn.amount, txn.splits, categories).map { split ->
        val category = split.categoryId?.let { names[it] } ?: "Uncategorized"
        SplitPreviewLine(
            label = split.memo?.takeIf { it.isNotBlank() }?.let { "$category — $it" } ?: category,
            amount = split.amount
        )
    }
}
