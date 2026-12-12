package com.financeapp.data

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.db.schema.ReconciliationSessions
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.goals.GoalProgressCalculator
import com.financeapp.domain.time.toCalendarDate
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * TODO 0.10: calendar dates are stored as UTC midnight, so they don't move when the computer's
 * time zone changes (travel, moving) between writing and reading them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CalendarDateTimeZoneTest {
    private val originalZone = java.util.TimeZone.getDefault()
    private lateinit var database: Database
    private val dispatcher = StandardTestDispatcher()

    private fun useZone(id: String) = java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(id))

    @BeforeTest fun setUp() { database = createTestDatabase() }

    @AfterTest fun tearDown() {
        java.util.TimeZone.setDefault(originalZone)
        database.clearAllTables()
    }

    private fun utcMidnight(d: LocalDate) = d.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

    @Test
    fun `a transaction keeps its date after the time zone moves west`() = runTest(dispatcher) {
        val accounts = AccountRepositoryImpl(database, dispatcher)
        val txns = TransactionRepositoryImpl(database, dispatcher)
        useZone("America/New_York")
        val accountId = accounts.insertAccount(TestDataFactory.createTestAccount())
        val id = txns.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, date = LocalDate(2026, 3, 1)))

        useZone("America/Los_Angeles")
        assertEquals(LocalDate(2026, 3, 1), txns.getTransactionById(id)?.date)
        assertEquals(listOf(LocalDate(2026, 3, 1)),
            txns.getTransactionsByDateRange(LocalDate(2026, 3, 1), LocalDate(2026, 3, 1)).first().map { it.date })
        val stored = transaction(database) { Transactions.selectAll().single()[Transactions.date] }
        assertEquals(utcMidnight(LocalDate(2026, 3, 1)), stored)
    }

    @Test
    fun `spending on the 1st stays in its month's budget after the time zone moves west`() = runTest(dispatcher) {
        val accounts = AccountRepositoryImpl(database, dispatcher)
        val txns = TransactionRepositoryImpl(database, dispatcher)
        val categories = CategoryRepositoryImpl(database, dispatcher)
        val budgets = BudgetRepositoryImpl(database, dispatcher, txns.transactionChanges)
        useZone("America/New_York")
        val accountId = accounts.insertAccount(TestDataFactory.createTestAccount())
        val categoryId = categories.insertCategory(TestDataFactory.createTestCategory(name = "Food"))
        budgets.insertOrUpdateBudget(TestDataFactory.createTestBudget(categoryId = categoryId, year = 2026, month = 3))
        txns.insertTransaction(TestDataFactory.createTestTransaction(
            accountId = accountId, categoryId = categoryId, date = LocalDate(2026, 3, 1), amount = -2500))

        useZone("America/Los_Angeles")
        assertEquals(2500L, budgets.getBudgetsWithSpendingByMonth(2026, 3).first().single().spent)
    }

    @Test
    fun `a reconciliation statement date is stored as UTC midnight`() = runTest(dispatcher) {
        val accounts = AccountRepositoryImpl(database, dispatcher)
        useZone("Asia/Tokyo")
        val accountId = accounts.insertAccount(TestDataFactory.createTestAccount())
        accounts.insertReconciliation(accountId, LocalDate(2026, 3, 31), 1000L, isCompleted = true)
        val stored = transaction(database) { ReconciliationSessions.selectAll().single()[ReconciliationSessions.statementDate] }
        assertEquals(utcMidnight(LocalDate(2026, 3, 31)), stored)
    }

    @Test
    fun `stored calendar dates round-trip in any zone`() {
        for (zone in listOf("Pacific/Kiritimati", "America/Los_Angeles", "Pacific/Pago_Pago", "UTC")) {
            useZone(zone)
            val d = LocalDate(2026, 1, 1)
            assertEquals(utcMidnight(d), d.toStoredMillis())
            assertEquals(d, d.toStoredMillis().toCalendarDate())
        }
    }

    @Test
    fun `a goal is not past its deadline on the evening before it, west of UTC`() {
        val la = TimeZone.of("America/Los_Angeles")
        val deadline = LocalDate(2026, 12, 13).toStoredMillis()
        val now = LocalDateTime(2026, 12, 12, 20, 0).toInstant(la).toEpochMilliseconds()
        val progress = GoalProgressCalculator.calculate(
            targetCents = 10_000, balanceCents = 5_000,
            createdAtMs = LocalDateTime(2026, 1, 1, 9, 0).toInstant(la).toEpochMilliseconds(),
            deadlineMs = deadline, nowMs = now, timeZone = la
        )
        assertFalse(progress.isPastDeadline)
        assertEquals(5_000L, progress.neededPerMonthCents)
    }
}
