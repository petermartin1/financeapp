package com.financeapp.domain.service

import com.financeapp.data.quotes.HistoricalPrice
import com.financeapp.data.quotes.StockQuote
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.data.repository.QuoteRepositoryImpl
import com.financeapp.domain.model.Holding
import com.financeapp.domain.repository.QuoteRepository
import com.financeapp.test.InMemoryPreferencesStore
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import com.financeapp.test.mockYahooClient
import com.financeapp.test.respondJson
import com.financeapp.test.yahooChartJson
import com.financeapp.test.yahooSymbol
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PriceRefreshServiceTest {
    private lateinit var database: Database
    private lateinit var investments: InvestmentRepositoryImpl
    private val prefs = InMemoryPreferencesStore()
    private val prices = mutableMapOf<String, String>()
    private var gate: CompletableDeferred<Unit>? = null
    private lateinit var quotes: QuoteRepositoryImpl
    private val scopes = mutableListOf<CoroutineScope>()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        investments = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher())
        val (client, _) = mockYahooClient { request ->
            gate?.await()
            val price = prices[request.yahooSymbol]
            if (price == null) respondJson("{}", HttpStatusCode.InternalServerError)
            else respondJson(yahooChartJson(price = price))
        }
        quotes = QuoteRepositoryImpl(client, investments, prefs)
    }

    @AfterTest
    fun tearDown() {
        scopes.forEach { it.cancel() }
        database.clearAllTables()
    }

    private fun TestScope.service(
        quoteRepository: QuoteRepository = quotes,
        clock: () -> Long = { 1_000_000L }
    ): PriceRefreshService {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()).also { scopes += it }
        return PriceRefreshService(quoteRepository, investments, scope, clock)
    }

    private suspend fun hold(vararg symbols: String) {
        val account = database.insertAccountRow()
        symbols.forEach {
            investments.insertHolding(Holding(accountId = account, symbol = it, name = null, shares = 1.0, costBasis = 1))
        }
    }

    @Test
    fun `refreshPrices counts successes and failures and records the failure`() = runTest {
        hold("GOOD", "BAD")
        prices["GOOD"] = "10.00"
        val service = service()

        val result = service.refreshPrices()

        assertEquals(RefreshResult.Success(successCount = 1, failureCount = 1), result)
        assertTrue(service.lastError.value!!.startsWith("BAD: "), service.lastError.value)
        assertFalse(service.isRefreshing.value)
        assertEquals(1_000L, investments.getLatestPrice("GOOD")!!.price)
    }

    @Test
    fun `a fully successful refresh clears an earlier error and stamps the time from the clock`() = runTest {
        hold("GOOD")
        var now = 1L
        val service = service(clock = { now })
        service.refreshPrices() // fails: no price configured yet
        prices["GOOD"] = "1.00"
        now = 42_000L

        service.refreshPrices()

        assertNull(service.lastError.value)
        assertEquals(42_000L, service.lastRefreshTime.value)
        assertEquals(42_000L, quotes.getLastRefreshTime())
    }

    @Test
    fun `only the first three failures are reported`() = runTest {
        hold("A", "B", "C", "D", "E")
        val service = service()

        val result = service.refreshPrices()

        assertEquals(RefreshResult.Success(0, 5), result)
        assertEquals(3, Regex("Failed to fetch").findAll(service.lastError.value!!).count())
    }

    @Test
    fun `a refresh where every quote fails does not stamp a refresh time`() = runTest {
        hold("BAD")
        val service = service()

        service.refreshPrices()

        assertNull(service.lastRefreshTime.value)
        assertNull(quotes.getLastRefreshTime())
    }

    @Test
    fun `a second refresh while one is running returns AlreadyInProgress`() = runTest {
        hold("SLOW")
        prices["SLOW"] = "2.00"
        gate = CompletableDeferred()
        val service = service()

        val first = async(start = CoroutineStart.UNDISPATCHED) { service.refreshPrices() }
        assertTrue(service.isRefreshing.value)
        assertEquals(RefreshResult.AlreadyInProgress, service.refreshPrices())

        gate!!.complete(Unit)
        assertEquals(RefreshResult.Success(1, 0), first.await())
        assertFalse(service.isRefreshing.value)
    }

    @Test
    fun `a repository exception becomes a Failure and releases the lock`() = runTest {
        val throwing = object : QuoteRepository by quotes {
            var calls = 0
            override suspend fun refreshAllPrices(): Map<String, Result<StockQuote>> {
                calls++
                throw IllegalStateException("database is locked")
            }
        }
        val service = service(quoteRepository = throwing)

        val result = service.refreshPrices()

        assertIs<RefreshResult.Failure>(result)
        assertEquals("database is locked", service.lastError.value)
        assertFalse(service.isRefreshing.value)
        assertIs<RefreshResult.Failure>(service.refreshPrices(), "lock must be released after a failure")
        assertEquals(2, throwing.calls)
    }

    @Test
    fun `refreshSymbol stores the new price on success`() = runTest {
        prices["MSFT"] = "400.00"

        val result = service().refreshSymbol("MSFT")

        assertTrue(result.isSuccess)
        assertEquals(40_000L, investments.getLatestPrice("MSFT")!!.price)
    }

    @Test
    fun `refreshSymbol reports a failed quote`() = runTest {
        assertTrue(service().refreshSymbol("MSFT").isFailure)
    }

    @Test
    fun `refreshSymbol turns a thrown exception into a failure`() = runTest {
        val throwing = object : QuoteRepository by quotes {
            override suspend fun refreshPrice(symbol: String): Result<StockQuote> = throw IllegalStateException("boom")
        }

        assertEquals("boom", service(quoteRepository = throwing).refreshSymbol("X").exceptionOrNull()?.message)
    }

    @Test
    fun `minutes since last refresh are whole minutes from the stored time`() = runTest {
        quotes.setLastRefreshTime(1_000_000L)
        val service = service(clock = { 1_000_000L + 20 * 60_000L + 59_999L })

        assertEquals(20L, service.getMinutesSinceLastRefresh())
    }

    @Test
    fun `never refreshed means no age and a refresh is needed`() = runTest {
        val service = service()

        assertNull(service.getMinutesSinceLastRefresh())
        assertTrue(service.needsRefresh())
    }

    @Test
    fun `prices exactly at the max age need a refresh`() = runTest {
        quotes.setLastRefreshTime(1_000_000L)

        assertTrue(service(clock = { 1_000_000L + 15 * 60_000L }).needsRefresh(maxAgeMinutes = 15))
    }

    @Test
    fun `prices just under the max age do not need a refresh`() = runTest {
        quotes.setLastRefreshTime(1_000_000L)

        assertFalse(service(clock = { 1_000_000L + 15 * 60_000L - 1 }).needsRefresh(maxAgeMinutes = 15))
    }

    /** Counts refreshAllPrices calls without touching the network or the database. */
    private class CountingQuotes : QuoteRepository {
        var refreshes = 0
        override suspend fun refreshAllPrices(): Map<String, Result<StockQuote>> { refreshes++; return emptyMap() }
        override suspend fun refreshPrice(symbol: String): Result<StockQuote> = Result.failure(UnsupportedOperationException())
        override suspend fun fetchPriceHistory(symbol: String, days: Int): Result<List<HistoricalPrice>> = Result.success(emptyList())
        override suspend fun getLastRefreshTime(): Long? = null
        override suspend fun setLastRefreshTime(timestamp: Long) {}
    }

    @Test
    fun `auto refresh runs immediately and then once per interval`() = runTest {
        val counting = CountingQuotes()
        val service = service(quoteRepository = counting)

        service.startAutoRefresh(intervalMinutes = 15)
        runCurrent()
        assertEquals(1, counting.refreshes)

        advanceTimeBy(15 * 60_000L - 1)
        runCurrent()
        assertEquals(1, counting.refreshes, "not before the interval elapses")

        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, counting.refreshes)
        service.stopAutoRefresh()
    }

    @Test
    fun `stopping auto refresh stops further refreshes`() = runTest {
        val counting = CountingQuotes()
        val service = service(quoteRepository = counting)
        service.startAutoRefresh(intervalMinutes = 1)
        runCurrent()

        service.stopAutoRefresh()
        advanceTimeBy(10 * 60_000L)
        runCurrent()

        assertEquals(1, counting.refreshes)
    }

    @Test
    fun `restarting auto refresh replaces the running loop instead of adding a second`() = runTest {
        val counting = CountingQuotes()
        val service = service(quoteRepository = counting)

        service.startAutoRefresh(intervalMinutes = 5)
        service.startAutoRefresh(intervalMinutes = 5)
        runCurrent()
        advanceTimeBy(5 * 60_000L)
        runCurrent()

        assertEquals(2, counting.refreshes) // one loop: immediate + one interval
        service.stopAutoRefresh()
    }

    @Test
    fun `shutdown stops the auto refresh loop`() = runTest {
        val counting = CountingQuotes()
        val service = service(quoteRepository = counting)
        service.startAutoRefresh(intervalMinutes = 1)
        runCurrent()

        service.shutdown()
        advanceTimeBy(5 * 60_000L)
        runCurrent()

        assertEquals(1, counting.refreshes)
    }

    @Test
    fun `cancelling a refresh is not an error`() = runTest {
        val waiting = object : QuoteRepository by quotes {
            override suspend fun refreshAllPrices(): Map<String, Result<StockQuote>> = kotlinx.coroutines.awaitCancellation()
            override suspend fun refreshPrice(symbol: String): Result<StockQuote> = kotlinx.coroutines.awaitCancellation()
        }
        val service = service(waiting)
        var returned = false
        val all = async(start = CoroutineStart.UNDISPATCHED) { service.refreshPrices(); returned = true }
        val one = async(start = CoroutineStart.UNDISPATCHED) { service.refreshSymbol("X"); returned = true }

        all.cancel(); one.cancel()
        runCurrent()

        assertNull(service.lastError.value)
        assertFalse(returned)
        assertFalse(service.isRefreshing.value)
    }
}
