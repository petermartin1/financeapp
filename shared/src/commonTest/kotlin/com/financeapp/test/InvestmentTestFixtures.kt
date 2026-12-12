package com.financeapp.test

import com.financeapp.data.quotes.YahooFinanceClient
import com.financeapp.data.repository.PreferencesStore
import com.financeapp.db.schema.Accounts
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/** Shared helpers for the investment / quote / performance tests. */

/** Inserts an account row directly (bypassing the repository) and returns its id. */
fun Database.insertAccountRow(name: String = "Brokerage", type: String = "INVESTMENT", isActive: Boolean = true): Long =
    transaction(this) {
        Accounts.insertAndGetId {
            it[Accounts.name] = name
            it[Accounts.type] = type
            it[Accounts.isActive] = isActive
            it[createdAt] = 0L
            it[updatedAt] = 0L
        }.value.toLong()
    }

/** In-memory [PreferencesStore]; the real one writes to the user's home directory. */
class InMemoryPreferencesStore : PreferencesStore {
    val values = mutableMapOf<String, String>()
    override suspend fun getString(key: String): String? = values[key]
    override suspend fun putString(key: String, value: String) { values[key] = value }
    override suspend fun remove(key: String) { values.remove(key) }
}

/** A Yahoo v8 chart body carrying a quote (meta) and an optional daily close history. */
fun yahooChartJson(
    price: String,
    currency: String = "USD",
    timestamps: List<Long>? = null,
    closes: List<String?>? = null,
    previousClose: String? = null,
    chartPreviousClose: String? = null
): String {
    val prev = (previousClose?.let { ",\"previousClose\":$it" } ?: "") +
        (chartPreviousClose?.let { ",\"chartPreviousClose\":$it" } ?: "")
    val ts = timestamps?.let { ",\"timestamp\":[" + it.joinToString(",") + "]" } ?: ""
    val ind = closes?.let { ",\"indicators\":{\"quote\":[{\"close\":[" + it.joinToString(",") { c -> c ?: "null" } + "]}]}" } ?: ""
    return "{\"chart\":{\"result\":[{\"meta\":{\"regularMarketPrice\":$price,\"currency\":\"$currency\",\"symbol\":\"X\"$prev}$ts$ind}],\"error\":null}}"
}

/** Responds with a JSON body and the given status. */
fun MockRequestHandleScope.respondJson(body: String, status: HttpStatusCode = HttpStatusCode.OK): HttpResponseData =
    respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))

/** The ticker in a Yahoo chart request: the last (decoded) path segment. */
val HttpRequestData.yahooSymbol: String
    get() = url.encodedPath.substringAfterLast('/').let { java.net.URLDecoder.decode(it, "UTF-8") }

/**
 * A [YahooFinanceClient] over a Ktor [MockEngine], with the same content negotiation as the
 * production client (see di/Modules.kt), so JSON decoding is exercised for real.
 */
fun mockYahooClient(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): Pair<YahooFinanceClient, MockEngine> {
    val engine = MockEngine(handler)
    val http = HttpClient(engine) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; isLenient = true })
        }
    }
    return YahooFinanceClient(http) to engine
}

/**
 * Waits (on real time, up to [timeoutMs]) for [flow] to emit a value matching [predicate]. View
 * models here run their work on Dispatchers.IO, which a test dispatcher can't advance.
 */
suspend fun <T> awaitValue(flow: Flow<T>, timeoutMs: Long = 5_000, predicate: (T) -> Boolean): T =
    withContext(Dispatchers.Default) { withTimeout(timeoutMs) { flow.first(predicate) } }
