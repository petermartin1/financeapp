package com.financeapp.ui.categories

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.financeapp.data.categorize.ColdStartKnowledge
import com.financeapp.data.repository.BulkCategoryRepositoryImpl
import com.financeapp.domain.categorize.CategoryModelStore
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.model.Payee
import com.financeapp.test.TestDataFactory
import com.financeapp.ui.UiTestEnv
import com.financeapp.ui.UI_WAIT_MS
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** TODO 5.1: the Categories screen's Auto-categorize review, headless. */
class AutoCategorizeUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val env = UiTestEnv()
    private val vm = AutoCategorizeViewModel(
        env.transactions, env.categories,
        CategoryPredictionService(
            CategoryModelStore({ emptyList() }),
            ColdStartKnowledge(sicCsv = "sicCode,categoryName\n", keywordCsv = "keyword,categoryName\nstarbucks,Coffee")
        ),
        BulkCategoryRepositoryImpl(env.database, env.transactions, Dispatchers.Unconfined)
    )

    @After
    fun teardown() {
        vm.cleanup()
        env.close()
    }

    private fun uncategorizedStarbucks(): Pair<Long, Long> = env.db {
        val coffee = env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Coffee"))
        val account = env.accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val payee = env.payees.insertPayee(Payee(name = "Starbucks"))
        coffee to env.transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = account, payeeId = payee, amount = -650)
        )
    }

    private fun show() = compose.setContent { MaterialTheme { CategoriesScreen(onBack = {}, autoCategorize = vm) } }

    @Test
    fun `reviewing and applying a suggestion categorizes the transaction`() {
        val (coffee, txn) = uncategorizedStarbucks()
        show()

        compose.onNodeWithText("Auto-categorize").performClick()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Starbucks").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("65% sure").assertExists()
        assertEquals(2, compose.onAllNodesWithText("Coffee").fetchSemanticsNodes().size, "the category list and the suggestion")
        assertNull(env.db { env.transactions.getTransactionById(txn) }?.categoryId, "nothing written before Apply")

        // A cold-start guess is not preselected: tick it, then apply.
        compose.onNodeWithText("Starbucks").performClick()
        compose.onNodeWithText("Apply 1").performClick()
        compose.waitUntil(UI_WAIT_MS) { env.db { env.transactions.getTransactionById(txn) }?.categoryId == coffee }

        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Categorized 1 transaction").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Apply 1").assertDoesNotExist()
    }

    @Test
    fun `cancel closes the review without categorizing`() {
        val (_, txn) = uncategorizedStarbucks()
        show()

        compose.onNodeWithText("Auto-categorize").performClick()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Starbucks").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Auto-categorize transactions").assertDoesNotExist()
        assertNull(env.db { env.transactions.getTransactionById(txn) }?.categoryId)
    }

    @Test
    fun `with nothing to suggest the review says so`() {
        show()

        compose.onNodeWithText("Auto-categorize").performClick()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("No suggestions", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Apply").assertIsNotEnabled()
    }
}
