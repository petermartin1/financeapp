package com.financeapp.data.repository

import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.GoalRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class GoalRepositoryTest {
    private lateinit var database: Database
    private lateinit var goals: GoalRepository
    private lateinit var accounts: AccountRepository
    private lateinit var transactions: TransactionRepository
    private var accountId: Long = 0
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        goals = GoalRepositoryImpl(database, accounts, dispatcher)
        accountId = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = "Vacation Savings")) }
    }

    @AfterTest
    fun teardown() = database.clearAllTables()

    @Test
    fun `created goal round-trips with account name and zero progress`() = runTest {
        goals.createGoal("Hawaii", 500_000, accountId, deadlineMs = null)
        val list = goals.getGoalsWithProgress().first()
        assertEquals(1, list.size)
        val g = list.single()
        assertEquals("Hawaii", g.goal.name)
        assertEquals(500_000, g.goal.targetAmountCents)
        assertEquals(accountId, g.goal.accountId)
        assertEquals("Vacation Savings", g.accountName)
        assertEquals(0, g.progress.currentCents)
        assertEquals(0, g.progress.percent)
        assertFalse(g.goal.archived)
    }

    @Test
    fun `progress reflects the linked account balance`() = runTest {
        goals.createGoal("Hawaii", 100_000, accountId, deadlineMs = null)
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = 25_000)
        )
        accounts.notifyBalancesChanged()
        val g = goals.getGoalsWithProgress().first().single()
        assertEquals(25_000, g.progress.currentCents)
        assertEquals(25, g.progress.percent)
        assertEquals(75_000, g.progress.remainingCents)
    }

    @Test
    fun `createGoal rejects blank name and non-positive target`() = runTest {
        assertFailsWith<IllegalArgumentException> { goals.createGoal("  ", 100, accountId, null) }
        assertFailsWith<IllegalArgumentException> { goals.createGoal("X", 0, accountId, null) }
        assertFailsWith<IllegalArgumentException> { goals.createGoal("X", -5, accountId, null) }
    }

    @Test
    fun `updateGoal changes fields and returns false for missing id`() = runTest {
        val id = goals.createGoal("Hawaii", 100_000, accountId, deadlineMs = null)
        assertTrue(goals.updateGoal(id, "Maui", 200_000, accountId, deadlineMs = 1_800_000_000_000))
        val g = goals.getGoalsWithProgress().first().single()
        assertEquals("Maui", g.goal.name)
        assertEquals(200_000, g.goal.targetAmountCents)
        assertEquals(1_800_000_000_000, g.goal.deadlineMs)
        assertFalse(goals.updateGoal(9999, "Nope", 100, accountId, null))
    }

    @Test
    fun `setArchived flips the flag and delete removes the row`() = runTest {
        val id = goals.createGoal("Hawaii", 100_000, accountId, deadlineMs = null)
        assertTrue(goals.setArchived(id, true))
        assertTrue(goals.getGoalsWithProgress().first().single().goal.archived)
        assertTrue(goals.deleteGoal(id))
        assertTrue(goals.getGoalsWithProgress().first().isEmpty())
        assertFalse(goals.deleteGoal(id), "second delete is a no-op returning false")
        assertFalse(goals.setArchived(id, false), "archiving a missing id returns false")
    }

    @Test
    fun `deleting the linked account unlinks the goal instead of failing or deleting it`() = runTest {
        val doomedAccountId = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Doomed"))
        val id = goals.createGoal("Orphan-to-be", 100_000, doomedAccountId, deadlineMs = null)

        accounts.deleteAccount(doomedAccountId)   // FK enforcement is ON: must not throw
        goals.notifyGoalsChanged()

        val g = goals.getGoalsWithProgress().first().single { it.goal.id == id }
        assertNull(g.goal.accountId, "goal must be unlinked, not deleted")
        assertNull(g.accountName)
        assertEquals(0, g.progress.currentCents)
        assertNull(g.progress.onTrack)
    }
    @Test
    fun `a goal on a closed account keeps the account name and is flagged closed`() = runTest {
        val closedId = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Old Savings"))
        val id = goals.createGoal("Car", 100_000, closedId, deadlineMs = null)

        accounts.updateAccount(accounts.getAccountById(closedId)!!.copy(isActive = false))
        goals.notifyGoalsChanged()

        val g = goals.getGoalsWithProgress().first().single { it.goal.id == id }
        assertEquals(closedId, g.goal.accountId, "still linked")
        assertEquals("Old Savings", g.accountName)
        assertTrue(g.accountClosed)
    }

    @Test
    fun `a goal on an open account is not flagged closed`() = runTest {
        goals.createGoal("Hawaii", 100_000, accountId, deadlineMs = null)
        assertFalse(goals.getGoalsWithProgress().first().single().accountClosed)
    }

    @Test
    fun `goal on an investment account counts its holdings, like net worth (TODO 0_22)`() = runTest {
        val investments = InvestmentRepositoryImpl(database, dispatcher)
        val goalsWithHoldings = GoalRepositoryImpl(database, accounts, dispatcher, investmentRepository = investments)
        val brokerageId = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage"))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = brokerageId, amount = 100_000))
        // Priced holding: 10 shares at $100 = $1,000 market value (cost $800).
        investments.addHoldingPurchase(brokerageId, "AAPL", null, 10.0, 80_000, 0L, null, null)
        investments.updatePrice("AAPL", 10_000, 1L)
        // Unpriced holding counts at cost basis, never $0.
        investments.addHoldingPurchase(brokerageId, "ZZZ", null, 1.0, 50_000, 0L, null, null)
        // A holding in another account must not count.
        investments.addHoldingPurchase(accountId, "MSFT", null, 1.0, 70_000, 0L, null, null)
        accounts.notifyBalancesChanged()
        goalsWithHoldings.createGoal("Retire", 1_000_000, brokerageId, deadlineMs = null)

        val g = goalsWithHoldings.getGoalsWithProgress().first().single()
        assertEquals(100_000 + 100_000 + 50_000, g.progress.currentCents)
        assertEquals(25, g.progress.percent)
    }

    @Test
    fun `goal progress refreshes when a holding is added (TODO 0_22)`() = runTest {
        val investments = InvestmentRepositoryImpl(database, dispatcher)
        val goalsWithHoldings = GoalRepositoryImpl(database, accounts, dispatcher, investmentRepository = investments)
        goalsWithHoldings.createGoal("Retire", 100_000, accountId, deadlineMs = null)
        assertEquals(0, goalsWithHoldings.getGoalsWithProgress().first().single().progress.currentCents)
        investments.addHoldingPurchase(accountId, "AAPL", null, 1.0, 40_000, 0L, null, null)
        assertEquals(40_000, goalsWithHoldings.getGoalsWithProgress().first().single().progress.currentCents)
    }
}
