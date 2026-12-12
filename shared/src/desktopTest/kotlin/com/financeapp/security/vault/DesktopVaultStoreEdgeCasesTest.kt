package com.financeapp.security.vault

import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlin.test.*

class DesktopVaultStoreEdgeCasesTest {

    private lateinit var root: File

    @BeforeTest fun setup() { root = Files.createTempDirectory("vault-edge").toFile() }
    @AfterTest fun teardown() { root.deleteRecursively() }

    private fun vault(salt: String) = VaultFile(
        version = 1,
        kdf = Argon2Params.DEFAULT,
        kdfSaltB64 = salt,
        wrappedDek = WrappedDek(SerializableBox("bm9uY2U=", "Y3Q="), recovery = null)
    )

    @Test
    fun `writing again replaces the vault and leaves no temp files behind`() = runTest {
        val store = DesktopVaultStore(File(root, "vault.json"))
        store.write(vault("Zmlyc3Q="))
        store.write(vault("c2Vjb25k"))
        assertEquals("c2Vjb25k", store.read()!!.kdfSaltB64)
        assertEquals(setOf("vault.json", "vault.json.bak"), root.list()!!.toSet())
    }

    // --- TODO 0.47: a power cut mid-replace must not lock the user out ---

    @Test
    fun `a backup copy of the vault is kept beside it`() = runTest {
        val store = DesktopVaultStore(File(root, "vault.json"))
        store.write(vault("Zmlyc3Q="))
        store.write(vault("c2Vjb25k"))
        assertTrue(File(root, "vault.json.bak").readText().contains("c2Vjb25k"))
    }

    @Test
    fun `an emptied vault file is recovered from the backup`() = runTest {
        val file = File(root, "vault.json")
        DesktopVaultStore(file).write(vault("c2FsdA=="))
        file.writeText("")   // what a power cut during an unsynced replace can leave behind
        assertEquals("c2FsdA==", DesktopVaultStore(file).read()!!.kdfSaltB64)
    }

    @Test
    fun `a truncated vault file is recovered from the backup`() = runTest {
        val file = File(root, "vault.json")
        DesktopVaultStore(file).write(vault("c2FsdA=="))
        file.writeText("{\"version\": 1, ")
        assertEquals("c2FsdA==", DesktopVaultStore(file).read()!!.kdfSaltB64)
    }

    @Test
    fun `deleting the vault removes its backup too`() = runTest {
        val file = File(root, "vault.json")
        val store = DesktopVaultStore(file)
        store.write(vault("c2FsdA=="))
        store.deleteVault()
        assertFalse(File(root, "vault.json.bak").exists())
        assertNull(store.read())
    }

    @Test
    fun `the vault folder is created private to its owner`() = runTest {
        val dir = File(root, ".financeapp")
        DesktopVaultStore(File(dir, "vault.json")).write(vault("c2FsdA=="))
        if (Files.getFileAttributeView(dir.toPath(), java.nio.file.attribute.PosixFileAttributeView::class.java) != null) {
            assertEquals(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE),
                Files.getPosixFilePermissions(dir.toPath())
            )
        }
    }

    @Test
    fun `deleting the vault removes the file`() = runTest {
        val file = File(root, "vault.json")
        val store = DesktopVaultStore(file)
        store.write(vault("c2FsdA=="))
        store.deleteVault()
        assertFalse(file.exists())
        assertNull(store.read())
    }

    @Test
    fun `a damaged vault file fails loudly instead of looking like a fresh install`() = runTest {
        val file = File(root, "vault.json").apply { writeText("{\"version\": 1, ") }
        assertFails { DesktopVaultStore(file).read() }
    }

    @Test
    fun `unknown fields from a newer app are ignored`() = runTest {
        val file = File(root, "vault.json")
        DesktopVaultStore(file).write(vault("c2FsdA=="))
        file.writeText(file.readText().replaceFirst("{", "{\"futureField\": true,"))
        assertEquals("c2FsdA==", DesktopVaultStore(file).read()!!.kdfSaltB64)
    }
}
