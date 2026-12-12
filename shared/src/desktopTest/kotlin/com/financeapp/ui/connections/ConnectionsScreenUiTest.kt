package com.financeapp.ui.connections

import com.financeapp.ui.UI_WAIT_MS
import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.financeapp.data.fileimport.OfxParser
import com.financeapp.data.ofx.BankConfigs
import com.financeapp.data.ofx.FakeBankCredentialStore
import com.financeapp.data.ofx.OfxAccountType
import com.financeapp.data.ofx.OfxClient
import com.financeapp.data.ofx.OfxRepository
import com.financeapp.data.ofx.OfxRepositoryTest.Companion.SIGNON_OK
import com.financeapp.data.ofx.OfxRepositoryTest.Companion.statement
import com.financeapp.data.ofx.OfxRepositoryTest.Companion.trn
import com.financeapp.db.schema.BankConnections
import com.financeapp.test.ImportTestStack
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import com.financeapp.test.storedTransactions
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.Rule
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The bank-connections screen over a real view model and H2, with the bank faked by a MockEngine. */
@OptIn(ExperimentalTestApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ConnectionsScreenUiTest {

    @get:Rule
    val compose = createComposeRule()

    // Headless tests have no Swing main dispatcher: the view model gets its own thread.
    private val mainThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private lateinit var stack: ImportTestStack
    private lateinit var credentials: FakeBankCredentialStore
    private lateinit var repo: OfxRepository
    private lateinit var vm: ConnectionsViewModel
    private var bank: (String) -> String = { SIGNON_OK }
    private var backPressed = 0

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(mainThread)
        stack = ImportTestStack(createTestDatabase(), Dispatchers.IO)
        credentials = FakeBankCredentialStore()
        val client = OfxClient { _ ->
            HttpClient(MockEngine { request -> respond(bank((request.body as TextContent).text), HttpStatusCode.OK) })
        }
        repo = OfxRepository(stack.database, client, stack.importRepository, credentials, OfxParser(), Dispatchers.IO)
    }

    @AfterTest
    fun tearDown() {
        if (::vm.isInitialized) vm.cleanup()
        Dispatchers.resetTestMain()
        mainThread.close()
    }

    private fun open() {
        vm = ConnectionsViewModel(repo)
        compose.setContent { MaterialTheme { ConnectionsScreen(viewModel = vm, onBack = { backPressed++ }) } }
        compose.waitForIdle()
    }

    private fun waitForText(text: String) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun field(label: String) = compose.onNode(hasText(label) and hasSetTextAction())

    private fun savedConnection(userId: String = "alice"): Long = runBlocking {
        repo.addConnection(BankConfigs.ALLIANT_CREDIT_UNION.name, userId, "correct-horse").getOrThrow()
    }

    @Test
    fun `with no connections the empty state offers to add one`() {
        open()

        compose.onNodeWithText("No bank connections").assertIsDisplayed()
        compose.onNodeWithText("Add Connection").performClick()

        compose.onNodeWithText("Add Bank Connection").assertIsDisplayed()
    }

    @Test
    fun `connect stays disabled until both user id and password are entered`() {
        open()
        compose.onNodeWithContentDescription("Add Connection").performClick()

        compose.onNodeWithText("Connect").assertIsNotEnabled()
        field("User ID").performTextInput("alice")
        compose.onNodeWithText("Connect").assertIsNotEnabled()
        field("Password").performTextInput("correct-horse")

        compose.onNodeWithText("Connect").assertIsEnabled()
    }

    @Test
    fun `connecting saves the connection for the chosen bank and closes the dialog`() {
        open()
        compose.onNodeWithContentDescription("Add Connection").performClick()
        compose.onNodeWithText("Alliant Credit Union").performClick()
        compose.onNodeWithText("Fidelity Investments").performClick()
        field("User ID").performTextInput("alice")
        field("Password").performTextInput("correct-horse")

        compose.onNodeWithText("Connect").performClick()
        compose.waitUntil(UI_WAIT_MS) { !vm.uiState.value.showAddDialog }

        val saved = runBlocking { repo.getAllConnections().first() }.single()
        assertEquals("Fidelity Investments", saved.bankName)
        assertEquals("alice", saved.userId)
        assertEquals("correct-horse", credentials.values["bank_connection_${saved.id}"])
    }

    @Test
    fun `a refused connection shows the reason, which can be dismissed`() {
        open()
        compose.onNodeWithContentDescription("Add Connection").performClick()
        field("User ID").performTextInput("alice")
        field("Password").performTextInput("short")

        compose.onNodeWithText("Connect").performClick()
        waitForText("Password must be at least 8 characters")
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertNull(vm.uiState.value.error)
        assertEquals(emptyList(), runBlocking { repo.getAllConnections().first() })
    }

    @Test
    fun `a saved connection shows its bank, user and last sync date`() {
        val id = savedConnection()
        // 2024-06-15T12:00:00Z is the 15th in every time zone from UTC-11 to UTC+11.
        transaction(stack.database) {
            BankConnections.update({ BankConnections.id eq id.toInt() }) { it[lastSynced] = 1_718_452_800_000 }
        }
        open()
        waitForText("User: alice")

        compose.onNodeWithText("Alliant Credit Union").assertIsDisplayed()
        compose.onNodeWithText("Last synced: 2024-06-15").assertIsDisplayed()
    }

    @Test
    fun `syncing imports the statement and shows the summary, which can be dismissed`() {
        val id = savedConnection()
        val local = runBlocking { stack.accountRepository.insertAccount(TestDataFactory.createTestAccount()) }
        runBlocking { repo.linkAccount(id, local, "CHK-1", OfxAccountType.CHECKING) }
        bank = { body -> if ("CHK-1" in body) statement("CHK-1", trn("C1", "-42.00", "GROCER")) else SIGNON_OK }
        open()
        waitForText("User: alice")

        compose.onNodeWithContentDescription("Sync").performClick()
        waitForText("Synced: 1 imported, 0 duplicates")
        assertEquals(listOf(-4200L), stack.database.storedTransactions().map { it.amount })

        compose.onAllNodesWithContentDescription("Dismiss")[0].performClick()
        compose.waitForIdle()
        assertNull(vm.uiState.value.lastSyncSummary)
    }

    @Test
    fun `a failed sync shows the error, which can be dismissed`() {
        savedConnection() // no linked accounts
        open()
        waitForText("User: alice")

        compose.onNodeWithContentDescription("Sync").performClick()
        waitForText("No accounts linked to this connection")
        compose.onNodeWithContentDescription("Dismiss").performClick()
        compose.waitForIdle()

        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `delete removes the connection and its password`() {
        val id = savedConnection()
        open()
        waitForText("User: alice")

        compose.onNodeWithContentDescription("Delete").performClick()
        compose.waitForIdle()
        assertNotNull(runBlocking { repo.getConnectionById(id) }, "nothing is deleted before confirming")
        compose.onNodeWithText("Delete").performClick()
        compose.waitUntil(UI_WAIT_MS) { runBlocking { repo.getConnectionById(id) } == null }

        assertNull(credentials.values["bank_connection_$id"])
    }

    @Test
    fun `back leaves the screen`() {
        open()
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, backPressed)
    }
}
