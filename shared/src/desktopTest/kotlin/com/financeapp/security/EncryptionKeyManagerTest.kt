package com.financeapp.security

import com.financeapp.security.FakeRunner.Companion.fail
import com.financeapp.security.FakeRunner.Companion.ok
import com.financeapp.security.FakeRunner.Companion.powerShellScript
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.test.*

/** The legacy DB-key store, driven through fake OS key stores and a temp key file. */
class EncryptionKeyManagerTest {

    private lateinit var dir: File
    private lateinit var keyFile: File
    private val secretService = FakeSecretService()

    // A valid legacy key: base64 of exactly 32 bytes.
    private val legacyKey = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })

    @BeforeTest fun setUp() {
        dir = Files.createTempDirectory("ekm-test").toFile()
        keyFile = File(dir, ".dbkey")
    }

    @AfterTest fun tearDown() { dir.deleteRecursively() }

    private fun manager(os: String, runner: FakeRunner) = EncryptionKeyManager(os, keyFile, runner, secretService)

    /** A fake macOS Keychain backed by a map. */
    private class Keychain(var item: String? = null, var addExitCode: Int = 0, var findExitCode: Int? = null) {
        val runner = FakeRunner { cmd, _ ->
            when (cmd.getOrNull(1)) {
                "find-generic-password" -> when {
                    findExitCode != null -> fail(findExitCode!!)
                    item != null -> ok(item!!)
                    else -> fail(44)    // errSecItemNotFound
                }
                "add-generic-password" -> {
                    if (addExitCode == 0) item = cmd[cmd.indexOf("-w") + 1]
                    if (addExitCode == 0) ok("") else fail(addExitCode)
                }
                "delete-generic-password" -> { item = null; ok("") }
                else -> fail(127)
            }
        }
    }

    // --- macOS ---

    @Test
    fun `an existing Keychain key is returned as-is and nothing is written`() {
        val keychain = Keychain(item = "existing-key")
        assertEquals("existing-key", manager("Mac OS X", keychain.runner).getOrCreateKey())
        assertFalse(keychain.runner.ran("security", "add-generic-password"))
    }

    @Test
    fun `with no key anywhere a fresh 256-bit key is minted and stored in the Keychain`() {
        val keychain = Keychain()
        val key = manager("Mac OS X", keychain.runner).getOrCreateKey()

        assertEquals(32, Base64.getDecoder().decode(key).size)
        assertEquals(key, keychain.item)
        val add = keychain.runner.calls.single { it[1] == "add-generic-password" }
        assertEquals(listOf("security", "add-generic-password", "-s", "com.financeapp", "-a", "database-encryption-key"), add.take(6))
        assertTrue("-U" in add, "must update an existing item rather than fail")
        assertFalse(keyFile.exists(), "the key must never be written to disk in plaintext")
    }

    @Test
    fun `a legacy plaintext key file is moved into the Keychain and then removed`() {
        keyFile.writeText(legacyKey + "\n")
        val keychain = Keychain()

        assertEquals(legacyKey, manager("Mac OS X", keychain.runner).getOrCreateKey(),
            "the existing database only opens with its existing key")
        assertEquals(legacyKey, keychain.item)
        assertFalse(keyFile.exists())
    }

    @Test
    fun `a key file that isn't a 256-bit key is not adopted`() {
        keyFile.writeText(Base64.getEncoder().encodeToString(ByteArray(16)))
        val keychain = Keychain()
        val key = manager("Mac OS X", keychain.runner).getOrCreateKey()
        assertEquals(32, Base64.getDecoder().decode(key).size)
        assertTrue(keyFile.exists(), "a file that wasn't migrated must not be deleted")

        keyFile.writeText("not base64 at all!")
        assertEquals(32, Base64.getDecoder().decode(manager("Mac OS X", Keychain().runner).getOrCreateKey()).size)
    }

    @Test
    fun `if the Keychain refuses the key, it fails loudly and keeps the legacy file`() {
        keyFile.writeText(legacyKey)
        val keychain = Keychain(addExitCode = 1)

        val error = assertFailsWith<KeyStorageException> { manager("Mac OS X", keychain.runner).getOrCreateKey() }
        assertTrue(error.message!!.contains("macOS Keychain"), error.message)
        assertEquals(legacyKey, keyFile.readText(), "deleting the only copy of the key would lose the database")
    }

    @Test
    fun `peeking finds an existing Keychain key without creating one`() {
        val keychain = Keychain(item = "existing-key")
        assertEquals("existing-key", manager("Mac OS X", keychain.runner).peekExistingKey())

        val empty = Keychain()
        assertNull(manager("Mac OS X", empty.runner).peekExistingKey())
        assertNull(empty.item, "peeking must never mint a key")
    }

    @Test
    fun `deleting the key removes the Keychain item`() {
        val keychain = Keychain(item = "existing-key")
        manager("Mac OS X", keychain.runner).deleteKey()
        assertNull(keychain.item)
        assertTrue(keychain.runner.ran("security", "delete-generic-password", "-s", "com.financeapp", "-a", "database-encryption-key"))
    }

    @Test
    fun `a crash while running the security tool counts as no key`() {
        val runner = FakeRunner { _, _ -> throw java.io.IOException("security not found") }
        assertNull(manager("Mac OS X", runner).peekExistingKey())
        manager("Mac OS X", runner).deleteKey()   // best effort: must not throw
    }

    @Test
    fun `a Keychain lookup that fails for a reason other than not-found is not mistaken for no key`() {
        val keychain = Keychain(item = "existing-key", findExitCode = 51)   // user denied access
        assertFails { manager("Mac OS X", keychain.runner).peekExistingKey() }
    }

    // --- Linux ---

    @Test
    fun `on Linux the key lives in the Secret Service`() {
        val runner = FakeRunner()
        val key = manager("Linux", runner).getOrCreateKey()
        assertEquals(key, secretService.secrets["database-encryption-key"])
        assertEquals(key, manager("Linux", runner).getOrCreateKey(), "the stored key is reused")
        assertEquals(key, manager("Linux", runner).peekExistingKey())
        assertTrue(runner.calls.isEmpty(), "nothing is shelled out directly on Linux")

        manager("Linux", runner).deleteKey()
        assertNull(secretService.secrets["database-encryption-key"])
    }

    @Test
    fun `on Linux a legacy key file is moved into the Secret Service and removed`() {
        keyFile.writeText(legacyKey)
        assertEquals(legacyKey, manager("Linux", FakeRunner()).getOrCreateKey())
        assertEquals(legacyKey, secretService.secrets["database-encryption-key"])
        assertFalse(keyFile.exists())
    }

    @Test
    fun `with no OS key store at all it refuses rather than write a plaintext key`() {
        secretService.available = false
        val error = assertFailsWith<KeyStorageException> { manager("Linux", FakeRunner()).getOrCreateKey() }
        assertTrue(error.message!!.contains("Refusing to write the key to disk in plaintext"), error.message)
        assertFalse(keyFile.exists())
        assertNull(manager("Linux", FakeRunner()).peekExistingKey())
    }

    // --- Windows ---

    /** A fake DPAPI: "protecting" wraps the base64 payload in a marker, "unprotecting" removes it. */
    private fun dpapi(unprotectFails: Boolean = false, protectFails: Boolean = false) = FakeRunner { cmd, _ ->
        val script = powerShellScript(cmd) ?: return@FakeRunner fail(127)
        val payload = Regex("FromBase64String\\('([^']*)'\\)").find(script)!!.groupValues[1]
        when {
            "::Unprotect" in script -> {
                if (unprotectFails || !payload.startsWith("DPAPI")) fail(1)
                else ok(String(Base64.getDecoder().decode(payload.removePrefix("DPAPI").removeSuffix("BLOB")), Charsets.UTF_8))
            }
            "::Protect" in script -> if (protectFails) fail(1) else ok("DPAPI${payload}BLOB")
            else -> fail(1)
        }
    }

    @Test
    fun `on Windows a new key is protected with DPAPI and only the protected blob is on disk`() {
        val runner = dpapi()
        val key = manager("Windows 11", runner).getOrCreateKey()
        val onDisk = keyFile.readText()
        assertTrue(onDisk.startsWith("DPAPI"), onDisk)
        assertFalse(onDisk.contains(key), "the raw key must not be on disk")
        assertEquals(key, manager("Windows 11", runner).getOrCreateKey(), "the protected key is read back")
        assertEquals(key, manager("Windows 11", runner).peekExistingKey())
    }

    @Test
    fun `on Windows a legacy plaintext key file is replaced by its DPAPI-protected form`() {
        keyFile.writeText(legacyKey)
        val key = manager("Windows 11", dpapi()).getOrCreateKey()
        assertEquals(legacyKey, key)
        assertTrue(keyFile.readText().startsWith("DPAPI"), "the plaintext must be overwritten by the blob")
    }

    @Test
    fun `on Windows a DPAPI failure while storing refuses to continue`() {
        assertFailsWith<KeyStorageException> { manager("Windows 11", dpapi(protectFails = true)).getOrCreateKey() }
        assertFalse(keyFile.exists())
    }

    @Test
    fun `on Windows a key file that isn't base64 is never pasted into a PowerShell script`() {
        keyFile.writeText("abc'); Remove-Item C:\\ -Recurse; ('")
        val runner = dpapi()
        assertNull(manager("Windows 11", runner).peekExistingKey())
        assertTrue(runner.calls.none { (powerShellScript(it) ?: "").contains("Remove-Item") })
    }

    @Test
    fun `on Windows deleting the key securely removes the key file`() {
        val runner = dpapi()
        manager("Windows 11", runner).getOrCreateKey()
        manager("Windows 11", runner).deleteKey()
        assertFalse(keyFile.exists())
    }

    @Test
    fun `on other systems with no key store, peeking finds nothing and runs nothing`() {
        secretService.available = false
        val runner = FakeRunner()
        assertNull(manager("FreeBSD", runner).peekExistingKey())
        manager("FreeBSD", runner).deleteKey()
        assertTrue(runner.calls.isEmpty())
    }

    @Test
    fun `a key left only in the old plaintext file is found and the file goes once it is migrated`() {
        for (os in listOf("Mac OS X", "Linux")) {
            keyFile.writeText(legacyKey)
            val manager = manager(os, Keychain().runner)
            assertEquals(legacyKey, manager.peekExistingKey(), os)
            assertTrue(keyFile.exists(), "looking must not delete it")
            manager.deleteKey()
            assertFalse(keyFile.exists(), os)
        }
    }
}
