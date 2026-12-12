package com.financeapp.ui.search

import com.financeapp.ui.UI_WAIT_MS
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.financeapp.domain.model.SplitItem
import com.financeapp.test.TestDataFactory
import com.financeapp.test.testDate
import com.financeapp.ui.UiTestEnv
import org.junit.Rule
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GlobalSearchDialogUiTest {

    @get:Rule
    val compose = createComposeRule()
    private val env = UiTestEnv()
    private lateinit var vm: SearchViewModel
    private var dismissed = 0

    @AfterTest
    fun tearDown() {
        if (::vm.isInitialized) vm.dispose()
        env.close()
    }

    private val checking = env.db { env.accounts.insertAccount(TestDataFactory.createTestAccount(name = "Joint Checking")) }

    private fun insert(amount: Long, memo: String? = null, payee: String? = null, day: Int = 1): Long = env.db {
        val payeeId = payee?.let { env.payees.insertPayee(TestDataFactory.createTestPayee(name = it)) }
        env.transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = checking, amount = amount, memo = memo, payeeId = payeeId, date = testDate(2024, 8, day))
        )
    }

    private fun show() {
        vm = SearchViewModel(env.transactions, env.tags, env.accounts)
        compose.setContent { MaterialTheme { GlobalSearchDialog(vm, onDismiss = { dismissed++ }) } }
    }

    private fun waitForText(text: String) = compose.waitUntil(UI_WAIT_MS) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun search(text: String) = compose.onNode(hasSetTextAction()).performTextInput(text)

    @Test
    fun anEmptyQueryCountsEveryTransaction() {
        insert(-1); insert(-2); insert(-3)
        show()

        waitForText("3 total transactions")
    }

    @Test
    fun typingShowsTheNumberOfMatches() {
        insert(-150_000, memo = "Rent"); insert(-2_000, memo = "Gas")
        show()
        waitForText("2 total transactions")

        search("rent")

        waitForText("1 results found")
        assertEquals(0, compose.onAllNodesWithText("Gas").fetchSemanticsNodes().size)
    }

    @Test
    fun aQueryWithNoMatchesSaysSo() {
        insert(-1, memo = "Rent")
        show()
        search("zzz")

        waitForText("No transactions found")
    }

    @Test
    fun resultsShowSignedAmountsPayeeOrFallbackAndTheAccount() {
        insert(-1_234, payee = "Kroger", day = 2)
        insert(50_000, memo = "Paycheck", day = 1)
        show()
        waitForText("Kroger")

        compose.onNodeWithText("-$12.34").assertExists()
        compose.onNodeWithText("$500.00").assertExists()
        compose.onNodeWithText("No payee").assertExists()
        assertEquals(2, compose.onAllNodesWithText("Joint Checking").fetchSemanticsNodes().size)
    }

    @Test
    fun aSplitResultSaysSplitAndAnUncategorizedOneSaysSo() {
        val id = insert(-1_000, memo = "Target run", day = 2)
        insert(-5, memo = "Gum", day = 1)
        env.db {
            env.tags.setSplitsForTransaction(id, listOf(
                SplitItem(transactionId = id, categoryId = null, amount = -600),
                SplitItem(transactionId = id, categoryId = null, amount = -400)
            ))
            env.transactions.notifyTransactionsChanged()
        }
        show()

        waitForText("2024-08-02 • Split")
        compose.onNodeWithText("2024-08-01 • Uncategorized").assertExists()
    }

    @Test
    fun clickingAResultOpensTheEditorAndSavingWritesTheMemo() {
        val id = insert(-700, payee = "Kroger")
        show()
        waitForText("Kroger")

        compose.onNodeWithText("Kroger").performClick()
        waitForText("Edit Transaction")
        compose.onNode(hasSetTextAction() and hasText("Memo")).performTextInput("milk")
        compose.onNodeWithText("Save").performClick()

        compose.waitUntil(UI_WAIT_MS) { env.db { env.transactions.getTransactionById(id) }?.memo == "milk" }
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Edit Transaction").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun deletingFromTheEditorRemovesTheTransaction() {
        val id = insert(-700, payee = "Kroger")
        show()
        waitForText("Kroger")
        compose.onNodeWithText("Kroger").performClick()
        waitForText("Edit Transaction")

        compose.onAllNodesWithText("Delete Transaction")[0].performClick()
        compose.onNodeWithText("Delete").performClick()

        compose.waitUntil(UI_WAIT_MS) { env.db { env.transactions.getTransactionById(id) } == null }
        waitForText("0 total transactions")
        assertNull(env.db { env.transactions.getTransactionById(id) })
    }

    @Test
    fun theCloseButtonDismisses() {
        show()
        compose.onNodeWithContentDescription("Close").performClick()

        assertEquals(1, dismissed)
    }
}
