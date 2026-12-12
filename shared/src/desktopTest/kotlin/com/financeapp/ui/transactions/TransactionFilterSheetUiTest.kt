package com.financeapp.ui.transactions

import com.financeapp.ui.UI_WAIT_MS
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.financeapp.test.TestDataFactory
import com.financeapp.ui.UiTestEnv
import org.junit.Rule
import kotlin.test.AfterTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TransactionFilterSheetUiTest {

    @get:Rule
    val compose = createComposeRule()
    private val env = UiTestEnv()

    @AfterTest
    fun tearDown() = env.close()

    private val applied = mutableListOf<TransactionFilter>()
    private var cleared = 0

    private fun show(current: TransactionFilter = TransactionFilter()) = compose.setContent {
        MaterialTheme {
            TransactionFilterSheet(current, onApply = { applied += it }, onClear = { cleared++ }, onDismiss = {})
        }
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))
    private fun apply() = compose.onNodeWithText("Apply").performClick()

    @Test
    fun typedAmountsAreAppliedAsCentsAndTheSearchIsKept() {
        show(TransactionFilter(searchQuery = "rent"))
        field("Min").performTextInput("10")
        field("Max").performTextInput("50.5")
        apply()

        assertEquals(TransactionFilter(searchQuery = "rent", minAmount = 1_000, maxAmount = 5_050), applied.single())
    }

    @Test
    fun blankAmountsApplyAsNoLimit() {
        show(TransactionFilter(minAmount = 1_234, maxAmount = 9_999))
        field("Min").performTextClearance()
        field("Max").performTextClearance()
        apply()

        assertEquals(TransactionFilter(), applied.single())
    }

    @Test
    fun existingAmountsArePrefilledAndSurviveAnUnchangedApply() {
        show(TransactionFilter(minAmount = 1_234, maxAmount = 100_000))
        compose.onNodeWithText("12.34").assertExists()
        apply()

        assertEquals(1_234L, applied.single().minAmount)
        assertEquals(100_000L, applied.single().maxAmount)
    }

    @Test
    fun aThirdDecimalDigitIsRejectedInTheAmountFields() {
        show()
        field("Min").performTextInput("1.99")
        field("Min").performTextInput("9")
        apply()

        assertEquals(199L, applied.single().minAmount)
    }

    @Test
    fun turningOffClearedAppliesOnlyUncleared() {
        show()
        compose.onNodeWithText("Cleared").performClick()
        apply()

        assertEquals(false, applied.single().showCleared)
        assertEquals(true, applied.single().showUncleared)
    }

    @Test
    fun aChosenCategoryIsAppliedAndAllCategoriesClearsIt() {
        val rent = env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Rent")) }
        show()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("All categories").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithText("All categories").performClick()
        compose.onNodeWithText("Rent").performClick()
        apply()
        compose.onNodeWithText("Rent").performClick()
        compose.onAllNodesWithText("All categories").let { it[it.fetchSemanticsNodes().size - 1].performClick() }
        apply()

        assertEquals(listOf<Long?>(rent, null), applied.map { it.categoryId })
    }

    @Test
    fun clearCallsOnClearAndAppliesNothing() {
        show(TransactionFilter(minAmount = 5))
        compose.onNodeWithText("Clear").performClick()

        assertEquals(1, cleared)
        assertTrue(applied.isEmpty())
    }

    @Ignore("BUG 0.44: a $10M+ filter amount is prefilled as \"1.0E7\", which then fails to parse and the limit is silently dropped")
    @Test
    fun aTenMillionDollarLimitSurvivesAnUnchangedApply() {
        show(TransactionFilter(minAmount = 1_000_000_000))
        apply()

        assertEquals(1_000_000_000L, applied.single().minAmount)
    }
}
