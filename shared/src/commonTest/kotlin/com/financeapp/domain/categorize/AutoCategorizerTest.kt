package com.financeapp.domain.categorize

import com.financeapp.data.categorize.ColdStartKnowledge
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.TransactionWithDetails
import com.financeapp.test.TestDataFactory
import com.financeapp.test.testDate
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TODO 5.1: suggesting categories for existing, uncategorized history. */
class AutoCategorizerTest {

    private val food = Category(id = 1, name = "Food", parentId = null, type = CategoryType.EXPENSE)
    private val coffee = Category(id = 3, name = "Coffee Shops", parentId = 1, type = CategoryType.EXPENSE)
    private val gas = Category(id = 20, name = "Gas", parentId = null, type = CategoryType.EXPENSE)
    private val misc = Category(id = 98, name = "Miscellaneous", parentId = null, type = CategoryType.EXPENSE)
    private val income = Category(id = 99, name = "Other Income", parentId = null, type = CategoryType.INCOME)
    private val categories = listOf(food, coffee, gas, misc, income)

    private val coldStart = ColdStartKnowledge(
        sicCsv = "sicCode,categoryName\n5541,Gas",
        keywordCsv = "keyword,categoryName\nstarbucks,Coffee Shops"
    )

    private fun service(history: List<TrainingSample> = emptyList()) =
        CategoryPredictionService(CategoryModelStore({ history }), coldStart)

    private fun row(
        id: Long,
        payee: String?,
        importedName: String? = null,
        categoryId: Long? = null,
        transferId: Long? = null,
        isSplit: Boolean = false,
        sic: String? = null,
        amount: Long = -650,
        day: Int = 1
    ) = TransactionWithDetails(
        transaction = TestDataFactory.createTestTransaction(
            id = id, categoryId = categoryId, transferId = transferId, importedName = importedName,
            sic = sic, amount = amount, date = testDate(day = day)
        ),
        payeeName = payee,
        categoryName = null,
        accountName = "Checking",
        isSplit = isSplit
    )

    @Test
    fun `suggests a category for an uncategorized transaction with the reason and confidence`() = runTest {
        val suggestions = AutoCategorizer(service()).suggest(listOf(row(7, "STARBUCKS #42")), categories)

        val s = suggestions.single()
        assertEquals(7, s.transactionId)
        assertEquals(coffee.id, s.categoryId)
        assertEquals("Coffee Shops", s.categoryName)
        assertEquals("STARBUCKS #42", s.payeeName)
        assertEquals("Checking", s.accountName)
        assertEquals(-650, s.amount)
        assertEquals(PredictionSource.KEYWORD, s.source)
        assertEquals(CategorizationThresholds.KEYWORD_PRIOR, s.confidence)
        assertFalse(s.autoApply, "a cold-start guess must not be preselected")
    }

    @Test
    fun `only plain uncategorized rows are candidates`() = runTest {
        val rows = listOf(
            row(1, "Starbucks", categoryId = gas.id),     // already categorized
            row(2, "Starbucks", isSplit = true),          // categorized per split line
            row(3, "Starbucks", transferId = 50),         // transfers carry no category
            row(4, null),                                 // nothing to predict from
            row(5, "  "),
            row(6, "Starbucks")
        )

        val ids = AutoCategorizer(service()).suggest(rows, categories).map { it.transactionId }

        assertEquals(listOf(6L), ids)
    }

    @Test
    fun `the bank name is used when there is no payee`() = runTest {
        val s = AutoCategorizer(service()).suggest(listOf(row(9, null, importedName = "STARBUCKS 0042")), categories)

        assertEquals("STARBUCKS 0042", s.single().payeeName)
        assertEquals(coffee.id, s.single().categoryId)
    }

    @Test
    fun `the amount-sign placeholder is never suggested`() = runTest {
        val s = AutoCategorizer(service()).suggest(listOf(row(1, "Unknown Vendor XYZ"), row(2, "Mystery Deposit", amount = 900)), categories)

        assertTrue(s.isEmpty(), "Miscellaneous / Other Income guesses are not real suggestions: $s")
    }

    @Test
    fun `learned suggestions are confident, preselectable and listed first`() = runTest {
        val history = buildList {
            repeat(12) { add(TrainingSample("Shell Gas $it", null, -5000, gas.id)) }
            repeat(12) { add(TrainingSample("Corner Bakery $it", null, -900, food.id)) }
        }
        val rows = listOf(row(1, "Starbucks", day = 5), row(2, "Shell Gas", amount = -5000, day = 3))

        val s = AutoCategorizer(service(history)).suggest(rows, categories)

        assertEquals(listOf(2L, 1L), s.map { it.transactionId }, "highest confidence first")
        assertEquals(gas.id, s[0].categoryId)
        assertEquals(PredictionSource.LEARNED_MODEL, s[0].source)
        assertTrue(s[0].autoApply)
    }

    @Test
    fun `predicts from the bank's text even when the payee was renamed`() = runTest {
        // The user renamed the payee to something the lexicon can't know; the bank text still says Starbucks.
        val s = AutoCategorizer(service()).suggest(listOf(row(11, "Morning coffee", importedName = "STARBUCKS #42")), categories)
        assertEquals(coffee.id, s.single().categoryId)
        assertEquals("Morning coffee", s.single().payeeName, "the payee is still what the preview shows")
    }
}
