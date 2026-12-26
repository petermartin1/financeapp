package com.financeapp.ui.transactions

import androidx.compose.ui.test.performTextReplacement
import com.financeapp.ui.UI_WAIT_MS
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.financeapp.domain.model.Account
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.SplitItem
import com.financeapp.test.TestDataFactory
import com.financeapp.ui.UiTestEnv
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.junit.Rule
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

class AddTransactionDialogUiTest {

    @get:Rule
    val compose = createComposeRule()
    private val env = UiTestEnv()

    @AfterTest
    fun tearDown() = env.close()

    private data class Confirmed(
        val amount: Long, val payee: String?, val categoryId: Long?, val memo: String?,
        val date: LocalDate, val cleared: Boolean, val tagIds: List<Long>, val splits: List<SplitItem>
    )
    private data class Transfer(val amount: Long, val toAccountId: Long, val memo: String?, val date: LocalDate)

    private val confirmed = mutableListOf<Confirmed>()
    private val transfers = mutableListOf<Transfer>()
    private var dismissed = 0

    private val checking = TestDataFactory.createTestAccount(id = 1, name = "Checking")
    private val savings = TestDataFactory.createTestAccount(id = 2, name = "Savings")

    private fun show(accounts: List<Account> = emptyList(), currentAccountId: Long = 1, prefill: TransactionPrefill? = null) {
        compose.setContent {
            MaterialTheme {
                AddTransactionDialog(
                    onDismiss = { dismissed++ },
                    onConfirm = { amount, payee, categoryId, memo, date, cleared, tagIds, splits ->
                        confirmed += Confirmed(amount, payee, categoryId, memo, date, cleared, tagIds, splits)
                    },
                    currentAccountId = currentAccountId,
                    accounts = accounts,
                    onTransfer = { amount, to, memo, date -> transfers += Transfer(amount, to, memo, date) },
                    prefill = prefill
                )
            }
        }
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))
    private fun add() = compose.onNodeWithText("Add")
    private fun waitForText(text: String) = compose.waitUntil(UI_WAIT_MS) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun today() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

    @Test
    fun aPrefillWithAPositiveAmountStartsAsIncomeWithItsMemo() {
        show(prefill = TransactionPrefill(amount = 2_500, memo = "Refund"))
        add().performClick()

        val c = confirmed.single()
        assertEquals(2_500L, c.amount)
        assertEquals("Refund", c.memo)
    }

    @Test
    fun addIsDisabledUntilAPositiveAmountIsTyped() {
        show()
        add().assertIsNotEnabled()

        field("Amount").performTextInput("0")
        add().assertIsNotEnabled()

        field("Amount").performTextInput(".01")
        add().assertIsEnabled()
    }

    @Test
    fun anExpenseIsConfirmedAsNegativeCentsWithEmptyOptionalFields() {
        show()
        field("Amount").performTextInput("12.34")
        add().performClick()

        val c = confirmed.single()
        assertEquals(-1_234L, c.amount)
        assertNull(c.payee)
        assertNull(c.categoryId)
        assertNull(c.memo)
        assertFalse(c.cleared)
        assertTrue(c.tagIds.isEmpty())
        assertTrue(c.splits.isEmpty())
        assertEquals(today(), c.date)
    }

    @Test
    fun incomeIsConfirmedAsPositiveCents() {
        show()
        compose.onNodeWithText("Income").performClick()
        field("Amount").performTextInput("2500")
        add().performClick()

        assertEquals(250_000L, confirmed.single().amount)
    }

    @Test
    fun aThirdDecimalDigitIsRejectedAndTheAmountKeepsTwo() {
        show()
        field("Amount").performTextInput("12.34")
        field("Amount").performTextInput("5")
        add().performClick()

        assertEquals(-1_234L, confirmed.single().amount)
    }

    @Test
    fun lettersAndSignsAreRejectedInTheAmount() {
        show()
        field("Amount").performTextInput("-5")
        field("Amount").performTextInput("abc")
        add().assertIsNotEnabled()
    }

    @Test
    fun aLargeAmountIsConfirmedToTheExactCent() {
        show()
        field("Amount").performTextInput("1234567.89")
        add().performClick()

        assertEquals(-123_456_789L, confirmed.single().amount)
    }

    @Test
    fun theChosenCategoryIdIsConfirmed() {
        val groceries = env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries")) }
        show()
        waitForText("Category")
        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Groceries").performClick()
        field("Amount").performTextInput("5")
        add().performClick()

        assertEquals(groceries, confirmed.single().categoryId)
    }

    @Test
    fun switchingToIncomeDropsTheExpenseCategoryAndOffersIncomeCategoriesFirst() {
        env.db {
            env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries"))
            env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Salary", type = CategoryType.INCOME))
        }
        show()
        waitForText("Category")
        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Groceries").performClick()

        compose.onNodeWithText("Income").performClick()
        compose.onNodeWithText("Category").performClick()
        fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
        assertTrue(top("Salary") < top("Expense categories"))
        assertTrue(top("Expense categories") < top("Groceries"))
        compose.onNodeWithText("Income").performClick() // close menu by re-selecting chip area
        field("Amount").performTextInput("1")
        add().performClick()

        assertNull(confirmed.single().categoryId)
    }

    @Test
    fun payeeMemoAndClearedArePassedThrough() {
        show()
        field("Amount").performTextInput("3")
        field("Payee").performTextInput("Costco")
        field("Memo (optional)").performTextInput("bulk run")
        compose.onNode(isToggleable()).performClick()
        add().performClick()

        val c = confirmed.single()
        assertEquals("Costco", c.payee)
        assertEquals("bulk run", c.memo)
        assertTrue(c.cleared)
    }

    @Test
    fun aPayeeSuggestionFillsInTheFullPayeeName() {
        env.db { env.payees.insertPayee(TestDataFactory.createTestPayee(name = "Costco Wholesale")) }
        show()
        field("Payee").performTextInput("cost")
        waitForText("Costco Wholesale")
        compose.onNodeWithText("Costco Wholesale").performClick()
        field("Amount").performTextInput("1")
        add().performClick()

        assertEquals("Costco Wholesale", confirmed.single().payee)
    }

    @Test
    fun selectedTagsAreConfirmed() {
        val tax = env.db { env.tags.insertTag(TestDataFactory.createTestTag(name = "Tax")) }
        env.db { env.tags.insertTag(TestDataFactory.createTestTag(name = "Work")) }
        show()
        waitForText("Tax")
        compose.onNodeWithText("Tax").performClick()
        field("Amount").performTextInput("1")
        add().performClick()

        assertEquals(listOf(tax), confirmed.single().tagIds)
    }

    @Test
    fun aBalancedSplitIsConfirmedAsSignedLinesWithNoParentCategory() {
        show()
        field("Amount").performTextInput("100")
        compose.onNodeWithText("Split across categories").performClick()
        val amounts = compose.onAllNodesWithText("Amount")
        amounts[1].performTextInput("60")
        amounts[2].performTextInput("40")
        compose.onNodeWithText("Fully assigned").assertExists()
        add().performClick()

        val c = confirmed.single()
        assertNull(c.categoryId)
        assertEquals(listOf(-6_000L, -4_000L), c.splits.map { it.amount })
    }

    @Test
    fun anUnbalancedSplitShowsWhatIsLeftAndDisablesAdd() {
        show()
        field("Amount").performTextInput("100")
        compose.onNodeWithText("Split across categories").performClick()
        val amounts = compose.onAllNodesWithText("Amount")
        amounts[1].performTextInput("60")
        amounts[2].performTextInput("30")

        compose.onNodeWithText("$10.00 left to assign").assertExists()
        add().assertIsNotEnabled()
    }

    @Test
    fun turningTheSplitOffAgainConfirmsAPlainTransaction() {
        show()
        field("Amount").performTextInput("100")
        compose.onNodeWithText("Split across categories").performClick()
        compose.onAllNodesWithText("Amount")[1].performTextInput("1")
        compose.onNodeWithText("Split across categories").performClick()
        add().assertIsEnabled().performClick()

        assertTrue(confirmed.single().splits.isEmpty())
    }

    @Test
    fun transferIsNotOfferedWithoutAnotherAccount() {
        show(accounts = listOf(checking), currentAccountId = 1)

        assertTrue(compose.onAllNodesWithText("Transfer").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aTransferGoesToTheChosenAccountAsPositiveCentsAndNeverListsTheCurrentAccount() {
        show(accounts = listOf(checking, savings), currentAccountId = 1)
        compose.onNodeWithText("Transfer").performClick()
        field("Amount").performTextInput("250")
        add().assertIsNotEnabled()

        compose.onNodeWithText("Transfer To").performClick()
        assertTrue(compose.onAllNodesWithText("Checking").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Savings").performClick()
        field("Memo (optional)").performTextInput("rainy day")
        add().assertIsEnabled().performClick()

        assertTrue(confirmed.isEmpty())
        assertEquals(Transfer(25_000, 2, "rainy day", today()), transfers.single())
    }

    @Test
    fun cancelDismissesWithoutConfirming() {
        show()
        field("Amount").performTextInput("5")
        compose.onNodeWithText("Cancel").performClick()

        assertEquals(1, dismissed)
        assertTrue(confirmed.isEmpty())
    }

    @Test
    fun theDateFieldShowsTodayAsMonthDayYear() {
        show()
        val t = today()
        compose.onNodeWithText("${t.month.ordinal + 1}/${t.day}/${t.year}").assertExists()
    }

    @Test
    fun aRefundCanBePutInItsExpenseCategory() {
        val groceries = env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries")) }
        show()
        waitForText("Category")
        compose.onNodeWithText("Income").performClick()
        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Groceries").performClick()
        field("Amount").performTextInput("5")
        add().performClick()

        assertEquals(500L to groceries, confirmed.single().let { it.amount to it.categoryId })
    }

    @Test
    fun aPaymentAndItsSplitLinesCanUseATransferCategory() {
        val payment = env.db {
            env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Card Payment", type = CategoryType.TRANSFER))
        }
        show()
        waitForText("Category")
        compose.onNodeWithText("Category").performClick()
        compose.onNodeWithText("Card Payment").performClick()
        field("Amount").performTextInput("5")
        compose.onNodeWithText("Split across categories").performClick()
        val amounts = compose.onAllNodesWithText("Amount")
        amounts[1].performTextInput("2")
        amounts[2].performTextInput("3")
        compose.onNodeWithText("Card Payment").assertExists() // the first line starts from the chosen category
        add().performClick()

        assertEquals(listOf(payment, null), confirmed.single().splits.map { it.categoryId })
    }

    @Test
    fun aTemplatesCategoryIsKeptWhateverItsType() {
        val groceries = env.db { env.categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries")) }
        show(prefill = TransactionPrefill(amount = 2_500, categoryId = groceries))
        waitForText("Groceries")
        add().performClick()

        assertEquals(2_500L to groceries, confirmed.single().let { it.amount to it.categoryId })
    }

    @Test
    fun payeeSuggestionsComeBackAfterAMistypedLetter() {
        env.db { env.payees.insertPayee(TestDataFactory.createTestPayee(name = "Costco Wholesale")) }
        show()
        field("Payee").performTextInput("cox")
        compose.waitForIdle()
        field("Payee").performTextReplacement("cos")

        waitForText("Costco Wholesale")
    }
}
