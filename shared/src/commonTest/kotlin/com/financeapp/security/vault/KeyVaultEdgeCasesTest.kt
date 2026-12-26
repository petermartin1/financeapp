package com.financeapp.security.vault

import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** Edge cases of [KeyVault] beyond the happy paths in KeyVaultTest. */
class KeyVaultEdgeCasesTest {

    private val cheap = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)
    private val password = "correct horse battery staple"
    private fun vault(store: VaultStore) = KeyVault(store, cheap)

    @Test
    fun `unlocking when no vault exists returns null`() = runTest {
        assertNull(vault(InMemoryVaultStore()).unlock(password.toCharArray()))
        assertNull(vault(InMemoryVaultStore()).unlockWithRecovery("0000"))
    }

    @Test
    fun `a wrong recovery key is rejected and the vault stays locked`() = runTest {
        val store = InMemoryVaultStore()
        vault(store).setUp(password.toCharArray())
        val otherKey = RecoveryKey.generate()   // well-formed, but not this vault's

        val before = store.read()
        val kv = vault(store)
        assertNull(kv.unlockWithRecovery(otherKey.display))
        assertEquals(KeyVault.Status.Locked, kv.status())
        assertFalse(kv.resetPasswordWithRecovery(otherKey.display, "a brand new passphrase here".toCharArray()))
        assertEquals(before, store.read(), "a failed reset must not rewrite the vault")
    }

    @Test
    fun `malformed recovery text is rejected without throwing`() = runTest {
        val store = InMemoryVaultStore()
        vault(store).setUp(password.toCharArray())
        assertNull(vault(store).unlockWithRecovery("not a recovery key"))
    }

    @Test
    fun `a vault set up without recovery has no recovery key and cannot be recovered`() = runTest {
        val store = InMemoryVaultStore()
        val setup = vault(store).setUp(password.toCharArray(), generateRecovery = false)
        assertNull(setup.recoveryKey)
        assertNull(store.read()!!.wrappedDek.recovery)
        assertNull(vault(store).unlockWithRecovery(RecoveryKey.generate().display))
    }

    @Test
    fun `changing the password with the wrong old password changes nothing`() = runTest {
        val store = InMemoryVaultStore()
        val dek = vault(store).setUp(password.toCharArray()).dek
        val before = store.read()

        assertFalse(vault(store).changePassword("not the password".toCharArray(), "another good passphrase x".toCharArray()))

        assertEquals(before, store.read())
        assertEquals(dek, vault(store).unlock(password.toCharArray()))
    }

    @Test
    fun `the original recovery key still works after a password change`() = runTest {
        val store = InMemoryVaultStore()
        val setup = vault(store).setUp(password.toCharArray())
        vault(store).changePassword(password.toCharArray(), "another good passphrase x".toCharArray())

        assertEquals(setup.dek, vault(store).unlockWithRecovery(setup.recoveryKey!!.display))
    }

    @Test
    fun `the recovery key keeps working after it was used to reset the password`() = runTest {
        val store = InMemoryVaultStore()
        val setup = vault(store).setUp(password.toCharArray())
        val code = setup.recoveryKey!!.display
        assertTrue(vault(store).resetPasswordWithRecovery(code, "a brand new passphrase here".toCharArray()))

        assertEquals(setup.dek, vault(store).unlockWithRecovery(code))
    }

    @Test
    fun `the recovery key is accepted in lower case without dashes`() = runTest {
        val store = InMemoryVaultStore()
        val setup = vault(store).setUp(password.toCharArray())
        val typed = setup.recoveryKey!!.display.replace("-", " ").lowercase()
        assertEquals(setup.dek, vault(store).unlockWithRecovery(typed))
    }

    @Test
    fun `locking forgets the key until the next unlock`() = runTest {
        val store = InMemoryVaultStore()
        val kv = vault(store)
        val dek = kv.setUp(password.toCharArray()).dek
        kv.lock()
        assertNull(kv.currentDek())
        assertEquals(KeyVault.Status.Locked, kv.status())
        assertEquals(dek, kv.unlock(password.toCharArray()))
        assertEquals(dek, kv.currentDek())
    }

    @Test
    fun `each setup mints a different key and salt`() = runTest {
        val a = InMemoryVaultStore()
        val b = InMemoryVaultStore()
        val dekA = vault(a).setUp(password.toCharArray()).dek
        val dekB = vault(b).setUp(password.toCharArray()).dek
        assertNotEquals(dekA, dekB)
        assertNotEquals(a.read()!!.kdfSaltB64, b.read()!!.kdfSaltB64)
        assertEquals(32, java.util.Base64.getDecoder().decode(dekA).size, "the DEK is 256 bits")
    }

    @Test
    fun `the vault records the KDF parameters it was sealed with`() = runTest {
        val store = InMemoryVaultStore()
        vault(store).setUp(password.toCharArray())
        assertEquals(cheap, store.read()!!.kdf)
        // A vault sealed with other parameters still opens: unlock uses the stored ones.
        assertNotNull(KeyVault(store, Argon2Params(memoryKiB = 2048, iterations = 2, parallelism = 1))
            .unlock(password.toCharArray()))
    }

    /** A store whose disk is full: reads work, writes fail. */
    private class FullDiskStore(private val vault: VaultFile) : VaultStore {
        override suspend fun read(): VaultFile = vault
        override suspend fun write(vault: VaultFile) = throw java.io.IOException("No space left on device")
        override suspend fun deleteVault() = Unit
    }

    @Test
    fun `a reset or password change that can't be saved leaves the vault locked`() = runTest {
        val store = InMemoryVaultStore()
        val recovery = vault(store).setUp(password.toCharArray()).recoveryKey!!
        val kv = vault(FullDiskStore(store.read()!!))

        assertFailsWith<java.io.IOException> { kv.resetPasswordWithRecovery(recovery.display, "a brand new passphrase here".toCharArray()) }
        assertNull(kv.currentDek(), "the key must not stay in memory behind the lock screen")

        assertFailsWith<java.io.IOException> { kv.changePassword(password.toCharArray(), "a brand new passphrase here".toCharArray()) }
        assertNull(kv.currentDek())
    }
}
