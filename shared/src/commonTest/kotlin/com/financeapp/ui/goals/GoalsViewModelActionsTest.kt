package com.financeapp.ui.goals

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
import com.financeapp.domain.model.AccountType
import com.financeapp.ui.error.AppErrorBus
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart

/** Create / update / archive / delete through GoalsViewModel, persisted by the real GoalRepositoryImpl. */
@OptIn(ExperimentalCoroutinesApi::class)
class GoalsViewModelActionsTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var goals: GoalRepositoryImpl
    private lateinit var vm: GoalsViewModel
    private var savingsId = 0L

    /** Waits (event-driven, no sleeps) for the flow to emit a value matching [predicate]. */
    private suspend fun <T> Flow<T>.await(predicate: (T) -> Boolean): T = withTimeout(5.seconds) { first(predicate) }

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        goals = GoalRepositoryImpl(database, accounts, dispatcher)
        savingsId = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = "Savings", type = AccountType.SAVINGS)) }
        vm = GoalsViewModel(goals, accounts)
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    @Test
    fun `createGoal stores the exact target and deadline`() = runBlocking<Unit> {
        vm.createGoal("Emergency fund", 1_000_000_00L, savingsId, 1_767_225_600_000L)

        val goal = vm.uiState.await { it.goals.isNotEmpty() }.goals.single().goal
        assertEquals("Emergency fund", goal.name)
        assertEquals(1_000_000_00L, goal.targetAmountCents)
        assertEquals(savingsId, goal.accountId)
        assertEquals(1_767_225_600_000L, goal.deadlineMs)
    }

    @Test
    fun `a rejected goal is reported to the user instead of failing silently`() = runBlocking<Unit> {
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5.seconds) { AppErrorBus.messages.first() } }

        vm.createGoal("   ", 50_000, savingsId, null)

        assertTrue(message.await().startsWith("Couldn't create the goal"), message.await())
        assertTrue(goals.getGoalsWithProgress().first().isEmpty())
    }

    @Test
    fun `updateGoal can unlink the account and clear the deadline`() = runBlocking<Unit> {
        val id = goals.createGoal("Car", 2_000_000, savingsId, 1_800_000_000_000L)

        vm.updateGoal(id, "New car", 2_500_000, null, null)

        val goal = vm.uiState.await { it.goals.singleOrNull()?.goal?.name == "New car" }.goals.single().goal
        assertEquals(2_500_000L, goal.targetAmountCents)
        assertNull(goal.accountId)
        assertNull(goal.deadlineMs)
    }

    @Test
    fun `archiving hides the goal and unarchiving brings it back`() = runBlocking<Unit> {
        val id = goals.createGoal("Trip", 300_000, savingsId, null)
        vm.uiState.await { it.goals.isNotEmpty() }

        vm.setArchived(id, true)
        vm.uiState.await { it.goals.isEmpty() }

        vm.setArchived(id, false)
        assertEquals(listOf(id), vm.uiState.await { it.goals.isNotEmpty() }.goals.map { it.goal.id })
    }

    @Test
    fun `deleteGoal removes the row`() = runBlocking<Unit> {
        val id = goals.createGoal("Trip", 300_000, savingsId, null)
        vm.uiState.await { it.goals.isNotEmpty() }

        vm.deleteGoal(id)

        vm.uiState.await { it.goals.isEmpty() }
        assertTrue(goals.getGoalsWithProgress().first().isEmpty())
    }

    @Test
    fun `parseDollarsToCents rejects amounts that would overflow cents`() {
        assertNull(GoalsViewModel.parseDollarsToCents("92233720368547758"))
        assertNull(GoalsViewModel.parseDollarsToCents("99999999999999999999"))
    }

    @Test
    fun `parseDollarsToCents accepts the largest representable dollar amount`() {
        assertEquals(9_223_372_036_854_775_799L, GoalsViewModel.parseDollarsToCents("92233720368547757.99"))
    }

    @Test
    fun `parseDollarsToCents trims whitespace and accepts ten million dollars`() {
        assertEquals(1_000_000_000L, GoalsViewModel.parseDollarsToCents("  10,000,000.00 "))
    }
}
