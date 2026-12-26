package com.financeapp.security

import com.financeapp.security.FakeRunner.Companion.fail
import com.financeapp.security.FakeRunner.Companion.ok
import com.financeapp.security.FakeRunner.Companion.powerShellScript
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.*

/**
 * Bank-login storage on each OS, through fake key stores and a temp data directory (the existing
 * SecureCredentialStoreTest covers input validation against the real store).
 */
class SecureCredentialStoreBackendsTest {

    private lateinit var dataDir: File
    private val secretService = FakeSecretService()

    @BeforeTest fun setUp() { dataDir = Files.createTempDirectory("cred-test").toFile() }
    @AfterTest fun tearDown() {
        File(dataDir, "credentials").setExecutable(true, true)   // see BUG NEW below
        dataDir.deleteRecursively()
    }

    private val masterKey = ByteArray(32) { (it * 7 + 1).toByte() }
    private val masterKeyB64 = Base64.getEncoder().encodeToString(masterKey)

    /** The on-disk name of a credential: "cred_" + the first 16 bytes of SHA-256(key), in hex. */
    private fun credentialFile(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
        return File(File(dataDir, "credentials"), "cred_$hash")
    }

    /** Writes a credential in the fallback file format: 12-byte IV then AES-256-GCM ciphertext. */
    private fun writeEncryptedCredential(key: String, value: String, withKey: ByteArray = masterKey) {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(withKey, "AES"), GCMParameterSpec(128, iv))
        val file = credentialFile(key)
        file.parentFile.mkdirs()
        file.writeBytes(iv + cipher.doFinal(value.toByteArray()))
    }

    private fun store(os: String, runner: FakeRunner = FakeRunner()) =
        SecureCredentialStore(os, dataDir, runner, secretService)

    private fun credentialFiles() = File(dataDir, "credentials").listFiles()?.toList().orEmpty()

    // --- macOS Keychain ---

    private class Keychain {
        val items = mutableMapOf<String, String>()
        val runner = FakeRunner { command, stdin ->
            // Writes go through `security -i` with the command on stdin.
            val cmd = if (command == listOf("security", "-i")) listOf("security") + stdin!!.trim().split(" ") else command
            val account = cmd[cmd.indexOf("-a") + 1]
            when (cmd[1]) {
                "add-generic-password" -> {
                    val hex = cmd[cmd.indexOf("-X") + 1]
                    items[account] = String(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray(), Charsets.UTF_8)
                    ok("")
                }
                "find-generic-password" -> items[account]?.let { ok(it) } ?: fail(44)
                "delete-generic-password" -> if (items.remove(account) != null) ok("") else fail(44)
                else -> fail(127)
            }
        }
    }

    @Test
    fun `on macOS a login is stored in, read from and deleted from the Keychain`() {
        val keychain = Keychain()
        val creds = store("Mac OS X", keychain.runner)

        assertTrue(creds.store("bank_connection_1", "hunter2"))
        assertEquals("hunter2", creds.retrieve("bank_connection_1"))
        assertEquals(listOf("security", "-i"), keychain.runner.calls.first())
        assertTrue(keychain.runner.stdins.first().startsWith("add-generic-password -U -s com.financeapp.credentials -a bank_connection_1 -X "))

        assertTrue(creds.delete("bank_connection_1"))
        assertNull(creds.retrieve("bank_connection_1"))
        assertFalse(creds.delete("bank_connection_1"), "deleting a missing item reports failure")
        assertTrue(credentialFiles().isEmpty(), "nothing is written to disk on macOS")
    }

    @Test
    fun `on macOS a Keychain failure is reported, not hidden`() {
        val creds = store("Mac OS X", FakeRunner { _, _ -> fail(1) })
        assertFalse(creds.store("bank_connection_1", "hunter2"))
        assertNull(creds.retrieve("bank_connection_1"))

        val crashing = store("Mac OS X", FakeRunner { _, _ -> throw java.io.IOException() })
        assertFalse(crashing.store("bank_connection_1", "hunter2"))
        assertNull(crashing.retrieve("bank_connection_1"))
        assertFalse(crashing.delete("bank_connection_1"))
    }

    @Test
    fun `invalid keys never reach the key store`() {
        val keychain = Keychain()
        val creds = store("Mac OS X", keychain.runner)
        assertFalse(creds.store("../etc/passwd", "x"))
        assertNull(creds.retrieve("a b"))
        assertFalse(creds.delete("a;b"))
        assertTrue(keychain.runner.calls.isEmpty())
    }

    @Test
    fun `on macOS the password is never put on the command line`() {
        val keychain = Keychain()
        store("Mac OS X", keychain.runner).store("bank_connection_1", "hunter2")
        assertTrue(keychain.runner.calls.none { cmd -> cmd.any { it.contains("hunter2") } })
    }

    @Test
    fun `storing a SecureString wipes it afterwards`() {
        val keychain = Keychain()
        val secret = SecureString("hunter2")
        assertTrue(store("Mac OS X", keychain.runner).storeSecure("bank_connection_1", secret))
        assertEquals("b64:aHVudGVyMg==", keychain.items["bank_connection_1"])
        assertFailsWith<IllegalStateException> { secret.toUnsafeString() }
    }

    @Test
    fun `retrieving as a SecureString returns the value, or null when missing`() {
        val keychain = Keychain().apply { items["bank_connection_1"] = "hunter2" }
        val creds = store("Mac OS X", keychain.runner)
        assertEquals("hunter2", creds.retrieveSecure("bank_connection_1")!!.toUnsafeString())
        assertNull(creds.retrieveSecure("bank_connection_2"))
    }

    // --- Linux: encrypted file, key in the Secret Service ---

    @Test
    fun `on Linux a stored login is decrypted with the master key from the Secret Service`() {
        secretService.secrets["credential-master-key"] = masterKeyB64
        writeEncryptedCredential("bank_connection_1", "hunter2 with spaces")
        writeEncryptedCredential("bank_connection_2", "other")

        val creds = store("Linux")
        assertEquals("hunter2 with spaces", creds.retrieve("bank_connection_1"))
        assertEquals("other", creds.retrieve("bank_connection_2"))
        assertNull(creds.retrieve("bank_connection_3"))
    }

    @Test
    fun `a login encrypted under another key is not readable`() {
        secretService.secrets["credential-master-key"] = masterKeyB64
        writeEncryptedCredential("bank_connection_1", "hunter2", withKey = ByteArray(32))
        assertNull(store("Linux").retrieve("bank_connection_1"))
    }

    @Test
    fun `a tampered or truncated credential file is rejected rather than decrypted to garbage`() {
        secretService.secrets["credential-master-key"] = masterKeyB64
        writeEncryptedCredential("bank_connection_1", "hunter2")
        val file = credentialFile("bank_connection_1")
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertNull(store("Linux").retrieve("bank_connection_1"))

        file.writeBytes(ByteArray(27))
        assertNull(store("Linux").retrieve("bank_connection_1"), "shorter than IV + tag")
    }

    @Test
    fun `a legacy plaintext master key is moved into the Secret Service so old logins still open`() {
        writeEncryptedCredential("bank_connection_1", "hunter2")
        File(dataDir, ".credkey").writeText(masterKeyB64)

        assertEquals("hunter2", store("Linux").retrieve("bank_connection_1"))
        assertEquals(masterKeyB64, secretService.secrets["credential-master-key"])
        assertFalse(File(dataDir, ".credkey").exists(), "the plaintext key file is removed once migrated")
    }

    @Test
    fun `without a Secret Service nothing is stored and no plaintext key appears`() {
        secretService.available = false
        writeEncryptedCredential("bank_connection_1", "hunter2")
        val creds = store("Linux")
        assertFalse(creds.store("bank_connection_2", "hunter2"))
        assertNull(creds.retrieve("bank_connection_1"))
        assertFalse(File(dataDir, ".credkey").exists())
    }

    @Test
    fun `deleting a login overwrites and removes its file, and deleting a missing one is fine`() {
        writeEncryptedCredential("bank_connection_1", "hunter2")
        val creds = store("Linux")
        assertTrue(creds.delete("bank_connection_1"))
        assertFalse(credentialFile("bank_connection_1").exists())
        assertTrue(creds.delete("bank_connection_1"))
    }

    @Test
    fun `on Linux a login round-trips through an encrypted file whose key is in the Secret Service`() {
        val creds = store("Linux")
        assertTrue(creds.store("bank_connection_1", "hunter2 with spaces"))
        assertEquals("hunter2 with spaces", creds.retrieve("bank_connection_1"))
        assertEquals("hunter2 with spaces", store("Linux").retrieve("bank_connection_1"), "a new instance reads it back")

        val file = credentialFile("bank_connection_1")
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("hunter2"), "the file is encrypted")
        assertEquals(32, Base64.getDecoder().decode(secretService.secrets.getValue("credential-master-key")).size)
        assertFalse(File(dataDir, ".credkey").exists(), "the master key is not written to disk")
    }

    // --- Windows: DPAPI with encrypted-file fallback ---

    private fun dpapi(fails: Boolean = false) = FakeRunner { cmd, _ ->
        val script = powerShellScript(cmd) ?: return@FakeRunner fail(127)
        if (fails) return@FakeRunner fail(1)
        val payload = Regex("FromBase64String\\('([^']*)'\\)").find(script)!!.groupValues[1]
        when {
            "::Unprotect" in script -> ok(payload.removePrefix("DPAPI"))   // returns base64 of the value
            "::Protect" in script -> ok("DPAPI" + payload)
            else -> fail(1)
        }
    }

    private fun writeDpapiCredential(key: String, value: String) {
        val file = credentialFile(key)
        file.parentFile.mkdirs()
        file.writeText("DPAPI" + Base64.getEncoder().encodeToString(value.toByteArray()))
    }

    @Test
    fun `on Windows a DPAPI-protected login is read back`() {
        writeDpapiCredential("bank_connection_1", "hunter2")
        val runner = dpapi()
        assertEquals("hunter2", store("Windows 10", runner).retrieve("bank_connection_1"))
        assertTrue(runner.calls.single().first() == "powershell.exe")
        assertNull(store("Windows 10", runner).retrieve("bank_connection_2"))
    }

    @Test
    fun `on Windows deleting a login removes its file`() {
        writeDpapiCredential("bank_connection_1", "hunter2")
        assertTrue(store("Windows 10", dpapi()).delete("bank_connection_1"))
        assertFalse(credentialFile("bank_connection_1").exists())
    }

    @Test
    fun `on Windows a credential file that isn't base64 is never pasted into PowerShell`() {
        val file = credentialFile("bank_connection_1")
        file.parentFile.mkdirs()
        file.writeText("x'); Remove-Item C:\\; ('")
        val runner = dpapi()
        assertNull(store("Windows 10", runner).retrieve("bank_connection_1"))
        assertTrue(runner.calls.isEmpty())
    }

    @Test
    fun `on Windows a login saved by the encrypted-file fallback is read back`() {
        secretService.secrets["credential-master-key"] = masterKeyB64
        writeEncryptedCredential("bank_connection_1", "hunter2")   // what storeWithDpapi's fallback writes
        assertEquals("hunter2", store("Windows 10", dpapi(fails = true)).retrieve("bank_connection_1"))
    }

    @Test
    fun `on Windows a login is protected with DPAPI and read back`() {
        val runner = dpapi()
        val creds = store("Windows 10", runner)
        assertTrue(creds.store("bank_connection_1", "hunter2"))
        assertEquals("hunter2", creds.retrieve("bank_connection_1"))
        val onDisk = credentialFile("bank_connection_1").readText()
        assertTrue(onDisk.startsWith("DPAPI"))
        assertFalse(onDisk.contains("hunter2"))
    }

    @Test
    fun `on macOS a password with accents or outer spaces comes back unchanged`() {
        val items = mutableMapOf<String, ByteArray>()
        // Like the real tool: anything but printable ASCII is printed as hex, and ProcessRunner trims.
        val runner = FakeRunner { command, stdin ->
            if (command == listOf("security", "-i")) {
                val cmd = stdin!!.trim().split(" ")
                items[cmd[cmd.indexOf("-a") + 1]] = cmd[cmd.indexOf("-X") + 1].chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                ok("")
            } else {
                val bytes = items.getValue(command[command.indexOf("-a") + 1])
                ok(if (bytes.all { it in 32..126 }) String(bytes).trim() else bytes.joinToString("") { "%02x".format(it) })
            }
        }
        val creds = store("Mac OS X", runner)
        for (password in listOf("café2024", " spaced ", "plain")) {
            assertTrue(creds.store("bank_connection_1", password))
            assertEquals(password, creds.retrieve("bank_connection_1"))
        }
    }

    @Test
    fun `on macOS a login saved by an earlier version is still read`() {
        val runner = FakeRunner { _, _ -> ok("hunter2") }
        assertEquals("hunter2", store("Mac OS X", runner).retrieve("bank_connection_1"))
    }
}
