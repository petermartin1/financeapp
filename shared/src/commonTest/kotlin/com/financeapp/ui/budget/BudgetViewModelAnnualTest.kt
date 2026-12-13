package com.financeapp.ui.budget

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AnnualBudget
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.CategoryType
import com.financeapp.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

/** The Budget screen's annual budgets and its messages (TODO 4.6). */
@OptIn(ExperimentalCoroutinesApi::class)
class BudgetViewModelAnnualTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var budgets: BudgetRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var vm: BudgetViewModel
    private var accountId = 0L
    private var gifts = 0L
    private var travel = 0L

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        transactions = TransactionRepositoryImpl(database, dispatcher)
        budgets = BudgetRepositoryImpl(database, dispatcher, transactions.transactionChanges)
        accounts = AccountRepositoryImpl(database, dispatcher)
        runBlocking {
            accountId = accounts.insertAccount(TestDataFactory.createTestAccount())
            val cats = CategoryRepositoryImpl(database, dispatcher)
            gifts = cats.insertCategory(TestDataFactory.createTestCategory(name = "Gifts", type = CategoryType.EXPENSE))
            travel = cats.insertCategory(TestDataFactory.createTestCategory(name = "Travel", type = CategoryType.EXPENSE))
        }
        vm = BudgetViewModel(budgets) { LocalDate(2026, 3, 15) }
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun state(predicate: (BudgetUiState) -> Boolean) =
        runBlocking { withTimeout(5.seconds) { vm.uiState.first { !it.isLoading && predicate(it) } } }

    private suspend fun spend(categoryId: Long, cents: Long, date: LocalDate) =
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId, categoryId = categoryId, amount = -cents, date = date))

    @Test
    fun `annual budgets show spending year to date, pace and totals for the viewed month's year`() = runBlocking<Unit> {
        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = gifts, year = 2026, amount = 1_200_00))
        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = travel, year = 2026, amount = 3_650_00))
        spend(gifts, 400_00, LocalDate(2026, 1, 5))
        spend(travel, 10_00, LocalDate(2026, 3, 1))
        spend(gifts, 99_00, LocalDate(2026, 4, 1)) // next month: not yet counted while viewing March

        val s = state { it.annualBudgets.size == 2 }
        val g = s.annualBudgets.single { it.item.budget.categoryId == gifts }
        assertEquals(400_00, g.item.spent)
        // March 15 (today) is day 74 of 365.
        assertEquals(1_200_00L * 74 / 365, g.paceToDate)
        assertEquals(400_00 - 1_200_00L * 74 / 365, g.aheadOfPaceBy)
        val t = s.annualBudgets.single { it.item.budget.categoryId == travel }
        assertEquals(740_00, t.paceToDate) // $10.00 a day
        assertEquals(0, t.aheadOfPaceBy)
        assertEquals(4_850_00, s.annualTotals.budgeted)
        assertEquals(410_00, s.annualTotals.spent)
        assertEquals(1_200_00L * 74 / 365 + 740_00, s.annualPaceToDate)
        // Monthly totals are unaffected by annual budgets.
        assertEquals(0, s.summary.totalBudgeted)
        assertEquals(0, s.summary.totalSpent)

        vm.loadBudgets(2026, 4)
        assertEquals(499_00, state { it.selectedMonth == 4 }.annualBudgets.single { it.item.budget.categoryId == gifts }.item.spent)
        vm.loadBudgets(2027, 1)
        assertTrue(state { it.selectedYear == 2027 }.annualBudgets.isEmpty())
    }

    @Test
    fun `adding and deleting an annual budget for the viewed year`() = runBlocking<Unit> {
        vm.addAnnualBudget(gifts, 600_00)
        val added = state { it.annualBudgets.isNotEmpty() }.annualBudgets.single()
        assertEquals(AnnualBudget(added.item.budget.id, gifts, 2026, 600_00), added.item.budget)
        vm.deleteAnnualBudget(added.item.budget.id)
        state { it.annualBudgets.isEmpty() }
        assertNull(budgets.getAnnualBudget(gifts, 2026))
    }

    @Test
    fun `a category can't be budgeted both ways in one year, and the screen says why`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, gifts, 50_00, 2026, 1))
        vm.addAnnualBudget(gifts, 600_00)
        assertEquals(
            "Gifts has monthly budgets in 2026. Delete them to set an annual budget.",
            state { it.message != null }.message
        )
        assertNull(budgets.getAnnualBudget(gifts, 2026))
        vm.dismissMessage()
        state { it.message == null }

        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = travel, year = 2026, amount = 1_000_00))
        vm.addBudget(travel, 50_00)
        assertEquals(
            "Travel has an annual budget for 2026. Delete it to budget by month.",
            state { it.message != null }.message
        )
        assertNull(budgets.getBudgetForCategoryAndMonth(travel, 2026, 3))
    }

    @Test
    fun `copying last month's budgets says how many were copied, or that there was nothing`() = runBlocking<Unit> {
        budgets.insertOrUpdateBudget(Budget(0, gifts, 50_00, 2026, 2))
        budgets.insertOrUpdateBudget(Budget(0, travel, 70_00, 2026, 2))

        vm.copyLastMonthsBudgets()
        assertEquals("Copied 2 budgets from February 2026", state { it.message != null }.message)
        vm.dismissMessage()

        vm.copyLastMonthsBudgets()
        assertEquals("Nothing to copy from February 2026", state { it.message != null }.message)
        vm.dismissMessage()

        budgets.deleteBudget(budgets.getBudgetForCategoryAndMonth(travel, 2026, 3)!!.id)
        vm.copyLastMonthsBudgets()
        assertEquals("Copied 1 budget from February 2026", state { it.message != null }.message)
    }
}
