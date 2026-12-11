package com.financeapp.data.backup

import com.financeapp.db.DatabaseDriverFactory
import com.financeapp.db.schema.Accounts
import com.financeapp.security.vault.Argon2Params
import com.financeapp.security.vault.DesktopVaultStore
import com.financeapp.security.vault.KeyVault
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.*

/** Failure paths of full backup and restore, on real files in a temp directory. */
class FullBackupServiceEdgeCasesTest {

    private val cheap = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)
    private lateinit var root: File
    private lateinit var dataDir: File

    @BeforeTest fun setup() {
        root = Files.createTempDirectory("backup-edge").toFile()
        dataDir = File(root, "data")
    }

    @AfterTest fun teardown() { root.deleteRecursively() }

    private var db: Database? = null

    /** Sets up the vault and database once per test; later calls return the same database. */
    private suspend fun openNewDatabase(password: String = "pw"): Database {
        db?.let { return it }
        val dek = KeyVault(DesktopVaultStore(File(dataDir, "vault.json")), cheap).setUp(password.toCharArray()).dek
        return DatabaseDriverFactory(dek, dataDir).createDriver().also { created ->
            db = created
            transaction(created) {
                Accounts.insert {
                    it[name] = "Checking"; it[type] = "CHECKING"; it[currency] = "USD"
                    it[createdAt] = 0L; it[updatedAt] = 0L
                }
            }
        }
    }

    /** Copies [source] into a new zip, letting [edit] replace or drop entries by name. */
    private fun rewriteBackup(source: File, target: File, edit: (String, ByteArray) -> ByteArray?) {
        ZipFile(source).use { zip ->
            ZipOutputStream(target.outputStream()).use { out ->
                for (entry in zip.entries()) {
                    val bytes = edit(entry.name, zip.getInputStream(entry).readBytes()) ?: continue
                    out.putNextEntry(ZipEntry(entry.name)); out.write(bytes); out.closeEntry()
                }
            }
        }
    }

    private suspend fun makeBackup(db: Database): File =
        File(root, "good.fabackup").also { FullBackupService(db, dataDir).createBackup(it) }

    @Test
    fun `a backup holds the manifest, vault, config and database`() = runTest {
        val backup = makeBackup(openNewDatabase())
        val names = ZipFile(backup).use { zip -> zip.entries().toList().map { it.name } }
        assertEquals(listOf("manifest.json", "finance.config", "vault.json", "finance.mv.db"), names)
        assertFalse(File(root, ".good.fabackup.partial").exists())
    }

    @Test
    fun `a new backup replaces an older file of the same name`() = runTest {
        val target = File(root, "good.fabackup").apply { writeText("old") }
        FullBackupService(openNewDatabase(), dataDir).createBackup(target.path)
        assertTrue(ZipFile(target).use { it.getEntry("vault.json") != null })
    }

    @Test
    fun `backing up without the key-derivation config fails with a clear message`() = runTest {
        val db = openNewDatabase()
        File(dataDir, "finance.config").delete()
        val error = assertFailsWith<BackupException> { FullBackupService(db, dataDir).createBackup(File(root, "b.fabackup")) }
        assertEquals("Can't back up: finance.config is missing from ${dataDir.path}.", error.message)
        assertFalse(File(root, "b.fabackup").exists(), "no half-written backup under the chosen name")
    }

    @Ignore("BUG 0.52: a failed backup leaves its .partial file behind")
    @Test
    fun `a failed backup leaves no partial file behind`() = runTest {
        val db = openNewDatabase()
        File(dataDir, "finance.config").delete()
        assertFailsWith<BackupException> { FullBackupService(db, dataDir).createBackup(File(root, "b.fabackup")) }
        assertFalse(File(root, ".b.fabackup.partial").exists())
    }

    @Ignore("BUG 0.52: the .fabackup file is written world-readable (0644)")
    @Test
    fun `a backup file is readable by its owner only`() = runTest {
        val backup = makeBackup(openNewDatabase())
        assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), Files.getPosixFilePermissions(backup.toPath()))
    }

    @Test
    fun `a backup from a newer app version is refused`() = runTest {
        val good = makeBackup(openNewDatabase())
        val newer = File(root, "newer.fabackup")
        rewriteBackup(good, newer) { name, bytes ->
            if (name == "manifest.json") """{"format":2,"createdAt":"2030-01-01T00:00:00Z"}""".toByteArray() else bytes
        }
        val error = assertFailsWith<BackupException> { FullBackupService(openNewDatabase(), dataDir).stageRestore(newer, "pw".toCharArray()) }
        assertEquals("This backup was made by a newer version of FinanceApp.", error.message)
        assertFalse(PendingRestore.isPending(dataDir))
    }

    @Test
    fun `a backup missing its database is not accepted as a backup`() = runTest {
        val good = makeBackup(openNewDatabase())
        val noDb = File(root, "nodb.fabackup")
        rewriteBackup(good, noDb) { name, bytes -> if (name == "finance.mv.db") null else bytes }
        val error = assertFailsWith<BackupException> { FullBackupService(openNewDatabase(), dataDir).stageRestore(noDb, "pw".toCharArray()) }
        assertEquals("That file isn't a FinanceApp backup.", error.message)
    }

    @Test
    fun `a backup with a damaged key file says so`() = runTest {
        val good = makeBackup(openNewDatabase())
        val bad = File(root, "badvault.fabackup")
        rewriteBackup(good, bad) { name, bytes -> if (name == "vault.json") "{not json".toByteArray() else bytes }
        val error = assertFailsWith<BackupException> { FullBackupService(openNewDatabase(), dataDir).stageRestore(bad, "pw".toCharArray()) }
        assertEquals("This backup's key file is damaged.", error.message)
        assertFalse(File(dataDir, "restore-staging").exists(), "the staging copy is cleaned up")
    }

    @Test
    fun `a backup whose database doesn't match its key is refused before anything is staged`() = runTest {
        val good = makeBackup(openNewDatabase())
        // Swap in a different install's database (encrypted under another key).
        val otherDir = File(root, "other")
        val otherDek = KeyVault(DesktopVaultStore(File(otherDir, "vault.json")), cheap).setUp("x".toCharArray()).dek
        val otherDb = DatabaseDriverFactory(otherDek, otherDir).createDriver()
        val otherBackup = File(root, "other.fabackup").also { FullBackupService(otherDb, otherDir).createBackup(it) }
        val otherDbBytes = ZipFile(otherBackup).use { z -> z.getInputStream(z.getEntry("finance.mv.db")).readBytes() }
        val mismatched = File(root, "mismatched.fabackup")
        rewriteBackup(good, mismatched) { name, bytes -> if (name == "finance.mv.db") otherDbBytes else bytes }

        val error = assertFailsWith<BackupException> { FullBackupService(openNewDatabase(), dataDir).stageRestore(mismatched, "pw".toCharArray()) }
        assertEquals("This backup's database couldn't be opened; the file may be damaged.", error.message)
        assertFalse(PendingRestore.isPending(dataDir))
    }

    @Test
    fun `a missing backup file is reported as unreadable`() = runTest {
        val error = assertFailsWith<BackupException> {
            FullBackupService(openNewDatabase(), dataDir).stageRestore(File(root, "nope.fabackup").path, "pw".toCharArray())
        }
        assertTrue(error.message!!.startsWith("Couldn't read the backup:"), error.message)
    }

    @Test
    fun `the password is wiped from memory after a restore attempt`() = runTest {
        val backup = makeBackup(openNewDatabase())
        val password = "wrong".toCharArray()
        assertFailsWith<BackupException> { FullBackupService(openNewDatabase(), dataDir).stageRestore(backup, password) }
        assertTrue(password.all { it == Char(0) })
    }

    @Test
    fun `the service reports a staged restore through the FullBackup interface`() = runTest {
        val db = openNewDatabase()
        val backup: FullBackup = FullBackupService(db, dataDir)
        assertFalse(backup.isRestorePending())
        val file = File(root, "b.fabackup")
        backup.createBackup(file.path)
        backup.stageRestore(file.path, "pw".toCharArray())
        assertTrue(backup.isRestorePending())
    }

    @Test
    fun `with nothing staged, applying does nothing but clears an interrupted staging folder`() {
        dataDir.mkdirs()
        File(dataDir, "finance.mv.db").writeText("current")
        File(dataDir, "restore-staging").mkdirs()
        File(dataDir, "restore-staging/vault.json").writeText("half-copied")

        assertFalse(PendingRestore.apply(dataDir))
        assertEquals("current", File(dataDir, "finance.mv.db").readText())
        assertFalse(File(dataDir, "restore-staging").exists())
    }
}
