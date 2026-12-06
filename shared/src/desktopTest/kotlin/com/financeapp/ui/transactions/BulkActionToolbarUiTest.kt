package com.financeapp.ui.transactions

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BulkActionToolbarUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun showBasic(count: Int) = compose.setContent {
        MaterialTheme {
            BulkActionToolbar(
                selectedCount = count,
                onCategorize = { calls += "categorize" },
                onTag = { calls += "tag" },
                onDelete = { calls += "delete" },
                onClearSelection = { calls += "clearSelection" }
            )
        }
    }

    private fun showExtended(count: Int) = compose.setContent {
        MaterialTheme {
            BulkActionToolbarExtended(
                selectedCount = count,
                onSelectAll = { calls += "selectAll" },
                onCategorize = { calls += "categorize" },
                onTag = { calls += "tag" },
                onMarkCleared = { calls += "markCleared" },
                onMarkUncleared = { calls += "markUncleared" },
                onDelete = { calls += "delete" },
                onClearSelection = { calls += "clearSelection" }
            )
        }
    }

    @Test
    fun theBasicToolbarIsHiddenWhenNothingIsSelected() {
        showBasic(0)

        assertTrue(compose.onAllNodesWithContentDescription("Delete").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("0 selected").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theBasicToolbarShowsTheCountAndEachButtonCallsItsOwnAction() {
        showBasic(3)
        compose.onNodeWithText("3 selected").assertExists()

        compose.onNodeWithContentDescription("Categorize").performClick()
        compose.onNodeWithContentDescription("Tag").performClick()
        compose.onNodeWithContentDescription("Delete").performClick()
        compose.onNodeWithContentDescription("Clear selection").performClick()

        assertEquals(listOf("categorize", "tag", "delete", "clearSelection"), calls)
    }

    @Test
    fun theExtendedToolbarIsHiddenWhenNothingIsSelected() {
        showExtended(0)

        assertTrue(compose.onAllNodesWithText("Select All").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theExtendedToolbarWiresEachActionToItsOwnCallback() {
        showExtended(12)
        compose.onNodeWithText("12 selected").assertExists()

        compose.onNodeWithText("Select All").performClick()
        compose.onNodeWithText("Categorize").performClick()
        compose.onNodeWithText("Tag").performClick()
        compose.onNodeWithText("Clear").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithContentDescription("Clear selection").performClick()

        assertEquals(listOf("selectAll", "categorize", "tag", "markCleared", "delete", "clearSelection"), calls)
    }

    @Ignore("BUG NEW: BulkActionToolbarExtended takes onMarkUncleared but renders no control for it, so bulk 'Mark Uncleared' is unreachable")
    @Test
    fun theExtendedToolbarOffersMarkUncleared() {
        showExtended(2)

        compose.onNodeWithText("Uncleared", substring = true, ignoreCase = true).performClick()

        assertEquals(listOf("markUncleared"), calls)
    }
}
