package com.financeapp.ui.components.forms

import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MultiStepWizardUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val completed = mutableListOf<List<Any?>>()
    private var dismissed = 0

    private fun show() = compose.setContent {
        MaterialTheme {
            MultiStepWizard(
                title = "New Account",
                steps = listOf(
                    WizardStep("Type", isComplete = { it != null }) { data, set ->
                        Button(onClick = { set("Checking") }) { Text(if (data == null) "Pick Checking" else "Picked $data") }
                    },
                    WizardStep("Name") { _, set -> Button(onClick = { set("Joint") }) { Text("Name it") } },
                    WizardStep("Confirm") { _, _ -> Text("All set") }
                ),
                onComplete = { completed += it },
                onDismiss = { dismissed++ }
            )
        }
    }

    @Test
    fun nextStaysDisabledUntilTheStepIsComplete() {
        show()
        compose.onNodeWithText("Step 1 of 3: Type").assertExists()
        compose.onNodeWithText("Next").assertIsNotEnabled()

        compose.onNodeWithText("Pick Checking").performClick()

        compose.onNodeWithText("Next").assertIsEnabled()
    }

    @Test
    fun finishingReportsEachStepsDataInOrder() {
        show()
        compose.onNodeWithText("Pick Checking").performClick()
        compose.onNodeWithText("Next").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Step 2 of 3: Name").assertExists()
        compose.onNodeWithText("Next").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Finish").performClick()

        assertEquals(listOf(listOf<Any?>("Checking", null, null)), completed)
    }

    @Test
    fun backReturnsToTheEarlierStepWithItsDataKept() {
        show()
        compose.onNodeWithText("Pick Checking").performClick()
        compose.onNodeWithText("Next").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Back").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Step 1 of 3: Type").assertExists()
        compose.onNodeWithText("Picked Checking").assertExists()
        compose.onNodeWithText("Next").assertIsEnabled()
    }

    @Test
    fun cancelOnTheFirstStepDismissesWithoutCompleting() {
        show()
        compose.onNodeWithText("Cancel").performClick()

        assertEquals(1, dismissed)
        assertTrue(completed.isEmpty())
    }
}
