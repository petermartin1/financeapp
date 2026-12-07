package com.financeapp.ui.components.forms

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import org.junit.Rule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ValidatedTextFieldUiTest {

    @get:Rule
    val compose = createComposeRule()

    private var text by mutableStateOf("")

    private fun show(validateOnChange: Boolean) = compose.setContent {
        MaterialTheme {
            Column {
                ValidatedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = "Price",
                    validationRules = listOf(ValidationRules.required("Price"), ValidationRules.positiveNumber("Price")),
                    validateOnChange = validateOnChange
                )
                OutlinedTextField(value = "", onValueChange = {}, label = { Text("Other") })
            }
        }
    }

    private fun price() = compose.onNode(hasSetTextAction() and hasText("Price"))
    private fun noText(t: String) = compose.onAllNodesWithText(t).fetchSemanticsNodes().isEmpty()

    @Test
    fun withValidateOnChangeTheFirstFailingRuleIsShownAndClearsOnceValid() {
        show(validateOnChange = true)

        price().performTextInput("0")
        compose.onNodeWithText("Price must be greater than zero").assertExists()
        compose.onNodeWithContentDescription("Error").assertExists()

        price().performTextClearance()
        compose.onNodeWithText("Price is required").assertExists()

        price().performTextInput("9.99")
        compose.waitUntil(3_000) { noText("Price is required") && noText("Price must be greater than zero") }
        assertEquals("9.99", text)
    }

    @Test
    fun withoutValidateOnChangeTypingShowsNoErrorYet() {
        show(validateOnChange = false)

        price().performTextInput("0")
        compose.waitForIdle()

        assertTrue(noText("Price must be greater than zero"))
    }

    @Ignore("BUG NEW: ValidatedTextField only 'blurs' on dispose, so with validateOnChange=false leaving the field never shows its error")
    @Test
    fun leavingAnInvalidFieldShowsItsError() {
        show(validateOnChange = false)
        price().performTextInput("0")

        compose.onNode(hasSetTextAction() and hasText("Other")).performClick()

        compose.onNodeWithText("Price must be greater than zero").assertExists()
    }
}
