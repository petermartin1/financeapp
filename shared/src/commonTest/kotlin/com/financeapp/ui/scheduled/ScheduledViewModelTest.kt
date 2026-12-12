package com.financeapp.ui.scheduled

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.ScheduledTransactionRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduledViewModelTest {
    private lateinit var database: Database

    @BeforeTest
    fun setup() {
        // Real threads, so two catch-up runs can genuinely overlap.
        Dispatchers.setTestMain(Dispatchers.Default)
        database = createTestDatabase()
    }

    @AfterTest
    fun teardown() {
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    /** Slows the "which occurrences are already posted?" read so concurrent runs interleave. */
    private class SlowExistingIdsRepository(private val real: TransactionRepository) : TransactionRepository by real {
        override suspend fun getExistingImportIds(accountId: Long, importIds: List<String>): Set<String> {
            delay(200)
            return real.getExistingImportIds(accountId, importIds)
        }
    }

    @Test
    fun `overlapping enter-due runs post each occurrence only once`() = runBlocking {
        val accounts = AccountRepositoryImpl(database, Dispatchers.IO)
        val transactions = TransactionRepositoryImpl(database, Dispatchers.IO)
        val scheduled = ScheduledTransactionRepositoryImpl(database, Dispatchers.IO)
        val accountId = accounts.insertAccount(TestDataFactory.createTestAccount())

        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        scheduled.insertScheduledTransaction(
            ScheduledTransaction(
                accountId = accountId, payeeId = null, categoryId = null, amount = -1_000, memo = "Rent",
                frequency = TransactionFrequency.MONTHLY,
                nextDate = today.minus(2, DateTimeUnit.MONTH), endDate = null
            )
        )

        val vm = ScheduledViewModel(scheduled, SlowExistingIdsRepository(transactions), accounts, com.financeapp.data.repository.PayeeRepositoryImpl(database, Dispatchers.IO))
        // e.g. a double-click on "Enter due"
        listOf(vm.enterDueTransactions(), vm.enterDueTransactions()).joinAll()

        vm.cleanup() // stop the view model's collector before the DB is torn down

        val posted = transactions.getTransactionsByAccount(accountId).first()
        assertEquals(3, posted.size, "three due occurrences (2 months ago, 1 month ago, today), each once")
    }

    @Test
    fun `enter-due skips an occurrence the bank import already recorded`() = runBlocking {
        val accounts = AccountRepositoryImpl(database, Dispatchers.IO)
        val transactions = TransactionRepositoryImpl(database, Dispatchers.IO)
        val scheduled = ScheduledTransactionRepositoryImpl(database, Dispatchers.IO)
        val payees = com.financeapp.data.repository.PayeeRepositoryImpl(database, Dispatchers.IO)
        val accountId = accounts.insertAccount(TestDataFactory.createTestAccount())
        val netflix = payees.insertPayee(com.financeapp.domain.model.Payee(name = "Netflix"))

        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val lastMonth = today.minus(1, DateTimeUnit.MONTH)
        scheduled.insertScheduledTransaction(
            ScheduledTransaction(
                accountId = accountId, payeeId = netflix, categoryId = null, amount = -1_599, memo = null,
                frequency = TransactionFrequency.MONTHLY, nextDate = lastMonth, endDate = null
            )
        )
        // The real charge for last month's occurrence arrived via bank import, a day late.
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = accountId, payeeId = netflix, amount = -1_599,
                date = lastMonth.plus(1, DateTimeUnit.DAY), importId = "FIT123"
            )
        )

        val vm = ScheduledViewModel(scheduled, transactions, accounts, payees)
        vm.enterDueTransactions().join()
        vm.cleanup()

        val posted = transactions.getTransactionsByAccount(accountId).first()
        assertEquals(2, posted.size, "the imported charge + only this month's scheduled entry")
    }
}

