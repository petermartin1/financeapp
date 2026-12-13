package com.financeapp.data.repository

import com.financeapp.domain.model.AnnualBudget
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.BudgetPeriodConflictException
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.annualBudgetPaceToDate
import com.financeapp.domain.model.annualTotals
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.*

/** Annual budgets (TODO 4.6): a yearly amount for a category, measured year to date. */
@OptIn(ExperimentalCoroutinesApi::class)
class AnnualBudgetTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var budgets: BudgetRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private var accountId = 0L
    private var gifts = 0L
    private var travel = 0L

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        budgets = BudgetRepositoryImpl(database, dispatcher, transactions.transactionChanges)
        accounts = AccountRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        runBlocking {
            accountId = accounts.insertAccount(TestDataFactory.createTestAccount())
            gifts = category("Gifts")
            travel = category("Travel")
        }
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private suspend fun category(name: String, parentId: Long? = null) =
        categories.insertCategory(TestDataFactory.createTestCategory(name = name, type = CategoryType.EXPENSE, parentId = parentId))

    private suspend fun spend(categoryId: Long, cents: Long, date: LocalDate) =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, categoryId = categoryId, amount = -cents, date = date)
        )

    private suspend fun annual(categoryId: Long, year: Int, cents: Long) =
        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = categoryId, year = year, amount = cents))

    private suspend fun through(year: Int, month: Int) = budgets.getAnnualBudgetsWithSpending(year, month).first()

    // --- spending year to date ---

    @Test
    fun `spent counts from January 1 through the end of the viewed month, to the cent`() = runBlocking<Unit> {
        annual(gifts, 2026, 1_200_00)
        spend(gifts, 10_01, LocalDate(2025, 12, 31))  // last year: not counted
        spend(gifts, 100_00, LocalDate(2026, 1, 1))
        spend(gifts, 25_50, LocalDate(2026, 3, 15))
        spend(gifts, 7_77, LocalDate(2026, 4, 30))    // last day of the viewed month
        spend(gifts, 300_00, LocalDate(2026, 5, 1))   // after the viewed month: not counted

        val item = through(2026, 4).single()
        assertEquals(133_27, item.spent)
        assertEquals(1_200_00 - 133_27, item.remaining)
        assertEquals(4, item.throughMonth)
        assertEquals("Gifts", item.categoryName)
        assertEquals(433_27, through(2026, 12).single().spent)
    }

    @Test
    fun `a refund in a later month offsets an earlier purchase across the year`() = runBlocking<Unit> {
        annual(gifts, 2026, 500_00)
        spend(gifts, 200_00, LocalDate(2026, 1, 10))
        spend(gifts, -150_00, LocalDate(2026, 3, 2))  // refund

        assertEquals(50_00, through(2026, 3).single().spent)
        assertEquals(200_00, through(2026, 2).single().spent)
    }

    @Test
    fun `subcategory spending counts toward a parent's annual budget`() = runBlocking<Unit> {
        val flights = category("Flights", parentId = travel)
        annual(travel, 2026, 3_000_00)
        spend(flights, 640_00, LocalDate(2026, 2, 3))
        spend(travel, 60_00, LocalDate(2026, 2, 4))

        assertEquals(700_00, through(2026, 2).single().spent)
    }

    @Test
    fun `transfers are not spending`() = runBlocking<Unit> {
        annual(gifts, 2026, 500_00)
        val other = transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, amount = 80_00, date = LocalDate(2026, 1, 5))
        )
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, categoryId = gifts, amount = -80_00, date = LocalDate(2026, 1, 5), transferId = other)
        )
        assertEquals(0, through(2026, 1).single().spent)
    }

    @Test
    fun `only the viewed year's annual budgets are listed`() = runBlocking<Unit> {
        annual(gifts, 2025, 100_00)
        annual(gifts, 2026, 200_00)
        assertEquals(listOf(200_00L), through(2026, 6).map { it.budget.amount })
        assertTrue(through(2027, 1).isEmpty())
    }

    @Test
    fun `the flow updates when spending is added`() = runBlocking<Unit> {
        annual(gifts, 2026, 500_00)
        assertEquals(0, through(2026, 6).single().spent)
        spend(gifts, 12_34, LocalDate(2026, 6, 1))
        assertEquals(12_34, through(2026, 6).single().spent)
    }

    // --- saving ---

    @Test
    fun `setting an annual budget again for the same year updates the amount`() = runBlocking<Unit> {
        val id = annual(gifts, 2026, 100_00)
        assertEquals(id, annual(gifts, 2026, 250_00))
        assertEquals(250_00, budgets.getAnnualBudget(gifts, 2026)?.amount)
        budgets.deleteAnnualBudget(id)
        assertNull(budgets.getAnnualBudget(gifts, 2026))
    }

    @Test
    fun `a category budgeted by month that year cannot also get an annual budget, and vice versa`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, gifts, 50_00, 2026, 3))
        assertFailsWith<BudgetPeriodConflictException> { annual(gifts, 2026, 600_00) }
        assertNull(budgets.getAnnualBudget(gifts, 2026))
        annual(gifts, 2027, 600_00) // another year is fine

        annual(travel, 2026, 1_000_00)
        assertFailsWith<BudgetPeriodConflictException> {
            budgets.insertOrUpdateBudget(Budget(0, travel, 50_00, 2026, 7))
        }
        assertNull(budgets.getBudgetForCategoryAndMonth(travel, 2026, 7))
        budgets.insertOrUpdateBudget(Budget(0, travel, 50_00, 2025, 12)) // another year is fine
    }

    @Test
    fun `copying last month's budgets skips a category with an annual budget in the new year`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, gifts, 50_00, 2025, 12))
        budgets.insertOrUpdateBudget(Budget(0, travel, 70_00, 2025, 12))
        annual(gifts, 2026, 600_00)

        assertEquals(1, budgets.copyBudgets(2025, 12, 2026, 1))
        assertNull(budgets.getBudgetForCategoryAndMonth(gifts, 2026, 1))
        assertEquals(70_00, budgets.getBudgetForCategoryAndMonth(travel, 2026, 1)?.amount)
    }

    // --- totals and pace ---

    @Test
    fun `annual totals skip a budget whose parent also has an annual budget`() = runBlocking<Unit> {
        val flights = category("Flights", parentId = travel)
        annual(travel, 2026, 3_000_00)
        annual(flights, 2026, 1_000_00)
        annual(gifts, 2026, 500_00)
        spend(flights, 400_00, LocalDate(2026, 2, 3))
        spend(gifts, 10_00, LocalDate(2026, 2, 3))

        val items = through(2026, 2)
        assertTrue(items.single { it.budget.categoryId == flights }.rolledIntoParentBudget)
        assertFalse(items.single { it.budget.categoryId == travel }.rolledIntoParentBudget)
        val totals = items.annualTotals()
        assertEquals(3_500_00, totals.budgeted)
        assertEquals(410_00, totals.spent)
    }

    @Test
    fun `a monthly budget's parent with only an annual budget does not hide it from month totals`() = runBlocking<Unit> {
        val flights = category("Flights", parentId = travel)
        annual(travel, 2026, 3_000_00)
        budgets.insertOrUpdateBudget(Budget(0, flights, 100_00, 2026, 2))
        assertFalse(budgets.getBudgetsWithSpendingByMonth(2026, 2).first().single().rolledIntoParentBudget)
    }

    @Test
    fun `pace to date is the annual amount spread evenly over the days of the year`() {
        // A past or future month: through its last day. March 31 is day 90 of 365.
        assertEquals(1_200_00L * 90 / 365, annualBudgetPaceToDate(1_200_00, 2026, 3, today = LocalDate(2027, 1, 5)))
        // The current month: through today. March 15 is day 74.
        assertEquals(1_200_00L * 74 / 365, annualBudgetPaceToDate(1_200_00, 2026, 3, today = LocalDate(2026, 3, 15)))
        // A leap year's December ends at the full amount.
        assertEquals(1_000_01L, annualBudgetPaceToDate(1_000_01, 2024, 12, today = LocalDate(2030, 1, 1)))
        assertEquals(1_000_00L * 60 / 366, annualBudgetPaceToDate(1_000_00, 2024, 2, today = LocalDate(2030, 1, 1)))
        // No overflow on huge amounts, never more than the amount.
        val huge = Long.MAX_VALUE / 2
        val pace = annualBudgetPaceToDate(huge, 2026, 6, today = LocalDate(2027, 1, 1))
        assertTrue(pace in 0..huge)
        assertEquals(huge, annualBudgetPaceToDate(huge, 2026, 12, today = LocalDate(2027, 1, 1)))
    }

    @Test
    fun `the monthly pace is a twelfth of the annual amount`() = runBlocking<Unit> {
        annual(gifts, 2026, 1_000_00)
        assertEquals(83_33, through(2026, 1).single().monthlyPace)
    }

    // --- category delete and merge (FK enforcement is on) ---

    @Test
    fun `deleting a category deletes its annual budgets`() = runBlocking<Unit> {
        annual(gifts, 2026, 100_00)
        categories.deleteCategory(gifts)
        assertTrue(through(2026, 1).isEmpty())
    }

    @Test
    fun `merging a category moves its annual budget, adding to one the target already has`() = runBlocking<Unit> {
        annual(gifts, 2025, 100_00)
        annual(gifts, 2026, 200_00)
        annual(travel, 2026, 1_000_00)
        categories.deleteCategory(gifts, reassignTo = travel)

        assertEquals(100_00, budgets.getAnnualBudget(travel, 2025)?.amount)
        assertEquals(1_200_00, budgets.getAnnualBudget(travel, 2026)?.amount)
    }

    @Test
    fun `category usage counts annual budgets`() = runBlocking<Unit> {
        annual(gifts, 2026, 100_00)
        budgets.insertOrUpdateBudget(Budget(0, gifts, 5_00, 2025, 1))
        assertEquals(2, categories.getCategoryUsage(gifts).budgets)
    }
}
