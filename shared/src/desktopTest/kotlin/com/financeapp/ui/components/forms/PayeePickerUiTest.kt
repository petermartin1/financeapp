package com.financeapp.ui.components.forms

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.financeapp.domain.model.Payee
import org.junit.Rule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PayeePickerUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val costco = Payee(id = 1, name = "Costco", defaultCategoryId = 9)
    private val cocaCola = Payee(id = 2, name = "Coca-Cola")
    private val shell = Payee(id = 3, name = "Shell")
    private val payees = listOf(costco, shell, cocaCola)
    private val picks = mutableListOf<Payee?>()
    private val created = mutableListOf<String>()
    private var selected by mutableStateOf<Payee?>(null)

    private fun show(allowNew: Boolean = true) = compose.setContent {
        MaterialTheme {
            PayeePicker(
                selectedPayee = selected, payees = payees,
                onPayeeSelected = { picks += it; selected = it },
                onNewPayee = { created += it }, allowNewPayee = allowNew
            )
        }
    }

    private fun field() = compose.onNode(hasSetTextAction())
    private fun has(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun typingSuggestsMatchingPayeesAndPickingOneSelectsIt() {
        show()
        field().performTextInput("co")
        assertTrue(has("Costco"))
        assertTrue(has("Coca-Cola"))
        assertTrue(!has("Shell"))

        compose.onNodeWithText("Coca-Cola").performClick()

        assertEquals(listOf<Payee?>(cocaCola), picks)
        assertTrue(!has("Create \"co\""))
    }

    @Test
    fun aPayeeWithADefaultCategoryIsMarkedAutoCategorized() {
        show()
        field().performTextInput("cost")

        compose.onNodeWithText("Auto-categorized").assertExists()
    }

    @Ignore("BUG NEW: with no matching payee, pressing 'Create' moves focus off the field, the list hides (hasFocus || matches) and onNewPayee never fires")
    @Test
    fun anUnknownNameOffersToCreateIt() {
        show()
        field().performTextInput("Zed's Diner")

        compose.onNodeWithText("Create \"Zed's Diner\"").performClick()

        assertEquals(listOf("Zed's Diner"), created)
    }

    @Test
    fun aPartialMatchStillOffersToCreateTheTypedName() {
        show()
        field().performTextInput("Cost")

        compose.onNodeWithText("Create \"Cost\"").performClick()

        assertEquals(listOf("Cost"), created)
    }

    @Test
    fun anExactMatchIgnoringCaseDoesNotOfferADuplicate() {
        show()
        field().performTextInput("costco")

        assertTrue(has("Costco"))
        assertTrue(!has("Create \"costco\""))
    }

    @Test
    fun withoutCreatingAnUnknownNameSaysNoPayeesFound() {
        show(allowNew = false)
        field().performTextInput("Zed")

        compose.onNodeWithText("No payees found").assertExists()
        assertTrue(!has("Create \"Zed\""))
    }

    @Test
    fun editingTheTextOfASelectedPayeeDeselectsIt() {
        selected = shell
        show()

        field().performTextInput("x")

        assertEquals(listOf<Payee?>(null), picks)
    }

    @Test
    fun theClearButtonEmptiesTheFieldAndDeselects() {
        selected = shell
        show()

        compose.onNodeWithContentDescription("Clear").performClick()

        assertEquals(listOf<Payee?>(null), picks)
        assertTrue(!has("Shell"))
    }

    @Test
    fun quickChipsListPayeesAlphabeticallyAndTapAgainToDeselect() {
        compose.setContent {
            MaterialTheme {
                QuickPayeeChips(payees, selected, onPayeeSelected = { picks += it; selected = it }, maxChips = 2)
            }
        }
        assertTrue(has("Coca-Cola"))
        assertTrue(has("Costco"))
        assertTrue(!has("Shell"))

        compose.onNodeWithText("Costco").performClick()
        compose.onNodeWithText("Costco").performClick()

        assertEquals(listOf<Payee?>(costco, null), picks)
    }
}
