package com.financeapp.ui.budget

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
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.CategoryType
import kotlinx.coroutines.CompletableDeferred

@OptIn(ExperimentalCoroutinesApi::class)
class BudgetViewModelCategoriesTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var budgets: BudgetRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var vm: BudgetViewModel

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        budgets = BudgetRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        vm = BudgetViewModel(budgets)
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    @Test
    fun `only expense categories are offered for a new budget`() = runBlocking<Unit> {
        val dining = categories.insertCategory(TestDataFactory.createTestCategory(name = "Dining", type = CategoryType.EXPENSE))
        categories.insertCategory(TestDataFactory.createTestCategory(name = "Salary", type = CategoryType.INCOME))
        categories.insertCategory(TestDataFactory.createTestCategory(name = "Card payment", type = CategoryType.TRANSFER))
        val result = CompletableDeferred<List<Pair<Long, String>>>()

        vm.getAvailableCategories { result.complete(it) }

        assertEquals(listOf(dining to "Dining"), withTimeout(5.seconds) { result.await() })
    }

    @Test
    fun `updating a budget that no longer exists does not create one`() = runBlocking<Unit> {
        val dining = categories.insertCategory(TestDataFactory.createTestCategory(name = "Dining"))
        val id = budgets.insertOrUpdateBudget(Budget(0, dining, 10_000, 2025, 1))
        budgets.deleteBudget(id)

        vm.updateBudget(id, 99_999)

        assertNull(budgets.getBudgetById(id))
        assertNull(budgets.getBudgetForCategoryAndMonth(dining, 2025, 1))
    }

    @Test
    fun `a new budget is filed under the month being viewed, not the current month`() = runBlocking<Unit> {
        val dining = categories.insertCategory(TestDataFactory.createTestCategory(name = "Dining"))
        vm.loadBudgets(2024, 2)

        vm.addBudget(dining, 45_000)

        assertEquals(45_000L, budgets.getBudgetForCategoryAndMonth(dining, 2024, 2)?.amount)
    }
}
