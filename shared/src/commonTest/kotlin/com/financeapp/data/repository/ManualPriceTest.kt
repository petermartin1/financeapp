package com.financeapp.data.repository

import com.financeapp.domain.model.Holding
import com.financeapp.domain.repository.ManualPriceException
import com.financeapp.domain.service.PriceRefreshService
import com.financeapp.domain.service.RefreshResult
import com.financeapp.test.InMemoryPreferencesStore
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.insertAccountRow
import com.financeapp.test.mockYahooClient
import com.financeapp.test.respondJson
import com.financeapp.test.yahooChartJson
import com.financeapp.test.yahooSymbol
import io.ktor.client.engine.mock.MockEngine
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A price typed in by hand sticks until the user chooses "Use quotes again" (TODO 0.44a):
 * automatic quote refreshes leave manually priced symbols alone.
 */
class ManualPriceTest {
    private lateinit var database: Database
    private lateinit var investments: InvestmentRepositoryImpl
    private val prefs = InMemoryPreferencesStore()

    /** Symbol -> price string; anything missing answers HTTP 500. */
    private val prices = mutableMapOf<String, String>()
    /** Runs inside the quote request, before Yahoo answers. */
    private var duringFetch: (suspend (String) -> Unit)? = null
    private lateinit var engine: MockEngine
    private lateinit var quotes: QuoteRepositoryImpl
    private val scopes = mutableListOf<CoroutineScope>()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        investments = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher())
        val (client, mock) = mockYahooClient { request ->
            duringFetch?.invoke(request.yahooSymbol)
            val price = prices[request.yahooSymbol]
            if (price == null) respondJson("{}", HttpStatusCode.InternalServerError)
            else respondJson(yahooChartJson(price = price))
        }
        engine = mock
        quotes = QuoteRepositoryImpl(client, investments, prefs)
    }

    @AfterTest
    fun tearDown() {
        scopes.forEach { it.cancel() }
        database.clearAllTables()
    }

    private suspend fun hold(accountId: Long, symbol: String): Long =
        investments.insertHolding(Holding(accountId = accountId, symbol = symbol, name = null, shares = 1.0, costBasis = 100))

    private fun requestedSymbols() = engine.requestHistory.map { it.yahooSymbol }

    private val now get() = System.currentTimeMillis()

    @Test
    fun `a price set by hand is stored and marks the symbol manually priced`() = runTest {
        hold(database.insertAccountRow(), "VTI")

        investments.setManualPrice("VTI", 123_45L, now)

        assertEquals(123_45L, investments.getLatestPrice("VTI")!!.price)
        assertEquals(setOf("VTI"), investments.getManuallyPricedSymbols())
    }

    @Test
    fun `a quoted price does not mark the symbol manually priced`() = runTest {
        hold(database.insertAccountRow(), "VTI")

        investments.updatePrice("VTI", 100_00L, now)

        assertEquals(emptySet(), investments.getManuallyPricedSymbols())
        assertFalse(investments.getPortfolio().first().single().isManualPrice)
    }

    @Test
    fun `every holding of a manually priced symbol shows the manual price flag, others do not`() = runTest {
        hold(database.insertAccountRow("Taxable"), "VTI")
        hold(database.insertAccountRow("IRA"), "VTI")
        hold(database.insertAccountRow("Other"), "BND")

        investments.setManualPrice("VTI", 50_00L, now)

        val bySymbol = investments.getPortfolio().first().groupBy { it.holding.symbol }
        assertTrue(bySymbol.getValue("VTI").all { it.isManualPrice && it.currentPrice == 50_00L })
        assertFalse(bySymbol.getValue("BND").single().isManualPrice)
    }

    @Test
    fun `refreshing all prices skips a manually priced symbol and updates the rest`() = runTest {
        val account = database.insertAccountRow()
        hold(account, "VTI")
        hold(account, "BND")
        investments.setManualPrice("VTI", 123_45L, now)
        prices["VTI"] = "250.00"
        prices["BND"] = "70.00"

        val results = quotes.refreshAllPrices()

        assertEquals(setOf("BND"), results.keys, "a skipped symbol is neither a success nor a failure")
        assertEquals(listOf("BND"), requestedSymbols(), "no quote is even fetched for the manual symbol")
        assertEquals(123_45L, investments.getLatestPrice("VTI")!!.price)
        assertEquals(70_00L, investments.getLatestPrice("BND")!!.price)
        assertEquals(setOf("VTI"), investments.getManuallyPricedSymbols(), "the flag sticks until cleared")
    }

    @Test
    fun `a manual price stays put through repeated refreshes on later days`() = runTest {
        hold(database.insertAccountRow(), "VTI")
        val yesterday = now - 86_400_000L
        investments.setManualPrice("VTI", 123_45L, yesterday)
        prices["VTI"] = "250.00"

        repeat(3) { quotes.refreshAllPrices() }

        assertEquals(123_45L, investments.getLatestPrice("VTI")!!.price)
    }

    @Test
    fun `a refresh with only manually priced symbols fetches nothing`() = runTest {
        hold(database.insertAccountRow(), "VTI")
        investments.setManualPrice("VTI", 123_45L, now)

        assertEquals(emptyMap(), quotes.refreshAllPrices())
        assertEquals(0, engine.requestHistory.size)
    }

    @Test
    fun `a price typed in while a refresh is in flight is not overwritten by that refresh`() = runTest {
        hold(database.insertAccountRow(), "VTI")
        prices["VTI"] = "250.00"
        duringFetch = { investments.setManualPrice("VTI", 123_45L, now) }

        val results = quotes.refreshAllPrices()

        assertEquals(123_45L, investments.getLatestPrice("VTI")!!.price)
        assertFalse("VTI" in results.keys, "a quote that was not stored is not reported as updated")
    }

    @Test
    fun `a per-symbol refresh does not overwrite a manual price`() = runTest {
        hold(database.insertAccountRow(), "VTI")
        investments.setManualPrice("VTI", 123_45L, now)
        prices["VTI"] = "250.00"

        val result = quotes.refreshPrice("VTI")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is ManualPriceException)
        assertEquals(0, engine.requestHistory.size)
        assertEquals(123_45L, investments.getLatestPrice("VTI")!!.price)
    }

    @Test
    fun `storing a quote reports false and writes nothing for a manually priced symbol`() = runTest {
        investments.setManualPrice("VTI", 123_45L, now)

        assertFalse(investments.updateQuotedPrice("VTI", 999_00L, now, 998_00L))
        assertTrue(investments.updateQuotedPrice("BND", 70_00L, now, null))

        assertEquals(123_45L, investments.getLatestPrice("VTI")!!.price)
        assertEquals(70_00L, investments.getLatestPrice("BND")!!.price)
    }

    @Test
    fun `use quotes again clears the flag and fetches the quote`() = runTest {
        hold(database.insertAccountRow(), "VTI")
        investments.setManualPrice("VTI", 123_45L, now)
        prices["VTI"] = "250.00"

        val quote = quotes.useQuotesAgain("VTI").getOrThrow()

        assertEquals(250_00L, quote.price)
        assertEquals(250_00L, investments.getLatestPrice("VTI")!!.price)
        assertEquals(emptySet(), investments.getManuallyPricedSymbols())
        assertFalse(investments.getPortfolio().first().single().isManualPrice)
    }

    @Test
    fun `use quotes again while offline clears the flag, keeps the last price, and reports the failure`() = runTest {
        hold(database.insertAccountRow(), "VTI")
        investments.setManualPrice("VTI", 123_45L, now)

        val result = quotes.useQuotesAgain("VTI")

        assertTrue(result.isFailure)
        assertEquals(emptySet(), investments.getManuallyPricedSymbols())
        assertEquals(123_45L, investments.getLatestPrice("VTI")!!.price)
        prices["VTI"] = "250.00"
        quotes.refreshAllPrices()
        assertEquals(250_00L, investments.getLatestPrice("VTI")!!.price, "the next refresh picks it up")
    }

    @Test
    fun `clearing a symbol that is not manually priced changes nothing`() = runTest {
        investments.setManualPrice("VTI", 123_45L, now)

        investments.clearManualPrice("BND")

        assertEquals(setOf("VTI"), investments.getManuallyPricedSymbols())
    }

    @Test
    fun `setting a manual price again keeps one flag and the newest price`() = runTest {
        investments.setManualPrice("VTI", 100_00L, now)
        investments.setManualPrice("VTI", 101_00L, now)

        assertEquals(setOf("VTI"), investments.getManuallyPricedSymbols())
        assertEquals(101_00L, investments.getLatestPrice("VTI")!!.price)
    }

    @Test
    fun `deleting the last holding of a symbol clears its manual flag`() = runTest {
        val id = hold(database.insertAccountRow(), "VTI")
        investments.setManualPrice("VTI", 123_45L, now)

        investments.deleteHolding(id)

        assertEquals(emptySet(), investments.getManuallyPricedSymbols())
    }

    @Test
    fun `a symbol bought again after its last holding was deleted gets quotes`() = runTest {
        val account = database.insertAccountRow()
        investments.deleteHolding(hold(account, "VTI").also { investments.setManualPrice("VTI", 123_45L, now) })
        hold(account, "VTI")
        prices["VTI"] = "250.00"

        quotes.refreshAllPrices()

        assertEquals(250_00L, investments.getLatestPrice("VTI")!!.price)
        assertFalse(investments.getPortfolio().first().single().isManualPrice)
    }

    @Test
    fun `deleting one of two holdings of a symbol keeps its manual flag`() = runTest {
        val first = hold(database.insertAccountRow("Taxable"), "VTI")
        hold(database.insertAccountRow("IRA"), "VTI")
        investments.setManualPrice("VTI", 123_45L, now)

        investments.deleteHolding(first)

        assertEquals(setOf("VTI"), investments.getManuallyPricedSymbols())
    }

    @Test
    fun `deleting the account holding a symbol's last holding clears its manual flag`() = runTest {
        val account = database.insertAccountRow("Brokerage")
        val keep = database.insertAccountRow("IRA")
        hold(account, "VTI")
        hold(account, "BND")
        hold(keep, "BND")
        investments.setManualPrice("VTI", 123_45L, now)
        investments.setManualPrice("BND", 70_00L, now)

        AccountRepositoryImpl(database, UnconfinedTestDispatcher()).deleteAccount(account)

        assertEquals(setOf("BND"), investments.getManuallyPricedSymbols())
    }

    @Test
    fun `renaming a holding's symbol away clears the old symbol's manual flag`() = runTest {
        val id = hold(database.insertAccountRow(), "VTI")
        investments.setManualPrice("VTI", 123_45L, now)

        investments.updateHolding(investments.getHoldingById(id)!!.copy(symbol = "VTSAX"))

        assertEquals(emptySet(), investments.getManuallyPricedSymbols())
    }

    @Test
    fun `the price refresh service counts a skipped manual symbol as neither success nor failure`() = runTest {
        val account = database.insertAccountRow()
        hold(account, "VTI")
        hold(account, "BND")
        investments.setManualPrice("VTI", 123_45L, now)
        prices["BND"] = "70.00"
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()).also { scopes += it }
        val service = PriceRefreshService(quotes, investments, scope) { 1_000_000L }

        assertEquals(RefreshResult.Success(1, 0), service.refreshPrices())
        assertNull(service.lastError.value)
    }

    @Test
    fun `the price refresh service's use quotes again resumes quotes for the symbol`() = runTest {
        hold(database.insertAccountRow(), "VTI")
        investments.setManualPrice("VTI", 123_45L, now)
        prices["VTI"] = "250.00"
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()).also { scopes += it }
        val service = PriceRefreshService(quotes, investments, scope) { 1_000_000L }

        assertTrue(service.useQuotesAgain("VTI").isSuccess)

        assertEquals(250_00L, investments.getLatestPrice("VTI")!!.price)
        assertEquals(emptySet(), investments.getManuallyPricedSymbols())
    }
}
