package com.financeapp.ui.transactions

import androidx.compose.ui.test.performScrollTo
import com.financeapp.ui.UI_WAIT_MS
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.TransactionWithDetails
import com.financeapp.test.TestDataFactory
import com.financeapp.test.testDate
import com.financeapp.ui.UiTestEnv
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate
import org.junit.Rule
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditTransactionDialogUiTest {

    @get:Rule
    val compose = createComposeRule()
    private val env = UiTestEnv()

    @AfterTest
    fun tearDown() = env.close()

    private data class Saved(
        val categoryId: Long?, val memo: String?, val date: LocalDate, val cleared: Boolean,
        val tagIds: List<Long>, val splits: List<SplitItem>?, val amount: Long = 0
    )

    private val saved = mutableListOf<Saved>()
    private var deleted = 0
    private var dismissed = 0

    private val account = env.db { env.accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking")) }
    private val groceries = env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries")) }
    private val salary = env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Salary", type = CategoryType.INCOME)) }

    private fun insert(
        amount: Long = -1_234,
        categoryId: Long? = groceries,
        cleared: Boolean = false,
        reconciled: Boolean = false,
        importedName: String? = null,
        type: String? = null
    ): TransactionWithDetails = env.db {
        val payee = env.payees.insertPayee(TestDataFactory.createTestPayee(name = "Trader Joe's"))
        val id = env.transactions.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = account, amount = amount, payeeId = payee, categoryId = categoryId,
                memo = "weekly", isCleared = cleared, isReconciled = reconciled,
                importedName = importedName, date = testDate(2024, 7, 4), transactionType = type
            )
        )
        env.transactions.getTransactionsWithDetailsByAccount(account).first().single { it.transaction.id == id }
    }

    private fun show(txn: TransactionWithDetails, initialTagIds: List<Long> = emptyList()) {
        compose.setContent {
            MaterialTheme {
                EditTransactionDialog(
                    transaction = txn,
                    onDismiss = { dismissed++ },
                    onSave = { categoryId, memo, date, cleared, tagIds, splits, amount ->
                        saved += Saved(categoryId, memo, date, cleared, tagIds, splits, amount)
                    },
                    onDelete = { deleted++ },
                    initialTagIds = initialTagIds
                )
            }
        }
        // The split switch only appears once existing splits have loaded.
        waitForText("Split across categories")
    }

    private fun waitForText(text: String, substring: Boolean = false) = compose.waitUntil(UI_WAIT_MS) {
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }
    // Split lines have their own "Memo" fields above it; the transaction's memo is the last one.
    private fun memoField() = compose.onAllNodes(hasSetTextAction() and hasText("Memo")).let {
        it[it.fetchSemanticsNodes().size - 1]
    }
    private fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
    private fun save() = compose.onNodeWithText("Save")
    // The transaction's own amount field comes first; split lines have their own "Amount" fields below it.
    private fun amountField() = compose.onAllNodes(hasSetTextAction() and hasText("Amount"))[0]
    private fun splitAmount(line: Int) = compose.onAllNodes(hasSetTextAction() and hasText("Amount"))[line + 1]
    private fun setAmount(text: String) {
        amountField().performTextClearance()
        amountField().performTextInput(text)
    }

    /** Checking -> Savings transfer of $500 shown from the checking side; [savingsReconciled] reconciles the other side. */
    private fun transferFromChecking(savingsReconciled: Boolean = false): TransactionWithDetails = env.db {
        val savings = env.accounts.insertAccount(TestDataFactory.createTestAccount(name = "Savings"))
        val (out, inn) = env.transactions.createTransfer(account, savings, 50_000, testDate(2024, 7, 4), null, "Checking", "Savings")
        if (savingsReconciled) env.transactions.markTransactionReconciled(inn, true)
        env.transactions.getTransactionsWithDetailsByAccount(account).first().single { it.transaction.id == out }
    }

    @Test
    fun showsThePayeeTheUnsignedAmountAndTheImportedName() {
        show(insert(amount = -1_234, importedName = "TRADER JOES #123"))

        compose.onNodeWithText("Trader Joe's").assertExists()
        amountField().assert(hasText("12.34"))
        compose.onNodeWithText("Imported as: TRADER JOES #123").assertExists()
    }

    @Test
    fun savingWithoutChangesKeepsEverythingAndLeavesSplitsUntouched() {
        show(insert())
        waitForText("Groceries")
        save().performClick()

        assertEquals(Saved(groceries, "weekly", testDate(2024, 7, 4), false, emptyList(), null, -1_234), saved.single())
    }

    @Test
    fun aClearedMemoIsSavedAsNoMemo() {
        show(insert())
        memoField().performTextClearance()
        save().performClick()

        assertNull(saved.single().memo)
    }

    @Test
    fun anEditedMemoAndTheClearedFlagAreSaved() {
        show(insert(cleared = false))
        memoField().performTextClearance()
        memoField().performTextInput("monthly")
        compose.onNode(isToggleable()).performClick()
        save().performClick()

        assertEquals("monthly", saved.single().memo)
        assertTrue(saved.single().cleared)
    }

    @Test
    fun anExpenseOffersExpenseCategoriesFirstAndSavesTheNewChoice() {
        val dining = env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Dining")) }
        show(insert())
        waitForText("Groceries")
        compose.onNodeWithText("Groceries").performClick()
        assertTrue(top("Dining") < top("Income categories"))
        assertTrue(top("Income categories") < top("Salary"))
        compose.onNodeWithText("Dining").performClick()
        save().performClick()

        assertEquals(dining, saved.single().categoryId)
    }

    @Test
    fun aDepositOffersIncomeCategoriesFirst() {
        show(insert(amount = 500_000, categoryId = null))
        compose.onNodeWithText("Category").performClick()

        assertTrue(top("Salary") < top("Expense categories"))
        assertTrue(top("Expense categories") < top("Groceries"))
    }

    @Test
    fun aCategoryDeletedWhileTheDialogIsOpenIsNotSaved() {
        show(insert())
        waitForText("Groceries")

        env.db { env.categories.deleteCategory(groceries) }
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Groceries").fetchSemanticsNodes().isEmpty() }
        save().performClick()

        assertNull(saved.single().categoryId)
    }

    @Test
    fun existingSplitsLoadIntoTheEditorAndSaveBackUnchanged() {
        val txn = insert(amount = -1_234)
        env.db {
            env.tags.setSplitsForTransaction(txn.transaction.id, listOf(
                SplitItem(transactionId = txn.transaction.id, categoryId = groceries, amount = -800),
                SplitItem(transactionId = txn.transaction.id, categoryId = null, amount = -434)
            ))
        }
        show(txn)
        waitForText("Fully assigned")
        compose.onNodeWithText("8.00").assertExists()
        compose.onNodeWithText("4.34").assertExists()
        save().performClick()

        val splits = saved.single().splits!!
        assertEquals(listOf(-800L, -434L), splits.map { it.amount })
        assertEquals(listOf(groceries, null), splits.map { it.categoryId })
        assertTrue(splits.all { it.transactionId == txn.transaction.id })
    }

    @Test
    fun turningOffAnExistingSplitSavesAnEmptyListToRemoveIt() {
        val txn = insert(amount = -1_000)
        env.db {
            env.tags.setSplitsForTransaction(txn.transaction.id, listOf(
                SplitItem(transactionId = txn.transaction.id, categoryId = null, amount = -500),
                SplitItem(transactionId = txn.transaction.id, categoryId = null, amount = -500)
            ))
        }
        show(txn)
        waitForText("Fully assigned")
        compose.onNodeWithText("Split across categories").performClick()
        compose.onNodeWithText("Remove split").performClick()
        save().performClick()

        assertEquals(emptyList(), saved.single().splits)
    }

    @Test
    fun turningOffAnExistingSplitAsksFirstAndKeepingItLeavesTheSplitInPlace() {
        val txn = insert(amount = -1_000)
        env.db {
            env.tags.setSplitsForTransaction(txn.transaction.id, listOf(
                SplitItem(transactionId = txn.transaction.id, categoryId = null, amount = -500),
                SplitItem(transactionId = txn.transaction.id, categoryId = null, amount = -500)
            ))
        }
        show(txn)
        waitForText("Fully assigned")
        compose.onNodeWithText("Split across categories").performClick()
        compose.onNodeWithText("Remove the split?").assertExists()
        compose.onNodeWithText("Keep split").performClick()
        save().performClick()

        assertEquals(listOf(-500L, -500L), saved.single().splits!!.map { it.amount })
    }

    @Test
    fun anUnbalancedNewSplitDisablesSave() {
        show(insert(amount = -1_000))
        compose.onNodeWithText("Split across categories").performClick()
        splitAmount(0).performTextInput("3")
        splitAmount(1).performTextInput("4")

        compose.onNodeWithText("$3.00 left to assign").assertExists()
        save().assertIsNotEnabled()
        splitAmount(1).performTextInput("0") // 3 + 40 = $43.00
        compose.onNodeWithText("$33.00 over the transaction amount").assertExists()
        save().assertIsNotEnabled()
    }

    @Test
    fun aNewSplitStartsFromTheCurrentCategoryAndSavesSignedLines() {
        show(insert(amount = -1_000))
        waitForText("Groceries")
        compose.onNodeWithText("Split across categories").performClick()
        splitAmount(0).performTextInput("7.5")
        splitAmount(1).performTextInput("2.5")
        save().assertIsEnabled().performClick()

        val splits = saved.single().splits!!
        assertEquals(listOf(-750L, -250L), splits.map { it.amount })
        assertEquals(listOf(groceries, null), splits.map { it.categoryId })
    }

    @Test
    fun initialTagsArePreselectedAndCanBeToggled() {
        val tax = env.db { env.tags.insertTag(TestDataFactory.createTestTag(name = "Tax")) }
        val work = env.db { env.tags.insertTag(TestDataFactory.createTestTag(name = "Work")) }
        show(insert(), initialTagIds = listOf(tax))
        waitForText("Work")
        compose.onNodeWithText("Tax").performClick()
        compose.onNodeWithText("Work").performClick()
        save().performClick()

        assertEquals(listOf(work), saved.single().tagIds)
    }

    @Test
    fun deleteAsksForConfirmationAndThenDeletes() {
        show(insert())
        compose.onAllNodesWithText("Delete Transaction")[0].performClick()
        compose.onNodeWithText("Are you sure you want to delete this transaction? This action cannot be undone.").assertExists()
        assertEquals(0, deleted)

        compose.onNodeWithText("Delete").performClick()

        assertEquals(1, deleted)
    }

    @Test
    fun cancellingTheDeleteConfirmationKeepsTheTransaction() {
        show(insert())
        compose.onAllNodesWithText("Delete Transaction")[0].performClick()
        compose.onAllNodesWithText("Cancel").let { it[it.fetchSemanticsNodes().size - 1].performClick() }

        assertEquals(0, deleted)
        assertTrue(compose.onAllNodesWithText("Are you sure", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun deletingAReconciledTransactionWarnsAboutTheReconciledBalance() {
        show(insert(cleared = true, reconciled = true))
        compose.onAllNodesWithText("Delete Transaction")[0].performClick()

        compose.onNodeWithText("This transaction is reconciled. Deleting it will change your reconciled balance.", substring = true)
            .assertExists()
    }

    @Test
    fun cancelDismissesWithoutSaving() {
        show(insert())
        compose.onAllNodesWithText("Cancel")[0].performClick()

        assertEquals(1, dismissed)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun aMemoEditCanBeSavedOnATransactionWithMixedSignSplits() {
        // Paycheck +$1,600 = +$2,000 salary and -$400 tax withheld, as imported from QIF.
        val txn = insert(amount = 160_000, categoryId = null)
        env.db {
            env.tags.setSplitsForTransaction(txn.transaction.id, listOf(
                SplitItem(transactionId = txn.transaction.id, categoryId = salary, amount = 200_000),
                SplitItem(transactionId = txn.transaction.id, categoryId = null, amount = -40_000)
            ))
        }
        show(txn)
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("2000.00").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("-400.00").assertExists()
        memoField().performTextClearance()
        memoField().performTextInput("bonus")

        save().assertIsEnabled().performClick()

        assertEquals("bonus", saved.single().memo)
        assertEquals(listOf(200_000L, -40_000L), saved.single().splits!!.map { it.amount })
        assertEquals(listOf(salary, null), saved.single().splits!!.map { it.categoryId })
    }

    @Test
    fun uncheckingClearedOnAReconciledTransactionAsksToConfirmTheUnreconcile() {
        show(insert(cleared = true, reconciled = true))
        compose.onNode(isToggleable()).performClick()

        assertTrue(compose.onAllNodesWithText("un-reconcile", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun keepingAReconciledTransactionReconciledLeavesItClearedOnSave() {
        show(insert(cleared = true, reconciled = true))
        compose.onNode(isToggleable()).performClick()
        compose.onNodeWithText("Keep reconciled").performClick()

        save().performClick()

        assertTrue(saved.single().cleared)
    }

    @Test
    fun confirmingTheUnreconcileSavesItUncleared() {
        show(insert(cleared = true, reconciled = true))
        compose.onNode(isToggleable()).performClick()
        compose.onNodeWithText("Un-reconcile").performClick()

        save().performClick()

        assertEquals(false, saved.single().cleared)
    }

    @Test
    fun uncheckingClearedOnAnUnreconciledTransactionDoesNotAsk() {
        show(insert(cleared = true, reconciled = false))
        compose.onNode(isToggleable()).performClick()

        compose.onNodeWithText("Un-reconcile Transaction?").assertDoesNotExist()
        save().performClick()
        assertEquals(false, saved.single().cleared)
    }

    // ---- amount edits (TODO 0.44c) ----

    @Test
    fun aNewAmountOnAnExpenseIsSavedAsAnExpense() {
        show(insert(amount = -1_234))
        setAmount("20.5")
        save().performClick()

        assertEquals(-2_050L, saved.single().amount)
    }

    @Test
    fun aNewAmountOnADepositStaysADeposit() {
        show(insert(amount = 500_000, categoryId = null))
        setAmount("5100")
        save().performClick()

        assertEquals(510_000L, saved.single().amount)
    }

    @Test
    fun aBlankOrZeroAmountCantBeSaved() {
        show(insert())
        amountField().performTextClearance()
        save().assertIsNotEnabled()
        amountField().performTextInput("0")
        save().assertIsNotEnabled()
        amountField().performTextInput(".01")
        save().assertIsEnabled()
    }

    @Test
    fun lettersAreNotAcceptedInTheAmount() {
        show(insert(amount = -1_234))
        amountField().performTextInput("x")

        amountField().assert(hasText("12.34"))
    }

    @Test
    fun changingAReconciledAmountWarnsAndSavesOnConfirm() {
        show(insert(cleared = true, reconciled = true))
        setAmount("15")
        save().performClick()

        assertTrue(saved.isEmpty())
        compose.onNodeWithText("Change a reconciled amount?").assertExists()
        compose.onNodeWithText("Change amount").performClick()

        assertEquals(-1_500L, saved.single().amount)
        assertTrue(saved.single().cleared)
    }

    @Test
    fun backingOutOfTheReconciledWarningSavesNothing() {
        show(insert(cleared = true, reconciled = true))
        setAmount("15")
        save().performClick()
        compose.onNodeWithText("Keep editing").performClick()

        assertTrue(saved.isEmpty())
        compose.onNodeWithText("Change a reconciled amount?").assertDoesNotExist()
    }

    @Test
    fun aReconciledTransactionSavedWithItsAmountUnchangedDoesNotWarn() {
        show(insert(cleared = true, reconciled = true))
        save().performClick()

        compose.onNodeWithText("Change a reconciled amount?").assertDoesNotExist()
        assertEquals(-1_234L, saved.single().amount)
    }

    @Test
    fun aTransferSaysItsOtherSideFollows() {
        show(transferFromChecking())
        waitForText("The other side of this transfer, in Savings, changes to match.")
        setAmount("600")
        save().performClick()

        compose.onNodeWithText("Change a reconciled amount?").assertDoesNotExist()
        assertEquals(-60_000L, saved.single().amount)
    }

    @Test
    fun aTransferWhoseOtherSideIsReconciledWarnsOnceAboutThatSide() {
        show(transferFromChecking(savingsReconciled = true))
        waitForText("The other side of this transfer, in Savings, changes to match.")
        setAmount("600")
        save().performClick()

        compose.onNodeWithText("Change a reconciled amount?").assertExists()
        compose.onNodeWithText("the other side of this transfer (in Savings) is reconciled", substring = true, ignoreCase = true).assertExists()
        compose.onNodeWithText("Change amount").performClick()
        assertEquals(-60_000L, saved.single().amount)
    }

    @Test
    fun changingASplitTotalShowsTheDifferenceAsUnassignedUntilTheLinesAddUp() {
        val txn = insert(amount = -1_000)
        env.db {
            env.tags.setSplitsForTransaction(txn.transaction.id, listOf(
                SplitItem(transactionId = txn.transaction.id, categoryId = groceries, amount = -600),
                SplitItem(transactionId = txn.transaction.id, categoryId = null, amount = -400)
            ))
        }
        show(txn)
        waitForText("Fully assigned")
        setAmount("15")

        compose.onNodeWithText("$5.00 left to assign").assertExists()
        save().assertIsNotEnabled()
        splitAmount(1).performTextClearance()
        splitAmount(1).performTextInput("9")
        save().assertIsEnabled().performClick()

        assertEquals(-1_500L, saved.single().amount)
        assertEquals(listOf(-600L, -900L), saved.single().splits!!.map { it.amount })
    }

    @Test
    fun theCashSideOfATradeShowsItsAmountLockedWithTheReason() {
        show(insert(amount = -2_000, type = "BUY"))
        waitForText("investment trade", substring = true)

        compose.onNodeWithText("$20.00").assertExists()
        assertTrue(compose.onAllNodes(hasSetTextAction() and hasText("Amount")).fetchSemanticsNodes().isEmpty())
        save().performClick()
        assertEquals(-2_000L, saved.single().amount)
    }

    @Test
    fun aRefundCanBeMovedToAnExpenseCategory() {
        show(insert(amount = 1_234, categoryId = null))
        compose.onNodeWithText("Category").performClick()
        waitForText("Groceries")
        compose.onNodeWithText("Groceries").performClick()
        save().performClick()

        assertEquals(groceries, saved.single().categoryId)
    }

    @Test
    fun deletingATransferWhoseOtherSideIsReconciledWarnsAboutIt() {
        show(transferFromChecking(savingsReconciled = true))
        compose.onNodeWithText("Delete Transaction").performScrollTo().performClick()

        waitForText("The other side of this transfer is reconciled", substring = true)
        compose.onNodeWithText("Delete").performClick()
        assertEquals(1, deleted)
    }
}
