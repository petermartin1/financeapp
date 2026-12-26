package com.financeapp.ui.scheduled

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.ScheduledTransactionRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.todayIn
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock

/** Two schedules for the same payee must not both count one bank charge as theirs. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScheduledSharedChargeTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private val due = Clock.System.todayIn(TimeZone.currentSystemDefault()).minus(2, DateTimeUnit.DAY)

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    /** Amounts in the account after "Enter due" with [schedules] due and one imported -15.00 charge. */
    private fun enterDue(vararg schedules: Long): List<Long> = runBlocking {
        val acct = accounts.insertAccount(TestDataFactory.createTestAccount())
        val payee = payees.insertPayee(Payee(name = "Host"))
        for (amount in schedules) scheduled.insertScheduledTransaction(
            ScheduledTransaction(
                accountId = acct, payeeId = payee, categoryId = null, amount = amount, memo = null,
                frequency = TransactionFrequency.MONTHLY, nextDate = due, endDate = null
            )
        )
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = acct, payeeId = payee, amount = -1_500, date = due, importId = "FIT1")
        )
        val vm = ScheduledViewModel(scheduled, transactions, accounts, payees)
        vm.enterDueTransactions().join()
        vm.cleanup()
        transactions.getTransactionsByAccount(acct).first().map { it.amount }.sorted()
    }

    @Test
    fun `one bank charge records only one of two equal schedules`() {
        assertEquals(listOf(-1_500L, -1_500L), enterDue(-1_500, -1_500))
    }

    @Test
    fun `the charge goes to the schedule whose amount it equals`() {
        assertEquals(listOf(-1_600L, -1_500L), enterDue(-1_600, -1_500), "the 16.00 bill is the one still to post")
    }
}
