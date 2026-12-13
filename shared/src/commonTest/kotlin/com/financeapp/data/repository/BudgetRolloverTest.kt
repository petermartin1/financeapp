package com.financeapp.data.repository

import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.BudgetWithSpending
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.monthTotals
import com.financeapp.test.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.SqlLogger
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.statements.StatementContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import kotlin.test.*

/**
 * Budget rollover (TODO 4.1): a budget marked "roll over" carries its unspent (or overspent) amount
 * into the same category's budget next month, envelope style.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BudgetRolloverTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var budgets: BudgetRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private var accountId = 0L
    private var groceries = 0L

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        budgets = BudgetRepositoryImpl(database, dispatcher, transactions.transactionChanges)
        runBlocking {
            accountId = AccountRepositoryImpl(database, dispatcher).insertAccount(TestDataFactory.createTestAccount())
            groceries = CategoryRepositoryImpl(database, dispatcher)
                .insertCategory(TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE))
        }
    }

    @AfterTest
    fun teardown() {
        database.clearAllTables()
    }

    private suspend fun budget(year: Int, month: Int, cents: Long, rollover: Boolean = false, categoryId: Long = groceries) =
        budgets.insertOrUpdateBudget(Budget(0, categoryId, cents, year, month, rollover = rollover))

    private suspend fun spend(date: LocalDate, cents: Long, categoryId: Long = groceries) {
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, categoryId = categoryId, amount = -cents, date = date)
        )
    }

    private suspend fun row(year: Int, month: Int, categoryId: Long = groceries): BudgetWithSpending =
        budgets.getBudgetsWithSpendingByMonth(year, month).first().single { it.budget.categoryId == categoryId }

    @Test
    fun `the rollover flag is saved and can be switched off`() = runTest {
        val id = budget(2025, 1, 10_000, rollover = true)
        assertTrue(budgets.getBudgetById(id)!!.rollover)

        budgets.updateBudget(budgets.getBudgetById(id)!!.copy(rollover = false))
        assertFalse(budgets.getBudgetById(id)!!.rollover)

        budgets.insertOrUpdateBudget(Budget(0, groceries, 12_000, 2025, 1, rollover = true))
        assertEquals(12_000L, budgets.getBudgetById(id)!!.amount)
        assertTrue(budgets.getBudgetById(id)!!.rollover)
    }

    @Test
    fun `without rollover nothing carries into next month`() = runTest {
        budget(2025, 1, 50_000)
        spend(LocalDate(2025, 1, 10), 30_000)
        budget(2025, 2, 50_000)

        val feb = row(2025, 2)
        assertEquals(0L, feb.carryover)
        assertEquals(50_000L, feb.remaining)
    }

    @Test
    fun `unspent money rolls into next month's budget`() = runTest {
        budget(2025, 1, 50_000, rollover = true)
        spend(LocalDate(2025, 1, 10), 30_000)
        budget(2025, 2, 50_000)
        spend(LocalDate(2025, 2, 3), 35_000)

        val feb = row(2025, 2)
        assertEquals(20_000L, feb.carryover)
        assertEquals(70_000L, feb.available)
        assertEquals(35_000L, feb.remaining)
        assertEquals(50, feb.percentUsed)
    }

    @Test
    fun `overspending rolls forward as a negative carryover`() = runTest {
        budget(2025, 1, 10_000, rollover = true)
        spend(LocalDate(2025, 1, 10), 15_050)
        budget(2025, 2, 50_000)

        val feb = row(2025, 2)
        assertEquals(-5_050L, feb.carryover)
        assertEquals(44_950L, feb.remaining)
    }

    @Test
    fun `carryover accumulates over consecutive rollover months`() = runTest {
        budget(2025, 1, 10_000, rollover = true)              // 100 left
        budget(2025, 2, 10_000, rollover = true)
        spend(LocalDate(2025, 2, 14), 5_000)                   // 100 + 100 - 50 = 150 left
        budget(2025, 3, 10_000)

        assertEquals(10_000L, row(2025, 2).carryover)
        assertEquals(15_000L, row(2025, 3).carryover)
        assertEquals(25_000L, row(2025, 3).remaining)
    }

    @Test
    fun `the chain stops at a month without a budget or without rollover`() = runTest {
        budget(2025, 1, 10_000, rollover = true)
        // no February budget
        budget(2025, 3, 10_000, rollover = false)
        budget(2025, 4, 10_000)

        assertEquals(0L, row(2025, 3).carryover)
        assertEquals(0L, row(2025, 4).carryover)
    }

    @Test
    fun `a rollover month still receives its own carry even if it stops passing it on`() = runTest {
        budget(2025, 1, 10_000, rollover = true)
        budget(2025, 2, 10_000, rollover = false)
        budget(2025, 3, 10_000)

        assertEquals(10_000L, row(2025, 2).carryover)
        assertEquals(0L, row(2025, 3).carryover)
    }

    @Test
    fun `rollover crosses the year boundary`() = runTest {
        budget(2024, 12, 10_000, rollover = true)
        spend(LocalDate(2024, 12, 31), 2_500)
        budget(2025, 1, 10_000)

        assertEquals(7_500L, row(2025, 1).carryover)
    }

    @Test
    fun `carryover is per category`() = runTest {
        val dining = CategoryRepositoryImpl(database, dispatcher)
            .insertCategory(TestDataFactory.createTestCategory(name = "Dining", type = CategoryType.EXPENSE))
        budget(2025, 1, 10_000, rollover = true)
        budget(2025, 2, 10_000)
        budget(2025, 2, 20_000, categoryId = dining)

        assertEquals(10_000L, row(2025, 2).carryover)
        assertEquals(0L, row(2025, 2, dining).carryover)
    }

    @Test
    fun `an overspent carry with no new spending is over budget`() = runTest {
        budget(2025, 1, 10_000, rollover = true)
        spend(LocalDate(2025, 1, 10), 30_000)
        budget(2025, 2, 10_000)

        val feb = row(2025, 2)
        assertEquals(-10_000L, feb.remaining)
        assertTrue(feb.percentUsed >= 100)
    }

    @Test
    fun `month totals include carryover`() = runTest {
        budget(2025, 1, 10_000, rollover = true)
        budget(2025, 2, 10_000)
        spend(LocalDate(2025, 2, 1), 4_000)

        val totals = budgets.getBudgetsWithSpendingByMonth(2025, 2).first().monthTotals()
        assertEquals(10_000L, totals.budgeted)
        assertEquals(10_000L, totals.carryover)
        assertEquals(4_000L, totals.spent)
        assertEquals(16_000L, totals.remaining)
    }

    @Test
    fun `a long rollover chain is read in a fixed number of queries`() = runTest {
        // TODO 7.1: each month of the chain used to run its own spending query, so five years of
        // rolling budgets took about a second to open. The count must not grow with the chain.
        var start = LocalDate(2023, 1, 1)
        repeat(24) {
            budget(start.year, start.monthNumber, 10_000, rollover = true)
            spend(LocalDate(start.year, start.monthNumber, 5), 9_000)
            start = start.plus(1, DateTimeUnit.MONTH)
        }
        budget(2025, 1, 10_000)

        var statements = 0
        val counting = Database.connect(
            url = database.url,
            driver = "org.h2.Driver",
            databaseConfig = DatabaseConfig {
                sqlLogger = object : SqlLogger {
                    override fun log(context: StatementContext, transaction: Transaction) { statements++ }
                }
            }
        )
        val jan = BudgetRepositoryImpl(counting, dispatcher, transactions.transactionChanges)
            .getBudgetsWithSpendingByMonth(2025, 1).first().single()

        assertEquals(24 * 1_000L, jan.carryover)
        assertTrue(statements <= 6, "expected a fixed handful of queries, ran $statements")
    }
}
