package com.financeapp.security

import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Deletes the bank logins that the removed Connections screen kept outside the database: Keychain
 * items on macOS, encrypted files in `~/.financeapp/credentials` elsewhere. It never reads them.
 */
internal class BankLoginCleanup(
    private val osName: String,
    dataDir: File,
    private val runner: CommandRunner,
    private val secretService: SecretServiceBackend
) {
    constructor(dataDir: File) : this(System.getProperty("os.name"), dataDir, ProcessRunner, LinuxSecretService)

    private val credentialsDir = File(dataDir, "credentials")
    private val legacyKeyFile = File(dataDir, ".credkey")

    /** Deletes the login of each connection. True when none of them is left, including ones that were already gone. */
    fun removeAll(connectionIds: List<Int>): Boolean {
        if (connectionIds.isEmpty()) return true
        // Every login is tried, even after one fails.
        val allGone = connectionIds.map { remove("bank_connection_$it") }.all { it }
        if (allGone && !isMacOS()) removeFileStore()
        return allGone
    }

    private fun isMacOS() = osName.contains("mac", ignoreCase = true)

    private fun remove(key: String): Boolean = try {
        if (isMacOS()) {
            val result = runner.run(
                listOf("security", "delete-generic-password", "-s", "com.financeapp.credentials", "-a", key),
                mergeStderr = true
            )
            result.exitCode == 0 || result.exitCode == KEYCHAIN_ITEM_NOT_FOUND
        } else {
            overwriteAndDelete(File(credentialsDir, fileName(key)))
        }
    } catch (e: Exception) {
        false
    }

    /** What only the login files needed: their folder and the key that encrypted them. */
    private fun removeFileStore() {
        runCatching {
            credentialsDir.delete() // only when empty
            overwriteAndDelete(legacyKeyFile)
            if (secretService.isAvailable()) secretService.clear("credential-master-key")
        }
    }

    private fun overwriteAndDelete(file: File): Boolean {
        if (!file.exists()) return true
        file.writeBytes(ByteArray(file.length().toInt()).also { SecureRandom().nextBytes(it) })
        return file.delete()
    }

    private fun fileName(key: String): String =
        "cred_" + MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            .take(16).joinToString("") { "%02x".format(it) }

    private companion object {
        /** `security` exit code when there is no such item. */
        const val KEYCHAIN_ITEM_NOT_FOUND = 44
    }
}
