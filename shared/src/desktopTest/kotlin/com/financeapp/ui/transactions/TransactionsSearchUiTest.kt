package com.financeapp.ui.transactions

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.financeapp.domain.model.SavedSearch
import com.financeapp.test.TestDataFactory
import com.financeapp.test.testDate
import com.financeapp.ui.UI_WAIT_MS
import com.financeapp.ui.UiTestEnv
import kotlinx.coroutines.flow.first
import org.junit.Rule
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Advanced register search (TODO 5.4): date range in the filter sheet and saved searches. */
class TransactionsSearchUiTest {

    @get:Rule
    val compose = createComposeRule()
    private val env = UiTestEnv()
    private val vm = TransactionsViewModel(env.transactions, env.accounts, env.categories, env.payees, env.tags, env.savedSearches)

    @AfterTest
    fun tearDown() {
        vm.cleanup()
        env.close()
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))
    private fun waitForText(text: String) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    // ---- the sheet on its own ------------------------------------------------------------------

    private val applied = mutableListOf<TransactionFilter>()
    private val saved = mutableListOf<Pair<String, TransactionFilter>>()
    private val appliedSaved = mutableListOf<SavedSearch>()
    private val deleted = mutableListOf<SavedSearch>()

    private fun showSheet(current: TransactionFilter = TransactionFilter(), searches: List<SavedSearch> = emptyList()) =
        compose.setContent {
            MaterialTheme {
                TransactionFilterSheet(
                    current, onApply = { applied += it }, onClear = {}, onDismiss = {},
                    savedSearches = searches,
                    onApplySaved = { appliedSaved += it },
                    onSaveSearch = { name, filter -> saved += name to filter },
                    onDeleteSaved = { deleted += it },
                    today = { testDate(2024, 3, 20) }
                )
            }
        }

    @Test
    fun limitingDatesDefaultsToThisMonthSoFar() {
        showSheet()
        compose.onNodeWithText("Limit to dates").performClick()
        compose.onNodeWithText("March 1, 2024").assertExists()
        compose.onNodeWithText("March 20, 2024").assertExists()
        compose.onNodeWithText("Apply").performClick()

        assertEquals(TransactionFilter(startDate = testDate(2024, 3, 1), endDate = testDate(2024, 3, 20)), applied.single())
    }

    @Test
    fun aDateRangeIsPrefilledAndTurningItOffClearsIt() {
        val current = TransactionFilter(startDate = testDate(2023, 1, 5), endDate = testDate(2023, 2, 6))
        showSheet(current)
        compose.onNodeWithText("January 5, 2023").assertExists()
        compose.onNodeWithText("February 6, 2023").assertExists()
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Limit to dates").performClick()
        compose.onNodeWithText("Apply").performClick()

        assertEquals(listOf(current, TransactionFilter()), applied)
    }

    @Test
    fun saveSearchSendsTheTrimmedNameAndTheEditedFilter() {
        showSheet(TransactionFilter(searchQuery = "rent"))
        compose.onNodeWithText("Save search").assertIsNotEnabled()
        field("Min").performTextInput("25")
        field("Save as").performTextInput("  Rent  ")
        compose.onNodeWithText("Save search").performClick()

        assertEquals(listOf("Rent" to TransactionFilter(searchQuery = "rent", minAmount = 2_500)), saved)
        assertTrue(applied.isEmpty())
    }

    @Test
    fun savedSearchesAreListedToApplyOrDelete() {
        val a = SavedSearch(id = 1, name = "Groceries", query = "market")
        val b = SavedSearch(id = 2, name = "Travel", query = "air")
        showSheet(searches = listOf(a, b))
        compose.onNodeWithText("Travel").performClick()
        compose.onNodeWithContentDescription("Delete saved search Groceries").performClick()

        assertEquals(listOf(b), appliedSaved)
        assertEquals(listOf(a), deleted)
    }

    // ---- the register end to end ----------------------------------------------------------------

    private val checking = env.db { env.accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking")) }

    private fun insert(amount: Long, day: Int, memo: String) = env.db {
        env.transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = checking, amount = amount, date = testDate(2024, 3, day), memo = memo)
        )
    }

    @Test
    fun aSearchIsSavedReappliedFromTheListAndDeleted() {
        insert(-100, 1, "coffee")
        insert(-90_000, 2, "laptop")
        compose.setContent { MaterialTheme { TransactionsScreen(accountId = checking, viewModel = vm, onBack = {}, onReconcile = { _, _ -> }) } }
        compose.waitUntil(UI_WAIT_MS) { !vm.uiState.value.isLoading }
        waitForText("coffee")

        // Save: the search is stored and applied at once.
        compose.onNodeWithContentDescription("Filter").performClick()
        field("Min").performTextInput("500")
        field("Save as").performTextInput("Big ones")
        compose.onNodeWithText("Save search").performClick()
        waitForText("1 of 2 transactions")
        assertEquals(0, compose.onAllNodesWithText("coffee").fetchSemanticsNodes().size)
        val stored = env.db { env.savedSearches.observeSavedSearches().first() }.single()
        assertEquals("Big ones", stored.name)
        assertEquals(50_000L, stored.minAmount)

        // Clear, then re-apply it from the list.
        compose.onNodeWithContentDescription("Filter").performClick()
        compose.onNodeWithText("Clear").performClick()
        waitForText("coffee")
        compose.onNodeWithContentDescription("Filter").performClick()
        waitForText("Big ones")
        compose.onNodeWithText("Big ones").performClick()
        waitForText("1 of 2 transactions")

        // Delete it.
        compose.onNodeWithContentDescription("Filter").performClick()
        compose.onNodeWithContentDescription("Delete saved search Big ones").performClick()
        compose.waitUntil(UI_WAIT_MS) { env.db { env.savedSearches.observeSavedSearches().first() }.isEmpty() }
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Big ones").fetchSemanticsNodes().isEmpty() }
    }
}
