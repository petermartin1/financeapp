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
import com.financeapp.domain.model.Payee

/** Payee names that differ only by case (TODO 0.34). */
@OptIn(ExperimentalCoroutinesApi::class)
class PayeeNameCaseTest {
    private lateinit var database: Database
    private lateinit var payees: PayeeRepositoryImpl
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        payees = PayeeRepositoryImpl(database, dispatcher)
    }

    @AfterTest
    fun teardown() = database.clearAllTables()

    @Test
    fun `getPayeesByNames matches regardless of case`() = runBlocking<Unit> {
        val id = payees.insertPayee(Payee(name = "Whole Foods"))

        val found = payees.getPayeesByNames(listOf("WHOLE FOODS"))

        assertEquals(id, found["whole foods"]?.id)
    }

    @Test
    fun `lookup by name still resolves when two payees differ only by case`() = runBlocking<Unit> {
        payees.insertPayee(Payee(name = "Netflix"))
        payees.insertPayee(Payee(name = "NETFLIX"))

        assertNotNull(payees.getPayeeByName("netflix"))
    }

    @Test
    fun `renaming a payee to another payee's name in a different case is rejected`() = runBlocking<Unit> {
        payees.insertPayee(Payee(name = "Netflix"))
        val otherId = payees.insertPayee(Payee(name = "Hulu"))

        runCatching { payees.updatePayee(Payee(id = otherId, name = "netflix")) }

        assertEquals("Hulu", payees.getPayeeById(otherId)?.name)
    }

    @Test
    fun `rename to another payee's name with extra spaces is rejected with a clear message`() = runBlocking<Unit> {
        payees.insertPayee(Payee(name = "Netflix"))
        val otherId = payees.insertPayee(Payee(name = "Hulu"))

        val error = assertFailsWith<DuplicatePayeeNameException> {
            payees.updatePayee(Payee(id = otherId, name = "  NETFLIX "))
        }
        assertTrue(error.message!!.contains("Netflix"))
    }

    @Test
    fun `renaming a payee to a different case of its own name is allowed`() = runBlocking<Unit> {
        val id = payees.insertPayee(Payee(name = "netflix"))

        payees.updatePayee(Payee(id = id, name = "Netflix"))

        assertEquals("Netflix", payees.getPayeeById(id)?.name)
    }

    @Test
    fun `inserting a case variant of an existing payee returns the existing payee`() = runBlocking<Unit> {
        val id = payees.insertPayee(Payee(name = "Netflix"))

        assertEquals(id, payees.insertPayee(Payee(name = " NETFLIX")))
        assertEquals(1, payees.getAllPayees().first().size)
    }
}
