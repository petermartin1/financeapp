package com.financeapp.data.repository

import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.testDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.TransactionTemplate

@OptIn(ExperimentalCoroutinesApi::class)
class TemplateRepositoryTest {
    private lateinit var database: Database
    private lateinit var templates: TemplateRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        templates = TemplateRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    @Test
    fun `insert then load round-trips every field including a negative amount`() = runBlocking<Unit> {
        val accountId = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val payeeId = payees.insertPayee(Payee(name = "Landlord"))
        val categoryId = categories.insertCategory(TestDataFactory.createTestCategory(name = "Rent"))

        val id = templates.insertTemplate(
            TransactionTemplate(
                name = "Rent", accountId = accountId, payeeId = payeeId, categoryId = categoryId,
                amount = -185_000, memo = "monthly rent"
            )
        )

        val loaded = assertNotNull(templates.getTemplateById(id))
        assertEquals("Rent", loaded.name)
        assertEquals(accountId, loaded.accountId)
        assertEquals(payeeId, loaded.payeeId)
        assertEquals(categoryId, loaded.categoryId)
        assertEquals(-185_000L, loaded.amount)
        assertEquals("monthly rent", loaded.memo)
    }

    @Test
    fun `a template with no links and no amount keeps them null rather than zero`() = runBlocking<Unit> {
        val id = templates.insertTemplate(TransactionTemplate(name = "Blank"))

        val loaded = assertNotNull(templates.getTemplateById(id))
        assertNull(loaded.accountId)
        assertNull(loaded.payeeId)
        assertNull(loaded.categoryId)
        assertNull(loaded.amount, "an unset amount must not become \$0.00")
        assertNull(loaded.memo)
    }

    @Test
    fun `amounts beyond the Int range are stored exactly`() = runBlocking<Unit> {
        val id = templates.insertTemplate(TransactionTemplate(name = "Big", amount = 987_654_321_012L))

        assertEquals(987_654_321_012L, templates.getTemplateById(id)?.amount)
    }

    @Test
    fun `getTemplateById returns null for a missing id`() = runBlocking<Unit> {
        assertNull(templates.getTemplateById(4242))
    }

    @Test
    fun `getAllTemplates resolves account, payee and category names`() = runBlocking<Unit> {
        val accountId = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Visa"))
        val payeeId = payees.insertPayee(Payee(name = "Netflix"))
        val categoryId = categories.insertCategory(TestDataFactory.createTestCategory(name = "Streaming"))
        templates.insertTemplate(
            TransactionTemplate(name = "TV", accountId = accountId, payeeId = payeeId, categoryId = categoryId, amount = -1_599)
        )

        val row = templates.getAllTemplates().first().single()
        assertEquals("Visa", row.accountName)
        assertEquals("Netflix", row.payeeName)
        assertEquals("Streaming", row.categoryName)
    }

    @Test
    fun `getAllTemplates leaves names null when the template has no links`() = runBlocking<Unit> {
        templates.insertTemplate(TransactionTemplate(name = "Loose"))

        val row = templates.getAllTemplates().first().single()
        assertNull(row.accountName)
        assertNull(row.payeeName)
        assertNull(row.categoryName)
    }

    @Test
    fun `getAllTemplates is sorted by name`() = runBlocking<Unit> {
        templates.insertTemplate(TransactionTemplate(name = "Utilities"))
        templates.insertTemplate(TransactionTemplate(name = "Coffee"))
        templates.insertTemplate(TransactionTemplate(name = "Mortgage"))

        assertEquals(
            listOf("Coffee", "Mortgage", "Utilities"),
            templates.getAllTemplates().first().map { it.template.name }
        )
    }

    @Test
    fun `update overwrites every field and can clear links back to null`() = runBlocking<Unit> {
        val accountId = accounts.insertAccount(TestDataFactory.createTestAccount())
        val categoryId = categories.insertCategory(TestDataFactory.createTestCategory(name = "Food"))
        val id = templates.insertTemplate(
            TransactionTemplate(name = "Lunch", accountId = accountId, categoryId = categoryId, amount = -1_250, memo = "m")
        )

        templates.updateTemplate(TransactionTemplate(id = id, name = "Dinner", amount = -4_000))

        val loaded = assertNotNull(templates.getTemplateById(id))
        assertEquals("Dinner", loaded.name)
        assertNull(loaded.accountId)
        assertNull(loaded.categoryId)
        assertEquals(-4_000L, loaded.amount)
        assertNull(loaded.memo)
    }

    @Test
    fun `update touches only the targeted template`() = runBlocking<Unit> {
        val a = templates.insertTemplate(TransactionTemplate(name = "A", amount = -100))
        val b = templates.insertTemplate(TransactionTemplate(name = "B", amount = -200))

        templates.updateTemplate(TransactionTemplate(id = a, name = "A2", amount = -101))

        assertEquals("B", templates.getTemplateById(b)?.name)
        assertEquals(-200L, templates.getTemplateById(b)?.amount)
    }

    @Test
    fun `the template list refreshes after insert, update and delete`() = runBlocking<Unit> {
        val flow = templates.getAllTemplates()
        val id = templates.insertTemplate(TransactionTemplate(name = "Gym", amount = -3_000))
        assertEquals(listOf("Gym"), flow.first().map { it.template.name })

        templates.updateTemplate(TransactionTemplate(id = id, name = "Gym+", amount = -3_500))
        assertEquals(listOf(-3_500L), flow.first().map { it.template.amount })

        templates.deleteTemplate(id)
        assertTrue(flow.first().isEmpty())
    }

    @Test
    fun `delete removes only that template`() = runBlocking<Unit> {
        val keep = templates.insertTemplate(TransactionTemplate(name = "Keep"))
        val drop = templates.insertTemplate(TransactionTemplate(name = "Drop"))

        templates.deleteTemplate(drop)

        assertNull(templates.getTemplateById(drop))
        assertNotNull(templates.getTemplateById(keep))
    }

    @Test
    fun `deleting a linked account, payee or category keeps the template but unlinks it`() = runBlocking<Unit> {
        val accountId = accounts.insertAccount(TestDataFactory.createTestAccount())
        val payeeId = payees.insertPayee(Payee(name = "Gym Co"))
        val categoryId = categories.insertCategory(TestDataFactory.createTestCategory(name = "Fitness"))
        val id = templates.insertTemplate(
            TransactionTemplate(name = "Gym", accountId = accountId, payeeId = payeeId, categoryId = categoryId, amount = -3_000)
        )

        accounts.deleteAccount(accountId)
        payees.deletePayee(payeeId)
        categories.deleteCategory(categoryId)

        val loaded = assertNotNull(templates.getTemplateById(id))
        assertNull(loaded.accountId)
        assertNull(loaded.payeeId)
        assertNull(loaded.categoryId)
        assertEquals(-3_000L, loaded.amount)
    }
}
