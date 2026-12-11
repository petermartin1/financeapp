package com.financeapp.data.ofx

import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.post
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The production HTTP clients (no test override), exercised against localhost only. */
class OfxClientRealEngineTest {

    private fun unusedPort(): Int = ServerSocket(0).use { it.localPort }

    private val creds = BankCredentials(0, "alice", "password1")

    @Test
    fun `an unreachable bank is a failed result, not a crash`() = runBlocking {
        val config = BankConfig("Local", "https://127.0.0.1:${unusedPort()}/ofx", "Org", "1")

        val result = OfxClient().fetchAccounts(config, creds)

        assertTrue(result.isFailure)
    }

    @Test
    fun `a pinned bank that is unreachable is a failed result, not a crash`() = runBlocking {
        val config = BankConfig(
            "Pinned", "https://127.0.0.1:${unusedPort()}/ofx", "Org", "1",
            certificatePins = listOf("sha256/" + "A".repeat(43) + "=")
        )

        val result = OfxClient().fetchTransactions(
            config, creds, "1", OfxAccountType.CHECKING, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31)
        )

        assertTrue(result.isFailure)
    }

    @Test
    fun `the secure client does not follow a redirect of an OFX POST to another host`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("Location", "http://evil.example/steal")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.start()
        try {
            val client = createSecureHttpClient(emptyMap())
            val response = client.post("http://127.0.0.1:${server.address.port}/ofx")
            client.close()

            assertEquals(HttpStatusCode.Found, response.status)
        } finally {
            server.stop(0)
        }
    }
}
