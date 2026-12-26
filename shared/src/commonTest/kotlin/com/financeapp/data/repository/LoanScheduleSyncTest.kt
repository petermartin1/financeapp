package com.financeapp.data.repository

import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.LoanRateChange
import com.financeapp.domain.model.LoanTerms
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The schedule paying a loan follows its terms and rate changes, so forecasts and alerts stay right. */
class LoanScheduleSyncTest {
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private lateinit var loans: LoanRepositoryImpl
    private var changes = 0
    private var loan = 0L
    private var checking = 0L

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, Dispatchers.Unconfined)
        scheduled = ScheduledTransactionRepositoryImpl(database, Dispatchers.Unconfined)
        loans = LoanRepositoryImpl(database, Dispatchers.Unconfined, onChanged = { changes++ })
        runBlocking {
            loan = accounts.insertAccountWithOpeningBalance(
                TestDataFactory.createTestAccount(name = "Mortgage", type = AccountType.LOAN), -20_000_000L, LocalDate(2026, 1, 1)
            )
            checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
            loans.saveTerms(LoanTerms(loan, 6_000, 150_000L, 1, escrowCents = 10_000L))
        }
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private suspend fun schedule(id: Long): ScheduledTransaction = assertNotNull(scheduled.getScheduledTransactionById(id))
    private suspend fun rateChange(date: LocalDate, payment: Long?) =
        loans.addRateChange(LoanRateChange(accountId = loan, effectiveDate = date, annualRateMilliPercent = 7_000, monthlyPaymentCents = payment))
    private suspend fun advanceTo(id: Long, date: LocalDate) =
        scheduled.updateScheduledTransactionNextDate(id, date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds())

    @Test
    fun `a new payment day moves the next payment within its month`() = runTest {
        val id = loans.schedulePayment(loan, checking, LocalDate(2027, 2, 1))

        loans.saveTerms(LoanTerms(loan, 7_000, 162_000L, 31, escrowCents = 10_000L))

        val s = schedule(id)
        assertEquals(LocalDate(2027, 2, 28), s.nextDate)
        assertEquals(31, s.dayOfMonth, "later months land on the 31st")
        assertEquals(-172_000L, s.amount)
    }

    @Test
    fun `saving terms with the same payment day leaves the next date alone`() = runTest {
        val id = loans.schedulePayment(loan, checking, LocalDate(2027, 2, 1))
        loans.saveTerms(LoanTerms(loan, 7_000, 162_000L, 1))
        assertEquals(LocalDate(2027, 2, 1), schedule(id).nextDate)
    }

    @Test
    fun `a rate change in effect by the next payment updates its amount, and deleting it restores it`() = runTest {
        val id = loans.schedulePayment(loan, checking, LocalDate(2027, 2, 1))
        val before = changes

        val change = rateChange(LocalDate(2027, 1, 15), 162_000L)
        assertEquals(-172_000L, schedule(id).amount)
        assertTrue(changes > before, "forecasts and alerts are told the schedule changed")

        loans.deleteRateChange(change)
        assertEquals(-160_000L, schedule(id).amount)
    }

    @Test
    fun `saving terms keeps the payment a rate change set`() = runTest {
        val id = loans.schedulePayment(loan, checking, LocalDate(2027, 2, 1))
        rateChange(LocalDate(2027, 1, 15), 162_000L)
        loans.saveTerms(LoanTerms(loan, 6_000, 150_000L, 1, escrowCents = 20_000L))
        assertEquals(-182_000L, schedule(id).amount)
    }

    @Test
    fun `a later rate change applies once the schedule reaches it`() = runTest {
        val id = loans.schedulePayment(loan, checking, LocalDate(2027, 2, 1))
        rateChange(LocalDate(2027, 3, 1), 162_000L)
        assertEquals(-160_000L, schedule(id).amount, "February is still at the old payment")

        advanceTo(id, LocalDate(2027, 3, 1))
        assertEquals(-172_000L, schedule(id).amount)
    }

    @Test
    fun `a new schedule starts at the payment in effect on its first date`() = runTest {
        rateChange(LocalDate(2027, 1, 15), 162_000L)
        val id = loans.schedulePayment(loan, checking, LocalDate(2027, 2, 1))
        assertEquals(-172_000L, schedule(id).amount)
    }
}
