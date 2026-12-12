package com.financeapp.ui.backup

import com.financeapp.ui.UI_WAIT_MS
import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.SaveOutcome
import com.financeapp.data.backup.ExportRepository
import com.financeapp.data.backup.FullBackup
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BackupScreenUiTest {

    @get:Rule
    val compose = createComposeRule()

    // Tests run headless, where there is no Swing Main dispatcher for the view model.
    @Before fun setMain() = Dispatchers.setTestMain(Dispatchers.Unconfined)
    @After fun resetMain() = Dispatchers.resetTestMain()

    private val database = createTestDatabase()
    private val saved = mutableListOf<Pair<String, String>>()
    private var quit = 0

    private class FakeFullBackup(private val pending: Boolean) : FullBackup {
        override suspend fun createBackup(targetPath: String) {}
        override suspend fun stageRestore(sourcePath: String, password: CharArray) {}
        override fun isRestorePending() = pending
    }

    private fun show(fullBackup: FullBackup? = null) {
        val vm = BackupViewModel(ExportRepository(database), fullBackup)
        compose.setContent {
            MaterialTheme {
                BackupScreen(
                    viewModel = vm,
                    onBack = {},
                    onSaveFile = { content, name -> saved += content to name; SaveOutcome.SAVED },
                    onQuitApp = { quit++ },
                )
            }
        }
    }

    private fun seed() = runBlocking {
        val account = AccountRepositoryImpl(database).insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        TransactionRepositoryImpl(database).insertTransaction(TestDataFactory.createTestTransaction(accountId = account, amount = -4_321))
    }

    private fun button(text: String) = compose.onNode(hasClickAction() and hasText(text))

    @Test
    fun `exporting transactions hands the CSV to the save dialog and reports the count`() {
        seed()
        show()
        button("Export Transactions").performClick()
        compose.waitUntil(UI_WAIT_MS) { saved.isNotEmpty() }

        assertEquals("transactions.csv", saved.single().second)
        assertTrue(saved.single().first.contains(",-43.21,"))
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Exported 1 transactions").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `picking OFX exports an OFX file`() {
        seed()
        show()
        button("OFX").performClick()
        button("Export Transactions").performClick()
        compose.waitUntil(UI_WAIT_MS) { saved.isNotEmpty() }
        assertEquals("transactions.ofx", saved.single().second)
    }

    @Test
    fun `each export button saves its own file`() {
        show()
        button("Export Accounts").performClick()
        compose.waitUntil(UI_WAIT_MS) { saved.size == 1 }
        compose.waitForIdle()
        button("Export Categories").performClick()
        compose.waitUntil(UI_WAIT_MS) { saved.size == 2 }
        compose.waitForIdle()
        button("Export Budgets").performClick()
        compose.waitUntil(UI_WAIT_MS) { saved.size == 3 }
        assertEquals(listOf("accounts.csv", "categories.csv", "budgets.csv"), saved.map { it.second })
    }

    @Test
    fun `the result notice can be dismissed`() {
        show()
        button("Export Accounts").performClick()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Exported 0 accounts").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Dismiss").performClick()
        compose.onNodeWithText("Exported 0 accounts").assertDoesNotExist()
    }

    @Test
    fun `without full-backup support the full backup card is not offered`() {
        show(fullBackup = null)
        compose.onNodeWithText("Full Backup").assertDoesNotExist()
        compose.onNodeWithText("Create Backup…").assertDoesNotExist()
    }

    @Test
    fun `with full-backup support the backup and restore actions are offered`() {
        show(fullBackup = FakeFullBackup(pending = false))
        button("Create Backup…").assertIsEnabled()
        button("Restore from Backup…").assertIsEnabled()
        button("Quit Now").assertDoesNotExist()
    }

    @Test
    fun `a staged restore asks the user to quit and Quit Now quits`() {
        show(fullBackup = FakeFullBackup(pending = true))
        button("Quit Now").performClick()
        assertEquals(1, quit)
    }
}
