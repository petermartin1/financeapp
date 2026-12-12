package com.financeapp.ui.categories

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.domain.model.CategoryType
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
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CategoriesScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var vm: CategoriesViewModel

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        categories = CategoryRepositoryImpl(database, dispatcher)
        vm = CategoriesViewModel(categories)
        startKoin { modules(module { single { vm } }) }
    }

    @After
    fun teardown() {
        stopKoin()
        vm.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun show(onBack: () -> Unit = {}) =
        compose.setContent { MaterialTheme { CategoriesScreen(onBack = onBack) } }

    private fun names() = runBlocking { categories.getAllCategories().first().map { it.name } }

    @Test
    fun `an empty ledger offers to add the first category`() {
        show()

        compose.onNodeWithText("No categories yet").assertExists()
        compose.onNodeWithText("Add Category").performClick()
        compose.onNodeWithText("Category Name").assertExists()
    }

    @Test
    fun `categories are grouped under Income and Expense headers`() {
        runBlocking {
            categories.insertCategory(TestDataFactory.createTestCategory(name = "Salary", type = CategoryType.INCOME))
            categories.insertCategory(TestDataFactory.createTestCategory(name = "Rent", type = CategoryType.EXPENSE))
        }
        show()

        compose.onNodeWithText("Income").assertExists()
        compose.onNodeWithText("Expense").assertExists()
        compose.onNodeWithText("Salary").assertExists()
        compose.onNodeWithText("Rent").assertExists()
        compose.onNodeWithText("Transfer").assertDoesNotExist()
    }

    @Test
    fun `adding a category with a typed name saves it as an expense by default`() {
        show()
        compose.onNodeWithContentDescription("Add Category").performClick()

        compose.onNodeWithText("Category Name").performTextInput("Groceries")
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()

        val saved = runBlocking { categories.getAllCategories().first() }.single()
        assertEquals("Groceries", saved.name)
        assertEquals(CategoryType.EXPENSE, saved.type)
        assertNull(saved.parentId)
        compose.onNodeWithText("Groceries").assertExists()
    }

    @Test
    fun `the type picker saves an income category`() {
        show()
        compose.onNodeWithContentDescription("Add Category").performClick()
        compose.onNodeWithText("Category Name").performTextInput("Bonus")

        compose.onNodeWithText("Expense").performClick()
        compose.onNodeWithText("Income").performClick()
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()

        assertEquals(CategoryType.INCOME, runBlocking { categories.getAllCategories().first() }.single().type)
    }

    @Test
    fun `Add is disabled until a non-blank name is typed`() {
        show()
        compose.onNodeWithContentDescription("Add Category").performClick()

        compose.onNodeWithText("Add").assertIsNotEnabled()
        compose.onNodeWithText("Category Name").performTextInput("   ")
        compose.onNodeWithText("Add").assertIsNotEnabled()
        compose.onNodeWithText("Category Name").performTextInput("x")
        compose.onNodeWithText("Add").assertIsEnabled()
    }

    @Test
    fun `cancelling the dialog saves nothing`() {
        show()
        compose.onNodeWithContentDescription("Add Category").performClick()
        compose.onNodeWithText("Category Name").performTextInput("Temp")

        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertTrue(names().isEmpty())
        compose.onNodeWithText("Category Name").assertDoesNotExist()
    }

    @Test
    fun `back calls onBack`() {
        var back = 0
        show(onBack = { back++ })

        compose.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, back)
    }

    @Test
    fun `deleting a category asks for confirmation first`() {
        runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = "Rent")) }
        show()

        compose.onNodeWithContentDescription("Delete").performClick()
        compose.waitForIdle()

        assertEquals(listOf("Rent"), names(), "nothing may be deleted before the user confirms")
    }

    private fun rentWithATransaction(): Pair<Long, Long> = runBlocking {
        val rent = categories.insertCategory(TestDataFactory.createTestCategory(name = "Rent"))
        val accountId = AccountRepositoryImpl(database, dispatcher).insertAccount(TestDataFactory.createTestAccount())
        val txnId = TransactionRepositoryImpl(database, dispatcher).insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, categoryId = rent, amount = -150_000)
        )
        rent to txnId
    }

    @Test
    fun `the delete confirmation shows how many transactions use the category`() {
        rentWithATransaction()
        show()

        compose.onNodeWithContentDescription("Delete").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Delete \"Rent\"?").assertExists()
        compose.onNodeWithText("1 transaction", substring = true).assertExists()
        compose.onNodeWithText("become uncategorized", substring = true).assertExists()
    }

    @Test
    fun `cancelling the delete confirmation keeps the category`() {
        rentWithATransaction()
        show()

        compose.onNodeWithContentDescription("Delete").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertEquals(listOf("Rent"), names())
    }

    @Test
    fun `confirming the delete leaves its transactions uncategorized`() {
        val (_, txnId) = rentWithATransaction()
        show()

        compose.onNodeWithContentDescription("Delete").performClick()
        compose.onNodeWithText("Delete", useUnmergedTree = true).performClick()
        compose.waitForIdle()

        assertTrue(names().isEmpty())
        assertNull(runBlocking { TransactionRepositoryImpl(database, dispatcher).getTransactionById(txnId) }?.categoryId)
    }

    @Test
    fun `the delete confirmation can move the transactions to another category`() {
        val (_, txnId) = rentWithATransaction()
        val housing = runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = "Housing")) }
        show()

        compose.onAllNodesWithContentDescription("Delete")[1].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Leave uncategorized").performClick()
        compose.onNodeWithText("Move to Housing").performClick()
        compose.onNodeWithText("Delete", useUnmergedTree = true).performClick()
        compose.waitForIdle()

        assertEquals(listOf("Housing"), names())
        assertEquals(housing, runBlocking { TransactionRepositoryImpl(database, dispatcher).getTransactionById(txnId) }?.categoryId)
    }

    @Test
    fun `the Tax chip marks a category as tax-related and back`() {
        val id = runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = "Charity")) }
        show()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Charity").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithText("Tax").performClick()
        compose.waitUntil(5_000) { runBlocking { categories.getCategoryById(id)?.isTaxRelated == true } }

        compose.onNodeWithText("Tax").performClick()
        compose.waitUntil(5_000) { runBlocking { categories.getCategoryById(id)?.isTaxRelated == false } }
    }
}
