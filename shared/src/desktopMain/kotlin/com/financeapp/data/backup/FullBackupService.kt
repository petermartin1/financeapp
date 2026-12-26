package com.financeapp.data.backup

import com.financeapp.db.DatabaseDriverFactory
import com.financeapp.db.defaultDataDir
import com.financeapp.db.schema.Accounts
import com.financeapp.security.vault.DesktopVaultStore
import com.financeapp.security.vault.KeyVault
import com.financeapp.security.vault.VaultFile
import com.financeapp.security.vault.VaultStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The files that make up the app's data, as named in [defaultDataDir] and inside a backup. */
internal object DataFiles {
    const val DATABASE = "finance.mv.db"
    const val CONFIG = "finance.config"
    const val VAULT = "vault.json"
    const val MANIFEST = "manifest.json"
    val ALL = listOf(DATABASE, CONFIG, VAULT)
}

@Serializable
internal data class BackupManifest(val format: Int, val createdAt: String, val app: String = "FinanceApp") {
    companion object { const val CURRENT_FORMAT = 1 }
}

private val manifestJson = Json { ignoreUnknownKeys = true }

class FullBackupService(
    private val database: Database,
    private val dataDir: File = defaultDataDir()
) : FullBackup {

    override suspend fun createBackup(targetPath: String) = createBackup(File(targetPath))
    override suspend fun stageRestore(sourcePath: String, password: CharArray) = stageRestore(File(sourcePath), password)
    override fun isRestorePending(): Boolean = PendingRestore.isPending(dataDir)

    suspend fun createBackup(target: File): Unit = withContext(Dispatchers.IO) {
        val work = Files.createTempDirectory("financeapp-backup").toFile()
        try {
            // H2's BACKUP takes a consistent copy of the live database; the copy stays encrypted.
            val h2Zip = File(work, "h2.zip")
            transaction(database) { exec("BACKUP TO '${h2Zip.absolutePath.replace("'", "''")}'") }

            val partial = File(target.absoluteFile.parentFile, ".${target.name}.partial")
            // The backup holds the vault and the (encrypted) database: owner-only from the first
            // byte, and never left behind half-written if anything fails (TODO 0.52).
            partial.delete()
            partial.createNewFile()
            restrictOwnerOnly(partial)
            try {
                ZipOutputStream(partial.outputStream().buffered()).use { out ->
                    out.putNextEntry(ZipEntry(DataFiles.MANIFEST))
                    val manifest = BackupManifest(BackupManifest.CURRENT_FORMAT, java.time.Instant.now().toString())
                    out.write(manifestJson.encodeToString(BackupManifest.serializer(), manifest).toByteArray())
                    out.closeEntry()
                    val config = File(dataDir, DataFiles.CONFIG)
                    if (!config.exists()) throw BackupException("Can't back up: ${config.name} is missing from ${dataDir.path}.")
                    out.putNextEntry(ZipEntry(DataFiles.CONFIG))
                    config.inputStream().use { it.copyTo(out) }
                    out.closeEntry()
                    out.putNextEntry(ZipEntry(DataFiles.VAULT))
                    out.write(manifestJson.encodeToString(VaultFile.serializer(), readableVault()).toByteArray())
                    out.closeEntry()
                    ZipFile(h2Zip).use { zip ->
                        val entry = zip.getEntry(DataFiles.DATABASE)
                            ?: throw BackupException("Can't back up: the database copy came out empty.")
                        out.putNextEntry(ZipEntry(DataFiles.DATABASE))
                        zip.getInputStream(entry).use { it.copyTo(out) }
                        out.closeEntry()
                    }
                }
                // Only a complete backup ever appears under the chosen name.
                moveReplacing(partial, target)
            } catch (e: Throwable) {
                partial.delete()
                throw e
            }
        } finally {
            work.deleteRecursively()
        }
    }

    /**
     * The vault the app itself unlocks from: vault.json, or its mirror when that is damaged or
     * missing. Copying vault.json as it is could save a backup that can never be restored.
     */
    private suspend fun readableVault(): VaultFile {
        val vault = try {
            DesktopVaultStore(File(dataDir, DataFiles.VAULT)).read()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw BackupException("Can't back up: the key file (${DataFiles.VAULT}) is damaged.", e)
        }
        return vault ?: throw BackupException("Can't back up: ${DataFiles.VAULT} (the key file) is missing from ${dataDir.path}.")
    }

    suspend fun stageRestore(source: File, password: CharArray): Unit = withContext(Dispatchers.IO) {
        val staging = File(dataDir, PendingRestore.STAGING_DIR)
        staging.deleteRecursively()
        staging.mkdirs()
        try {
            extractBackup(source, staging)

            val backupVault = try {
                manifestJson.decodeFromString(VaultFile.serializer(), File(staging, DataFiles.VAULT).readText())
            } catch (e: Exception) {
                throw BackupException("This backup's key file is damaged.", e)
            }
            val backupKeys = KeyVault(FixedVaultStore(backupVault))
            val dek = backupKeys.unlock(password)
                ?: backupKeys.unlockWithRecovery(String(password))
                ?: throw BackupException("That password doesn't unlock this backup.")

            verifyDatabaseOpens(staging, dek)

            File(staging, PendingRestore.READY_MARKER).writeText(java.time.Instant.now().toEpochMilli().toString())
            val pending = File(dataDir, PendingRestore.PENDING_DIR)
            pending.deleteRecursively()
            Files.move(staging.toPath(), pending.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: BackupException) {
            staging.deleteRecursively()
            throw e
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw BackupException("Couldn't read the backup: ${e.message.orEmpty()}".trim(), e)
        } finally {
            password.fill('\u0000')
        }
    }

    private fun extractBackup(source: File, into: File) {
        val seen = mutableSetOf<String>()
        var manifest: BackupManifest? = null
        try {
            ZipInputStream(source.inputStream().buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    when (name) {
                        DataFiles.MANIFEST -> manifest = runCatching {
                            manifestJson.decodeFromString(BackupManifest.serializer(), zip.readBytes().decodeToString())
                        }.getOrNull()
                        // Only known file names are written, always to fixed paths (no path traversal).
                        in DataFiles.ALL -> File(into, name).outputStream().use { zip.copyTo(it) }
                        else -> continue
                    }
                    seen += name
                }
            }
        } catch (e: ZipException) {
            throw BackupException("That file isn't a FinanceApp backup.", e)
        }
        val m = manifest
        if (m == null || !seen.containsAll(DataFiles.ALL)) {
            throw BackupException("That file isn't a FinanceApp backup.")
        }
        if (m.format > BackupManifest.CURRENT_FORMAT) {
            throw BackupException("This backup was made by a newer version of FinanceApp.")
        }
        restrictOwnerOnly(File(into, DataFiles.VAULT))
        restrictOwnerOnly(File(into, DataFiles.CONFIG))
    }

    /** Opens the staged copy with the backup's key and reads from it, proving it decrypts. */
    private fun verifyDatabaseOpens(dir: File, dek: String) {
        try {
            val db = DatabaseDriverFactory(dek, dir).createDriver()
            // H2 closes the file when this, its only connection, closes.
            transaction(db) { Accounts.selectAll().count() }
        } catch (e: Exception) {
            throw BackupException("This backup's database couldn't be opened; the file may be damaged.", e)
        }
    }

    /** A read-only [VaultStore] over the vault inside a backup. */
    private class FixedVaultStore(private val vault: VaultFile) : VaultStore {
        override suspend fun read(): VaultFile = vault
        override suspend fun write(vault: VaultFile) = error("backup vaults are read-only")
        override suspend fun deleteVault() = error("backup vaults are read-only")
    }
}

/**
 * Finishes a staged restore. Call at startup, before anything opens the vault or the database.
 * The current files are first set aside in `pre-restore-<id>/` (kept, never deleted), then the
 * staged files replace them. Every attempt takes a fresh set-aside copy, so work entered after a
 * failed attempt is kept, until the first file is replaced: from then on ([REPLACING]) the current
 * files may be a mix, and the copy already taken is the one that holds the originals.
 */
object PendingRestore {
    internal const val PENDING_DIR = "restore-pending"
    internal const val STAGING_DIR = "restore-staging"
    internal const val READY_MARKER = "READY"
    private const val SET_ASIDE_COMPLETE = "COMPLETE"
    private const val REPLACING = "REPLACING"
    private const val VAULT_MIRROR = DataFiles.VAULT + ".bak"

    fun isPending(dataDir: File = defaultDataDir()): Boolean =
        File(File(dataDir, PENDING_DIR), READY_MARKER).exists()

    /** Drops a staged restore; the current data stays as it is. */
    fun cancel(dataDir: File = defaultDataDir()) {
        // The marker goes first, so a half-deleted staging folder is never applied.
        File(File(dataDir, PENDING_DIR), READY_MARKER).delete()
        File(dataDir, PENDING_DIR).deleteRecursively()
    }

    /** Returns true when a restore was applied. */
    fun apply(dataDir: File = defaultDataDir()): Boolean = apply(dataDir, crashAfterSetAside = false)

    internal fun apply(dataDir: File, crashAfterSetAside: Boolean): Boolean {
        File(dataDir, STAGING_DIR).deleteRecursively() // an interrupted stageRestore
        val pending = File(dataDir, PENDING_DIR)
        val ready = File(pending, READY_MARKER)
        if (!ready.exists()) return false
        val id = ready.readText().trim().ifEmpty { "unknown" }

        val setAside = File(dataDir, "pre-restore-$id")
        val replacing = File(pending, REPLACING)
        if (!replacing.exists() || !File(setAside, SET_ASIDE_COMPLETE).exists()) {
            setAside.deleteRecursively()
            setAside.mkdirs()
            for (name in DataFiles.ALL + VAULT_MIRROR) {
                val current = File(dataDir, name)
                if (current.exists()) Files.copy(current.toPath(), File(setAside, name).toPath())
            }
            File(setAside, SET_ASIDE_COMPLETE).writeText(id)
        }
        if (crashAfterSetAside) return false

        // Everything that needs disk space happens before the first current file is touched.
        val copies = DataFiles.ALL.associateWith { File(dataDir, ".$it.restoring") }
        try {
            for ((name, tmp) in copies) {
                Files.copy(File(pending, name).toPath(), tmp.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            copies.values.forEach { if (it.isFile) it.delete() }
            throw e
        }

        replacing.writeText(id)
        try {
            for ((name, tmp) in copies) moveReplacing(tmp, File(dataDir, name))
            // The vault's crash-recovery mirror belongs to the vault being replaced (TODO 0.47).
            File(dataDir, VAULT_MIRROR).delete()
        } catch (e: Exception) {
            // Put the originals back, so the app never opens a mix of old and restored files.
            for (name in DataFiles.ALL + VAULT_MIRROR) {
                val original = File(setAside, name)
                if (original.exists()) Files.copy(original.toPath(), File(dataDir, name).toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            replacing.delete()
            throw e
        }
        restrictOwnerOnly(File(dataDir, DataFiles.VAULT))
        restrictOwnerOnly(File(dataDir, DataFiles.CONFIG))
        pending.deleteRecursively()
        return true
    }
}

private fun moveReplacing(from: File, to: File) {
    try {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

private fun restrictOwnerOnly(file: File) {
    try {
        Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
    } catch (_: Exception) {
        file.setReadable(false, false); file.setReadable(true, true)
        file.setWritable(false, false); file.setWritable(true, true)
    }
}
