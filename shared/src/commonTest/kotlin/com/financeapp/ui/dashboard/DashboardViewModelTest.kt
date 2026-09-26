package com.financeapp.ui.dashboard

import app.cash.turbine.test
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.PreferencesRepositoryImpl
import com.financeapp.data.repository.PreferencesStore
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.Holding
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private var viewModel: DashboardViewModel? = null

    private class InMemoryPrefs : PreferencesStore {
        private val map = mutableMapOf<String, String>()
        override suspend fun getString(key: String): String? = map[key]
        override suspend fun putString(key: String, value: String) { map[key] = value }
        override suspend fun remove(key: String) { map.remove(key) }
    }

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        database = createTestDatabase()
    }

    @AfterTest
    fun teardown() {
        viewModel?.cleanup()
        database.clearAllTables()
        Dispatchers.resetMain()
    }

    @Test
    fun `net worth widget includes investment holdings`() = runTest(testDispatcher, timeout = 10.seconds) {
        val accounts = AccountRepositoryImpl(database, testDispatcher)
        val transactions = TransactionRepositoryImpl(database, testDispatcher)
        val investments = InvestmentRepositoryImpl(database, testDispatcher)
        val checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val brokerage = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Brokerage", type = AccountType.INVESTMENT))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, amount = 100_000))
        investments.insertHolding(Holding(accountId = brokerage, symbol = "VTI", name = null, shares = 10.0, costBasis = 200_000))
        investments.updatePrice("VTI", 25_000, date = 1L)

        val vm = DashboardViewModel(
            accounts, transactions, PreferencesRepositoryImpl(InMemoryPrefs()),
            BudgetRepositoryImpl(database, testDispatcher), investments
        )
        viewModel = vm

        vm.uiState.test(timeout = 10.seconds) {
            var state = awaitItem()
            while (state.isLoading || state.accounts.size < 2) state = awaitItem()
            assertEquals(350_000L, state.totalBalance)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
