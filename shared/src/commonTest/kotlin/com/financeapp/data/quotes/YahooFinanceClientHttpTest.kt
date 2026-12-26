package com.financeapp.data.quotes

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import com.financeapp.test.mockYahooClient
import com.financeapp.test.respondJson
import com.financeapp.test.yahooChartJson
import com.financeapp.test.yahooSymbol
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** YahooFinanceClient against a Ktor MockEngine: request shape, decoding, cents conversion, errors. */
class YahooFinanceClientHttpTest {

    @Test
    fun `getQuote converts the market price to cents rounding rather than truncating`() = runTest {
        // 187.29 * 100 == 18728.999999999996 in floating point; truncation would lose a cent.
        val (client, _) = mockYahooClient { respondJson(yahooChartJson(price = "187.29")) }

        val quote = client.getQuote("AAPL").getOrThrow()

        assertEquals(18_729L, quote.price)
        assertEquals("AAPL", quote.symbol)
    }

    @Test
    fun `getQuote reports Yahoo's previous close in cents (TODO 0_23)`() = runTest {
        val (client, _) = mockYahooClient { respondJson(yahooChartJson(price = "187.29", previousClose = "185.07")) }

        assertEquals(18_507L, client.getQuote("AAPL").getOrThrow().previousClose)
    }

    @Test
    fun `getQuote falls back to chartPreviousClose when previousClose is absent (TODO 0_23)`() = runTest {
        val (client, _) = mockYahooClient { respondJson(yahooChartJson(price = "10", chartPreviousClose = "9.5")) }

        assertEquals(9_50L, client.getQuote("X").getOrThrow().previousClose)
    }

    @Test
    fun `getQuote has no previous close when Yahoo sends none (TODO 0_23)`() = runTest {
        val (client, _) = mockYahooClient { respondJson(yahooChartJson(price = "10")) }

        assertNull(client.getQuote("X").getOrThrow().previousClose)
    }

    @Test
    fun `a quote in another currency is refused with how to price it instead`() = runTest {
        // GBp is pence: 1/100 of a pound, so never dollars either.
        for (currency in listOf("CAD", "GBP", "GBp")) {
            val (client, _) = mockYahooClient {
                respondJson(yahooChartJson(price = "70.5", currency = currency, timestamps = listOf(86_400L), closes = listOf("70.5")))
            }

            for (result in listOf(client.getQuote("VOD.L"), client.getPriceHistory("VOD.L", 5))) {
                val message = com.financeapp.ui.error.ErrorMessages.describe(result.exceptionOrNull())
                assertTrue("VOD.L" in message && currency in message && "by hand" in message, message)
            }
        }
    }

    @Test
    fun `prices are rounded to the cent in decimal, not binary`() = runTest {
        // 1.005 * 100 == 100.49999999999999 in floating point.
        val (client, _) = mockYahooClient {
            respondJson(yahooChartJson(price = "1.005", previousClose = "1.005", timestamps = listOf(86_400L), closes = listOf("1.005")))
        }

        val quote = client.getQuote("X").getOrThrow()
        assertEquals(101L, quote.price)
        assertEquals(101L, quote.previousClose)
        assertEquals(101L, client.getPriceHistory("X", 1).getOrThrow().single().price)
    }

    @Test
    fun `a cancelled request is cancelled, not a failed quote`() = runTest {
        val (client, _) = mockYahooClient { kotlinx.coroutines.awaitCancellation() }
        var returned = false
        val job = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            client.getQuote("X")
            returned = true
        }

        job.cancelAndJoin()

        assertFalse(returned)
    }

    @Test
    fun `getQuote asks for one day of daily data for the requested symbol`() = runTest {
        val (client, engine) = mockYahooClient { respondJson(yahooChartJson(price = "10")) }

        client.getQuote("MSFT")

        val request = engine.requestHistory.single()
        assertEquals("query1.finance.yahoo.com", request.url.host)
        assertEquals("/v8/finance/chart/MSFT", request.url.encodedPath)
        assertEquals("1d", request.url.parameters["interval"])
        assertEquals("1d", request.url.parameters["range"])
    }

    @Test
    fun `a symbol with a slash stays one path segment on the wire`() = runTest {
        val (client, engine) = mockYahooClient { respondJson(yahooChartJson(price = "10")) }

        client.getQuote("BRK/B")

        val request = engine.requestHistory.single()
        assertEquals("/v8/finance/chart/BRK%2FB", request.url.encodedPath)
        assertEquals("BRK/B", request.yahooSymbol)
    }

    @Test
    fun `getQuote reports an HTTP error status as a failure naming the status and symbol`() = runTest {
        val (client, _) = mockYahooClient { respondJson("{}", HttpStatusCode.NotFound) }

        val result = client.getQuote("NOPE")

        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()!!.message!!
        assertTrue("HTTP 404" in message, message)
        assertTrue("NOPE" in message, message)
    }

    @Test
    fun `getQuote fails when Yahoo returns no result for the symbol`() = runTest {
        val (client, _) = mockYahooClient { respondJson("{\"chart\":{\"result\":[],\"error\":null}}") }

        val result = client.getQuote("ZZZZ")

        assertEquals("No data for symbol: ZZZZ", result.exceptionOrNull()?.message)
    }

    @Test
    fun `getQuote turns an undecodable body into a failure instead of throwing`() = runTest {
        val (client, _) = mockYahooClient { respondJson("<html>rate limited</html>") }

        val result = client.getQuote("AAPL")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.startsWith("Couldn't get a quote for AAPL"))
    }

    @Test
    fun `getQuotes returns one result per symbol across batches with failures kept separate`() = runTest {
        // 12 symbols span two batches of 10; S7 fails and must not affect the others.
        val symbols = (1..12).map { "S$it" }
        val (client, engine) = mockYahooClient { request ->
            val symbol = request.yahooSymbol
            if (symbol == "S7") respondJson("{}", HttpStatusCode.InternalServerError)
            else respondJson(yahooChartJson(price = symbol.drop(1) + ".01"))
        }

        val results = client.getQuotes(symbols)

        assertEquals(symbols.toSet(), results.keys)
        assertEquals(12, engine.requestHistory.size)
        assertTrue(results.getValue("S7").isFailure)
        assertEquals(101L, results.getValue("S1").getOrThrow().price)
        assertEquals(1_201L, results.getValue("S12").getOrThrow().price)
    }

    @Test
    fun `getQuotes with no symbols makes no requests`() = runTest {
        val (client, engine) = mockYahooClient { respondJson(yahooChartJson(price = "1")) }

        assertEquals(emptyMap(), client.getQuotes(emptyList()))
        assertEquals(0, engine.requestHistory.size)
    }

    @Test
    fun `getPriceHistory converts seconds to millis and dollars to cents, skipping null closes`() = runTest {
        val (client, _) = mockYahooClient {
            respondJson(
                yahooChartJson(
                    price = "12",
                    timestamps = listOf(1_700_000_000L, 1_700_086_400L, 1_700_172_800L),
                    closes = listOf("10.5", null, "0.07")
                )
            )
        }

        val history = client.getPriceHistory("VTI", 5).getOrThrow()

        assertEquals(
            listOf(
                HistoricalPrice("VTI", 1_700_000_000_000L, 1_050L),
                HistoricalPrice("VTI", 1_700_172_800_000L, 7L)
            ),
            history
        )
    }

    @Test
    fun `getPriceHistory requests the given number of days`() = runTest {
        val (client, engine) = mockYahooClient { respondJson(yahooChartJson(price = "1", timestamps = emptyList(), closes = emptyList())) }

        client.getPriceHistory("VTI", 30)

        assertEquals("30d", engine.requestHistory.single().url.parameters["range"])
        assertEquals("1d", engine.requestHistory.single().url.parameters["interval"])
    }

    @Test
    fun `getPriceHistory with no indicator block is an empty history, not an error`() = runTest {
        val (client, _) = mockYahooClient { respondJson(yahooChartJson(price = "1", timestamps = listOf(1L, 2L))) }

        assertEquals(emptyList(), client.getPriceHistory("VTI", 2).getOrThrow())
    }

    @Test
    fun `getPriceHistory reports an HTTP error as a failure`() = runTest {
        val (client, _) = mockYahooClient { respondJson("{}", HttpStatusCode.TooManyRequests) }

        val result = client.getPriceHistory("VTI", 5)

        assertTrue("HTTP 429" in result.exceptionOrNull()!!.message!!)
    }

    @Test
    fun `getPriceHistory fails when Yahoo returns no result`() = runTest {
        val (client, _) = mockYahooClient { respondJson("{\"chart\":{\"result\":[]}}") }

        assertEquals("No data for symbol: VTI", client.getPriceHistory("VTI", 5).exceptionOrNull()?.message)
    }

    @Test
    fun `getPriceHistory turns a network exception into a failure`() = runTest {
        val (client, _) = mockYahooClient { throw java.io.IOException("connection reset") }

        val result = client.getPriceHistory("VTI", 5)

        assertTrue(result.exceptionOrNull()!!.message!!.startsWith("Couldn't get price history for VTI"))
        assertFalse(result.exceptionOrNull()!!.message!!.contains("connection reset"))
    }
}
