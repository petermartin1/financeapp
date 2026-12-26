package com.financeapp.security

import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cross-platform secure credential storage for desktop.
 * - macOS: Uses Keychain via security CLI
 * - Windows: Uses DPAPI via PowerShell (tied to Windows user account)
 * - Linux: Uses freedesktop Secret Service via secret-tool, with encrypted file fallback
 */
actual class SecureCredentialStore internal constructor(
    // Seams for tests (defaults are the real OS, ~/.financeapp and key stores).
    private val osName: String,
    dataDir: File,
    private val runner: CommandRunner,
    private val secretService: SecretServiceBackend
) {
    actual constructor() : this(
        osName = System.getProperty("os.name"),
        dataDir = File(System.getProperty("user.home"), ".financeapp"),
        runner = ProcessRunner,
        secretService = LinuxSecretService
    )

    private val serviceName = "com.financeapp.credentials"
    private val credentialsDir = File(dataDir, "credentials")
    private val masterKeyFile = File(dataDir, ".credkey")

    private fun isValidKey(key: String): Boolean {
        if (key.length > 128) return false
        return key.all { it.isLetterOrDigit() || it == '_' || it == '-' }
    }

    private fun isValidValue(value: String): Boolean {
        if (value.length > 1024) return false
        return !value.any { it == '\u0000' || (it.code < 32 && it != '\t') }
    }

    actual fun store(key: String, value: String): Boolean {
        if (!isValidKey(key) || !isValidValue(value)) {
            return false
        }
        return when {
            isMacOS() -> storeInKeychain(key, value)
            isWindows() -> storeWithDpapi(key, value)
            else -> storeInEncryptedFile(key, value)
        }
    }

    actual fun retrieve(key: String): String? {
        if (!isValidKey(key)) {
            return null
        }
        return when {
            isMacOS() -> retrieveFromKeychain(key)
            isWindows() -> retrieveWithDpapi(key)
            else -> retrieveFromEncryptedFile(key)
        }
    }

    actual fun delete(key: String): Boolean {
        if (!isValidKey(key)) {
            return false
        }
        return when {
            isMacOS() -> deleteFromKeychain(key)
            isWindows() -> deleteFromEncryptedFile(key)
            else -> deleteFromEncryptedFile(key)
        }
    }

    actual fun storeSecure(key: String, value: SecureString): Boolean {
        return value.use { charArray ->
            val stringValue = String(charArray)
            try {
                store(key, stringValue)
            } finally {
                // Note: Can't zero String in JVM, but SecureString is cleared by use {}
            }
        }
    }

    actual fun retrieveSecure(key: String): SecureString? {
        val value = retrieve(key) ?: return null
        return SecureString(value)
    }

    // ==============================================================
    // Platform Detection
    // ==============================================================

    private fun isMacOS(): Boolean {
        return osName.lowercase().contains("mac")
    }

    private fun isWindows(): Boolean {
        return osName.lowercase().contains("win")
    }

    // ==============================================================
    // macOS Keychain
    // ==============================================================

    private fun storeInKeychain(key: String, value: String): Boolean {
        return try {
            // The password goes in on stdin (via `security -i`), hex-encoded so no quoting is
            // needed: on the command line it would be visible to every user in `ps` (TODO 0.52).
            // [key] is already restricted to letters, digits, '_' and '-' by isValidKey.
            // Stored as marked base64: `find-generic-password -w` prints anything but plain ASCII as
            // hex, which would come back as the wrong password.
            val encoded = KEYCHAIN_BASE64 + Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
            val hex = encoded.toByteArray(Charsets.US_ASCII).joinToString("") { "%02x".format(it) }
            val result = runner.runWithStdin(
                listOf("security", "-i"),
                "add-generic-password -U -s $serviceName -a $key -X $hex\n"
            )
            result.exitCode == 0 && !result.stdout.contains("error", ignoreCase = true) &&
                !result.stderr.contains("error", ignoreCase = true)
        } catch (e: Exception) {
            false
        }
    }

    private fun retrieveFromKeychain(key: String): String? {
        return try {
            val result = runner.run(
                listOf(
                    "security", "find-generic-password",
                    "-s", serviceName,
                    "-a", key,
                    "-w"
                )
            )
            if (result.exitCode != 0 || result.stdout.isEmpty()) return null
            // Logins saved by earlier versions have no marker and are returned as they are.
            val stored = result.stdout
            if (!stored.startsWith(KEYCHAIN_BASE64)) return stored
            String(Base64.getDecoder().decode(stored.removePrefix(KEYCHAIN_BASE64)), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    private fun deleteFromKeychain(key: String): Boolean {
        return try {
            val result = runner.run(
                listOf(
                    "security", "delete-generic-password",
                    "-s", serviceName,
                    "-a", key
                ),
                mergeStderr = true
            )
            result.exitCode == 0
        } catch (e: Exception) {
            false
        }
    }

    // ==============================================================
    // Windows DPAPI via PowerShell
    // ==============================================================

    private fun runPowerShellCommand(script: String): Pair<Int, String> {
        val encodedCommand = Base64.getEncoder().encodeToString(
            script.toByteArray(Charsets.UTF_16LE)
        )
        val result = runner.run(
            listOf(
                "powershell.exe", "-NoProfile", "-NonInteractive",
                "-ExecutionPolicy", "Bypass",
                "-EncodedCommand", encodedCommand
            )
        )
        return result.exitCode to result.stdout
    }

    private fun storeWithDpapi(key: String, value: String): Boolean {
        return try {
            credentialsDir.mkdirs()
            setRestrictedPermissions(credentialsDir)

            // Base64-encode the value first to safely embed it in the PowerShell script
            val valueBase64 = Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
            val script = """
                Add-Type -AssemblyName System.Security
                ${'$'}bytes = [Convert]::FromBase64String('$valueBase64')
                ${'$'}enc = [System.Security.Cryptography.ProtectedData]::Protect(${'$'}bytes, ${'$'}null, [System.Security.Cryptography.DataProtectionScope]::CurrentUser)
                [Convert]::ToBase64String(${'$'}enc)
            """.trimIndent()

            val (exitCode, output) = runPowerShellCommand(script)
            if (exitCode != 0 || output.isEmpty()) {
                // Fall back to encrypted file storage if DPAPI fails
                return storeInEncryptedFile(key, value)
            }

            val credentialFile = File(credentialsDir, sanitizeFilename(key))
            credentialFile.writeText(output)
            setRestrictedPermissions(credentialFile)
            true
        } catch (e: Exception) {
            // Fall back to encrypted file storage
            storeInEncryptedFile(key, value)
        }
    }

    private fun retrieveWithDpapi(key: String): String? {
        return try {
            val credentialFile = File(credentialsDir, sanitizeFilename(key))
            if (!credentialFile.exists()) return null

            val encryptedBase64 = credentialFile.readText(Charsets.ISO_8859_1).trim()
            if (encryptedBase64.isEmpty()) return null

            // Only safe Base64 is ever interpolated into PowerShell. Anything else (the binary file
            // storeWithDpapi's fallback writes when DPAPI fails) is read as an encrypted file.
            if (!isValidBase64(encryptedBase64)) return retrieveFromEncryptedFile(key)

            val script = """
                Add-Type -AssemblyName System.Security
                ${'$'}enc = [Convert]::FromBase64String('$encryptedBase64')
                ${'$'}bytes = [System.Security.Cryptography.ProtectedData]::Unprotect(${'$'}enc, ${'$'}null, [System.Security.Cryptography.DataProtectionScope]::CurrentUser)
                [Convert]::ToBase64String(${'$'}bytes)
            """.trimIndent()

            val (exitCode, output) = runPowerShellCommand(script)
            if (exitCode != 0 || output.isEmpty()) {
                // Try encrypted file fallback (might be legacy format)
                return retrieveFromEncryptedFile(key)
            }

            String(Base64.getDecoder().decode(output), Charsets.UTF_8)
        } catch (e: Exception) {
            // Try encrypted file fallback
            retrieveFromEncryptedFile(key)
        }
    }

    // ==============================================================
    // Encrypted File Storage (Linux fallback)
    // ==============================================================

    private fun storeInEncryptedFile(key: String, value: String): Boolean {
        return try {
            credentialsDir.mkdirs()
            setRestrictedPermissions(credentialsDir)

            val masterKey = getOrCreateMasterKey()

            val iv = ByteArray(12)
            SecureRandom().nextBytes(iv)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val gcmSpec = GCMParameterSpec(128, iv)
            val secretKey = SecretKeySpec(masterKey, "AES")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, gcmSpec)

            val valueBytes = value.toByteArray(Charsets.UTF_8)
            val ciphertext = cipher.doFinal(valueBytes)

            val credentialFile = File(credentialsDir, sanitizeFilename(key))
            credentialFile.outputStream().use { out ->
                out.write(iv)
                out.write(ciphertext)
            }

            setRestrictedPermissions(credentialFile)
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun retrieveFromEncryptedFile(key: String): String? {
        return try {
            val credentialFile = File(credentialsDir, sanitizeFilename(key))
            if (!credentialFile.exists()) return null

            val fileBytes = credentialFile.readBytes()
            if (fileBytes.size < 28) return null

            val iv = fileBytes.copyOfRange(0, 12)
            val ciphertext = fileBytes.copyOfRange(12, fileBytes.size)

            val masterKey = getOrCreateMasterKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val gcmSpec = GCMParameterSpec(128, iv)
            val secretKey = SecretKeySpec(masterKey, "AES")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, gcmSpec)

            val decryptedBytes = cipher.doFinal(ciphertext)
            String(decryptedBytes, Charsets.UTF_8)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun deleteFromEncryptedFile(key: String): Boolean {
        return try {
            val credentialFile = File(credentialsDir, sanitizeFilename(key))
            if (credentialFile.exists()) {
                val random = ByteArray(credentialFile.length().toInt())
                SecureRandom().nextBytes(random)
                credentialFile.writeBytes(random)
                credentialFile.delete()
            } else {
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Master key for the encrypted-file credential fallback. Stored only in the OS Secret
     * Service; refuses to persist a plaintext key file. A legacy plaintext master key is
     * migrated into the Secret Service (preserving existing credentials) then deleted.
     *
     * Callers (storeInEncryptedFile/retrieveFromEncryptedFile) catch the thrown
     * [KeyStorageException], so credential storage simply fails gracefully where no Secret
     * Service is available rather than silently writing an unprotected key.
     */
    private fun getOrCreateMasterKey(): ByteArray {
        if (!secretService.isAvailable()) {
            throw KeyStorageException(
                "No Secret Service is available to protect the credential master key; " +
                    "refusing to store it on disk in plaintext."
            )
        }

        secretService.lookup(CRED_KEY_ATTRIBUTE)?.let { existing ->
            runCatching { Base64.getDecoder().decode(existing) }.getOrNull()?.let { return it }
        }

        // Adopt a legacy plaintext master key if present, otherwise mint a fresh one.
        val key = readLegacyPlaintextMasterKey() ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
        val encoded = Base64.getEncoder().encodeToString(key)
        if (!secretService.store(CRED_KEY_ATTRIBUTE, "FinanceApp Credential Key", encoded)) {
            throw KeyStorageException(
                "Failed to store the credential master key in the Secret Service; refusing to " +
                    "fall back to a plaintext key file."
            )
        }
        if (masterKeyFile.exists()) {
            secureDeleteFile(masterKeyFile)
        }
        return key
    }

    private fun readLegacyPlaintextMasterKey(): ByteArray? {
        if (!masterKeyFile.exists()) return null
        return try {
            val decoded = Base64.getDecoder().decode(masterKeyFile.readText().trim())
            if (decoded.size == 32) decoded else null
        } catch (e: Exception) {
            null
        }
    }

    private fun sanitizeFilename(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hashBytes = digest.digest(key.toByteArray(Charsets.UTF_8))
        val hash = hashBytes.take(16).joinToString("") { "%02x".format(it) }
        return "cred_$hash"
    }

    private fun setRestrictedPermissions(file: File) {
        try {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
            file.setExecutable(false, false)
            // A directory needs its owner's execute bit (0700) or nothing inside it can be created or opened.
            if (file.isDirectory) file.setExecutable(true, true)
        } catch (e: Exception) {
            // Ignore on systems that don't support POSIX permissions
        }
    }

    private fun secureDeleteFile(file: File) {
        try {
            if (file.exists()) {
                val random = ByteArray(file.length().toInt())
                SecureRandom().nextBytes(random)
                file.writeBytes(random)
                file.delete()
            }
        } catch (e: Exception) {
            // Best-effort secure deletion
        }
    }

    private companion object {
        private const val CRED_KEY_ATTRIBUTE = "credential-master-key"
        /** Marks a Keychain value saved as base64 of its UTF-8 bytes. */
        private const val KEYCHAIN_BASE64 = "b64:"
    }
}
