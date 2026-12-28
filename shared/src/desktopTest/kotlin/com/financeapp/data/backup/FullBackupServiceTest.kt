package com.financeapp.data.backup

import com.financeapp.db.DatabaseDriverFactory
import com.financeapp.db.schema.Accounts
import com.financeapp.security.vault.Argon2Params
import com.financeapp.security.vault.DesktopVaultStore
import com.financeapp.security.vault.KeyVault
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class FullBackupServiceTest {

    private val cheap = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)
    private lateinit var root: File
    private lateinit var dataDir: File

    @BeforeTest fun setup() {
        root = Files.createTempDirectory("backup-test").toFile()
        dataDir = File(root, "data")
    }
    @AfterTest fun teardown() { root.deleteRecursively() }

    private suspend fun setUpVault(password: String): String =
        KeyVault(DesktopVaultStore(File(dataDir, "vault.json")), cheap).setUp(password.toCharArray()).dek

    private suspend fun unlock(password: String): String? =
        KeyVault(DesktopVaultStore(File(dataDir, "vault.json")), cheap).unlock(password.toCharArray())

    private fun open(dek: String): Database = DatabaseDriverFactory(dek, dataDir).createDriver()

    private fun Database.addAccount(name: String) = transaction(this) {
        Accounts.insert {
            it[Accounts.name] = name
            it[Accounts.type] = "CHECKING"
            it[Accounts.currency] = "USD"
            it[Accounts.createdAt] = 0L
            it[Accounts.updatedAt] = 0L
        }
    }

    private fun Database.accountNames(): List<String> =
        transaction(this) { Accounts.selectAll().map { it[Accounts.name] }.sorted() }

    @Test
    fun `backup then restore brings back the backed-up data and keeps the replaced files`() = runTest {
        val dek = setUpVault("backup-password")
        val db = open(dek)
        db.addAccount("Checking")
        val backup = File(root, "my.fabackup")
        FullBackupService(db, dataDir).createBackup(backup)

        // Life goes on after the backup: new data, and a new master password.
        db.addAccount("Added later")
        KeyVault(DesktopVaultStore(File(dataDir, "vault.json")), cheap)
            .changePassword("backup-password".toCharArray(), "newer-password".toCharArray())

        FullBackupService(db, dataDir).stageRestore(backup, "backup-password".toCharArray())
        assertTrue(PendingRestore.isPending(dataDir))

        // Next launch: applied before anything opens the vault or the database.
        assertTrue(PendingRestore.apply(dataDir))
        assertFalse(PendingRestore.isPending(dataDir))

        // The restored vault takes the backup's password, and the data is as of the backup.
        assertNull(unlock("newer-password"))
        val restoredDek = assertNotNull(unlock("backup-password"))
        assertEquals(listOf("Checking"), open(restoredDek).accountNames())
        // The replaced vault's crash-recovery mirror must not outlive it (TODO 0.47).
        assertFalse(File(dataDir, "vault.json.bak").exists())

        // The replaced database is kept, not deleted.
        val kept = dataDir.listFiles()!!.single { it.isDirectory && it.name.startsWith("pre-restore-") }
        assertTrue(File(kept, "finance.mv.db").exists())
        assertTrue(File(kept, "vault.json").exists())
    }

    @Test
    fun `attachments are in the backup and come back on restore`() = runTest {
        // TODO 5.5: attachments live in the encrypted database, so the backup carries them.
        val dek = setUpVault("pw")
        val db = open(dek)
        db.addAccount("Checking")
        val receipt = ByteArray(4096) { (it % 7).toByte() }
        val attachmentId = transaction(db) {
            val accountId = Accounts.selectAll().single()[Accounts.id]
            val txnId = com.financeapp.db.schema.Transactions.insertAndGetId {
                it[com.financeapp.db.schema.Transactions.accountId] = accountId
                it[com.financeapp.db.schema.Transactions.date] = 0L
                it[com.financeapp.db.schema.Transactions.amount] = -100L
                it[com.financeapp.db.schema.Transactions.createdAt] = 0L
                it[com.financeapp.db.schema.Transactions.updatedAt] = 0L
            }
            txnId.value.toLong()
        }.let { txnId ->
            com.financeapp.data.repository.AttachmentRepositoryImpl(db).addAttachment(txnId, "receipt.pdf", receipt)
        }
        val backup = File(root, "with-attachment.fabackup")
        FullBackupService(db, dataDir).createBackup(backup)
        com.financeapp.data.repository.AttachmentRepositoryImpl(db).deleteAttachment(attachmentId)

        FullBackupService(db, dataDir).stageRestore(backup, "pw".toCharArray())
        assertTrue(PendingRestore.apply(dataDir))

        val restored = open(assertNotNull(unlock("pw")))
        assertContentEquals(receipt, com.financeapp.data.repository.AttachmentRepositoryImpl(restored).getAttachmentData(attachmentId))
    }

    @Test
    fun `short sales and covers are in the backup and come back on restore`() = runTest { // TODO 3.7
        val db = open(setUpVault("pw"))
        db.addAccount("Brokerage")
        val investments = com.financeapp.data.repository.InvestmentRepositoryImpl(db)
        fun trade(id: String, day: Int, action: com.financeapp.domain.model.InvestmentAction, shares: Double, cents: Long) =
            com.financeapp.domain.model.ImportedInvestmentTransaction(id, kotlinx.datetime.LocalDate(2024, 1, day), action, "GME", null, shares, cents)
        investments.importInvestmentTransactions(
            1, listOf(
                trade("S", 5, com.financeapp.domain.model.InvestmentAction.SELL_SHORT, 10.0, 500_00),
                trade("C", 8, com.financeapp.domain.model.InvestmentAction.BUY_TO_COVER, 4.0, 160_00)
            )
        )
        val trades = investments.getShortTrades()
        val backup = File(root, "shorts.fabackup")
        FullBackupService(db, dataDir).createBackup(backup)
        investments.undoShortCover(trades.covers.single().id)

        FullBackupService(db, dataDir).stageRestore(backup, "pw".toCharArray())
        assertTrue(PendingRestore.apply(dataDir))

        val restored = com.financeapp.data.repository.InvestmentRepositoryImpl(open(assertNotNull(unlock("pw"))))
        assertEquals(trades, restored.getShortTrades())
    }

    @Test
    fun `a wrong password stages nothing`() = runTest {
        val db = open(setUpVault("right"))
        val backup = File(root, "b.fabackup")
        FullBackupService(db, dataDir).createBackup(backup)

        val error = assertFailsWith<BackupException> {
            FullBackupService(db, dataDir).stageRestore(backup, "wrong".toCharArray())
        }
        assertEquals("That password doesn't unlock this backup.", error.message)
        assertFalse(PendingRestore.isPending(dataDir))
        assertFalse(PendingRestore.apply(dataDir))
    }

    @Test
    fun `a file that isn't a backup is rejected`() = runTest {
        val db = open(setUpVault("pw"))
        val notBackup = File(root, "x.fabackup")
        ZipOutputStream(notBackup.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("hello.txt")); zip.write("hi".toByteArray()); zip.closeEntry()
        }
        assertFailsWith<BackupException> { FullBackupService(db, dataDir).stageRestore(notBackup, "pw".toCharArray()) }
        File(root, "plain.txt").writeText("not a zip")
        assertFailsWith<BackupException> {
            FullBackupService(db, dataDir).stageRestore(File(root, "plain.txt"), "pw".toCharArray())
        }
        assertFalse(PendingRestore.isPending(dataDir))
    }

    @Test
    fun `an interrupted restore can be applied again without losing the original files`() = runTest {
        val dek = setUpVault("pw")
        val db = open(dek)
        db.addAccount("Original")
        val backup = File(root, "b.fabackup")
        FullBackupService(db, dataDir).createBackup(backup)
        FullBackupService(db, dataDir).stageRestore(backup, "pw".toCharArray())
        val originalDb = File(dataDir, "finance.mv.db").readBytes()

        // Simulate a crash after the originals were set aside but before the pending marker was cleared.
        PendingRestore.apply(dataDir, crashAfterSetAside = true)
        assertTrue(PendingRestore.isPending(dataDir))
        assertTrue(PendingRestore.apply(dataDir))

        val kept = dataDir.listFiles()!!.single { it.isDirectory && it.name.startsWith("pre-restore-") }
        assertContentEquals(originalDb, File(kept, "finance.mv.db").readBytes())
    }

    @Test
    fun `the backup's recovery key also unlocks a restore`() = runTest {
        val setup = KeyVault(DesktopVaultStore(File(dataDir, "vault.json")), cheap).setUp("forgotten".toCharArray())
        val db = open(setup.dek)
        db.addAccount("Checking")
        val backup = File(root, "b.fabackup")
        FullBackupService(db, dataDir).createBackup(backup)

        FullBackupService(db, dataDir).stageRestore(backup, setup.recoveryKey!!.display.toCharArray())

        assertTrue(PendingRestore.isPending(dataDir))
    }
}
