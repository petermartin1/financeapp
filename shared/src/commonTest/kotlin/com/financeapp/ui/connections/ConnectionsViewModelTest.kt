package com.financeapp.ui.connections

import com.financeapp.data.ofx.BankConfigs
import com.financeapp.data.ofx.FakeBankCredentialStore
import com.financeapp.data.ofx.OfxAccountType
import com.financeapp.data.ofx.OfxClient
import com.financeapp.data.ofx.OfxRepository
import com.financeapp.data.ofx.OfxRepositoryTest.Companion.SIGNON_OK
import com.financeapp.data.ofx.OfxRepositoryTest.Companion.statement
import com.financeapp.data.ofx.OfxRepositoryTest.Companion.trn
import com.financeapp.data.ofx.SyncSummary
import com.financeapp.data.fileimport.OfxParser
import com.financeapp.db.schema.BankConnections
import com.financeapp.test.ImportTestStack
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionsViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var stack: ImportTestStack
    private lateinit var credentials: FakeBankCredentialStore
    private lateinit var repo: OfxRepository
    private val requestBodies = mutableListOf<String>()
    private var bank: (String) -> String = { SIGNON_OK }
    private var today = LocalDate(2024, 3, 1)
    private val created = mutableListOf<ConnectionsViewModel>()

    private val alliant = BankConfigs.ALLIANT_CREDIT_UNION.name

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(dispatcher)
        stack = ImportTestStack(createTestDatabase(), dispatcher)
        credentials = FakeBankCredentialStore()
        val client = OfxClient { _ ->
            HttpClient(MockEngine { request ->
                val body = (request.body as TextContent).text
                requestBodies += body
                respond(bank(body), HttpStatusCode.OK)
            })
        }
        repo = OfxRepository(stack.database, client, stack.importRepository, credentials, OfxParser(), dispatcher)
    }

    @AfterTest
    fun tearDown() {
        created.forEach { it.cleanup() }
        Dispatchers.resetMain()
    }

    private fun viewModel() = ConnectionsViewModel(repo, today = { today }).also { created += it }

    /** A saved connection with one linked checking account; returns the connection id. */
    private suspend fun linkedConnection(): Long {
        val id = repo.addConnection(alliant, "alice", "correct-horse").getOrThrow()
        val local = stack.accountRepository.insertAccount(TestDataFactory.createTestAccount())
        repo.linkAccount(id, local, "CHK-1", OfxAccountType.CHECKING)
        return id
    }

    private fun TestScope.settle() = advanceUntilIdle()

    /** The mock bank answers on Ktor's own dispatcher, so wait for the resulting state, not for idle. */
    private suspend fun ConnectionsViewModel.awaitState(predicate: (ConnectionsUiState) -> Boolean) =
        uiState.first(predicate)

    @Test
    fun `existing connections are listed on open`() = runTest(dispatcher) {
        val id = linkedConnection()

        val vm = viewModel()
        settle()

        assertEquals(listOf(id), vm.uiState.value.connections.map { it.id })
        assertEquals(listOf("Alliant Credit Union", "Fidelity Investments"), vm.uiState.value.availableBanks)
    }

    @Test
    fun `a successful add closes the dialog and stops loading`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.showAddDialog()

        vm.addConnection(alliant, "alice", "correct-horse")
        assertTrue(vm.uiState.value.isLoading)
        vm.awaitState { !it.isLoading }

        assertFalse(vm.uiState.value.isLoading)
        assertFalse(vm.uiState.value.showAddDialog)
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `a failed add keeps the dialog open and shows why`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.showAddDialog()

        vm.addConnection(alliant, "alice", "short")
        settle()

        assertTrue(vm.uiState.value.showAddDialog)
        assertFalse(vm.uiState.value.isLoading)
        assertEquals("Password must be at least 8 characters", vm.uiState.value.error)
    }

    @Ignore // BUG NEW: getAllConnections emits once, so a connection added in this session never appears in the list
    @Test
    fun `a newly added connection appears in the list`() = runTest(dispatcher) {
        val vm = viewModel()
        settle()

        vm.addConnection(alliant, "alice", "correct-horse")
        vm.awaitState { !it.isLoading }
        settle()

        assertEquals(listOf("alice"), vm.uiState.value.connections.map { it.userId })
    }

    @Ignore // BUG NEW: getAllConnections emits once, so a deleted connection stays listed until restart
    @Test
    fun `a deleted connection disappears from the list`() = runTest(dispatcher) {
        val id = linkedConnection()
        val vm = viewModel()
        settle()

        vm.deleteConnection(id)
        settle()

        assertEquals(emptyList(), vm.uiState.value.connections)
    }

    @Test
    fun `deleting a connection removes it from storage`() = runTest(dispatcher) {
        val id = linkedConnection()
        val vm = viewModel()
        settle()

        vm.deleteConnection(id)
        settle()

        assertNull(repo.getConnectionById(id))
        assertNull(credentials.values["bank_connection_$id"])
    }

    @Test
    fun `syncing shows progress for that connection, then the summary`() = runTest(dispatcher) {
        val id = linkedConnection()
        bank = { statement("CHK-1", trn("C1", "-12.34", "LUNCH"), trn("C2", "100.00", "REFUND")) }
        val vm = viewModel()
        settle()

        vm.syncConnection(id)
        assertEquals(id, vm.uiState.value.syncingConnectionId)
        vm.awaitState { it.syncingConnectionId == null }

        assertNull(vm.uiState.value.syncingConnectionId)
        assertEquals(SyncSummary(imported = 2, duplicates = 0, failedAccounts = 0), vm.uiState.value.lastSyncSummary)
    }

    @Test
    fun `sync asks the bank for the 30 days up to today`() = runTest(dispatcher) {
        val id = linkedConnection()
        bank = { statement("CHK-1") }
        today = LocalDate(2024, 3, 1) // 30 days back crosses the leap day
        val vm = viewModel()

        vm.syncConnection(id)
        vm.awaitState { it.lastSyncSummary != null }

        assertTrue(requestBodies.last().contains("<DTSTART>20240131</DTSTART><DTEND>20240301</DTEND>"), requestBodies.last())
    }

    @Test
    fun `a failed sync shows the error and clears the progress indicator`() = runTest(dispatcher) {
        val id = repo.addConnection(alliant, "alice", "correct-horse").getOrThrow() // no linked accounts
        val vm = viewModel()

        vm.syncConnection(id)
        settle()

        assertNull(vm.uiState.value.syncingConnectionId)
        assertEquals("No accounts linked to this connection", vm.uiState.value.error)
        assertNull(vm.uiState.value.lastSyncSummary)
    }

    @Ignore // BUG TODO 0.16: sync always fetches the last 30 days, ignoring lastSynced, so a longer gap loses rows
    @Test
    fun `after a 45-day gap sync reaches back to the last sync`() = runTest(dispatcher) {
        val id = linkedConnection()
        bank = { statement("CHK-1") }
        today = LocalDate(2024, 3, 1)
        // Last synced 2024-01-16 (45 days before today), stored as epoch millis at UTC noon.
        transaction(stack.database) {
            BankConnections.update({ BankConnections.id eq id.toInt() }) { it[lastSynced] = 1_705_406_400_000 }
        }
        val vm = viewModel()

        vm.syncConnection(id)
        vm.awaitState { it.lastSyncSummary != null }

        val start = Regex("<DTSTART>(\\d{8})").find(requestBodies.last())!!.groupValues[1]
        assertTrue(start <= "20240116", "sync started at $start, after the last sync on 20240116")
    }

    @Test
    fun `opening the add dialog clears a stale error, closing it clears it too`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.addConnection(alliant, "alice", "short")
        settle()
        assertEquals("Password must be at least 8 characters", vm.uiState.value.error)

        vm.showAddDialog()
        assertTrue(vm.uiState.value.showAddDialog)
        assertNull(vm.uiState.value.error)

        vm.addConnection(alliant, "alice", "short")
        settle()
        vm.hideAddDialog()
        assertFalse(vm.uiState.value.showAddDialog)
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `errors and sync summaries can be dismissed`() = runTest(dispatcher) {
        val id = linkedConnection()
        bank = { statement("CHK-1") }
        val vm = viewModel()
        vm.syncConnection(id)
        vm.awaitState { it.lastSyncSummary != null }
        vm.syncConnection(404)
        settle()
        assertEquals("Connection not found", vm.uiState.value.error)

        vm.clearError()
        vm.clearSyncSummary()

        assertNull(vm.uiState.value.error)
        assertNull(vm.uiState.value.lastSyncSummary)
    }
}
