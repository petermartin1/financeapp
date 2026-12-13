package com.financeapp.ui.backup

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.SaveOutcome
import com.financeapp.data.backup.ExportRepository
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.ExportFormat
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlin.test.*

/**
 * Exports driven through the view model against a real in-memory database. The export itself runs
 * on Dispatchers.IO, so each test waits (bounded) for the export to finish.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModelExportTest {

    private val database = createTestDatabase()
    private val saved = mutableListOf<Pair<String, String>>()
    private lateinit var viewModel: BackupViewModel

    @BeforeTest fun setUp() {
        Dispatchers.setTestMain(UnconfinedTestDispatcher())
        viewModel = BackupViewModel(ExportRepository(database))
    }

    @AfterTest fun tearDown() { Dispatchers.resetTestMain() }

    private fun save(content: String, filename: String): SaveOutcome {
        saved += content to filename
        return SaveOutcome.SAVED
    }

    private fun awaitDone() = runBlocking {
        withTimeout(10_000) { viewModel.uiState.first { !it.isExporting && it.lastResult != null } }
    }

    private fun awaitIdle() = runBlocking {
        withTimeout(10_000) { viewModel.uiState.first { !it.isExporting } }
    }

    private fun seedTwoTransactions() = runBlocking {
        val account = AccountRepositoryImpl(database).insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val txns = TransactionRepositoryImpl(database)
        txns.insertTransaction(TestDataFactory.createTestTransaction(accountId = account, amount = -1_250))
        txns.insertTransaction(TestDataFactory.createTestTransaction(accountId = account, amount = 99_999))
    }

    @Test
    fun `transactions export as CSV by default and report how many were written`() {
        seedTwoTransactions()
        viewModel.exportTransactions(::save)
        val state = awaitDone()

        assertEquals("transactions.csv", saved.single().second)
        assertTrue(saved.single().first.startsWith("Date,Account,Payee"))
        assertTrue(saved.single().first.contains(",-12.50,"))
        val result = assertNotNull(state.lastResult)
        assertTrue(result.success)
        assertEquals("Exported 2 transactions", result.message)
        assertEquals(2, result.recordCount)
    }

    @Test
    fun `choosing OFX writes an OFX file with an ofx name`() {
        seedTwoTransactions()
        viewModel.setExportFormat(ExportFormat.OFX)
        assertEquals(ExportFormat.OFX, viewModel.uiState.value.selectedFormat)

        viewModel.exportTransactions(::save)
        awaitDone()

        assertEquals("transactions.ofx", saved.single().second)
        assertTrue(saved.single().first.startsWith("OFXHEADER:100"))
        assertTrue(saved.single().first.contains("<TRNAMT>999.99</TRNAMT>"))
    }

    @Test
    fun `accounts, categories and budgets each export to their own csv file`() {
        seedTwoTransactions()
        viewModel.exportAccounts(::save); awaitDone()
        assertEquals("Exported 1 accounts", viewModel.uiState.value.lastResult?.message)
        viewModel.exportCategories(::save); awaitDone()
        assertEquals("Exported 0 categories", viewModel.uiState.value.lastResult?.message)
        viewModel.exportBudgets(::save); awaitDone()
        assertEquals("Exported 0 budget entries", viewModel.uiState.value.lastResult?.message)

        assertEquals(listOf("accounts.csv", "categories.csv", "budgets.csv"), saved.map { it.second })
        assertTrue(saved[0].first.contains("Checking,CHECKING"))
    }

    @Test
    fun `a failing export reports the error and saves nothing`() {
        // A database whose tables were never created makes every export query fail.
        val broken = org.jetbrains.exposed.v1.jdbc.Database.connect(
            "jdbc:h2:mem:broken_${System.nanoTime()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver"
        )
        viewModel = BackupViewModel(ExportRepository(broken))
        viewModel.exportAccounts(::save)
        val result = assertNotNull(awaitDone().lastResult)

        assertFalse(result.success)
        assertTrue(result.message.startsWith("Export failed. "), result.message)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `cancelling the save dialog reports nothing as exported`() {
        seedTwoTransactions()
        var asked = 0
        viewModel.exportTransactions { _, _ -> asked++; SaveOutcome.CANCELLED }
        runBlocking { withTimeout(10_000) { while (asked == 0) kotlinx.coroutines.delay(10) } }
        val state = awaitIdle()

        assertEquals(1, asked)
        assertNull(state.lastResult, "a cancelled save must not claim anything was exported")
    }

    @Test
    fun `a save that fails to write reports a failure, not a success`() {
        seedTwoTransactions()
        viewModel.exportTransactions { _, _ -> SaveOutcome.FAILED }
        val result = assertNotNull(awaitDone().lastResult)

        assertFalse(result.success)
        assertTrue(result.message.startsWith("Export failed"), result.message)
        assertFalse(result.message.contains("Exported"))
    }

    @Test
    fun `a save that throws reports a failure`() {
        seedTwoTransactions()
        viewModel.exportTransactions { _, _ -> throw java.io.IOException("disk full") }
        val result = assertNotNull(awaitDone().lastResult)

        assertFalse(result.success)
        assertTrue(result.message.contains("disk is full"), result.message)
    }

    @Test
    fun `the export stays busy until the save dialog has closed`() {
        seedTwoTransactions()
        var busyWhileSaving: Boolean? = null
        viewModel.exportTransactions { _, _ -> busyWhileSaving = viewModel.uiState.value.isExporting; SaveOutcome.SAVED }
        awaitDone()
        assertEquals(true, busyWhileSaving)
    }

    @Test
    fun `dismissing the result clears it`() {
        viewModel.exportAccounts(::save)
        awaitDone()
        viewModel.clearResult()
        assertNull(viewModel.uiState.value.lastResult)
    }

    @Test
    fun `without full-backup support the backup actions do nothing`() {
        assertFalse(viewModel.uiState.value.fullBackupAvailable)
        viewModel.createFullBackup("/tmp/never.fabackup")
        viewModel.restoreFromBackup("/tmp/never.fabackup", "pw".toCharArray())
        assertFalse(viewModel.uiState.value.isExporting)
        assertNull(viewModel.uiState.value.lastResult)
    }
}
