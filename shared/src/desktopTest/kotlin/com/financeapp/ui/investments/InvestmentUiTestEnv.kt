package com.financeapp.ui.investments

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.PerformanceRepositoryImpl
import com.financeapp.data.repository.QuoteRepositoryImpl
import com.financeapp.data.repository.TargetAllocationRepositoryImpl
import com.financeapp.domain.model.Holding
import com.financeapp.domain.repository.PerformanceRepository
import com.financeapp.domain.service.PriceRefreshService
import com.financeapp.test.InMemoryPreferencesStore
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import com.financeapp.test.mockYahooClient
import com.financeapp.test.respondJson
import com.financeapp.test.yahooChartJson
import com.financeapp.test.yahooSymbol
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineDispatcher
import javax.swing.SwingUtilities
import kotlin.coroutines.CoroutineContext
import org.jetbrains.exposed.v1.jdbc.insert

/**
 * Real repositories over an in-memory H2 database plus a mocked Yahoo endpoint, for the
 * investment screens' UI tests. [quotes] maps a symbol to the price Yahoo should return;
 * unknown symbols get HTTP 404.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class InvestmentUiTestEnv {
    /**
     * The view models launch on Dispatchers.Main, which in the app is the Swing event thread that
     * also composes and measures. Use that thread here too, not a thread of its own: the test's
     * composition dispatcher is unconfined, so collectAsState writes Compose state on whichever
     * thread the view model emitted from, and a write from another thread can change a LazyColumn's
     * item count while the UI thread is measuring it ("Index 3, size 3", TODO 0.72).
     */
    private val mainDispatcher = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = SwingUtilities.invokeLater(block)
    }
    init { Dispatchers.setTestMain(mainDispatcher) }

    val database = createTestDatabase()
    val investments = InvestmentRepositoryImpl(database)
    val quotes = mutableMapOf<String, String>()
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val client = mockYahooClient { request ->
        quotes[request.yahooSymbol]?.let { respondJson(yahooChartJson(price = it)) }
            ?: respondJson("{}", HttpStatusCode.NotFound)
    }.first
    val quoteRepository = QuoteRepositoryImpl(client, investments, InMemoryPreferencesStore())
    val performance = PerformanceRepositoryImpl(database, investments, quoteRepository)
    val refreshService = PriceRefreshService(quoteRepository, investments, serviceScope)

    fun account(name: String = "Brokerage", type: String = "INVESTMENT"): Long = database.insertAccountRow(name, type)

    /** A holding bought as one lot, optionally priced today. */
    fun purchase(accountId: Long, symbol: String, shares: Double, cost: Long, price: Long? = null, name: String? = null): Long =
        runBlocking {
            val id = investments.addHoldingPurchase(accountId, symbol, name, shares, cost, 1_000L, null, null)
            if (price != null) investments.updatePrice(symbol, price, System.currentTimeMillis())
            id
        }

    /** Puts [cents] of uninvested cash in the account's register. */
    fun deposit(accountId: Long, cents: Long) {
        org.jetbrains.exposed.v1.jdbc.transactions.transaction(database) {
            com.financeapp.db.schema.Transactions.insert {
                it[com.financeapp.db.schema.Transactions.accountId] = accountId.toInt()
                it[date] = 0L
                it[amount] = cents
                it[createdAt] = 0L
                it[updatedAt] = 0L
            }
        }
    }

    fun legacyHolding(accountId: Long, symbol: String, shares: Double, cost: Long): Long = runBlocking {
        investments.insertHolding(Holding(accountId = accountId, symbol = symbol, name = null, shares = shares, costBasis = cost))
    }

    val targets = TargetAllocationRepositoryImpl(database)
    fun investmentViewModel() = InvestmentViewModel(investments, AccountRepositoryImpl(database), refreshService, targets)
    fun performanceViewModel(repo: PerformanceRepository = performance) = PerformanceTabViewModel(repo, refreshService)
    fun holdingDetailViewModel(holdingId: Long, repo: PerformanceRepository = performance) =
        HoldingDetailViewModel(holdingId, investments, repo, refreshService)

    fun close() {
        serviceScope.cancel()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }
}
