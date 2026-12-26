package com.financeapp.ui.forecast

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.ScheduledTransactionRepositoryImpl
import com.financeapp.data.repository.SubscriptionRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.subscriptions.SubscriptionDetector
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ForecastViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private var today = LocalDate(2027, 1, 1)
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private lateinit var vm: ForecastViewModel
    private var checkingId = 0L

    private suspend fun <T> Flow<T>.await(predicate: (T) -> Boolean): T = withTimeout(5.seconds) { first(predicate) }

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(dispatcher)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
        val subscriptions = SubscriptionRepositoryImpl(database, transactions, scheduled, SubscriptionDetector(), dispatcher) { today }
        runBlocking {
            checkingId = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
            val now = Clock.System.now()
            transactions.insertTransaction(
                Transaction(accountId = checkingId, date = LocalDate(2026, 12, 1), amount = 50_000, createdAt = now, updatedAt = now)
            )
            accounts.notifyBalancesChanged()
        }
        vm = ForecastViewModel(accounts, scheduled, subscriptions, transactions) { today }
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetMain()
    }

    private fun schedule(amount: Long, next: LocalDate, frequency: TransactionFrequency = TransactionFrequency.MONTHLY) = runBlocking {
        scheduled.insertScheduledTransaction(
            ScheduledTransaction(
                accountId = checkingId, payeeId = null, categoryId = null, amount = amount, memo = "Rent",
                frequency = frequency, nextDate = next, endDate = null
            )
        )
    }

    @Test
    fun `a new schedule updates the forecast and flags the day the account goes negative`() = runBlocking<Unit> {
        vm.uiState.await { !it.isLoading }
        schedule(-80_000, LocalDate(2027, 1, 14))

        val state = vm.uiState.await { it.forecast?.accounts?.isNotEmpty() == true }
        val acct = state.forecast!!.accounts.single()
        assertEquals(50_000, acct.startingBalance)
        assertEquals(LocalDate(2027, 1, 14), acct.firstNegativeDate)
        assertEquals(-30_000, acct.endingBalance)
        assertEquals("Rent", acct.lines.single().event.description)
    }

    @Test
    fun `a longer horizon projects further ahead`() = runBlocking<Unit> {
        schedule(-1_000, LocalDate(2027, 1, 10))
        vm.uiState.await { it.forecast?.accounts?.singleOrNull()?.lines?.size == 1 }

        vm.setHorizon(90)

        val state = vm.uiState.await { it.horizonDays == 90 }
        assertEquals(LocalDate(2027, 4, 1), state.forecast!!.endDate)
        assertEquals(3, state.forecast!!.accounts.single().lines.size) // Jan 10, Feb 10, Mar 10
    }

    @Test
    fun `an app left open overnight moves the forecast to the new day`() = runBlocking<Unit> {
        schedule(-1_000, LocalDate(2027, 1, 10))
        vm.uiState.await { it.forecast?.startDate == LocalDate(2027, 1, 1) }

        today = LocalDate(2027, 1, 2)
        dispatcher.scheduler.advanceTimeBy(61_000)
        dispatcher.scheduler.runCurrent()

        vm.uiState.await { it.forecast?.startDate == LocalDate(2027, 1, 2) }
    }
}
