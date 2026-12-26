package com.financeapp.data.ofx

import com.financeapp.db.schema.BankConnections
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.PayeeAlias
import com.financeapp.domain.model.MatchType
import com.financeapp.test.ImportTestStack
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import com.financeapp.test.storedTransactions
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class FakeBankCredentialStore : BankCredentialStore {
    val values = mutableMapOf<String, String>()
    var failStores = false
    override fun store(key: String, value: String): Boolean {
        if (failStores) return false
        values[key] = value
        return true
    }
    override fun retrieve(key: String): String? = values[key]
    override fun delete(key: String): Boolean = values.remove(key) != null
}

/** OfxRepository with a real H2 database and import stack, the bank faked by a Ktor MockEngine. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfxRepositoryTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var stack: ImportTestStack
    private lateinit var credentials: FakeBankCredentialStore
    private lateinit var repo: OfxRepository
    private val requests = mutableListOf<HttpRequestData>()
    /** Bank reply for a request body. */
    private var bank: (String) -> String = { SIGNON_OK }
    private var networkDown = false

    private val alliant = BankConfigs.ALLIANT_CREDIT_UNION.name

    @BeforeTest
    fun setup() {
        stack = ImportTestStack(createTestDatabase(), dispatcher)
        credentials = FakeBankCredentialStore()
        val client = OfxClient { _ ->
            HttpClient(MockEngine { request ->
                requests += request
                if (networkDown) throw java.io.IOException("offline")
                respond(bank((request.body as TextContent).text), HttpStatusCode.OK)
            })
        }
        repo = OfxRepository(stack.database, client, stack.importRepository, credentials, com.financeapp.data.fileimport.OfxParser(), dispatcher)
    }

    private fun HttpRequestData.text() = (body as TextContent).text

    private suspend fun localAccount(name: String) =
        stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = name))

    private suspend fun connected(): Long = repo.addConnection(alliant, "alice", "correct-horse").getOrThrow()

    // --- addConnection ---

    @Test
    fun `adding a connection tests the login, saves it and keeps the password only in the keystore`() = runTest {
        val id = repo.addConnection(alliant, "alice", "correct-horse").getOrThrow()

        val saved = repo.getConnectionById(id)
        assertEquals(alliant, saved?.bankName)
        assertEquals("alice", saved?.userId)
        assertNull(saved?.lastSynced)
        assertEquals("correct-horse", credentials.values["bank_connection_$id"])
        assertTrue(requests.single().text().contains("<ACCTINFORQ>"))
        assertEquals(listOf(id), repo.getAllConnections().first().map { it.id })
    }

    @Test
    fun `an unsupported bank is refused without contacting anyone`() = runTest {
        val result = repo.addConnection("Bank of Nowhere", "alice", "correct-horse")

        assertEquals("Bank not supported", result.exceptionOrNull()?.message)
        assertEquals(0, requests.size)
        assertEquals(emptyList(), repo.getAllConnections().first())
    }

    @Test
    fun `a blank bank name is refused`() = runTest {
        assertEquals("Invalid bank name", repo.addConnection(" ", "alice", "correct-horse").exceptionOrNull()?.message)
    }

    @Test
    fun `a user id with control characters is refused`() = runTest {
        assertEquals("Invalid user ID format", repo.addConnection(alliant, "alice\nbob", "correct-horse").exceptionOrNull()?.message)
        assertEquals(0, requests.size)
    }

    @Test
    fun `an empty password is refused with the reason`() = runTest {
        assertEquals("Password cannot be empty", repo.addConnection(alliant, "alice", "").exceptionOrNull()?.message)
    }

    @Test
    fun `an unreachable bank does not save the connection`() = runTest {
        networkDown = true

        val result = repo.addConnection(alliant, "alice", "correct-horse")

        assertEquals("Unable to connect to bank", result.exceptionOrNull()?.message)
        assertEquals(emptyList(), repo.getAllConnections().first())
        assertTrue(credentials.values.isEmpty())
    }

    @Test
    fun `a non-authentication bank error code is reported with its code and nothing is saved`() = runTest {
        bank = { SIGNON_OK.replace("<CODE>0", "<CODE>2003") }

        val result = repo.addConnection(alliant, "alice", "correct-horse")

        assertEquals("Authentication failed (code: 2003)", result.exceptionOrNull()?.message)
        assertEquals(emptyList(), repo.getAllConnections().first())
    }

    @Test
    fun `if the keystore refuses the password the connection is rolled back`() = runTest {
        credentials.failStores = true

        val result = repo.addConnection(alliant, "alice", "correct-horse")

        assertEquals("Failed to store credentials securely", result.exceptionOrNull()?.message)
        assertEquals(emptyList(), repo.getAllConnections().first())
    }

    @Test
    fun `a wrong password is reported as invalid credentials`() = runTest {
        bank = { SIGNON_OK.replace("<CODE>0", "<CODE>15500") }
        assertEquals("Invalid credentials", repo.addConnection(alliant, "alice", "wrong-pass").exceptionOrNull()?.message)
    }

    @Test
    fun `a reply that is not OFX does not save the connection`() = runTest {
        bank = { "<html><body>503 Service Unavailable</body></html>" }

        val result = repo.addConnection(alliant, "alice", "correct-horse")

        assertTrue(result.isFailure)
        assertEquals(emptyList(), repo.getAllConnections().first())
    }

    // --- syncConnection ---

    @Test
    fun `syncing imports each linked account's statement into its local account and stamps lastSynced`() = runTest {
        val id = connected()
        val checking = localAccount("Checking")
        val card = localAccount("Visa")
        repo.linkAccount(id, checking, "CHK-1", OfxAccountType.CHECKING)
        repo.linkAccount(id, card, "CC-9", OfxAccountType.CREDIT_CARD)
        bank = { body ->
            when {
                "CHK-1" in body -> statement("CHK-1", trn("C1", "-1234.56", "RENT"), trn("C2", "2500.00", "PAYROLL"))
                "CC-9" in body -> statement("CC-9", trn("V1", "-19.99", "NETFLIX"))
                else -> SIGNON_OK
            }
        }

        val summary = repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31)).getOrThrow()

        assertEquals(SyncSummary(imported = 3, duplicates = 0, failedAccounts = 0), summary)
        val rows = stack.database.storedTransactions()
        assertEquals(listOf(-123_456L, 250_000L), rows.filter { it.accountId == checking }.map { it.amount })
        assertEquals(listOf(-1_999L), rows.filter { it.accountId == card }.map { it.amount })
        assertNotNull(repo.getConnectionById(id)?.lastSynced)
    }

    @Test
    fun `syncing an investment account imports its trades into holdings and its cash rows into the register`() = runTest {
        val id = connected()
        val brokerage = localAccount("Brokerage")
        repo.linkAccount(id, brokerage, "INV-1", OfxAccountType.INVESTMENT)
        val samples = com.financeapp.test.InvestmentOfxSamples
        bank = { body ->
            if ("INV-1" in body) samples.statement(
                samples.cash("C1", "20240102", "2000.00", "Deposit") +
                    samples.buy("B1", "20240105", samples.AAPL, "10", "150.00", "-1501.00"),
                acctId = "INV-1"
            ) else SIGNON_OK
        }

        val summary = repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31)).getOrThrow()

        assertEquals(SyncSummary(imported = 2, duplicates = 0, failedAccounts = 0), summary)
        val holding = stack.investmentRepository.getHoldingsByAccount(brokerage).first().single()
        assertEquals("AAPL", holding.symbol)
        assertEquals(10.0, holding.shares)
        assertEquals(1501_00L, holding.costBasis)
        assertEquals(listOf(2000_00L, -1501_00L), stack.database.storedTransactions().map { it.amount })

        val second = repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31)).getOrThrow()
        assertEquals(SyncSummary(imported = 0, duplicates = 2, failedAccounts = 0), second)
        assertEquals(10.0, stack.investmentRepository.getHoldingsByAccount(brokerage).first().single().shares)
    }

    @Test
    fun `the sync request asks for exactly the requested date window`() = runTest {
        val id = connected()
        repo.linkAccount(id, localAccount("Checking"), "CHK-1", OfxAccountType.CHECKING)
        bank = { statement("CHK-1") }

        repo.syncConnection(id, LocalDate(2023, 12, 31), LocalDate(2024, 2, 29)).getOrThrow()

        assertTrue(requests.last().text().contains("<DTSTART>20231231</DTSTART><DTEND>20240229</DTEND>"))
    }

    @Test
    fun `syncing twice imports nothing new the second time`() = runTest {
        val id = connected()
        repo.linkAccount(id, localAccount("Checking"), "CHK-1", OfxAccountType.CHECKING)
        bank = { statement("CHK-1", trn("C1", "-5.00", "COFFEE")) }
        repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31)).getOrThrow()

        val second = repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31)).getOrThrow()

        assertEquals(SyncSummary(imported = 0, duplicates = 1, failedAccounts = 0), second)
        assertEquals(1, stack.database.storedTransactions().size)
    }

    @Test
    fun `one account's bank error is counted while the other account still imports`() = runTest {
        val id = connected()
        val checking = localAccount("Checking")
        repo.linkAccount(id, checking, "CHK-1", OfxAccountType.CHECKING)
        repo.linkAccount(id, localAccount("Savings"), "SAV-2", OfxAccountType.SAVINGS)
        bank = { body ->
            if ("SAV-2" in body) statement("SAV-2", trn("S1", "1.00", "INTEREST")).replace("<STMTTRNRS><STATUS><CODE>0", "<STMTTRNRS><STATUS><CODE>2003")
            else statement("CHK-1", trn("C1", "-5.00", "COFFEE"))
        }

        val summary = repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31)).getOrThrow()

        assertEquals(SyncSummary(imported = 1, duplicates = 0, failedAccounts = 1), summary)
        assertEquals(listOf(checking), stack.database.storedTransactions().map { it.accountId })
    }

    @Test
    fun `when every account fails the sync fails and lastSynced is not stamped`() = runTest {
        val id = connected()
        repo.linkAccount(id, localAccount("Checking"), "CHK-1", OfxAccountType.CHECKING)
        networkDown = true

        val result = repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31))

        assertEquals("Failed to sync - check your connection", result.exceptionOrNull()?.message)
        assertNull(repo.getConnectionById(id)?.lastSynced)
    }

    @Test
    fun `syncing an unknown connection fails`() = runTest {
        assertEquals("Connection not found", repo.syncConnection(404, LocalDate(2024, 1, 1), LocalDate(2024, 1, 2)).exceptionOrNull()?.message)
    }

    @Test
    fun `syncing a connection with no linked accounts fails without fetching statements`() = runTest {
        val id = connected()
        requests.clear()

        val result = repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 2))

        assertEquals("No accounts linked to this connection", result.exceptionOrNull()?.message)
        assertEquals(0, requests.size)
    }

    @Test
    fun `syncing without a stored password asks the user to re-add the connection`() = runTest {
        val id = connected()
        credentials.values.clear()

        val result = repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 2))

        assertEquals("Credentials expired - please re-add the connection", result.exceptionOrNull()?.message)
    }

    @Test
    fun `a connection for a bank that is no longer supported cannot sync`() = runTest {
        val id = transaction(stack.database) {
            BankConnections.insert {
                it[bankName] = "Defunct Savings & Loan"
                it[userId] = "alice"
                it[lastSynced] = null
                it[createdAt] = 1_700_000_000_000
            }[BankConnections.id].value.toLong()
        }

        val result = repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 2))

        assertEquals("Bank configuration not found", result.exceptionOrNull()?.message)
    }

    @Test
    fun `a synced row whose name has a remembered alias is assigned that payee`() = runTest {
        val id = connected()
        repo.linkAccount(id, localAccount("Checking"), "CHK-1", OfxAccountType.CHECKING)
        val starbucks = stack.payeeRepository.insertPayee(Payee(name = "Starbucks"))
        stack.payeeMatchingRepository.batchInsertAliases(listOf(PayeeAlias(
            aliasName = "STARBUCKS STORE 00123", canonicalPayeeId = starbucks, matchType = MatchType.MANUAL,
            confidence = null, createdAt = kotlin.time.Instant.fromEpochMilliseconds(0)
        )))
        bank = { statement("CHK-1", trn("C1", "-5.75", "STARBUCKS STORE 00123")) }

        repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31)).getOrThrow()

        assertEquals("Starbucks", stack.database.storedTransactions().single().payeeName)
    }

    @Test
    fun `a synced row takes its alias's preferred category, or else its payee's default category`() = runTest {
        val id = connected()
        repo.linkAccount(id, localAccount("Checking"), "CHK-1", OfxAccountType.CHECKING)
        val coffee = stack.categoryRepository.insertCategory(Category(name = "Coffee", type = CategoryType.EXPENSE))
        val groceries = stack.categoryRepository.insertCategory(Category(name = "Groceries", type = CategoryType.EXPENSE))
        val starbucks = stack.payeeRepository.insertPayee(Payee(name = "Starbucks"))
        val safeway = stack.payeeRepository.insertPayee(Payee(name = "Safeway", defaultCategoryId = groceries))
        stack.payeeMatchingRepository.batchInsertAliases(listOf(
            PayeeAlias(aliasName = "STARBUCKS STORE 00123", canonicalPayeeId = starbucks, matchType = MatchType.MANUAL,
                confidence = null, preferredCategoryId = coffee, createdAt = kotlin.time.Instant.fromEpochMilliseconds(0)),
            PayeeAlias(aliasName = "SAFEWAY #42", canonicalPayeeId = safeway, matchType = MatchType.MANUAL,
                confidence = null, createdAt = kotlin.time.Instant.fromEpochMilliseconds(0))
        ))
        bank = { statement("CHK-1", trn("C1", "-5.75", "STARBUCKS STORE 00123"), trn("C2", "-40.00", "SAFEWAY #42")) }

        repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31)).getOrThrow()

        val rows = stack.database.storedTransactions()
        assertEquals(listOf("Starbucks" to coffee, "Safeway" to groceries), rows.map { it.payeeName to it.categoryId })
        assertEquals(listOf(-575L, -4000L), rows.map { it.amount })
    }

    @Test
    fun `a synced name with no alias becomes one payee named as the bank wrote it`() = runTest {
        val id = connected()
        repo.linkAccount(id, localAccount("Checking"), "CHK-1", OfxAccountType.CHECKING)
        bank = { statement("CHK-1", trn("C1", "-3.00", "CORNER DELI"), trn("C2", "-4.00", "CORNER DELI")) }

        val summary = repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31)).getOrThrow()

        assertEquals(2, summary.imported)
        assertEquals(listOf("CORNER DELI", "CORNER DELI"), stack.database.storedTransactions().map { it.payeeName })
        assertEquals(listOf("CORNER DELI"), stack.payeeRepository.getAllPayees().first().map { it.name })
    }

    // --- deleteConnection ---

    @Test
    fun `deleting a connection removes it, its account links and its stored password`() = runTest {
        val id = connected()
        val keep = repo.addConnection(alliant, "bob", "battery-staple").getOrThrow()
        repo.linkAccount(id, localAccount("Checking"), "CHK-1", OfxAccountType.CHECKING)

        repo.deleteConnection(id)

        assertEquals(listOf(keep), repo.getAllConnections().first().map { it.id })
        assertNull(credentials.values["bank_connection_$id"])
        assertEquals("battery-staple", credentials.values["bank_connection_$keep"])
    }

    companion object {
        const val SIGNON_OK = "<OFX><SIGNONMSGSRSV1><SONRS><STATUS><CODE>0<SEVERITY>INFO</STATUS></SONRS></SIGNONMSGSRSV1></OFX>"

        fun trn(fitId: String, amount: String, name: String) =
            "<STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240115<TRNAMT>$amount<FITID>$fitId<NAME>$name</STMTTRN>"

        fun statement(acctId: String, vararg trns: String) = """
            <OFX><SIGNONMSGSRSV1><SONRS><STATUS><CODE>0<SEVERITY>INFO</STATUS></SONRS></SIGNONMSGSRSV1>
            <BANKMSGSRSV1><STMTTRNRS><STATUS><CODE>0<SEVERITY>INFO</STATUS><STMTRS><CURDEF>USD
            <BANKACCTFROM><BANKID>1<ACCTID>$acctId<ACCTTYPE>CHECKING</BANKACCTFROM>
            <BANKTRANLIST>${trns.joinToString("")}</BANKTRANLIST></STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>
        """.trimIndent()
    }

    @Test
    fun `a sync summary lists what it couldn't import`() {
        val summary = SyncSummary(imported = 3, duplicates = 0, unreadableRows = 2, notApplied = listOf("2024-01-05 Sell VTI: only 5 shares were held."))
        assertTrue(summary.hasProblems)
        assertEquals(listOf("2 rows couldn't be read", "2024-01-05 Sell VTI: only 5 shares were held."), summary.problems())
    }

    @Test
    fun `rows a synced statement can't read are reported`() = runTest {
        val id = connected()
        repo.linkAccount(id, localAccount("Checking"), "CHK-1", OfxAccountType.CHECKING)
        bank = { statement("CHK-1", trn("C1", "-3.00", "CORNER DELI"), trn("C2", "not a number", "BROKEN ROW")) }

        val summary = repo.syncConnection(id, LocalDate(2024, 1, 1), LocalDate(2024, 1, 31)).getOrThrow()

        assertEquals(1, summary.imported)
        assertEquals(1, summary.unreadableRows)
    }
}
