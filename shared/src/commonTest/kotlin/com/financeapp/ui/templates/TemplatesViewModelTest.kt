package com.financeapp.ui.templates

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.*
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.TransactionTemplate
import com.financeapp.domain.model.TransactionTemplateWithDetails
import com.financeapp.domain.repository.TemplateRepository
import kotlinx.coroutines.flow.flow

@OptIn(ExperimentalCoroutinesApi::class)
class TemplatesViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var templates: TemplateRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl

    /** Waits (event-driven, no sleeps) for the flow to emit a value matching [predicate]. */
    private suspend fun <T> Flow<T>.await(predicate: (T) -> Boolean): T = withTimeout(5.seconds) { first(predicate) }

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        templates = TemplateRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun viewModel(repo: TemplateRepository = templates) =
        TemplatesViewModel(repo, accounts, categories, payees) // no cleanup(): its collectors idle on per-test repos

    @Test
    fun `loads templates together with the account, category and payee pickers`() = runBlocking<Unit> {
        val accountId = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val categoryId = categories.insertCategory(TestDataFactory.createTestCategory(name = "Rent"))
        val payeeId = payees.insertPayee(Payee(name = "Landlord"))
        templates.insertTemplate(
            TransactionTemplate(name = "Rent", accountId = accountId, payeeId = payeeId, categoryId = categoryId, amount = -185_000)
        )

        val state = viewModel().uiState.await { !it.isLoading && it.templates.isNotEmpty() }

        val row = state.templates.single()
        assertEquals("Checking", row.accountName)
        assertEquals("Landlord", row.payeeName)
        assertEquals("Rent", row.categoryName)
        assertEquals(listOf("Checking"), state.accounts.map { it.name })
        assertEquals(listOf("Rent"), state.categories.map { it.name })
        assertEquals(listOf("Landlord"), state.payees.map { it.name })
    }

    @Test
    fun `addTemplate stores the exact amount and links`() = runBlocking<Unit> {
        val accountId = accounts.insertAccount(TestDataFactory.createTestAccount())
        val model = viewModel()

        model.addTemplate("Coffee", accountId, null, null, -475, "latte")

        val saved = templates.getAllTemplates().await { it.isNotEmpty() }.single().template
        assertEquals("Coffee", saved.name)
        assertEquals(accountId, saved.accountId)
        assertEquals(-475L, saved.amount)
        assertEquals("latte", saved.memo)
        assertNull(saved.payeeId)
    }

    @Test
    fun `addTemplate without an amount keeps it unset`() = runBlocking<Unit> {
        viewModel().addTemplate("Variable bill", null, null, null, null, null)

        assertNull(templates.getAllTemplates().await { it.isNotEmpty() }.single().template.amount)
    }

    @Test
    fun `a new template appears in the view model's list`() = runBlocking<Unit> {
        val model = viewModel()
        model.uiState.await { !it.isLoading }

        model.addTemplate("Gym", null, null, null, -3_000, null)

        assertEquals(listOf("Gym"), model.uiState.await { it.templates.isNotEmpty() }.templates.map { it.template.name })
    }

    @Test
    fun `updateTemplate persists the edited amount`() = runBlocking<Unit> {
        val id = templates.insertTemplate(TransactionTemplate(name = "Gym", amount = -3_000))

        viewModel().updateTemplate(TransactionTemplate(id = id, name = "Gym", amount = -3_500))

        assertEquals(-3_500L, templates.getAllTemplates().await { it.single().template.amount == -3_500L }.single().template.amount)
    }

    @Test
    fun `deleteTemplate removes it`() = runBlocking<Unit> {
        val id = templates.insertTemplate(TransactionTemplate(name = "Old"))
        val model = viewModel()
        model.uiState.await { it.templates.isNotEmpty() }

        model.deleteTemplate(id)

        assertTrue(model.uiState.await { it.templates.isEmpty() }.templates.isEmpty())
        assertNull(templates.getTemplateById(id))
    }

    @Test
    fun `a failing load stops the spinner instead of loading forever`() = runBlocking<Unit> {
        val broken = object : TemplateRepository by templates {
            override fun getAllTemplates(): Flow<List<TransactionTemplateWithDetails>> = flow { error("db closed") }
        }

        val state = viewModel(broken).uiState.await { !it.isLoading }

        assertFalse(state.isLoading)
        assertTrue(state.templates.isEmpty())
    }
}
