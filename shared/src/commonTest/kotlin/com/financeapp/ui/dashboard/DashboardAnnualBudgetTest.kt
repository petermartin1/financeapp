package com.financeapp.ui.dashboard

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AnnualBudget
import com.financeapp.domain.model.Budget
import com.financeapp.domain.repository.PreferencesRepository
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

/** The dashboard budget tile's annual budgets (TODO 4.6): year to date against the annual amounts and the even pace. */
@OptIn(ExperimentalCoroutinesApi::class)
class DashboardAnnualBudgetTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var budgets: BudgetRepositoryImpl
    private var vm: DashboardViewModel? = null

    private class Prefs : PreferencesRepository {
        override suspend fun getThemeMode(): String? = null
        override suspend fun setThemeMode(mode: String) = Unit
        override suspend fun getDashboardConfig(): String? = null
        override suspend fun setDashboardConfig(config: String) = Unit
        override suspend fun isSubscriptionInitialScanDone() = false
        override suspend fun markSubscriptionInitialScanDone() = Unit
        override suspend fun isOnboardingDone() = true
        override suspend fun markOnboardingDone() = Unit
    }

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        budgets = BudgetRepositoryImpl(database, dispatcher, transactions.transactionChanges)
    }

    @AfterTest
    fun teardown() {
        vm?.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    @Test
    fun `the budget tile adds this year's annual budgets beside the monthly total`() = runBlocking<Unit> {
        val checking = accounts.insertAccount(TestDataFactory.createTestAccount())
        val cats = CategoryRepositoryImpl(database, dispatcher)
        val gifts = cats.insertCategory(TestDataFactory.createTestCategory(name = "Gifts"))
        val food = cats.insertCategory(TestDataFactory.createTestCategory(name = "Food"))
        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = gifts, year = 2026, amount = 3_650_00))
        budgets.insertOrUpdateAnnualBudget(AnnualBudget(categoryId = gifts, year = 2025, amount = 9_99)) // another year
        budgets.insertOrUpdateBudget(Budget(0, food, 200_00, 2026, 6))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, categoryId = gifts, amount = -500_00, date = LocalDate(2026, 2, 1)))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, categoryId = gifts, amount = -25_00, date = LocalDate(2026, 6, 2)))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, categoryId = food, amount = -50_00, date = LocalDate(2026, 6, 3)))

        val model = DashboardViewModel(accounts, transactions, Prefs(), budgets, today = { LocalDate(2026, 6, 15) }).also { vm = it }
        val state = withTimeout(5.seconds) { model.uiState.first { !it.isLoading && it.annualBudgetTotal > 0 } }

        assertEquals(3_650_00, state.annualBudgetTotal)
        assertEquals(525_00, state.annualBudgetSpent)
        assertEquals(1_660_00, state.annualBudgetPaceToDate) // June 15 is day 166 of 365: $10.00 a day
        assertEquals(200_00, state.monthlyBudgetTotal)    // the monthly total is unchanged
        assertEquals(50_00, state.monthlyBudgetSpent)
    }
}
