package com.financeapp.data.repository

import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.CategoryType
import com.financeapp.test.*
import com.financeapp.ui.budget.BudgetViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.*

/** "Copy last month's budgets" (TODO 4.6): amounts and rollover flags, never overwriting the target month. */
@OptIn(ExperimentalCoroutinesApi::class)
class BudgetCopyTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var budgets: BudgetRepositoryImpl
    private var groceries = 0L
    private var fuel = 0L
    private var fun_ = 0L

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        budgets = BudgetRepositoryImpl(database, dispatcher)
        runBlocking {
            val cats = CategoryRepositoryImpl(database, dispatcher)
            groceries = cats.insertCategory(TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE))
            fuel = cats.insertCategory(TestDataFactory.createTestCategory(name = "Fuel", type = CategoryType.EXPENSE))
            fun_ = cats.insertCategory(TestDataFactory.createTestCategory(name = "Fun", type = CategoryType.EXPENSE))
        }
    }

    @AfterTest
    fun teardown() {
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private suspend fun put(cat: Long, y: Int, m: Int, cents: Long, rollover: Boolean = false) =
        budgets.insertOrUpdateBudget(Budget(0, cat, cents, y, m, rollover = rollover))

    private suspend fun month(y: Int, m: Int) = budgets.getBudgetsByMonth(y, m).first().associateBy { it.categoryId }

    @Test
    fun `copies amounts and rollover flags into an empty month`() = runTest {
        put(groceries, 2025, 1, 40_000, rollover = true)
        put(fuel, 2025, 1, 15_000, rollover = false)

        assertEquals(2, budgets.copyBudgets(2025, 1, 2025, 2))

        val feb = month(2025, 2)
        assertEquals(40_000, feb.getValue(groceries).amount)
        assertTrue(feb.getValue(groceries).rollover)
        assertEquals(15_000, feb.getValue(fuel).amount)
        assertFalse(feb.getValue(fuel).rollover)
        assertEquals(2, month(2025, 1).size, "source month is untouched")
    }

    @Test
    fun `does not overwrite budgets already set in the target month`() = runTest {
        put(groceries, 2025, 1, 40_000, rollover = true)
        put(fuel, 2025, 1, 15_000)
        put(groceries, 2025, 2, 55_000, rollover = false)

        assertEquals(1, budgets.copyBudgets(2025, 1, 2025, 2))

        val feb = month(2025, 2)
        assertEquals(55_000, feb.getValue(groceries).amount)
        assertFalse(feb.getValue(groceries).rollover)
        assertEquals(15_000, feb.getValue(fuel).amount)
    }

    @Test
    fun `copying twice is idempotent and an empty source copies nothing`() = runTest {
        put(groceries, 2025, 1, 40_000)
        assertEquals(1, budgets.copyBudgets(2025, 1, 2025, 2))
        assertEquals(0, budgets.copyBudgets(2025, 1, 2025, 2))
        assertEquals(0, budgets.copyBudgets(2024, 6, 2025, 2))
        assertEquals(1, month(2025, 2).size)
    }

    @Test
    fun `copies across a year boundary via the view model and refreshes the flow`() = runTest {
        put(groceries, 2024, 12, 30_000, rollover = true)
        val vm = BudgetViewModel(budgets) { LocalDate(2025, 1, 15) }
        try {
            vm.loadBudgets(2025, 1)
            var copied = -1
            vm.copyLastMonthsBudgets { copied = it }
            assertEquals(1, copied)
            val jan = month(2025, 1).getValue(groceries)
            assertEquals(30_000, jan.amount)
            assertTrue(jan.rollover)
        } finally {
            vm.cleanup()
        }
    }
}
