package com.financeapp.ui.forecast

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.LoanRepositoryImpl
import com.financeapp.data.repository.ScheduledTransactionRepositoryImpl
import com.financeapp.data.repository.SubscriptionRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.LoanRateChange
import com.financeapp.domain.model.LoanTerms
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
    private lateinit var loans: LoanRepositoryImpl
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
        loans = LoanRepositoryImpl(database, dispatcher, onChanged = { scheduled.notifyScheduledTransactionsChanged() })
        vm = ForecastViewModel(accounts, scheduled, subscriptions, transactions, loans) { today }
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

    /** What the forecast takes from checking, once it is [expected] (or as it stands when that never comes). */
    private suspend fun payments(expected: List<Long>): List<Long> {
        fun ForecastUiState.amounts() = forecast?.accounts?.singleOrNull { it.account.id == checkingId }?.lines.orEmpty().map { it.event.amount }
        return runCatching { vm.uiState.await { it.amounts() == expected } }.getOrElse { vm.uiState.value }.amounts()
    }

    @Test
    fun `a loan's rate change inside the forecast changes the payments from its date on`() = runBlocking<Unit> { // TODO 1.11
        val loan = accounts.insertAccountWithOpeningBalance(
            TestDataFactory.createTestAccount(name = "Mortgage", type = AccountType.LOAN), -20_000_000L, LocalDate(2026, 1, 1)
        )
        loans.saveTerms(LoanTerms(loan, 6_000, 150_000L, 10, escrowCents = 10_000L))
        loans.schedulePayment(loan, checkingId, LocalDate(2027, 1, 10))
        vm.setHorizon(90)
        assertEquals(listOf(-160_000L, -160_000L, -160_000L), payments(listOf(-160_000L, -160_000L, -160_000L)))

        suspend fun change(date: LocalDate, payment: Long?) =
            loans.addRateChange(LoanRateChange(accountId = loan, effectiveDate = date, annualRateMilliPercent = 7_000, monthlyPaymentCents = payment))
        val february = change(LocalDate(2027, 2, 10), 162_000L)
        change(LocalDate(2027, 2, 20), null) // a new rate with the same payment
        assertEquals(listOf(-160_000L, -172_000L, -172_000L), payments(listOf(-160_000L, -172_000L, -172_000L)))
        change(LocalDate(2027, 3, 1), 170_000L)
        assertEquals(listOf(-160_000L, -172_000L, -180_000L), payments(listOf(-160_000L, -172_000L, -180_000L)))

        loans.deleteRateChange(february)
        assertEquals(listOf(-160_000L, -160_000L, -180_000L), payments(listOf(-160_000L, -160_000L, -180_000L)))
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
