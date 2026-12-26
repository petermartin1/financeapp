package com.financeapp.data.backup

import com.financeapp.db.DatabaseDriverFactory
import com.financeapp.db.schema.Accounts
import com.financeapp.security.vault.Argon2Params
import com.financeapp.security.vault.DesktopVaultStore
import com.financeapp.security.vault.KeyVault
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.io.File
import java.nio.file.Files
import kotlin.test.*

/** A failed restore never costs data, and a backup is only reported saved if it can be restored. */
class RestoreAndVaultSafetyTest {

    private val cheap = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)
    private lateinit var dataDir: File
    private lateinit var root: File

    @BeforeTest fun setup() {
        root = Files.createTempDirectory("restore-safety").toFile()
        dataDir = File(root, "data").apply { mkdirs() }
    }

    @AfterTest fun teardown() { root.deleteRecursively() }

    private val names = listOf("finance.config", "vault.json", "finance.mv.db")

    /** Plain files stand in for the real ones: applying a restore only moves files. */
    private fun stage(content: String) {
        val pending = File(dataDir, "restore-pending").apply { mkdirs() }
        names.forEach { File(pending, it).writeText(content) }
        File(pending, "READY").writeText("42")
    }

    private fun writeCurrent(content: String) = names.forEach { File(dataDir, it).writeText(content) }

    @Test
    fun `work entered after a failed restore is in the safety copy of the next attempt`() {
        writeCurrent("old")
        stage("backup")
        // The first attempt fails: a directory is in the way of the database's temporary copy.
        val blocker = File(dataDir, ".finance.mv.db.restoring").apply { mkdirs() }
        File(blocker, "x").writeText("x")
        assertFails { PendingRestore.apply(dataDir) }
        names.forEach { assertEquals("old", File(dataDir, it).readText(), "$it must be untouched by a failed restore") }

        File(dataDir, "finance.mv.db").writeText("old plus a week of work")
        blocker.deleteRecursively()
        assertTrue(PendingRestore.apply(dataDir))

        assertEquals("backup", File(dataDir, "finance.mv.db").readText())
        assertEquals("old plus a week of work", File(dataDir, "pre-restore-42/finance.mv.db").readText())
    }

    @Test
    fun `a restore interrupted while replacing files keeps the original safety copy`() {
        writeCurrent("old")
        stage("backup")
        PendingRestore.apply(dataDir, crashAfterSetAside = true)
        // The process died after replacing one file: the current set is now a mix.
        File(dataDir, "restore-pending/REPLACING").writeText("")
        File(dataDir, "finance.config").writeText("backup")

        assertTrue(PendingRestore.apply(dataDir))
        names.forEach {
            assertEquals("backup", File(dataDir, it).readText())
            assertEquals("old", File(dataDir, "pre-restore-42/$it").readText())
        }
    }

    @Test
    fun `a staged restore can be cancelled`() {
        writeCurrent("old")
        stage("backup")
        PendingRestore.cancel(dataDir)
        assertFalse(PendingRestore.isPending(dataDir))
        assertFalse(PendingRestore.apply(dataDir))
        assertEquals("old", File(dataDir, "finance.mv.db").readText())
    }

    private suspend fun newDatabase(): Database {
        val dek = KeyVault(DesktopVaultStore(File(dataDir, "vault.json")), cheap).setUp("pw".toCharArray()).dek
        return DatabaseDriverFactory(dek, dataDir).createDriver().also { transaction(it) { Accounts.selectAll().count() } }
    }

    @Test
    fun `a backup made while the key file is damaged can still be restored`() = runTest {
        val db = newDatabase()
        File(dataDir, "vault.json").writeText("{damaged")
        val service = FullBackupService(db, dataDir)
        val backup = File(root, "b.fabackup")
        service.createBackup(backup)
        service.stageRestore(backup, "pw".toCharArray())
        assertTrue(PendingRestore.isPending(dataDir))
    }

    @Test
    fun `a backup made while the key file is missing uses its mirror copy`() = runTest {
        val db = newDatabase()
        File(dataDir, "vault.json").delete()
        val service = FullBackupService(db, dataDir)
        val backup = File(root, "b.fabackup")
        service.createBackup(backup)
        service.stageRestore(backup, "pw".toCharArray())
        assertTrue(PendingRestore.isPending(dataDir))
    }

    @Test
    fun `a backup is refused when no readable key file is left`() = runTest {
        val db = newDatabase()
        File(dataDir, "vault.json").writeText("{damaged")
        File(dataDir, "vault.json.bak").writeText("{damaged")
        val target = File(root, "b.fabackup")
        val error = assertFailsWith<BackupException> { FullBackupService(db, dataDir).createBackup(target) }
        assertTrue(error.message!!.contains("key file"), error.message)
        assertFalse(target.exists())
    }
}
