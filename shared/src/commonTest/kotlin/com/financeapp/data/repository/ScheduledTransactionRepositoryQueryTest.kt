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
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.TransactionFrequency
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn

/** Queries and updates of ScheduledTransactionRepositoryImpl against a real H2 database. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScheduledTransactionRepositoryQueryTest {
    private lateinit var database: Database
    private lateinit var repository: ScheduledTransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private var accountId = 0L
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repository = ScheduledTransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        accountId = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking")) }
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private fun millis(date: LocalDate) = date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

    private suspend fun schedule(
        nextDate: LocalDate,
        endDate: LocalDate? = null,
        isActive: Boolean = true,
        amount: Long = -10_000,
        payeeId: Long? = null,
        categoryId: Long? = null,
        frequency: TransactionFrequency = TransactionFrequency.MONTHLY
    ) = repository.insertScheduledTransaction(
        ScheduledTransaction(
            accountId = accountId, payeeId = payeeId, categoryId = categoryId, amount = amount, memo = null,
            frequency = frequency, nextDate = nextDate, endDate = endDate, isActive = isActive
        )
    )

    @Test
    fun `a leap-day next date and end date round-trip exactly`() = runBlocking<Unit> {
        val id = schedule(nextDate = LocalDate(2024, 2, 29), endDate = LocalDate(2028, 2, 29))

        val loaded = assertNotNull(repository.getScheduledTransactionById(id))
        assertEquals(LocalDate(2024, 2, 29), loaded.nextDate)
        assertEquals(LocalDate(2028, 2, 29), loaded.endDate)
        assertEquals(29, loaded.dayOfMonth)
    }

    @Test
    fun `amount, frequency and active flag round-trip`() = runBlocking<Unit> {
        val id = schedule(nextDate = LocalDate(2025, 1, 6), amount = 250_000_000_00L, frequency = TransactionFrequency.BIWEEKLY)

        val loaded = assertNotNull(repository.getScheduledTransactionById(id))
        assertEquals(250_000_000_00L, loaded.amount)
        assertEquals(TransactionFrequency.BIWEEKLY, loaded.frequency)
        assertTrue(loaded.isActive)
        assertNull(loaded.endDate)
    }

    @Test
    fun `getScheduledTransactionById returns null for a missing id`() = runBlocking<Unit> {
        assertNull(repository.getScheduledTransactionById(999))
    }

    @Test
    fun `the list resolves account, payee and category names`() = runBlocking<Unit> {
        val payeeId = PayeeRepositoryImpl(database, dispatcher).insertPayee(Payee(name = "Landlord"))
        val categoryId = CategoryRepositoryImpl(database, dispatcher)
            .insertCategory(TestDataFactory.createTestCategory(name = "Rent"))
        schedule(nextDate = LocalDate(2025, 1, 1), payeeId = payeeId, categoryId = categoryId)

        val row = repository.getAllScheduledTransactions().first().single()
        assertEquals("Checking", row.accountName)
        assertEquals("Landlord", row.payeeName)
        assertEquals("Rent", row.categoryName)
    }

    @Test
    fun `the list leaves payee and category names null when unset`() = runBlocking<Unit> {
        schedule(nextDate = LocalDate(2025, 1, 1))

        val row = repository.getAllScheduledTransactions().first().single()
        assertNull(row.payeeName)
        assertNull(row.categoryName)
    }

    @Test
    fun `the list hides inactive schedules`() = runBlocking<Unit> {
        schedule(nextDate = LocalDate(2025, 1, 1), amount = -1)
        schedule(nextDate = LocalDate(2025, 1, 1), amount = -2, isActive = false)

        assertEquals(listOf(-1L), repository.getAllScheduledTransactions().first().map { it.scheduled.amount })
    }

    @Test
    fun `deactivating a schedule removes it from the list and from due`() = runBlocking<Unit> {
        val id = schedule(nextDate = LocalDate(2025, 1, 1))

        repository.updateScheduledTransactionActive(id, false)

        assertTrue(repository.getAllScheduledTransactions().first().isEmpty())
        assertTrue(repository.getDueScheduledTransactions(millis(LocalDate(2025, 6, 1))).isEmpty())
        assertFalse(assertNotNull(repository.getScheduledTransactionById(id)).isActive)
    }

    @Test
    fun `reactivating a schedule brings it back`() = runBlocking<Unit> {
        val id = schedule(nextDate = LocalDate(2025, 1, 1), isActive = false)

        repository.updateScheduledTransactionActive(id, true)

        assertEquals(1, repository.getAllScheduledTransactions().first().size)
    }

    @Test
    fun `updating the next date moves only that schedule`() = runBlocking<Unit> {
        val a = schedule(nextDate = LocalDate(2025, 1, 31))
        val b = schedule(nextDate = LocalDate(2025, 1, 15))

        repository.updateScheduledTransactionNextDate(a, millis(LocalDate(2025, 2, 28)))

        assertEquals(LocalDate(2025, 2, 28), repository.getScheduledTransactionById(a)?.nextDate)
        assertEquals(LocalDate(2025, 1, 15), repository.getScheduledTransactionById(b)?.nextDate)
        assertEquals(31, repository.getScheduledTransactionById(a)?.dayOfMonth, "the anchor day is not changed by a move")
    }

    @Test
    fun `a schedule is due on its next date, inclusive`() = runBlocking<Unit> {
        schedule(nextDate = LocalDate(2025, 3, 10))

        assertEquals(1, repository.getDueScheduledTransactions(millis(LocalDate(2025, 3, 10))).size)
    }

    @Test
    fun `a schedule is not due the day before its next date`() = runBlocking<Unit> {
        schedule(nextDate = LocalDate(2025, 3, 10))

        assertTrue(repository.getDueScheduledTransactions(millis(LocalDate(2025, 3, 9))).isEmpty())
    }

    @Test
    fun `an inactive schedule is never due`() = runBlocking<Unit> {
        schedule(nextDate = LocalDate(2025, 3, 10), isActive = false)

        assertTrue(repository.getDueScheduledTransactions(millis(LocalDate(2025, 12, 31))).isEmpty())
    }

    @Test
    fun `a schedule whose next date is its end date is still due`() = runBlocking<Unit> {
        schedule(nextDate = LocalDate(2025, 3, 10), endDate = LocalDate(2025, 3, 10))

        assertEquals(1, repository.getDueScheduledTransactions(millis(LocalDate(2025, 4, 1))).size)
    }

    @Test
    fun `a schedule whose next date is past its end date is not due`() = runBlocking<Unit> {
        schedule(nextDate = LocalDate(2025, 3, 11), endDate = LocalDate(2025, 3, 10))

        assertTrue(repository.getDueScheduledTransactions(millis(LocalDate(2025, 4, 1))).isEmpty())
    }

    @Test
    fun `the list refreshes when a schedule is deleted`() = runBlocking<Unit> {
        val flow = repository.getAllScheduledTransactions()
        val id = schedule(nextDate = LocalDate(2025, 1, 1))
        assertEquals(1, flow.first().size)

        repository.deleteScheduledTransaction(id)

        assertTrue(flow.first().isEmpty())
        assertNull(repository.getScheduledTransactionById(id))
    }
}
