package com.financeapp.ui.subscriptions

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
import com.financeapp.db.schema.DetectedSubscriptions
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.SubscriptionStatus
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.subscriptions.SubscriptionDetector
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/** SubscriptionViewModel over the real SubscriptionRepositoryImpl with seeded detection rows. */
@OptIn(ExperimentalCoroutinesApi::class)
class SubscriptionViewModelStateTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var repo: SubscriptionRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var vm: SubscriptionViewModel

    /** Waits (event-driven, no sleeps) for the flow to emit a value matching [predicate]. */
    private suspend fun <T> Flow<T>.await(predicate: (T) -> Boolean): T = withTimeout(5.seconds) { first(predicate) }

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        val transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
        repo = SubscriptionRepositoryImpl(
            database, transactions, ScheduledTransactionRepositoryImpl(database, dispatcher), SubscriptionDetector(), dispatcher
        )
    }

    @AfterTest
    fun teardown() {
        if (::vm.isInitialized) vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private var seq = 0
    private fun seed(
        cadence: TransactionFrequency,
        medianCents: Long,
        status: SubscriptionStatus = SubscriptionStatus.CONFIRMED,
        isActive: Boolean = true,
        isPossible: Boolean = false
    ): Long = transaction(database) {
        seq++
        DetectedSubscriptions.insert {
            it[matchKey] = "name:sub$seq"; it[DetectedSubscriptions.cadence] = cadence.name; it[DetectedSubscriptions.status] = status.name
            it[medianAmount] = medianCents; it[minAmount] = medianCents; it[maxAmount] = medianCents
            it[isVariable] = false; it[occurrenceCount] = 4
            it[firstSeen] = 0L; it[lastSeen] = 0L; it[nextExpectedDate] = 0L
            it[confidence] = 80; it[DetectedSubscriptions.isActive] = isActive
            it[DetectedSubscriptions.isPossible] = isPossible
            it[createdAt] = 0L; it[updatedAt] = 0L
        }[DetectedSubscriptions.id].value.toLong()
    }

    // TODO 4.4: "possible" near-misses are listed apart and left out of the total until confirmed.
    @Test
    fun `possible subscriptions are listed separately and not counted in the total`() = runBlocking<Unit> {
        seed(TransactionFrequency.MONTHLY, 1_000)
        val maybe = seed(TransactionFrequency.MONTHLY, 3_000, status = SubscriptionStatus.CANDIDATE, isPossible = true)
        vm = SubscriptionViewModel(repo, payees)

        val state = vm.uiState.await { it.possible.isNotEmpty() }

        assertEquals(listOf(maybe), state.possible.map { it.id })
        assertEquals(1, state.subscriptions.size)
        assertEquals(1_000L, state.estimatedMonthlyCents)
    }

    @Test
    fun `confirming a possible subscription moves it into the list and the total`() = runBlocking<Unit> {
        seed(TransactionFrequency.MONTHLY, 1_000)
        val maybe = seed(TransactionFrequency.MONTHLY, 3_000, status = SubscriptionStatus.CANDIDATE, isPossible = true)
        vm = SubscriptionViewModel(repo, payees)
        vm.uiState.await { it.possible.isNotEmpty() }

        vm.confirm(maybe)

        val state = vm.uiState.await { it.possible.isEmpty() }
        assertEquals(2, state.subscriptions.size)
        assertEquals(4_000L, state.estimatedMonthlyCents)
    }

    @Test
    fun `dismissing a possible subscription hides it`() = runBlocking<Unit> {
        val maybe = seed(TransactionFrequency.MONTHLY, 3_000, status = SubscriptionStatus.CANDIDATE, isPossible = true)
        vm = SubscriptionViewModel(repo, payees)
        vm.uiState.await { it.possible.isNotEmpty() }

        vm.dismiss(maybe)

        val state = vm.uiState.await { it.possible.isEmpty() }
        assertTrue(state.subscriptions.isEmpty())
    }

    private suspend fun monthlyTotalFor(cadence: TransactionFrequency, medianCents: Long): Long {
        seed(cadence, medianCents)
        vm = SubscriptionViewModel(repo, payees)
        return vm.uiState.await { it.subscriptions.isNotEmpty() }.estimatedMonthlyCents
    }

    @Test
    fun `a weekly charge of 10 dollars is 43 dollars 33 a month`() = runBlocking<Unit> {
        assertEquals(4_333L, monthlyTotalFor(TransactionFrequency.WEEKLY, 1_000))
    }

    @Test
    fun `a biweekly charge of 10 dollars is 21 dollars 66 a month`() = runBlocking<Unit> {
        assertEquals(2_166L, monthlyTotalFor(TransactionFrequency.BIWEEKLY, 1_000))
    }

    @Test
    fun `a daily charge of 1 dollar is 30 dollars a month`() = runBlocking<Unit> {
        assertEquals(3_000L, monthlyTotalFor(TransactionFrequency.DAILY, 100))
    }

    @Test
    fun `a yearly charge of 119 dollars 88 is 9 dollars 99 a month`() = runBlocking<Unit> {
        assertEquals(999L, monthlyTotalFor(TransactionFrequency.YEARLY, 11_988))
    }

    @Test
    fun `a monthly charge counts at face value`() = runBlocking<Unit> {
        assertEquals(1_599L, monthlyTotalFor(TransactionFrequency.MONTHLY, 1_599))
    }

    @Test
    fun `inactive subscriptions are listed but excluded from the monthly total`() = runBlocking<Unit> {
        seed(TransactionFrequency.MONTHLY, 1_000)
        seed(TransactionFrequency.MONTHLY, 5_000, isActive = false)
        vm = SubscriptionViewModel(repo, payees)

        val state = vm.uiState.await { it.subscriptions.size == 2 }

        assertEquals(1_000L, state.estimatedMonthlyCents)
    }

    @Test
    fun `dismissing removes it from the list and from the monthly total`() = runBlocking<Unit> {
        seed(TransactionFrequency.MONTHLY, 1_000)
        val gym = seed(TransactionFrequency.MONTHLY, 4_000)
        vm = SubscriptionViewModel(repo, payees)
        vm.uiState.await { it.subscriptions.size == 2 }

        vm.dismiss(gym)

        val state = vm.uiState.await { it.subscriptions.size == 1 }
        assertEquals(1_000L, state.estimatedMonthlyCents)
        assertEquals(SubscriptionStatus.DISMISSED, repo.getSubscriptions().first().first { it.id == gym }.status)
    }

    @Test
    fun `showing dismissed lists them but still leaves them out of the total`() = runBlocking<Unit> {
        seed(TransactionFrequency.MONTHLY, 1_000)
        seed(TransactionFrequency.MONTHLY, 4_000, status = SubscriptionStatus.DISMISSED)
        vm = SubscriptionViewModel(repo, payees)
        vm.uiState.await { it.subscriptions.size == 1 }

        vm.toggleShowDismissed()

        val shown = vm.uiState.value
        assertTrue(shown.showDismissed)
        assertEquals(2, shown.subscriptions.size)
        assertEquals(1_000L, shown.estimatedMonthlyCents)

        vm.toggleShowDismissed()
        assertEquals(1, vm.uiState.value.subscriptions.size)
    }

    @Test
    fun `confirm writes CONFIRMED to the database`() = runBlocking<Unit> {
        val id = seed(TransactionFrequency.MONTHLY, 1_000, status = SubscriptionStatus.CANDIDATE)
        vm = SubscriptionViewModel(repo, payees)
        vm.uiState.await { it.subscriptions.isNotEmpty() }

        vm.confirm(id)

        assertEquals(SubscriptionStatus.CONFIRMED, vm.uiState.await { it.subscriptions.single().status == SubscriptionStatus.CONFIRMED }.subscriptions.single().status)
    }

    @Test
    fun `skipping the bridge offer clears it without creating a schedule`() = runBlocking<Unit> {
        val payeeId = payees.insertPayee(Payee(name = "Netflix"))
        val id = transaction(database) {
            DetectedSubscriptions.insert {
                it[matchKey] = "payee:$payeeId"; it[DetectedSubscriptions.payeeId] = payeeId.toInt()
                it[cadence] = "MONTHLY"; it[status] = "CANDIDATE"
                it[medianAmount] = 1_599; it[minAmount] = 1_599; it[maxAmount] = 1_599
                it[isVariable] = false; it[occurrenceCount] = 3; it[firstSeen] = 0L; it[lastSeen] = 0L
                it[nextExpectedDate] = 0L; it[confidence] = 80; it[isActive] = true; it[createdAt] = 0L; it[updatedAt] = 0L
            }[DetectedSubscriptions.id].value.toLong()
        }
        vm = SubscriptionViewModel(repo, payees)
        vm.uiState.await { it.subscriptions.isNotEmpty() }
        vm.confirm(id)
        vm.uiState.await { it.pendingBridge != null }

        vm.skipBridge()

        assertNull(vm.uiState.value.pendingBridge)
        assertNull(repo.getSubscriptions().first().single().scheduledTransactionId)
    }

    @Test
    fun `accepting the bridge with no pending offer does nothing`() = runBlocking<Unit> {
        vm = SubscriptionViewModel(repo, payees)

        vm.addScheduledForPending()

        assertNull(vm.uiState.value.pendingBridge)
    }

    @Test
    fun `the payee picker opens, closes, and closes after marking a payee`() = runBlocking<Unit> {
        val payeeId = payees.insertPayee(Payee(name = "Gym"))
        vm = SubscriptionViewModel(repo, payees)
        assertEquals(listOf("Gym"), vm.uiState.await { it.payees.isNotEmpty() }.payees.map { it.name })

        vm.openPayeePicker()
        assertTrue(vm.uiState.value.showPayeePicker)
        vm.closePayeePicker()
        assertFalse(vm.uiState.value.showPayeePicker)

        vm.openPayeePicker()
        vm.markPayeeAsSubscription(payeeId)
        assertFalse(vm.uiState.value.showPayeePicker)
        assertEquals(payeeId, vm.uiState.await { it.subscriptions.isNotEmpty() }.subscriptions.single().payeeId)
    }
}
