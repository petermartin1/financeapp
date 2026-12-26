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
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.BudgetWithSpending
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.SplitItem
import kotlinx.datetime.LocalDate
import kotlin.test.Ignore

/** Edge cases of budget "spent": month boundaries, zero budgets, uncategorized lines, refunds. */
@OptIn(ExperimentalCoroutinesApi::class)
class BudgetRepositoryEdgeCaseTest {
    private lateinit var database: Database
    private lateinit var budgets: BudgetRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private var accountId = 0L
    private var groceries = 0L
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        budgets = BudgetRepositoryImpl(database, dispatcher, transactions.transactionChanges)
        accounts = AccountRepositoryImpl(database, dispatcher)
        tags = TagRepositoryImpl(database, dispatcher)
        runBlocking {
            accountId = accounts.insertAccount(TestDataFactory.createTestAccount())
            groceries = CategoryRepositoryImpl(database, dispatcher)
                .insertCategory(TestDataFactory.createTestCategory(name = "Groceries"))
        }
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private suspend fun spend(date: LocalDate, cents: Long, categoryId: Long? = groceries) =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, categoryId = categoryId, amount = cents, date = date)
        )

    private suspend fun budgetFor(year: Int, month: Int): BudgetWithSpending =
        budgets.getBudgetsWithSpendingByMonth(year, month).first().single()

    @Test
    fun `spending on the leap day counts in February, not March`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, groceries, 50_000, 2024, 2))
        budgets.insertOrUpdateBudget(Budget(0, groceries, 50_000, 2024, 3))
        spend(LocalDate(2024, 2, 29), -1_234)

        assertEquals(1_234L, budgetFor(2024, 2).spent)
        assertEquals(0L, budgetFor(2024, 3).spent)
    }

    @Test
    fun `the first of the next month and the last of the prior month are outside the month`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, groceries, 50_000, 2024, 2))
        spend(LocalDate(2024, 1, 31), -100)
        spend(LocalDate(2024, 2, 1), -200)
        spend(LocalDate(2024, 3, 1), -400)

        assertEquals(200L, budgetFor(2024, 2).spent)
    }

    @Test
    fun `December spending is bounded by January 1 of the next year`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, groceries, 50_000, 2024, 12))
        spend(LocalDate(2024, 12, 31), -700)
        spend(LocalDate(2025, 1, 1), -900)

        assertEquals(700L, budgetFor(2024, 12).spent)
    }

    @Test
    fun `a zero budget reports 0 percent used instead of dividing by zero`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, groceries, 0, 2025, 5))
        spend(LocalDate(2025, 5, 3), -2_500)

        val b = budgetFor(2025, 5)
        assertEquals(2_500L, b.spent)
        assertEquals(-2_500L, b.remaining)
        assertEquals(0, b.percentUsed)
    }

    @Test
    fun `percent used truncates rather than rounds up`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, groceries, 30_000, 2025, 5))
        spend(LocalDate(2025, 5, 3), -9_999)

        assertEquals(33, budgetFor(2025, 5).percentUsed)
    }

    @Test
    fun `uncategorized spending counts toward no budget`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, groceries, 10_000, 2025, 5))
        spend(LocalDate(2025, 5, 3), -4_000, categoryId = null)

        assertEquals(0L, budgetFor(2025, 5).spent)
    }

    @Test
    fun `an uncategorized split line is skipped while its categorized sibling counts`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, groceries, 10_000, 2025, 5))
        val id = spend(LocalDate(2025, 5, 3), -5_000)
        tags.setSplitsForTransaction(
            id,
            listOf(
                SplitItem(transactionId = id, categoryId = groceries, amount = -3_000, memo = null),
                SplitItem(transactionId = id, categoryId = null, amount = -2_000, memo = null)
            )
        )

        assertEquals(3_000L, budgetFor(2025, 5).spent)
    }

    @Test
    fun `a month with spending but no budgets yields no rows`() = runBlocking<Unit> {
        spend(LocalDate(2025, 5, 3), -4_000)

        assertTrue(budgets.getBudgetsWithSpendingByMonth(2025, 5).first().isEmpty())
    }

    @Test
    fun `a refund in the same category reduces spent`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, groceries, 20_000, 2025, 5))
        spend(LocalDate(2025, 5, 3), -20_000)
        spend(LocalDate(2025, 5, 9), 20_000)

        val b = budgetFor(2025, 5)
        assertEquals(0L, b.spent)
        assertEquals(20_000L, b.remaining)
        assertEquals(0, b.percentUsed)
    }

    @Test
    fun `a refund larger than the month's purchases never makes spent negative`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, groceries, 20_000, 2025, 5))
        spend(LocalDate(2025, 5, 3), -5_000)
        spend(LocalDate(2025, 5, 9), 8_000)

        assertTrue(budgetFor(2025, 5).spent >= 0)
    }

    @Test
    fun `a transfer subcategory doesn't count toward its expense parent's budgets`() = runBlocking<Unit> {
        val categories = CategoryRepositoryImpl(database, dispatcher)
        val debt = categories.insertCategory(TestDataFactory.createTestCategory(name = "Debt", type = CategoryType.EXPENSE))
        val payment = categories.insertCategory(TestDataFactory.createTestCategory(name = "Card payment", type = CategoryType.TRANSFER, parentId = debt))
        val account = AccountRepositoryImpl(database, dispatcher).insertAccount(TestDataFactory.createTestAccount())
        val txns = TransactionRepositoryImpl(database, dispatcher)
        listOf(debt to -1_000L, payment to -50_000L).forEach { (category, amount) ->
            txns.insertTransaction(TestDataFactory.createTestTransaction(accountId = account, amount = amount, categoryId = category, date = LocalDate(2026, 3, 5)))
        }
        val repo = BudgetRepositoryImpl(database, dispatcher)
        repo.insertOrUpdateBudget(com.financeapp.domain.model.Budget(0, debt, 10_000, 2026, 3))
        repo.insertOrUpdateAnnualBudget(com.financeapp.domain.model.AnnualBudget(categoryId = debt, year = 2025, amount = 10_000))

        assertEquals(1_000L, repo.getBudgetsWithSpendingByMonth(2026, 3).first().single().spent)
    }
}
