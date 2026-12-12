package com.financeapp.ui.scheduled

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
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.TransactionFrequency
import kotlinx.datetime.LocalDate

/** Add / delete / skip / enter-due actions of ScheduledViewModel against real repositories. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScheduledViewModelActionsTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var vm: ScheduledViewModel
    private var accountId = 0L

    /** Waits (event-driven, no sleeps) for the flow to emit a value matching [predicate]. */
    private suspend fun <T> Flow<T>.await(predicate: (T) -> Boolean): T = withTimeout(5.seconds) { first(predicate) }

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        accountId = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount()) }
        vm = ScheduledViewModel(scheduled, transactions, accounts, PayeeRepositoryImpl(database, dispatcher))
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private suspend fun schedule(
        nextDate: LocalDate,
        endDate: LocalDate? = null,
        frequency: TransactionFrequency = TransactionFrequency.MONTHLY,
        amount: Long = -150_000,
        payeeId: Long? = null,
        categoryId: Long? = null
    ) = scheduled.insertScheduledTransaction(
        ScheduledTransaction(
            accountId = accountId, payeeId = payeeId, categoryId = categoryId, amount = amount, memo = "Rent",
            frequency = frequency, nextDate = nextDate, endDate = endDate
        )
    )

    private suspend fun nextDateOf(id: Long, predicate: (LocalDate?) -> Boolean): LocalDate? =
        scheduled.getAllScheduledTransactions()
            .await { list -> predicate(list.firstOrNull { it.scheduled.id == id }?.scheduled?.nextDate) }
            .firstOrNull { it.scheduled.id == id }?.scheduled?.nextDate

    @Test
    fun `the list shows active schedules from the repository`() = runBlocking<Unit> {
        schedule(LocalDate(2025, 1, 1), amount = -1_000)

        val state = vm.uiState.await { !it.isLoading && it.scheduledTransactions.isNotEmpty() }

        assertEquals(-1_000L, state.scheduledTransactions.single().scheduled.amount)
    }

    @Test
    fun `addScheduledTransaction persists every field as an active schedule`() = runBlocking<Unit> {
        vm.addScheduledTransaction(
            accountId = accountId, payeeId = null, categoryId = null, amount = -12_345, memo = "Insurance",
            frequency = TransactionFrequency.YEARLY, nextDate = LocalDate(2025, 2, 28), endDate = LocalDate(2030, 2, 28)
        )

        val s = scheduled.getAllScheduledTransactions().await { it.isNotEmpty() }.single().scheduled
        assertEquals(-12_345L, s.amount)
        assertEquals("Insurance", s.memo)
        assertEquals(TransactionFrequency.YEARLY, s.frequency)
        assertEquals(LocalDate(2025, 2, 28), s.nextDate)
        assertEquals(LocalDate(2030, 2, 28), s.endDate)
        assertTrue(s.isActive)
    }

    @Test
    fun `a typed payee name is matched to the existing payee or created`() = runBlocking<Unit> {
        val payees = PayeeRepositoryImpl(database, dispatcher)
        val landlord = payees.insertPayee(Payee(name = "Landlord"))

        vm.addScheduledTransaction(
            accountId = accountId, payeeId = null, categoryId = null, amount = -100_000, memo = null,
            frequency = TransactionFrequency.MONTHLY, nextDate = LocalDate(2031, 1, 1), endDate = null,
            payeeName = "  landlord "
        )
        vm.addScheduledTransaction(
            accountId = accountId, payeeId = null, categoryId = null, amount = -5_000, memo = null,
            frequency = TransactionFrequency.MONTHLY, nextDate = LocalDate(2031, 1, 1), endDate = null,
            payeeName = "Power Co"
        )

        val saved = scheduled.getAllScheduledTransactions().await { it.size == 2 }.map { it.scheduled }
        assertEquals(landlord, saved.single { it.amount == -100_000L }.payeeId)
        val powerId = saved.single { it.amount == -5_000L }.payeeId
        assertNotNull(powerId)
        assertEquals("Power Co", payees.getPayeeById(powerId)?.name)
    }

    @Test
    fun `deleteScheduledTransaction removes it`() = runBlocking<Unit> {
        val id = schedule(LocalDate(2025, 1, 1))

        vm.deleteScheduledTransaction(id)

        assertTrue(scheduled.getAllScheduledTransactions().await { it.isEmpty() }.isEmpty())
    }

    @Test
    fun `skipping a monthly schedule anchored on the 31st lands on Feb 28 and then returns to Mar 31`() = runBlocking<Unit> {
        val id = schedule(LocalDate(2025, 1, 31))

        vm.skipNextOccurrence(id)
        assertEquals(LocalDate(2025, 2, 28), nextDateOf(id) { it == LocalDate(2025, 2, 28) })

        vm.skipNextOccurrence(id)
        assertEquals(LocalDate(2025, 3, 31), nextDateOf(id) { it == LocalDate(2025, 3, 31) })
    }

    @Test
    fun `skipping a weekly schedule moves it exactly seven days`() = runBlocking<Unit> {
        val id = schedule(LocalDate(2024, 2, 26), frequency = TransactionFrequency.WEEKLY)

        vm.skipNextOccurrence(id)

        assertEquals(LocalDate(2024, 3, 4), nextDateOf(id) { it != LocalDate(2024, 2, 26) })
    }

    @Test
    fun `skipping past the end date deactivates the schedule instead of moving it`() = runBlocking<Unit> {
        val id = schedule(LocalDate(2025, 1, 15), endDate = LocalDate(2025, 2, 14))

        vm.skipNextOccurrence(id)

        assertTrue(scheduled.getAllScheduledTransactions().await { it.isEmpty() }.isEmpty())
        val s = assertNotNull(scheduled.getScheduledTransactionById(id))
        assertFalse(s.isActive)
        assertEquals(LocalDate(2025, 1, 15), s.nextDate)
    }

    @Test
    fun `skipping onto the end date itself keeps the schedule active`() = runBlocking<Unit> {
        val id = schedule(LocalDate(2025, 1, 15), endDate = LocalDate(2025, 2, 15))

        vm.skipNextOccurrence(id)

        assertEquals(LocalDate(2025, 2, 15), nextDateOf(id) { it == LocalDate(2025, 2, 15) })
        assertTrue(assertNotNull(scheduled.getScheduledTransactionById(id)).isActive)
    }

    @Test
    fun `enter due posts each past occurrence up to the end date and then deactivates`() = runBlocking<Unit> {
        val payeeId = PayeeRepositoryImpl(database, dispatcher).insertPayee(Payee(name = "Landlord"))
        val categoryId = CategoryRepositoryImpl(database, dispatcher)
            .insertCategory(TestDataFactory.createTestCategory(name = "Rent", type = CategoryType.EXPENSE))
        val id = schedule(
            LocalDate(2024, 1, 15), endDate = LocalDate(2024, 3, 15), payeeId = payeeId, categoryId = categoryId
        )

        vm.enterDueTransactions().join()

        val posted = transactions.getTransactionsByAccount(accountId).first().sortedBy { it.date }
        assertEquals(listOf(LocalDate(2024, 1, 15), LocalDate(2024, 2, 15), LocalDate(2024, 3, 15)), posted.map { it.date })
        assertTrue(posted.all { it.amount == -150_000L && it.payeeId == payeeId && it.categoryId == categoryId })
        assertTrue(posted.none { it.isCleared }, "posted entries are uncleared until the bank confirms them")
        assertEquals(-450_000L, accounts.getAccountBalance(accountId))
        assertFalse(assertNotNull(scheduled.getScheduledTransactionById(id)).isActive)
        assertEquals(3, vm.uiState.value.lastEnteredCount)
    }

    @Test
    fun `running enter due twice never double-posts`() = runBlocking<Unit> {
        schedule(LocalDate(2024, 1, 15), endDate = LocalDate(2024, 2, 15))

        vm.enterDueTransactions().join()
        vm.enterDueTransactions().join()

        assertEquals(2, transactions.getTransactionsByAccount(accountId).first().size)
        assertEquals(0, vm.uiState.value.lastEnteredCount)
    }

    @Test
    fun `enter due with nothing due reports zero and clearing resets the message`() = runBlocking<Unit> {
        schedule(LocalDate(2999, 1, 1))

        vm.enterDueTransactions().join()
        assertEquals(0, vm.uiState.value.lastEnteredCount)
        assertTrue(transactions.getTransactionsByAccount(accountId).first().isEmpty())

        vm.clearEnteredCount()
        assertNull(vm.uiState.value.lastEnteredCount)
    }
}
