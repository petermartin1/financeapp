package com.financeapp.ui.templates

import com.financeapp.ui.UI_WAIT_MS
import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.data.repository.*
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.TransactionTemplate

@OptIn(ExperimentalCoroutinesApi::class)
class TemplatesScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var templates: TemplateRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private val used = mutableListOf<TransactionTemplate>()

    /** Waits for asynchronously loaded content (repositories that hop to Dispatchers.IO). */
    private fun waitForText(text: String, substring: Boolean = false) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        templates = TemplateRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
    }

    @After
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun show() {
        val vm = TemplatesViewModel(templates, accounts, categories, payees)
        compose.setContent { MaterialTheme { TemplatesScreen(viewModel = vm, onBack = {}, onUseTemplate = { used += it }) } }
    }

    private fun template(t: TransactionTemplate) = runBlocking { templates.insertTemplate(t) }
    private fun saved() = runBlocking { templates.getAllTemplates().first() }.map { it.template }

    private fun openMenuItem(item: String) {
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText(item).performClick()
    }

    @Test
    fun `no templates shows the empty state`() {
        show()

        waitForText("No templates yet")
    }

    @Test
    fun `a template row shows payee, category and signed amount`() {
        val payeeId = runBlocking { payees.insertPayee(Payee(name = "Landlord")) }
        val categoryId = runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = "Housing")) }
        template(TransactionTemplate(name = "Rent", payeeId = payeeId, categoryId = categoryId, amount = -95_050))
        show()

        waitForText("Rent")
        compose.onNodeWithText("Landlord").assertExists()
        compose.onNodeWithText("Housing").assertExists()
        compose.onNodeWithText("-$950.50").assertExists()
    }

    @Test
    fun `a template without an amount shows no amount`() {
        template(TransactionTemplate(name = "Groceries"))
        show()

        waitForText("Groceries")
        compose.onNodeWithText("$", substring = true).assertDoesNotExist()
    }

    @Test
    fun `adding an expense template stores a negative amount and the chosen links`() {
        val accountId = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking")) }
        runBlocking { payees.insertPayee(Payee(name = "Cafe")) }
        show()
        waitForText("No templates yet")
        compose.onNodeWithContentDescription("Add Template").performClick()

        compose.onNodeWithText("Template Name").performTextInput("Coffee")
        compose.onNodeWithText("Any Account").performClick()
        compose.onNodeWithText("Checking").performClick()
        compose.onNodeWithText("No Payee").performClick()
        compose.onNodeWithText("Cafe").performClick()
        compose.onNodeWithText("Amount (optional)").performTextInput("4.75")
        compose.onNodeWithText("Memo").performTextInput("latte")
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { saved().isNotEmpty() }
        val t = saved().single()
        assertEquals("Coffee", t.name)
        assertEquals(-475L, t.amount)
        assertEquals(accountId, t.accountId)
        assertNotNull(t.payeeId)
        assertNull(t.categoryId)
        assertEquals("latte", t.memo)
    }

    @Test
    fun `choosing Income stores a positive amount`() {
        show()
        waitForText("No templates yet")
        compose.onNodeWithContentDescription("Add Template").performClick()

        compose.onNodeWithText("Template Name").performTextInput("Paycheck")
        compose.onNodeWithText("Income").performClick()
        compose.onNodeWithText("Amount (optional)").performTextInput("2,000.00")
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { saved().isNotEmpty() }
        assertEquals(200_000L, saved().single().amount)
    }

    @Test
    fun `a blank amount and memo are saved as null`() {
        show()
        waitForText("No templates yet")
        compose.onNodeWithContentDescription("Add Template").performClick()

        compose.onNodeWithText("Template Name").performTextInput("Variable")
        compose.onNodeWithText("Add").performClick()

        compose.waitUntil(UI_WAIT_MS) { saved().isNotEmpty() }
        assertNull(saved().single().amount)
        assertNull(saved().single().memo)
    }

    @Test
    fun `an amount that does not parse blocks saving instead of dropping it`() {
        show()
        waitForText("No templates yet")
        compose.onNodeWithContentDescription("Add Template").performClick()
        compose.onNodeWithText("Template Name").performTextInput("Oops")

        compose.onNodeWithText("Amount (optional)").performTextInput("12abc")

        compose.onNodeWithText("Add").assertIsNotEnabled()
    }

    @Test
    fun `a blank name blocks saving`() {
        show()
        waitForText("No templates yet")
        compose.onNodeWithContentDescription("Add Template").performClick()

        compose.onNodeWithText("Add").assertIsNotEnabled()
    }

    @Test
    fun `editing prefills the amount and saving unchanged keeps it an exact expense`() {
        template(TransactionTemplate(name = "Rent", amount = -12_345, memo = "m"))
        show()
        waitForText("Rent")

        openMenuItem("Edit")
        compose.onNodeWithText("Edit Template").assertExists()
        compose.onNodeWithText("123.45").assertExists()
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()

        val t = saved().single()
        assertEquals(-12_345L, t.amount)
        assertEquals("m", t.memo)
    }

    @Test
    fun `editing an income template keeps it income`() {
        template(TransactionTemplate(name = "Salary", amount = 500_000))
        show()
        waitForText("Salary")

        openMenuItem("Edit")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()

        assertEquals(500_000L, saved().single().amount)
    }

    @Test
    fun `clearing the amount in the editor removes it`() {
        template(TransactionTemplate(name = "Rent", amount = -12_345))
        show()
        waitForText("Rent")

        openMenuItem("Edit")
        compose.onNodeWithText("Amount (optional)").performTextReplacement("")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()

        assertNull(saved().single().amount)
    }

    @Test
    fun `Use from the menu and a row click both hand the template to the caller`() {
        template(TransactionTemplate(name = "Rent", amount = -100))
        show()
        waitForText("Rent")

        openMenuItem("Use")
        compose.onNodeWithText("Rent").performClick()

        assertEquals(listOf("Rent", "Rent"), used.map { it.name })
    }

    @Test
    fun `Delete from the menu removes the template`() {
        template(TransactionTemplate(name = "Rent"))
        show()
        waitForText("Rent")

        openMenuItem("Delete")
        compose.waitForIdle()
        assertTrue(saved().isNotEmpty(), "nothing is deleted before confirming")
        compose.onNodeWithText("Delete \"Rent\"?").assertExists()
        compose.onNodeWithText("Delete").performClick()

        waitForText("No templates yet")
        assertTrue(saved().isEmpty())
    }
}
