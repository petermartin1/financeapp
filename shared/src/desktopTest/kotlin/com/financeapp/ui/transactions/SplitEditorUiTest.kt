package com.financeapp.ui.transactions

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class SplitEditorUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val food = Category(id = 1, name = "Food", type = CategoryType.EXPENSE)
    private val fuel = Category(id = 2, name = "Fuel", type = CategoryType.EXPENSE)
    private var lines by mutableStateOf(listOf<SplitLineDraft>())

    private fun show(initial: List<SplitLineDraft>, parentCents: Long = -1_000) {
        lines = initial
        compose.setContent {
            MaterialTheme {
                SplitEditor(
                    lines = lines,
                    onLinesChange = { lines = it },
                    categories = listOf(food, fuel),
                    check = checkSplitDraft(parentCents, lines)
                )
            }
        }
    }

    private fun removeButtons() = compose.onAllNodesWithContentDescription("Remove line")

    @Test
    fun withTwoLinesNeitherCanBeRemoved() {
        show(listOf(SplitLineDraft(), SplitLineDraft()))

        removeButtons()[0].assertIsNotEnabled()
        removeButtons()[1].assertIsNotEnabled()
    }

    @Test
    fun addLineAppendsAnEmptyLineWhichMakesLinesRemovable() {
        show(listOf(SplitLineDraft(1, "4"), SplitLineDraft(2, "6")))

        compose.onNodeWithText("Add line").performClick()

        assertEquals(listOf(SplitLineDraft(1, "4"), SplitLineDraft(2, "6"), SplitLineDraft()), lines)
        removeButtons()[0].assertIsEnabled()
    }

    @Test
    fun removingTheMiddleLineKeepsTheOthersInOrder() {
        show(listOf(SplitLineDraft(1, "1"), SplitLineDraft(2, "2"), SplitLineDraft(null, "7")))

        removeButtons()[1].performClick()

        assertEquals(listOf(SplitLineDraft(1, "1"), SplitLineDraft(null, "7")), lines)
    }

    @Test
    fun typingAnAmountUpdatesOnlyThatLine() {
        show(listOf(SplitLineDraft(1, ""), SplitLineDraft(2, "")))

        compose.onAllNodesWithText("Amount")[1].performTextInput("3.5")

        assertEquals(listOf(SplitLineDraft(1, ""), SplitLineDraft(2, "3.5")), lines)
    }

    @Test
    fun aMinusSignCanBeTypedForAnOppositeSignLine() {
        show(listOf(SplitLineDraft(), SplitLineDraft()))

        compose.onAllNodesWithText("Amount")[1].performTextInput("-400.5")

        assertEquals("-400.5", lines[1].amountText)
    }

    @Test
    fun aThirdDecimalDigitIsRejected() {
        show(listOf(SplitLineDraft(), SplitLineDraft()))

        compose.onAllNodesWithText("Amount")[0].performTextInput("1.25")
        compose.onAllNodesWithText("Amount")[0].performTextInput("9")

        assertEquals("1.25", lines[0].amountText)
    }

    @Test
    fun pickingACategorySetsItAndUncategorizedClearsIt() {
        show(listOf(SplitLineDraft(), SplitLineDraft(1)))

        compose.onAllNodesWithText("Category")[0].performClick()
        compose.onNodeWithText("Fuel").performClick()
        assertEquals(listOf<Long?>(2, 1), lines.map { it.categoryId })

        compose.onAllNodesWithText("Category")[1].performClick()
        compose.onAllNodesWithText("Uncategorized").let { it[it.fetchSemanticsNodes().size - 1].performClick() }
        assertEquals(listOf<Long?>(2, null), lines.map { it.categoryId })
    }

    @Test
    fun theFooterShowsTheProblemThenFullyAssignedOnceBalanced() {
        show(listOf(SplitLineDraft(1, "4"), SplitLineDraft(2, "")), parentCents = -1_000)
        compose.onNodeWithText("Enter an amount on every line").assertExists()

        compose.onAllNodesWithText("Amount")[1].performTextInput("5")
        compose.onNodeWithText("$1.00 left to assign").assertExists()

        compose.onAllNodesWithText("Amount")[1].performTextInput("0") // "50" -> $54.00 of $10.00
        compose.onNodeWithText("$44.00 over the transaction amount").assertExists()

        lines = listOf(SplitLineDraft(1, "4"), SplitLineDraft(2, "6"))
        compose.onNodeWithText("Fully assigned").assertExists()
    }
}
