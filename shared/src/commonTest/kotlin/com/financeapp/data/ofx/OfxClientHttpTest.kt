package com.financeapp.data.ofx

import com.financeapp.security.RateLimitException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** OfxClient over a Ktor MockEngine: what it sends to the bank and how it reads the reply. */
class OfxClientHttpTest {

    private val requests = mutableListOf<HttpRequestData>()
    private var reply: () -> Pair<String, HttpStatusCode> = { OK_RESPONSE to HttpStatusCode.OK }
    private var failWith: Throwable? = null

    private val client = OfxClient { _ ->
        HttpClient(MockEngine { request ->
            requests += request
            failWith?.let { throw it }
            val (body, status) = reply()
            respond(body, status)
        })
    }

    private val config = BankConfig(
        name = "Test CU",
        ofxUrl = "https://ofx.test-cu.example/ofx",
        fiOrg = "TestCU",
        fiId = "1234",
        routingNumber = "071000013",
        brokerId = "broker.example"
    )
    private val creds = BankCredentials(odataConnectionId = 1, userId = "alice", password = "p&ss<word>")

    private fun HttpRequestData.text() = (body as TextContent).text

    private suspend fun fetch(
        type: OfxAccountType = OfxAccountType.CHECKING,
        start: LocalDate = LocalDate(2024, 2, 1),
        end: LocalDate = LocalDate(2024, 2, 29),
        credentials: BankCredentials = creds
    ) = client.fetchTransactions(config, credentials, "ACCT-9", type, start, end)

    @Test
    fun `a statement request is POSTed as OFX to the bank's URL and the reply body is returned`() = runTest {
        val result = fetch()

        assertEquals(OK_RESPONSE, result.getOrThrow())
        val request = requests.single()
        assertEquals("https://ofx.test-cu.example/ofx", request.url.toString())
        assertEquals("POST", request.method.value)
        assertEquals("application/x-ofx", request.body.contentType.toString())
    }

    @Test
    fun `the statement request carries the exact date window, account and escaped credentials`() = runTest {
        fetch(start = LocalDate(2024, 1, 31), end = LocalDate(2024, 2, 29))

        val body = requests.single().text()
        assertTrue(body.contains("<DTSTART>20240131</DTSTART><DTEND>20240229</DTEND>"), body)
        assertTrue(body.contains("<BANKID>071000013</BANKID><ACCTID>ACCT-9</ACCTID><ACCTTYPE>CHECKING</ACCTTYPE>"), body)
        assertTrue(body.contains("<USERID>alice</USERID><USERPASS>p&amp;ss&lt;word&gt;</USERPASS>"), body)
        assertTrue(body.contains("<ORG>TestCU</ORG><FID>1234</FID>"), body)
        assertTrue(body.startsWith("OFXHEADER:100"), body)
    }

    @Test
    fun `a savings request asks for a SAVINGS bank statement`() = runTest {
        fetch(type = OfxAccountType.SAVINGS)
        assertTrue(requests.single().text().contains("<ACCTTYPE>SAVINGS</ACCTTYPE>"))
    }

    @Test
    fun `a credit card request uses the credit card message set without a routing number`() = runTest {
        fetch(type = OfxAccountType.CREDIT_CARD)

        val body = requests.single().text()
        assertTrue(body.contains("<CCSTMTRQ><CCACCTFROM><ACCTID>ACCT-9</ACCTID></CCACCTFROM>"), body)
        assertFalse(body.contains("<BANKID>"), body)
    }

    @Test
    fun `an investment request names the broker and asks for positions and balances`() = runTest {
        fetch(type = OfxAccountType.INVESTMENT)

        val body = requests.single().text()
        assertTrue(body.contains("<INVACCTFROM><BROKERID>broker.example</BROKERID><ACCTID>ACCT-9</ACCTID>"), body)
        assertTrue(body.contains("<INCPOS><INCLUDE>Y</INCLUDE></INCPOS><INCBAL>Y</INCBAL>"), body)
    }

    @Test
    fun `a sign-on rejection is reported as an authentication failure, not as data`() = runTest {
        reply = { AUTH_FAILED_RESPONSE to HttpStatusCode.OK }

        val result = fetch()

        assertEquals("Authentication failed", result.exceptionOrNull()?.message)
    }

    @Test
    fun `a network error is returned as a failure`() = runTest {
        failWith = java.io.IOException("connection reset")

        val result = fetch()

        assertIs<java.io.IOException>(result.exceptionOrNull())
    }

    @Test
    fun `after five failed logins the user is locked out without contacting the bank`() = runTest {
        reply = { AUTH_FAILED_RESPONSE to HttpStatusCode.OK }
        repeat(5) { assertTrue(fetch().isFailure) }
        assertEquals(5, requests.size)

        val sixth = fetch()

        assertIs<RateLimitException>(sixth.exceptionOrNull())
        assertEquals(5, requests.size)
    }

    @Test
    fun `a lockout for one user does not block another user at the same bank`() = runTest {
        reply = { AUTH_FAILED_RESPONSE to HttpStatusCode.OK }
        repeat(5) { fetch() }
        reply = { OK_RESPONSE to HttpStatusCode.OK }

        val other = fetch(credentials = BankCredentials(2, "bob", "password1"))

        assertTrue(other.isSuccess)
    }

    @Test
    fun `a successful login clears earlier failures`() = runTest {
        reply = { AUTH_FAILED_RESPONSE to HttpStatusCode.OK }
        repeat(4) { fetch() }
        reply = { OK_RESPONSE to HttpStatusCode.OK }
        assertTrue(fetch().isSuccess)
        reply = { AUTH_FAILED_RESPONSE to HttpStatusCode.OK }

        // Four more failures would lock out only if the earlier four still counted.
        repeat(4) { fetch() }
        reply = { OK_RESPONSE to HttpStatusCode.OK }

        assertTrue(fetch().isSuccess)
    }

    @Test
    fun `a plain-HTTP bank URL is refused before anything is sent`() = runTest {
        val insecure = config.copy(ofxUrl = "http://ofx.test-cu.example/ofx")

        assertFailsWith<IllegalArgumentException> {
            client.fetchTransactions(insecure, creds, "ACCT-9", OfxAccountType.CHECKING, LocalDate(2024, 1, 1), LocalDate(2024, 1, 2))
        }
        assertEquals(0, requests.size)
    }

    @Test
    fun `an account-list request asks for account info and returns the reply`() = runTest {
        val result = client.fetchAccounts(config, creds)

        assertEquals(OK_RESPONSE, result.getOrThrow())
        val body = requests.single().text()
        assertTrue(body.contains("<ACCTINFORQ><DTACCTUP>19700101</DTACCTUP></ACCTINFORQ>"), body)
        assertTrue(body.contains("<USERID>alice</USERID>"), body)
    }

    @Test
    fun `an account-list sign-on rejection is an authentication failure`() = runTest {
        reply = { AUTH_FAILED_RESPONSE to HttpStatusCode.OK }
        assertEquals("Authentication failed", client.fetchAccounts(config, creds).exceptionOrNull()?.message)
    }

    @Test
    fun `an account-list network error is a failure`() = runTest {
        failWith = java.io.IOException("timeout")
        assertTrue(client.fetchAccounts(config, creds).isFailure)
    }

    @Test
    fun `an HTTP server error is a failure, not a successful reply`() = runTest {
        reply = { "<html>Service Unavailable</html>" to HttpStatusCode.ServiceUnavailable }

        assertTrue(fetch().isFailure)
    }

    companion object {
        const val OK_RESPONSE = "<OFX><SIGNONMSGSRSV1><SONRS><STATUS><CODE>0<SEVERITY>INFO</STATUS></SONRS></SIGNONMSGSRSV1></OFX>"
        const val AUTH_FAILED_RESPONSE = "<OFX><SIGNONMSGSRSV1><SONRS><STATUS><CODE>15500<SEVERITY>ERROR</STATUS></SONRS></SIGNONMSGSRSV1></OFX>"
    }

    @Test
    fun `an error page is a failed login even when it holds no OFX error code`() = runTest {
        for (page in listOf("<html>Not Found</html>" to HttpStatusCode.NotFound, "<html>Welcome</html>" to HttpStatusCode.OK, OK_RESPONSE to HttpStatusCode.ServiceUnavailable)) {
            reply = { page }
            assertTrue(client.fetchAccounts(config, creds.copy(userId = "u${page.second.value}${page.first.length}")).isFailure, "$page")
        }
    }
}
