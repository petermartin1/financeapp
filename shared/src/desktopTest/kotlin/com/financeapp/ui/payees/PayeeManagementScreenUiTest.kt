package com.financeapp.ui.payees

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.financeapp.ui.UI_WAIT_MS
import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.financeapp.data.repository.*
import com.financeapp.domain.matching.PayeeMatcher
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.SplitItem
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PayeeManagementScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private lateinit var vm: PayeeManagementViewModel
    private var accountId = 0L

    private fun waitForText(text: String, substring: Boolean = false) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        payees = PayeeRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        tags = TagRepositoryImpl(database, dispatcher)
        accountId = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = "Everyday")) }
        vm = PayeeManagementViewModel(payees, categories, transactions, tags, PayeeMatchingRepositoryImpl(database, PayeeMatcher(), dispatcher))
    }

    @After
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun show(narrow: Boolean = false, onBack: () -> Unit = {}) = compose.setContent {
        MaterialTheme {
            if (narrow) Box(Modifier.width(600.dp)) { PayeeManagementScreen(viewModel = vm, onBack = onBack) }
            else PayeeManagementScreen(viewModel = vm, onBack = onBack)
        }
    }

    private fun payee(name: String, defaultCategoryId: Long? = null) =
        runBlocking { payees.insertPayee(Payee(name = name, defaultCategoryId = defaultCategoryId)) }

    private fun txn(payeeId: Long, cents: Long, memo: String? = null, categoryId: Long? = null, date: LocalDate = LocalDate(2024, 3, 5)) =
        runBlocking {
            transactions.insertTransaction(
                TestDataFactory.createTestTransaction(accountId = accountId, payeeId = payeeId, amount = cents, memo = memo, categoryId = categoryId, date = date)
            )
        }

    private fun allPayees() = runBlocking { payees.getAllPayees().first() }

    private fun menu(item: String, index: Int = 0) {
        compose.onAllNodesWithContentDescription("More options")[index].performClick()
        compose.onNodeWithText(item).performClick()
    }

    @Test
    fun `no payees shows the empty message`() {
        show()

        waitForText("No payees yet")
    }

    @Test
    fun `each payee shows its transaction count and auto-category`() {
        val food = runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries")) }
        val grocer = payee("Grocer", defaultCategoryId = food)
        txn(grocer, -1_000)
        txn(grocer, -2_000)
        payee("Plumber")
        show()

        waitForText("Grocer")
        compose.onNodeWithText("2 transactions").assertExists()
        compose.onNodeWithText("0 transactions").assertExists()
        compose.onNodeWithText("Auto-category: Groceries").assertExists()
        compose.onAllNodesWithText("Auto-category:", substring = true).assertCountEquals(1)
    }

    @Test
    fun `search filters case-insensitively and says when nothing matches`() {
        payee("Whole Foods")
        payee("Shell")
        show()
        waitForText("Shell")

        compose.onNodeWithText("Search payees...").performTextInput("FOOD")
        compose.onNodeWithText("Whole Foods").assertExists()
        compose.onNodeWithText("Shell").assertDoesNotExist()

        compose.onNode(hasSetTextAction()).performTextReplacement("zzz")
        compose.onNodeWithText("No payees match your search").assertExists()
    }

    @Test
    fun `selecting a payee lists its transactions with signed amounts and details`() {
        val food = runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = "Groceries")) }
        val grocer = payee("Grocer")
        txn(grocer, -12_345, memo = "Weekly shop", categoryId = food)
        txn(grocer, 2_500, memo = null, categoryId = null, date = LocalDate(2024, 12, 31))
        show()
        waitForText("Grocer")

        compose.onNodeWithText("Grocer").performClick()

        waitForText("Weekly shop")
        compose.onNodeWithText("-$123.45").assertExists()
        compose.onNodeWithText("Everyday - Groceries - Mar 5, 2024").assertExists()
        compose.onNodeWithText("Transaction").assertExists()
        compose.onNodeWithText("$25.00").assertExists()
        compose.onNodeWithText("Everyday - Uncategorized - Dec 31, 2024").assertExists()
    }

    @Test
    fun `a payee whose only transaction is split shows the empty-panel message`() {
        val p = payee("Costco")
        val id = txn(p, -10_000)
        runBlocking {
            tags.setSplitsForTransaction(
                id,
                listOf(
                    SplitItem(transactionId = id, categoryId = null, amount = -6_000, memo = null),
                    SplitItem(transactionId = id, categoryId = null, amount = -4_000, memo = null)
                )
            )
        }
        show()
        waitForText("Costco")

        compose.onNodeWithText("Costco").performClick()

        waitForText("No non-split, non-transfer transactions for this payee")
    }

    @Test
    fun `closing the panel deselects the payee`() {
        val p = payee("Grocer")
        txn(p, -1_000, memo = "Milk")
        show()
        waitForText("Grocer")
        compose.onNodeWithText("Grocer").performClick()
        waitForText("Milk")

        compose.onNodeWithContentDescription("Close").performClick()

        compose.onNodeWithText("Milk").assertDoesNotExist()
    }

    @Test
    fun `the narrow layout stacks the transaction panel under the list`() {
        val p = payee("Grocer")
        txn(p, -4_200, memo = "Bread")
        show(narrow = true)
        waitForText("Grocer")

        compose.onNodeWithText("Grocer").performClick()

        waitForText("Bread")
        compose.onNodeWithText("-$42.00").assertExists()
    }

    @Test
    fun `editing a payee saves both the new name and the default category`() {
        runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = "Fuel")) }
        payee("SHELL OIL 123")
        show()
        waitForText("SHELL OIL 123")

        menu("Edit")
        compose.onNodeWithText("Edit Payee").assertExists()
        compose.onNodeWithText("Name").performTextReplacement("Shell")
        compose.onNodeWithText("Default Category").performClick()
        compose.onNodeWithText("Fuel").performClick()
        compose.onNodeWithText("Save").performClick()

        compose.waitUntil(UI_WAIT_MS) { allPayees().single().let { it.name == "Shell" && it.defaultCategoryId != null } }
    }

    @Test
    fun `choosing None clears the default category`() {
        val fuel = runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = "Fuel")) }
        payee("Shell", defaultCategoryId = fuel)
        show()
        waitForText("Shell")

        menu("Edit")
        compose.onNodeWithText("Default Category").performClick()
        compose.onNodeWithText("None").performClick()
        compose.onNodeWithText("Save").performClick()

        compose.waitUntil(UI_WAIT_MS) { allPayees().single().defaultCategoryId == null }
        assertEquals("Shell", allPayees().single().name)
    }

    @Test
    fun `a blank name cannot be saved`() {
        payee("Shell")
        show()
        waitForText("Shell")

        menu("Edit")
        compose.onNodeWithText("Name").performTextReplacement("  ")

        compose.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun `merging moves the transactions to the chosen payee and removes the source`() {
        val raw = payee("AMZN MKTP")
        val amazon = payee("Amazon")
        payee("Apple")
        txn(raw, -1_999)
        show()
        waitForText("AMZN MKTP")

        // Payees are sorted by name: AMZN MKTP, Amazon, Apple.
        menu("Merge into...", index = 0)
        compose.onNodeWithText("Merge \"AMZN MKTP\" into...").assertExists()
        compose.onNodeWithText("All 1 transactions will be moved to the selected payee.").assertExists()
        compose.onNodeWithText("Merge").assertIsNotEnabled()
        compose.onNodeWithText("Search target payee...").performTextInput("amaz")
        compose.onNode(hasText("Apple") and hasAnyAncestor(isDialog())).assertDoesNotExist()
        compose.onNode(hasText("Amazon") and hasAnyAncestor(isDialog()) and hasClickAction()).performClick()
        compose.onNodeWithText("Merge").performClick()

        compose.waitUntil(UI_WAIT_MS) { allPayees().map { it.name } == listOf("Amazon", "Apple") }
        assertEquals(amazon, runBlocking { transactions.getTransactionsByAccount(accountId).first() }.single().payeeId)
    }

    @Test
    fun `deleting asks first and keeps the payee's transactions`() {
        val p = payee("Shell")
        val id = txn(p, -3_000)
        show()
        waitForText("Shell")

        menu("Delete")
        compose.onNodeWithText("Delete Payee").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(1, allPayees().size)

        menu("Delete")
        compose.onNodeWithText("Delete").performClick()

        compose.waitUntil(UI_WAIT_MS) { allPayees().isEmpty() }
        val kept = runBlocking { transactions.getTransactionById(id) }
        assertEquals(-3_000L, kept?.amount)
        assertNull(kept?.payeeId)
    }

    @Test
    fun `back calls onBack`() {
        var back = 0
        show(onBack = { back++ })

        compose.onNodeWithContentDescription("Back").performClick()

        assertTrue(back == 1)
    }

    @Test
    fun `coming back to the screen shows the search that is still filtering the list`() {
        runBlocking { payees.insertPayee(Payee(name = "Shell")); payees.insertPayee(Payee(name = "Target")) }
        var open by androidx.compose.runtime.mutableStateOf(true)
        compose.setContent { MaterialTheme { if (open) PayeeManagementScreen(vm, onBack = {}) } }
        waitForText("Target")
        compose.onNode(hasSetTextAction()).performTextInput("shell")
        compose.waitForIdle()
        open = false
        compose.waitForIdle()
        open = true
        waitForText("Shell")

        compose.onNode(hasSetTextAction()).assert(hasText("shell"))
        compose.onNodeWithText("Target").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextClearance()
        waitForText("Target")
    }
}
