package com.financeapp.data.repository

import com.financeapp.domain.model.AnnualBudget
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
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.TransactionFrequency
import kotlinx.datetime.LocalDate

/** What deleting a category does to everything that references it (FK enforcement is on). */
@OptIn(ExperimentalCoroutinesApi::class)
class CategoryDeleteCascadeTest {
    private lateinit var database: Database
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var budgets: BudgetRepositoryImpl
    private lateinit var scheduled: ScheduledTransactionRepositoryImpl
    private var accountId = 0L
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        categories = CategoryRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        tags = TagRepositoryImpl(database, dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
        budgets = BudgetRepositoryImpl(database, dispatcher, transactions.transactionChanges)
        scheduled = ScheduledTransactionRepositoryImpl(database, dispatcher)
        accountId = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount()) }
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private suspend fun category(name: String, parentId: Long? = null) =
        categories.insertCategory(TestDataFactory.createTestCategory(name = name, type = CategoryType.EXPENSE, parentId = parentId))

    @Test
    fun `subcategories survive their parent's deletion as top-level categories`() = runBlocking<Unit> {
        val housing = category("Housing")
        val rent = category("Rent", parentId = housing)

        categories.deleteCategory(housing)

        val survivor = assertNotNull(categories.getCategoryById(rent))
        assertNull(survivor.parentId)
        assertNull(categories.getCategoryById(housing))
    }

    @Test
    fun `transactions in the category become uncategorized but keep their amount`() = runBlocking<Unit> {
        val dining = category("Dining")
        val id = transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, categoryId = dining, amount = -4_321)
        )

        categories.deleteCategory(dining)

        val txn = assertNotNull(transactions.getTransactionById(id))
        assertNull(txn.categoryId)
        assertEquals(-4_321L, txn.amount)
        assertEquals(-4_321L, accounts.getAccountBalance(accountId))
    }

    @Test
    fun `split lines in the category become uncategorized and still sum to the parent`() = runBlocking<Unit> {
        val dining = category("Dining")
        val fuel = category("Fuel")
        val id = transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, amount = -10_000))
        tags.setSplitsForTransaction(
            id,
            listOf(
                SplitItem(transactionId = id, categoryId = dining, amount = -6_000, memo = null),
                SplitItem(transactionId = id, categoryId = fuel, amount = -4_000, memo = null)
            )
        )

        categories.deleteCategory(dining)

        val lines = tags.getSplitsForTransaction(id).associateBy { it.amount }
        assertNull(lines.getValue(-6_000).categoryId)
        assertEquals(fuel, lines.getValue(-4_000).categoryId)
        assertEquals(-10_000L, lines.values.sumOf { it.amount })
    }

    @Test
    fun `a payee's default category and a schedule's category are cleared`() = runBlocking<Unit> {
        val gym = category("Gym")
        val payeeId = payees.insertPayee(Payee(name = "Planet Fitness", defaultCategoryId = gym))
        val scheduleId = scheduled.insertScheduledTransaction(
            ScheduledTransaction(
                accountId = accountId, payeeId = payeeId, categoryId = gym, amount = -2_500, memo = null,
                frequency = TransactionFrequency.MONTHLY, nextDate = LocalDate(2025, 1, 1), endDate = null
            )
        )

        categories.deleteCategory(gym)

        assertNull(payees.getPayeeById(payeeId)?.defaultCategoryId)
        val schedule = assertNotNull(scheduled.getScheduledTransactionById(scheduleId))
        assertNull(schedule.categoryId)
        assertEquals(payeeId, schedule.payeeId)
    }

    @Test
    fun `only the deleted category's budgets are removed`() = runBlocking<Unit> {
        val dining = category("Dining")
        val fuel = category("Fuel")
        budgets.insertOrUpdateBudget(Budget(0, dining, 30_000, 2025, 1))
        budgets.insertOrUpdateBudget(Budget(0, dining, 30_000, 2025, 2))
        budgets.insertOrUpdateBudget(Budget(0, fuel, 15_000, 2025, 1))

        categories.deleteCategory(dining)

        assertNull(budgets.getBudgetForCategoryAndMonth(dining, 2025, 1))
        assertNull(budgets.getBudgetForCategoryAndMonth(dining, 2025, 2))
        assertEquals(15_000L, budgets.getBudgetForCategoryAndMonth(fuel, 2025, 1)?.amount)
    }

    // --- TODO 0.6: usage counts and reassign-on-delete ---

    private suspend fun populate(cat: Long): Map<String, Long> {
        val txnId = transactions.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = accountId, categoryId = cat, amount = -1_000)
        )
        val splitParent = transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, amount = -500))
        tags.setSplitsForTransaction(splitParent, listOf(SplitItem(transactionId = splitParent, categoryId = cat, amount = -500, memo = null)))
        val payeeId = payees.insertPayee(Payee(name = "Corner Cafe", defaultCategoryId = cat))
        val scheduleId = scheduled.insertScheduledTransaction(
            ScheduledTransaction(
                accountId = accountId, payeeId = payeeId, categoryId = cat, amount = -2_500, memo = null,
                frequency = TransactionFrequency.MONTHLY, nextDate = LocalDate(2025, 1, 1), endDate = null
            )
        )
        budgets.insertOrUpdateBudget(Budget(0, cat, 30_000, 2025, 1))
        budgets.insertOrUpdateBudget(Budget(0, cat, 20_000, 2025, 2))
        return mapOf("txn" to txnId, "split" to splitParent, "payee" to payeeId, "schedule" to scheduleId)
    }

    @Test
    fun `usage counts everything that references the category`() = runBlocking<Unit> {
        val dining = category("Dining")
        category("Takeout", parentId = dining)
        populate(dining)

        val usage = categories.getCategoryUsage(dining)

        assertEquals(1, usage.transactions)
        assertEquals(1, usage.splits)
        assertEquals(2, usage.budgets)
        assertEquals(1, usage.schedules)
        assertEquals(1, usage.payeeDefaults)
        assertEquals(1, usage.subcategories)
        assertFalse(usage.isUnused)
        assertTrue(categories.getCategoryUsage(category("Unused")).isUnused)
    }

    @Test
    fun `deleting with a reassignment moves every reference and merges budgets by month`() = runBlocking<Unit> {
        val dining = category("Dining")
        val food = category("Food")
        val ids = populate(dining)
        budgets.insertOrUpdateBudget(Budget(0, food, 10_000, 2025, 1))

        categories.deleteCategory(dining, reassignTo = food)

        assertNull(categories.getCategoryById(dining))
        assertEquals(food, transactions.getTransactionById(ids.getValue("txn"))?.categoryId)
        assertEquals(food, tags.getSplitsForTransaction(ids.getValue("split")).single().categoryId)
        assertEquals(food, payees.getPayeeById(ids.getValue("payee"))?.defaultCategoryId)
        assertEquals(food, scheduled.getScheduledTransactionById(ids.getValue("schedule"))?.categoryId)
        assertEquals(40_000L, budgets.getBudgetForCategoryAndMonth(food, 2025, 1)?.amount)
        assertEquals(20_000L, budgets.getBudgetForCategoryAndMonth(food, 2025, 2)?.amount)
        assertEquals(-1_500L, accounts.getAccountBalance(accountId))
    }

    @Test
    fun `a failed reassignment changes nothing`() = runBlocking<Unit> {
        val dining = category("Dining")
        val ids = populate(dining)

        assertFailsWith<IllegalArgumentException> { categories.deleteCategory(dining, reassignTo = 999_999) }
        assertFailsWith<IllegalArgumentException> { categories.deleteCategory(dining, reassignTo = dining) }

        assertNotNull(categories.getCategoryById(dining))
        assertEquals(dining, transactions.getTransactionById(ids.getValue("txn"))?.categoryId)
        assertEquals(30_000L, budgets.getBudgetForCategoryAndMonth(dining, 2025, 1)?.amount)
    }

    // --- Moving a deleted category's budgets ---

    @Test
    fun `moving a subcategory into its own parent leaves the parent's budget alone`() = runBlocking<Unit> {
        val food = category("Food")
        val groceries = category("Groceries", parentId = food)
        budgets.insertOrUpdateBudget(Budget(0, food, 150_000, 2026, 1))
        budgets.insertOrUpdateBudget(Budget(0, groceries, 100_000, 2026, 1))
        budgets.insertOrUpdateBudget(Budget(0, groceries, 90_000, 2026, 2))
        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = food, year = 2025, amount = 1_500_000))
        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = groceries, year = 2025, amount = 1_000_000))

        categories.deleteCategory(groceries, reassignTo = food)

        assertEquals(150_000L, budgets.getBudgetForCategoryAndMonth(food, 2026, 1)?.amount)
        assertEquals(90_000L, budgets.getBudgetForCategoryAndMonth(food, 2026, 2)?.amount, "the only budget that month is kept")
        assertEquals(1_500_000L, budgets.getAnnualBudget(food, 2025)?.amount)
    }

    @Test
    fun `moving a parent into its own subcategory keeps the parent's covering amount`() = runBlocking<Unit> {
        val food = category("Food")
        val groceries = category("Groceries", parentId = food)
        budgets.insertOrUpdateBudget(Budget(0, food, 150_000, 2026, 1))
        budgets.insertOrUpdateBudget(Budget(0, groceries, 100_000, 2026, 1))

        categories.deleteCategory(food, reassignTo = groceries)

        assertEquals(150_000L, budgets.getBudgetForCategoryAndMonth(groceries, 2026, 1)?.amount)
    }

    @Test
    fun `monthly budgets moved into a category with an annual budget join its annual amount`() = runBlocking<Unit> {
        val dining = category("Dining")
        val food = category("Food")
        budgets.insertOrUpdateBudget(Budget(0, dining, 10_000, 2026, 1))
        budgets.insertOrUpdateBudget(Budget(0, dining, 12_000, 2026, 2))
        budgets.insertOrUpdateBudget(Budget(0, dining, 9_000, 2025, 12))
        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = food, year = 2026, amount = 600_000))

        categories.deleteCategory(dining, reassignTo = food)

        assertEquals(622_000L, budgets.getAnnualBudget(food, 2026)?.amount)
        assertNull(budgets.getBudgetForCategoryAndMonth(food, 2026, 1))
        assertEquals(9_000L, budgets.getBudgetForCategoryAndMonth(food, 2025, 12)?.amount, "another year still moves as it is")
        // Later edits must not hit the monthly/annual conflict.
        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = food, year = 2026, amount = 700_000))
    }

    @Test
    fun `an annual budget moved into a category budgeted by month is spread over the year to the cent`() = runBlocking<Unit> {
        val gifts = category("Gifts")
        val food = category("Food")
        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = gifts, year = 2026, amount = 120_005))
        budgets.insertOrUpdateBudget(Budget(0, food, 50_000, 2026, 3, rollover = true))

        categories.deleteCategory(gifts, reassignTo = food)

        assertNull(budgets.getAnnualBudget(food, 2026))
        val months = (1..12).map { assertNotNull(budgets.getBudgetForCategoryAndMonth(food, 2026, it)) }
        assertEquals(170_005L, months.sumOf { it.amount })
        assertEquals(60_001L, months[2].amount)
        assertTrue(months[2].rollover)
        assertFalse(months[3].rollover)
        budgets.insertOrUpdateBudget(Budget(0, food, 55_000, 2026, 3))
    }

    @Test
    fun `an annual subcategory budget is not added to its parent's monthly budgets`() = runBlocking<Unit> {
        val food = category("Food")
        val groceries = category("Groceries", parentId = food)
        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = groceries, year = 2026, amount = 1_200_000))
        for (m in 1..12) budgets.insertOrUpdateBudget(Budget(0, food, 150_000, 2026, m))

        categories.deleteCategory(groceries, reassignTo = food)

        assertNull(budgets.getAnnualBudget(food, 2026))
        for (m in 1..12) assertEquals(150_000L, budgets.getBudgetForCategoryAndMonth(food, 2026, m)?.amount)
    }
}
