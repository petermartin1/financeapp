package com.financeapp.ui.components.forms

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CategoryPickerUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val groceries = Category(id = 1, name = "Groceries", type = CategoryType.EXPENSE)
    private val gas = Category(id = 2, name = "Gas", type = CategoryType.EXPENSE)
    private val salary = Category(id = 3, name = "Salary", type = CategoryType.INCOME)
    private val all = listOf(groceries, gas, salary)
    private val picks = mutableListOf<Category?>()
    private var selected by mutableStateOf<Category?>(null)

    private fun show(filterType: CategoryType? = null, showNone: Boolean = true, enabled: Boolean = true) = compose.setContent {
        MaterialTheme {
            CategoryPicker(
                selectedCategory = selected, categories = all,
                onCategorySelected = { picks += it; selected = it },
                filterType = filterType, showNone = showNone, enabled = enabled
            )
        }
    }

    private fun open() = compose.onNodeWithContentDescription("Select category").performClick()
    private fun has(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun withNothingSelectedTheFieldSaysNone() {
        show()
        compose.onNodeWithText("None").assertExists()
    }

    @Test
    fun theDialogGroupsByTypeAndPickingOneReportsItAndCloses() {
        show()
        open()
        compose.onNodeWithText("Expense").assertExists()
        compose.onNodeWithText("Income").assertExists()

        compose.onNodeWithText("Salary").performClick()

        assertEquals(listOf<Category?>(salary), picks)
        assertTrue(!has("Select Category"))
        compose.onNodeWithText("Salary").assertExists() // now shown in the field
    }

    @Test
    fun searchNarrowsTheListCaseInsensitively() {
        show()
        open()
        compose.onNode(hasSetTextAction() and hasText("Search categories")).performTextInput("GR")

        assertTrue(has("Groceries"))
        assertTrue(!has("Gas"))
        assertTrue(!has("Salary"))
    }

    @Test
    fun aTypeFilterHidesOtherTypes() {
        show(filterType = CategoryType.INCOME)
        open()

        assertTrue(has("Salary"))
        assertTrue(!has("Groceries"))
        assertTrue(!has("Expense"))
    }

    @Test
    fun choosingNoneReportsNoCategory() {
        selected = gas
        show()
        open()
        compose.onAllNodesWithText("None").let { it[it.fetchSemanticsNodes().size - 1].performClick() }

        assertEquals(listOf<Category?>(null), picks)
    }

    @Test
    fun withoutShowNoneThereIsNoNoneOption() {
        show(showNone = false)
        open()

        assertTrue(!has("None"))
    }

    @Test
    fun cancelKeepsTheSelection() {
        selected = gas
        show()
        open()
        compose.onNodeWithText("Cancel").performClick()

        assertTrue(picks.isEmpty())
        assertTrue(!has("Select Category"))
    }

    @Test
    fun aDisabledPickerDoesNotOpen() {
        show(enabled = false)
        open()

        assertTrue(!has("Select Category"))
    }

    @Test
    fun quickChipsShowTheFirstFewAndTapAgainToDeselect() {
        compose.setContent {
            MaterialTheme {
                QuickCategoryChips(all, selected, onCategorySelected = { picks += it; selected = it }, maxChips = 2)
            }
        }
        assertTrue(!has("Salary"))

        compose.onNodeWithText("Gas").performClick()
        compose.onNodeWithText("Gas").performClick()

        assertEquals(listOf<Category?>(gas, null), picks)
    }

    @Test
    fun clickingAnywhereOnTheFieldOpensTheDialog() {
        show()
        compose.onNodeWithText("None").performClick()

        assertTrue(has("Select Category"))
    }

    @Test
    fun clickingADisabledFieldDoesNothing() {
        show(enabled = false)
        compose.onNodeWithText("None").performClick()

        assertTrue(!has("Select Category"))
    }
}
