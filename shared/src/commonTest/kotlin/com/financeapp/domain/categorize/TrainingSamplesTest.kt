package com.financeapp.domain.categorize

import com.financeapp.domain.model.TransactionWithDetails
import com.financeapp.test.TestDataFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The model must learn from the same text it is later asked about. Import predicts from the bank's
 * own text (the imported name), so history is learned from that as well as from the payee name.
 */
class TrainingSamplesTest {

    private fun row(payee: String?, importedName: String?, categoryId: Long?, sic: String? = null) = TransactionWithDetails(
        transaction = TestDataFactory.createTestTransaction(categoryId = categoryId, importedName = importedName, sic = sic, amount = -500),
        payeeName = payee,
        categoryName = null,
        accountName = "Checking"
    )

    @Test
    fun `learns from both the bank text and the payee name`() {
        val samples = trainingSamples(listOf(row("Starbucks", "SQ *STARBUCKS 123 SEATTLE WA", 4, sic = "5814")))
        assertEquals(setOf("SQ *STARBUCKS 123 SEATTLE WA", "Starbucks"), samples.map { it.merchantName }.toSet())
        samples.forEach { assertEquals(4L, it.categoryId); assertEquals("5814", it.sic); assertEquals(-500L, it.amountCents) }
    }

    @Test
    fun `one sample when the payee name is the bank text`() {
        assertEquals(1, trainingSamples(listOf(row("STARBUCKS", "STARBUCKS", 4))).size)
    }

    @Test
    fun `skips uncategorized rows and rows with no name at all`() {
        val samples = trainingSamples(listOf(row("Starbucks", null, null), row(null, null, 4), row(" ", "", 4)))
        assertEquals(emptyList(), samples)
    }
}
