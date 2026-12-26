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
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.subscriptions.SubscriptionDetector
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/** "Track as scheduled" for a confirmed subscription: what schedule it creates. */
@OptIn(ExperimentalCoroutinesApi::class)
class SubscriptionBridgeTest {
    private lateinit var database: Database
    private lateinit var subscriptions: SubscriptionRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
        scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
        subscriptions = SubscriptionRepositoryImpl(database, transactions, scheduled, SubscriptionDetector(), dispatcher)
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private suspend fun charge(accountId: Long, payeeId: Long?, date: LocalDate, cents: Long, categoryId: Long? = null, name: String = "Netflix") =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = accountId, payeeId = payeeId, categoryId = categoryId, amount = cents, date = date, importedName = name
            )
        )

    @Test
    fun `the schedule posts the median charge as an outflow into the most recently used account and category`() = runBlocking<Unit> {
        val oldCard = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Old card"))
        val newCard = accounts.insertAccount(TestDataFactory.createTestAccount(name = "New card"))
        val streaming = CategoryRepositoryImpl(database, dispatcher)
            .insertCategory(TestDataFactory.createTestCategory(name = "Streaming", type = CategoryType.EXPENSE))
        val netflix = payees.insertPayee(Payee(name = "Netflix"))
        charge(oldCard, netflix, LocalDate(2026, 8, 12), -1_599)
        charge(oldCard, netflix, LocalDate(2026, 9, 12), -1_599)
        charge(newCard, netflix, LocalDate(2026, 10, 12), -1_599, categoryId = streaming)
        subscriptions.rescan()
        val sub = subscriptions.getSubscriptions().first().single()

        subscriptions.createScheduledFromSubscription(sub.id)

        val schedule = scheduled.getAllScheduledTransactions().first().single().scheduled
        assertEquals(-1_599L, schedule.amount)
        assertEquals(newCard, schedule.accountId)
        assertEquals(streaming, schedule.categoryId)
        assertEquals(netflix, schedule.payeeId)
        assertEquals(TransactionFrequency.MONTHLY, schedule.frequency)
    }

    @Test
    fun `a name-only subscription with no payee is not bridged`() = runBlocking<Unit> {
        val card = accounts.insertAccount(TestDataFactory.createTestAccount())
        listOf(8, 9, 10).forEach { m -> charge(card, null, LocalDate(2026, m, 3), -999, name = "SPOTIFY") }
        subscriptions.rescan()
        val sub = subscriptions.getSubscriptions().first().single()

        subscriptions.createScheduledFromSubscription(sub.id)

        assertTrue(scheduled.getAllScheduledTransactions().first().isEmpty())
        assertNull(subscriptions.getSubscriptions().first().single().scheduledTransactionId)
    }

    @Test
    fun `bridging an unknown subscription id does nothing`() = runBlocking<Unit> {
        subscriptions.createScheduledFromSubscription(12_345)

        assertTrue(scheduled.getAllScheduledTransactions().first().isEmpty())
    }

    @Test
    fun `a schedule created from a stale subscription starts no earlier than today`() = runBlocking<Unit> {
        val card = accounts.insertAccount(TestDataFactory.createTestAccount())
        val gym = payees.insertPayee(Payee(name = "Gym"))
        listOf(1, 2, 3).forEach { m -> charge(card, gym, LocalDate(2020, m, 15), -4_000, name = "Gym") }
        subscriptions.rescan()
        val sub = subscriptions.getSubscriptions().first().single()

        subscriptions.createScheduledFromSubscription(sub.id)

        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val schedule = scheduled.getAllScheduledTransactions().first().single().scheduled
        assertTrue(schedule.nextDate >= today, "schedule starts ${schedule.nextDate}, before today $today")
    }

    @Test
    fun `a refund, a transfer or an unrelated purchase doesn't decide the schedule's account and category`() = runBlocking<Unit> {
        val card = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Card"))
        val other = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Other card"))
        val categories = CategoryRepositoryImpl(database, dispatcher)
        val streaming = categories.insertCategory(TestDataFactory.createTestCategory(name = "Streaming", type = CategoryType.EXPENSE))
        val income = categories.insertCategory(TestDataFactory.createTestCategory(name = "Other Income", type = CategoryType.INCOME))
        val netflix = payees.insertPayee(Payee(name = "Netflix"))
        listOf(8, 9, 10).forEach { m -> charge(card, netflix, LocalDate(2026, m, 12), -1_599, categoryId = streaming) }
        subscriptions.rescan()
        charge(other, netflix, LocalDate(2026, 10, 14), 1_599, categoryId = income)
        charge(other, netflix, LocalDate(2026, 10, 16), -9_000, categoryId = income)
        val sub = subscriptions.getSubscriptions().first().single()

        subscriptions.createScheduledFromSubscription(sub.id)

        val schedule = scheduled.getAllScheduledTransactions().first().single().scheduled
        assertEquals(card, schedule.accountId)
        assertEquals(streaming, schedule.categoryId)
    }
}
