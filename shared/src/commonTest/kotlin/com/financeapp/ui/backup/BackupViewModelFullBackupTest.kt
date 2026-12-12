package com.financeapp.ui.backup

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.backup.BackupException
import com.financeapp.data.backup.ExportRepository
import com.financeapp.data.backup.FullBackup
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModelFullBackupTest {

    private class FakeFullBackup : FullBackup {
        var backedUpTo: String? = null
        var restoreError: BackupException? = null
        var pending = false
        var passwordSeen: String? = null
        override suspend fun createBackup(targetPath: String) { backedUpTo = targetPath }
        override suspend fun stageRestore(sourcePath: String, password: CharArray) {
            passwordSeen = String(password)
            restoreError?.let { throw it }
            pending = true
        }
        override fun isRestorePending() = pending
    }

    private val fake = FakeFullBackup()
    private lateinit var viewModel: BackupViewModel

    @BeforeTest fun setup() {
        Dispatchers.setTestMain(UnconfinedTestDispatcher())
        viewModel = BackupViewModel(ExportRepository(createTestDatabase()), fake)
    }
    @AfterTest fun teardown() { Dispatchers.resetTestMain() }

    private fun awaitIdle() {
        val deadline = System.currentTimeMillis() + 5_000
        while (viewModel.uiState.value.isExporting && System.currentTimeMillis() < deadline) Thread.sleep(10)
    }

    @Test
    fun `a full backup reports where it was saved`() {
        viewModel.createFullBackup("/tmp/x.fabackup")
        awaitIdle()
        assertEquals("/tmp/x.fabackup", fake.backedUpTo)
        val result = assertNotNull(viewModel.uiState.value.lastResult)
        assertTrue(result.success)
        assertEquals("/tmp/x.fabackup", result.filePath)
    }

    @Test
    fun `a staged restore asks for a restart`() {
        viewModel.restoreFromBackup("/tmp/x.fabackup", "pw".toCharArray())
        awaitIdle()
        assertEquals("pw", fake.passwordSeen)
        assertTrue(viewModel.uiState.value.restorePending)
    }

    @Test
    fun `a failed restore shows why and stays unstaged`() {
        fake.restoreError = BackupException("That password doesn't unlock this backup.")
        viewModel.restoreFromBackup("/tmp/x.fabackup", "nope".toCharArray())
        awaitIdle()
        assertFalse(viewModel.uiState.value.restorePending)
        val result = assertNotNull(viewModel.uiState.value.lastResult)
        assertFalse(result.success)
        assertEquals("That password doesn't unlock this backup.", result.message)
    }
}
