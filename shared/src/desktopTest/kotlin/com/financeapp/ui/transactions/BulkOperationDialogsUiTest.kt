package com.financeapp.ui.transactions

import com.financeapp.ui.UI_WAIT_MS
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.financeapp.test.TestDataFactory
import com.financeapp.ui.UiTestEnv
import org.junit.Rule
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BulkOperationDialogsUiTest {

    @get:Rule
    val compose = createComposeRule()
    private val env = UiTestEnv()

    @AfterTest
    fun tearDown() = env.close()

    private val categorized = mutableListOf<Long?>()
    private val tagged = mutableListOf<List<Long>>()
    private var dismissed = 0

    private fun waitForText(text: String) = compose.waitUntil(UI_WAIT_MS) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun showCategorize(count: Int) = compose.setContent {
        MaterialTheme { BulkCategorizeDialog(count, onDismiss = { dismissed++ }, onConfirm = { categorized += it }) }
    }

    private fun showTag(count: Int) = compose.setContent {
        MaterialTheme { BulkTagDialog(count, onDismiss = { dismissed++ }, onConfirm = { tagged += it }) }
    }

    @Test
    fun categorizeAppliesThePickedCategoryId() {
        env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Rent")) }
        val groceries = env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries")) }
        showCategorize(4)
        compose.onNodeWithText("Categorize 4 Transaction(s)").assertExists()

        compose.onNodeWithContentDescription("Select category").performClick()
        waitForText("Groceries")
        compose.onNodeWithText("Groceries").performClick()
        compose.onNodeWithText("Apply").performClick()

        assertEquals(listOf<Long?>(groceries), categorized)
    }

    @Test
    fun categorizeWithNoneChosenAppliesNoCategory() {
        env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries")) }
        showCategorize(2)
        compose.onNodeWithContentDescription("Select category").performClick()
        waitForText("None")

        compose.onNodeWithText("None").performClick()
        compose.onNodeWithText("Apply").performClick()

        assertEquals(listOf<Long?>(null), categorized)
    }

    @Test
    fun cancellingCategorizeAppliesNothing() {
        showCategorize(2)
        compose.onNodeWithText("Cancel").performClick()

        assertEquals(1, dismissed)
        assertTrue(categorized.isEmpty())
    }

    @Test
    fun tagDialogExplainsWhenThereAreNoTagsAndCannotConfirm() {
        showTag(3)

        compose.onNodeWithText("No tags available. Create tags first in the Tags screen.").assertExists()
        compose.onNodeWithText("Add Tags").assertIsNotEnabled()
    }

    @Test
    fun tagDialogConfirmsOnlyTheTagsLeftSelected() {
        val tax = env.db { env.tags.insertTag(TestDataFactory.createTestTag(name = "Tax")) }
        env.db { env.tags.insertTag(TestDataFactory.createTestTag(name = "Work")) }
        showTag(3)
        compose.onNodeWithText("Tag 3 Transaction(s)").assertExists()
        waitForText("Work")
        compose.onNodeWithText("Add Tags").assertIsNotEnabled()

        compose.onNodeWithText("Tax").performClick()
        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithText("Add Tags").assertIsEnabled().performClick()

        assertEquals(listOf(listOf(tax)), tagged)
    }

    @Test
    fun categorizeStartsWithNothingChosenAndCannotBeApplied() {
        env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries")) }
        showCategorize(2)

        compose.onNodeWithText("Apply").assertIsNotEnabled()
        compose.onNodeWithText("None").assertDoesNotExist()
    }
}
