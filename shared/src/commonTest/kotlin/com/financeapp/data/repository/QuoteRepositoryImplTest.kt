package com.financeapp.data.repository

import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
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
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** QuoteRepositoryImpl over a real H2 database and a mocked Yahoo endpoint. */
class QuoteRepositoryImplTest {
    private lateinit var database: Database
    private lateinit var investments: InvestmentRepositoryImpl
    private val prefs = InMemoryPreferencesStore()

    /** Symbol -> price string; anything missing answers HTTP 500. */
    private val prices = mutableMapOf<String, String>()
    private lateinit var engine: MockEngine
    private lateinit var repository: QuoteRepositoryImpl

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        investments = InvestmentRepositoryImpl(database, UnconfinedTestDispatcher())
        val (client, mock) = mockYahooClient { request ->
            val price = prices[request.yahooSymbol]
            if (price == null) respondJson("{}", HttpStatusCode.InternalServerError)
            else respondJson(yahooChartJson(price = price))
        }
        engine = mock
        repository = QuoteRepositoryImpl(client, investments, prefs)
    }

    @AfterTest
    fun tearDown() = database.clearAllTables()

    private suspend fun hold(accountId: Long, symbol: String) =
        investments.insertHolding(Holding(accountId = accountId, symbol = symbol, name = null, shares = 1.0, costBasis = 100))

    @Test
    fun `refreshAllPrices with no holdings makes no requests and does not stamp a refresh time`() = runTest {
        val results = repository.refreshAllPrices()

        assertEquals(emptyMap(), results)
        assertEquals(0, engine.requestHistory.size)
        assertNull(repository.getLastRefreshTime())
    }

    @Test
    fun `refreshAllPrices fetches a symbol held in two accounts only once`() = runTest {
        hold(database.insertAccountRow("Taxable"), "VTI")
        hold(database.insertAccountRow("IRA"), "VTI")
        prices["VTI"] = "250.10"

        val results = repository.refreshAllPrices()

        assertEquals(setOf("VTI"), results.keys)
        assertEquals(1, engine.requestHistory.size)
        assertEquals(25_010L, investments.getLatestPrice("VTI")!!.price)
    }

    @Test
    fun `refreshAllPrices also fetches a symbol only sold short, until it is covered`() = runTest { // TODO 3.7
        val account = database.insertAccountRow()
        fun trade(id: String, action: InvestmentAction, day: Int) =
            ImportedInvestmentTransaction(id, LocalDate(2024, 1, day), action, "GME", null, 1.0, 20_00)
        investments.importInvestmentTransactions(account, listOf(trade("S", InvestmentAction.SELL_SHORT, 5)))
        prices["GME"] = "25.00"

        assertEquals(setOf("GME"), repository.refreshAllPrices().keys)
        investments.importInvestmentTransactions(account, listOf(trade("C", InvestmentAction.BUY_TO_COVER, 6)))
        assertEquals(emptySet(), repository.refreshAllPrices().keys)
    }

    @Test
    fun `a failed quote leaves that symbol's last price untouched while others update`() = runTest {
        val account = database.insertAccountRow()
        hold(account, "GOOD")
        hold(account, "BAD")
        investments.updatePrice("BAD", 5_000L, 0L) // an old known price
        prices["GOOD"] = "12.34"

        val results = repository.refreshAllPrices()

        assertTrue(results.getValue("BAD").isFailure)
        assertEquals(1_234L, investments.getLatestPrice("GOOD")!!.price)
        assertEquals(5_000L, investments.getLatestPrice("BAD")!!.price)
        assertTrue(repository.getLastRefreshTime() != null, "one success is enough to stamp the refresh")
    }

    @Test
    fun `when every quote fails the last refresh time is not stamped`() = runTest {
        hold(database.insertAccountRow(), "BAD")

        repository.refreshAllPrices()

        assertNull(repository.getLastRefreshTime())
    }

    @Test
    fun `refreshPrice stores the fetched price`() = runTest {
        prices["AAPL"] = "199.99"

        val quote = repository.refreshPrice("AAPL").getOrThrow()

        assertEquals(19_999L, quote.price)
        assertEquals(19_999L, investments.getLatestPrice("AAPL")!!.price)
    }

    @Test
    fun `refreshing stores Yahoo's previous close alongside the price (TODO 0_23)`() = runTest {
        hold(database.insertAccountRow(), "VTI")
        val (client, _) = mockYahooClient { respondJson(yahooChartJson(price = "250.10", previousClose = "248.00")) }
        val repo = QuoteRepositoryImpl(client, investments, prefs)

        repo.refreshAllPrices()
        assertEquals(24_800L, investments.getLatestPrice("VTI")!!.previousClose)

        repo.refreshPrice("AAPL")
        assertEquals(24_800L, investments.getLatestPrice("AAPL")!!.previousClose)
    }

    @Test
    fun `a failed refreshPrice writes nothing`() = runTest {
        val result = repository.refreshPrice("AAPL")

        assertTrue(result.isFailure)
        assertNull(investments.getLatestPrice("AAPL"))
    }

    @Test
    fun `fetchPriceHistory passes Yahoo's history through`() = runTest {
        val (client, _) = mockYahooClient {
            respondJson(yahooChartJson(price = "1", timestamps = listOf(86_400L), closes = listOf("3.21")))
        }
        val repo = QuoteRepositoryImpl(client, investments, prefs)

        val history = repo.fetchPriceHistory("VTI", 1).getOrThrow()

        assertEquals(1, history.size)
        assertEquals(86_400_000L, history.single().date)
        assertEquals(321L, history.single().price)
    }

    @Test
    fun `the last refresh time round-trips through preferences`() = runTest {
        repository.setLastRefreshTime(1_733_500_000_123L)

        assertEquals(1_733_500_000_123L, repository.getLastRefreshTime())
    }

    @Test
    fun `a corrupted stored refresh time reads as never refreshed`() = runTest {
        prefs.values["last_quote_refresh"] = "not-a-number"

        assertNull(repository.getLastRefreshTime())
    }

    @Test
    fun `a price in another currency is never stored as dollars`() = runTest {
        hold(database.insertAccountRow(), "VOD.L")
        val (client, _) = mockYahooClient { respondJson(yahooChartJson(price = "70", currency = "GBp")) }
        val repo = QuoteRepositoryImpl(client, investments, prefs)

        assertTrue(repo.refreshAllPrices().getValue("VOD.L").isFailure)
        assertTrue(repo.refreshPrice("VOD.L").isFailure)
        assertNull(investments.getLatestPrice("VOD.L"))
    }
}
