package com.financeapp.security.vault

import com.financeapp.security.DurableFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class DesktopVaultStore(
    private val file: File = File(System.getProperty("user.home"), ".financeapp/vault.json")
) : VaultStore {

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val backup get() = DurableFile.backupOf(file)

    override suspend fun read(): VaultFile? = withContext(Dispatchers.IO) {
        val main = if (file.exists()) runCatching { decode(file) } else null
        if (main != null && main.isSuccess) return@withContext main.getOrThrow()
        // vault.json is missing, empty or damaged (e.g. a power cut mid-replace): fall back to the
        // mirror kept beside it, so the user isn't locked out (TODO 0.47).
        val bak = if (backup.exists()) runCatching { decode(backup) }.getOrNull() else null
        if (bak != null) return@withContext bak
        main?.getOrThrow()
    }

    private fun decode(f: File): VaultFile = json.decodeFromString(VaultFile.serializer(), f.readText())

    override suspend fun write(vault: VaultFile) = withContext(Dispatchers.IO) {
        val dir = file.absoluteFile.parentFile
        if (dir != null) ensureRestrictedDir(dir)
        val content = json.encodeToString(VaultFile.serializer(), vault)
        DurableFile.write(file, content.toByteArray(Charsets.UTF_8), ownerOnly = true, keepBackup = true)
    }

    override suspend fun deleteVault() = withContext(Dispatchers.IO) {
        file.delete()
        backup.delete()
        Unit
    }

    private fun ensureRestrictedDir(dir: File) {
        dir.mkdirs()
        try {
            Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------"))
        } catch (_: Exception) { /* non-POSIX: rely on default ACLs */ }
    }
}
