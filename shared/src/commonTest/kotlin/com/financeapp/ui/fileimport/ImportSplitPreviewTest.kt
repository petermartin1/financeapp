package com.financeapp.ui.fileimport

import com.financeapp.data.fileimport.ImportedSplit
import com.financeapp.data.fileimport.ImportedTransaction
import com.financeapp.data.fileimport.TransactionType
import com.financeapp.test.TestDataFactory
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class ImportSplitPreviewTest {
    private val categories = listOf(TestDataFactory.createTestCategory(id = 1, name = "Groceries"))

    private fun txn(amount: Long, splits: List<ImportedSplit>) = ImportedTransaction(
        fitId = "f1", date = LocalDate(2026, 3, 1), amount = amount, name = "Costco",
        memo = null, checkNumber = null, type = TransactionType.DEBIT, splits = splits
    )

    @Test
    fun `a transaction without splits has no preview lines`() {
        assertEquals(emptyList(), importSplitPreviewLines(txn(-5_000, emptyList()), categories))
    }

    @Test
    fun `split lines show the category they will import into, memo, and the remainder line`() {
        val lines = importSplitPreviewLines(
            txn(
                -5_000,
                listOf(
                    ImportedSplit("Groceries", "food", -3_000),
                    ImportedSplit("No Such Category", null, -1_500)
                )
            ),
            categories
        )
        assertEquals(
            listOf(
                SplitPreviewLine("Groceries — food", -3_000),
                SplitPreviewLine("Uncategorized", -1_500),
                SplitPreviewLine("Uncategorized — Unallocated split remainder", -500)
            ),
            lines
        )
    }
}
