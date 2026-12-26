package com.financeapp.ui.transactions

import androidx.compose.ui.test.onRoot
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performKeyInput
import com.financeapp.ui.UI_WAIT_MS
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.rightClick
import com.financeapp.domain.model.SplitItem
import com.financeapp.test.TestDataFactory
import com.financeapp.test.testDate
import com.financeapp.ui.UiTestEnv
import kotlinx.coroutines.flow.first
import org.junit.Rule
import kotlin.test.AfterTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The account register end to end: a real TransactionsViewModel over an in-memory H2 database,
 * asserting what the user sees and what lands in the database.
 */
class TransactionsScreenUiTest {

    @get:Rule
    val compose = createComposeRule()
    private val env = UiTestEnv()
    private val vm = TransactionsViewModel(env.transactions, env.accounts, env.categories, env.payees, env.tags, env.savedSearches)

    @AfterTest
    fun tearDown() {
        vm.cleanup()
        env.close()
    }

    private val checking = env.db { env.accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking")) }
    private var backs = 0
    private val reconciles = mutableListOf<Pair<Long, String>>()

    private fun insert(
        amount: Long, day: Int, memo: String? = null, payee: String? = null, cleared: Boolean = false,
        reconciled: Boolean = false, checkNumber: String? = null, type: String? = null
    ): Long = env.db {
        val payeeId = payee?.let { env.payees.insertPayee(TestDataFactory.createTestPayee(name = it)) }
        env.transactions.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = checking, amount = amount, date = testDate(2024, 3, day), memo = memo,
                payeeId = payeeId, isCleared = cleared, isReconciled = reconciled,
                checkNumber = checkNumber, transactionType = type
            )
        )
    }

    private fun show() {
        compose.setContent {
            MaterialTheme {
                TransactionsScreen(
                    accountId = checking,
                    viewModel = vm,
                    onBack = { backs++ },
                    onReconcile = { id, name -> reconciles += id to name }
                )
            }
        }
        compose.waitUntil(UI_WAIT_MS) { !vm.uiState.value.isLoading }
    }

    private fun waitForText(text: String, substring: Boolean = false) = compose.waitUntil(UI_WAIT_MS) {
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }
    private fun waitForNoText(text: String, substring: Boolean = false) = compose.waitUntil(UI_WAIT_MS) {
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isEmpty()
    }
    // Unmerged: a row card merges its texts into one node, so "$500.00" twice in one row is one merged node.
    private fun count(text: String) = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun row(id: Long) = env.db { env.transactions.getTransactionById(id) }
    private fun selectRow(index: Int) = compose.onAllNodes(isToggleable())[index].performClick()

    /** Opening $500.00 on Mar 1, -$25.50 on Mar 2 and -$123.45 coffee on Mar 3: balance $351.05. */
    private fun seedThree(): List<Long> = listOf(
        insert(50_000, 1, memo = "Opening"),
        insert(-2_550, 2, memo = "Lunch"),
        insert(-12_345, 3, memo = "Coffee machine")
    )

    @Test
    fun eachRowShowsItsAmountAndTheRunningBalanceAfterIt() {
        seedThree()
        show()
        waitForText("Coffee machine")

        // $500.00: the opening amount and its running balance; $351.05: the last running balance
        // and the header balance.
        assertEquals(
            mapOf("$500.00" to 2, "-$25.50" to 1, "$474.50" to 1, "-$123.45" to 1, "$351.05" to 2),
            listOf("$500.00", "-$25.50", "$474.50", "-$123.45", "$351.05").associateWith { count(it) }
        )
    }

    @Test
    fun sameDayRowsAccumulateInEntryOrder() {
        insert(1_000, 1, memo = "Opening")
        insert(-100, 5, memo = "first")
        insert(-200, 5, memo = "second")
        show()
        waitForText("second")

        assertEquals(1, count("$9.00"))
        assertEquals(2, count("$7.00"))     // last running balance and the header balance
    }

    @Test
    fun rowsAreGroupedUnderTheirDate() {
        seedThree()
        show()

        waitForText("Mar 1, 2024")
        compose.onNodeWithText("Mar 2, 2024").assertExists()
        compose.onNodeWithText("Mar 3, 2024").assertExists()
    }

    @Test
    fun theHeaderShowsTheAccountNameAndANegativeBalanceWithAMinusSign() {
        insert(-4_210, 1)
        show()

        waitForText("Checking")
        assertEquals(3, count("-$42.10"))   // the amount, its running balance and the header balance
    }

    @Test
    fun searchingKeepsTheRunningBalancesOfTheFullLedger() {
        seedThree()
        show()
        compose.onNode(hasSetTextAction()).performTextInput("coffee")

        waitForText("1 of 3 transactions")
        assertEquals(0, count("Lunch"))
        assertEquals(2, count("$351.05"))
    }

    @Test
    fun clearingTheSearchShowsEveryRowAgain() {
        seedThree()
        show()
        compose.onNode(hasSetTextAction()).performTextInput("coffee")
        waitForText("1 of 3 transactions")

        compose.onNodeWithContentDescription("Clear search").performClick()

        waitForText("Lunch")
        assertEquals(0, count("1 of 3 transactions"))
    }

    @Test
    fun aSearchWithNoMatchesOffersToClearTheFilters() {
        seedThree()
        show()
        compose.onNode(hasSetTextAction()).performTextInput("zzz")
        waitForText("No matching transactions")

        compose.onNodeWithText("Clear filters").performClick()

        waitForText("Lunch")
    }

    @Test
    fun anEmptyAccountInvitesTheFirstTransactionAndAddingItSavesIt() {
        show()
        waitForText("No transactions yet")
        compose.onAllNodesWithText("Add Transaction")[0].performClick()

        compose.onNode(hasSetTextAction() and hasText("Amount")).performTextInput("12.34")
        compose.onNodeWithText("Add").performClick()

        waitForText("-$12.34")
        val saved = env.db { env.transactions.getTransactionsByAccount(checking).first() }
        assertEquals(listOf(-1_234L), saved.map { it.amount })
    }

    @Test
    fun aTransferFromTheAddDialogCreatesBothLegs() {
        val savings = env.db { env.accounts.insertAccount(TestDataFactory.createTestAccount(name = "Savings")) }
        show()
        compose.onNodeWithContentDescription("Add Transaction").performClick()
        compose.onNodeWithText("Transfer").performClick()
        compose.onNode(hasSetTextAction() and hasText("Amount")).performTextInput("75")
        compose.onNodeWithText("Transfer To").performClick()
        compose.onNodeWithText("Savings").performClick()
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { env.db { env.accounts.getAccountBalance(savings) } == 7_500L }
        assertEquals(-7_500L, env.db { env.accounts.getAccountBalance(checking) })
    }

    @Test
    fun checkingARowShowsTheBulkToolbarWithTheCount() {
        seedThree()
        show()
        waitForText("Lunch")

        selectRow(0)
        selectRow(1)

        compose.onNodeWithText("2 selected").assertExists()
    }

    @Test
    fun bulkDeleteRemovesExactlyTheSelectedRowsAfterConfirming() {
        val (opening, lunch, coffee) = seedThree()
        show()
        waitForText("Lunch")
        selectRow(0)   // newest first: coffee
        selectRow(1)   // lunch

        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Are you sure you want to delete 2 transaction(s)? This action cannot be undone.").assertExists()
        compose.onAllNodesWithText("Delete").let { it[it.fetchSemanticsNodes().size - 1].performClick() }

        waitForNoText("Lunch")
        assertNull(row(lunch))
        assertNull(row(coffee))
        assertEquals(50_000L, row(opening)!!.amount)
    }

    @Test
    fun bulkDeleteOfAReconciledRowWarnsAboutTheReconciledBalance() {
        insert(-100, 1, memo = "rec", cleared = true, reconciled = true)
        show()
        waitForText("rec")
        selectRow(0)
        compose.onNodeWithText("Delete").performClick()

        compose.onNodeWithText("This transaction is reconciled", substring = true).assertExists()
    }

    @Test
    fun bulkMarkClearedClearsTheSelectedRowsAndEndsTheSelection() {
        val (_, lunch, coffee) = seedThree()
        show()
        waitForText("Lunch")
        selectRow(1)

        compose.onNodeWithText("Clear").performClick()

        compose.waitUntil(UI_WAIT_MS) { row(lunch)!!.isCleared }
        assertFalse(row(coffee)!!.isCleared)
        waitForNoText("1 selected")
    }

    @Test
    fun bulkCategorizeSetsTheCategoryAndKeepsExistingTags() {
        val (_, lunch, coffee) = seedThree()
        val dining = env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Dining")) }
        val tag = env.db { env.tags.insertTag(TestDataFactory.createTestTag(name = "Work")) }
        env.db { env.tags.setTransactionTags(lunch, listOf(tag)) }
        show()
        waitForText("Lunch")
        selectRow(0)
        selectRow(1)

        compose.onNodeWithText("Categorize").performClick()
        compose.onNodeWithContentDescription("Select category").performClick()
        waitForText("Dining")
        compose.onNodeWithText("Dining").performClick()
        compose.onNodeWithText("Apply").performClick()

        compose.waitUntil(UI_WAIT_MS) { row(lunch)!!.categoryId == dining && row(coffee)!!.categoryId == dining }
        assertEquals(listOf(tag), env.db { env.tags.getTagsForTransaction(lunch) }.map { it.id })
    }

    @Test
    fun bulkTagAddsToTheTagsEachRowAlreadyHas() {
        val (_, lunch, _) = seedThree()
        val work = env.db { env.tags.insertTag(TestDataFactory.createTestTag(name = "Work")) }
        val tax = env.db { env.tags.insertTag(TestDataFactory.createTestTag(name = "Tax")) }
        env.db { env.tags.setTransactionTags(lunch, listOf(work)) }
        show()
        waitForText("Lunch")
        selectRow(1)

        compose.onNodeWithText("Tag").performClick()
        waitForText("Tax")
        compose.onNodeWithText("Tax").performClick()
        compose.onNodeWithText("Add Tags").performClick()

        compose.waitUntil(UI_WAIT_MS) { env.db { env.tags.getTagsForTransaction(lunch) }.size == 2 }
        assertEquals(setOf(work, tax), env.db { env.tags.getTagsForTransaction(lunch) }.map { it.id }.toSet())
    }

    @Test
    fun aFilterThatHidesASelectedRowAlsoDeselectsIt() {
        seedThree()
        show()
        waitForText("Lunch")
        selectRow(1) // lunch
        compose.onNodeWithText("1 selected").assertExists()

        compose.onNode(hasSetTextAction()).performTextInput("coffee")

        waitForNoText("1 selected")
    }

    @Test
    fun tappingTheClearedMarkOnAClearedRowUnclearsIt() {
        val id = insert(-100, 1, memo = "x", cleared = true)
        show()
        waitForText("x")

        compose.onNodeWithContentDescription("Cleared").performClick()

        compose.waitUntil(UI_WAIT_MS) { !row(id)!!.isCleared }
    }

    @Test
    fun unclearingAReconciledRowAsksFirstAndCancelKeepsItReconciled() {
        val id = insert(-100, 1, memo = "x", cleared = true, reconciled = true)
        show()
        waitForText("x")

        compose.onNodeWithContentDescription("Reconciled").performClick()
        compose.onNodeWithText("Un-reconcile Transaction?").assertExists()
        compose.onNodeWithText("Cancel").performClick()

        assertTrue(row(id)!!.isReconciled)
    }

    @Test
    fun confirmingTheUnreconcileUnclearsAndUnreconcilesTheRow() {
        val id = insert(-100, 1, memo = "x", cleared = true, reconciled = true)
        show()
        waitForText("x")

        compose.onNodeWithContentDescription("Reconciled").performClick()
        compose.onNodeWithText("Un-reconcile").performClick()

        compose.waitUntil(UI_WAIT_MS) { row(id)!!.let { !it.isReconciled && !it.isCleared } }
    }

    @Test
    fun doubleClickingARowOpensTheEditorAndSavingWritesTheChange() {
        val id = insert(-2_000, 4, payee = "Shell")
        show()
        waitForText("Shell")

        compose.onNodeWithText("Shell").performTouchInput { doubleClick() }
        waitForText("Edit Transaction")
        compose.onNode(hasSetTextAction() and hasText("Memo")).performTextInput("fuel")
        compose.onNodeWithText("Save").performClick()

        compose.waitUntil(UI_WAIT_MS) { row(id)!!.memo == "fuel" }
        assertEquals(-2_000L, row(id)!!.amount)
    }

    @Test
    fun deletingFromTheRowMenuRemovesTheRowAfterConfirming() {
        val id = insert(-2_000, 4, payee = "Shell")
        show()
        waitForText("Shell")

        compose.onNodeWithText("Shell").performMouseInput { rightClick() }
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete Transaction").assertExists()
        compose.onAllNodesWithText("Delete").let { it[it.fetchSemanticsNodes().size - 1].performClick() }

        compose.waitUntil(UI_WAIT_MS) { row(id) == null }
    }

    @Test
    fun theFilterSheetAppliesAClearedFilterToTheList() {
        insert(-100, 1, memo = "done", cleared = true)
        insert(-200, 2, memo = "pending", cleared = false)
        show()
        waitForText("pending")

        compose.onNodeWithContentDescription("Filter").performClick()
        compose.onNodeWithText("Cleared").performClick()
        compose.onNodeWithText("Apply").performClick()

        waitForText("1 of 2 transactions")
        assertEquals(0, count("done"))
        compose.onNodeWithText("pending").assertExists()
    }

    @Test
    fun theMenuStartsReconcilingThisAccountAndBackLeaves() {
        show()
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNodeWithText("Reconcile").performClick()
        compose.onNodeWithContentDescription("Back").performClick()

        assertEquals(listOf(checking to "Checking"), reconciles)
        assertEquals(1, backs)
    }

    @Test
    fun aSplitRowSaysSplitInsteadOfACategoryAndShowsItsCheckNumber() {
        val id = insert(-1_000, 1, payee = "Target", checkNumber = "1001")
        env.db {
            env.tags.setSplitsForTransaction(id, listOf(
                SplitItem(transactionId = id, categoryId = null, amount = -600),
                SplitItem(transactionId = id, categoryId = null, amount = -400)
            ))
            env.transactions.notifyTransactionsChanged()
        }
        show()
        waitForText("Target")

        compose.onNodeWithText("Split").assertExists()
        compose.onNodeWithText("#1001").assertExists()
    }

    @Test
    fun largeAmountsUseThousandsSeparatorsLikeTheRestOfTheApp() {
        insert(-123_456, 1, memo = "TV")
        show()
        waitForText("TV")

        compose.onAllNodesWithText("-$1,234.56")[0].assertExists()
    }

    // TODO 5.1: a paperclip marks rows that have attachments, and appears as soon as one is added.
    @Test
    fun rowsWithAttachmentsShowAPaperclip() {
        val withReceipt = insert(-2_550, 2, memo = "Lunch")
        insert(-1_000, 3, memo = "Coffee")
        env.db { kotlinx.coroutines.runBlocking { env.attachments.addAttachment(withReceipt, "r.jpg", ByteArray(8) { 1 }) } }
        show()
        waitForText("Coffee")

        val clips = { compose.onAllNodesWithContentDescription("Has attachments", useUnmergedTree = true).fetchSemanticsNodes().size }
        assertEquals(1, clips())

        val other = env.db { env.transactions.getTransactionsWithDetailsByAccount(checking).first().first { it.transaction.memo == "Coffee" }.transaction.id }
        env.db { kotlinx.coroutines.runBlocking { env.attachments.addAttachment(other, "c.jpg", ByteArray(8) { 1 }) } }
        compose.waitUntil(UI_WAIT_MS) { clips() == 2 }
    }

    private fun reconciledTransferOut(): Long = env.db {
        val savings = env.accounts.insertAccount(TestDataFactory.createTestAccount(name = "Savings"))
        val (out, inn) = env.transactions.createTransfer(checking, savings, 5_000, testDate(2024, 3, 4), "to savings", "Checking", "Savings")
        env.transactions.markTransactionReconciled(inn, true)
        out
    }

    @Test
    fun deletingATransferWarnsWhenItsOtherSideIsReconciled() {
        reconciledTransferOut()
        show()
        waitForText("to savings", substring = true)
        compose.onNodeWithText("to savings", substring = true).performMouseInput { rightClick() }
        compose.onNodeWithText("Delete").performClick()
        waitForText("The other side of this transfer is reconciled", substring = true)
        compose.onNodeWithText("Cancel").performClick()

        selectRow(0)
        compose.onNodeWithText("Delete").performClick()
        waitForText("The other side of this transfer is reconciled", substring = true)
    }

    @Test
    fun bulkCategorizeLeavesSplitRowsAloneAndSaysSo() {
        val (_, lunch, coffee) = seedThree()
        val dining = env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Dining")) }
        env.db {
            env.tags.setSplitsForTransaction(lunch, listOf(
                SplitItem(transactionId = lunch, categoryId = null, amount = -2_000),
                SplitItem(transactionId = lunch, categoryId = null, amount = -550)
            ))
        }
        show()
        waitForText("Lunch")
        selectRow(0)
        selectRow(1)
        compose.onNodeWithText("Categorize").performClick()
        compose.onNodeWithText("1 split transaction is left as it is", substring = true).assertExists()
        compose.onNodeWithContentDescription("Select category").performClick()
        waitForText("Dining")
        compose.onNodeWithText("Dining").performClick()
        compose.onNodeWithText("Apply").performClick()

        compose.waitUntil(UI_WAIT_MS) { row(coffee)!!.categoryId == dining }
        compose.waitForIdle()
        assertNull(row(lunch)!!.categoryId)
    }

    @Test
    fun backspaceAsksToDeleteTheSelectedRowsButNotWhileTypingInTheSearch() {
        seedThree()
        show()
        waitForText("Lunch")
        compose.onNode(hasSetTextAction()).performTextInput("l")
        waitForText("1 of 3 transactions")
        selectRow(0)
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Backspace); pressKey(Key.Backspace); pressKey(Key.Delete) }
        compose.waitForIdle()
        compose.onNodeWithText("Delete Transactions").assertDoesNotExist()

        waitForText("Coffee machine")
        compose.onNodeWithText("Categorize").requestFocus()
        compose.onNodeWithText("Categorize").performKeyInput { pressKey(Key.Backspace) }
        waitForText("Delete Transactions")
    }

    @Test
    fun keyboardShortcutsWorkAsSoonAsTheRegisterOpens() {
        seedThree()
        show()
        waitForText("Coffee machine")
        compose.onRoot().performKeyInput { pressKey(Key.Escape) }
        compose.waitForIdle()
        assertEquals(1, backs)
    }
}
