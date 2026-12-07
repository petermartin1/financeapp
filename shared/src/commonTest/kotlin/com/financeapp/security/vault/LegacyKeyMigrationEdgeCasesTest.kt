package com.financeapp.security.vault

import kotlinx.coroutines.test.runTest
import kotlin.test.*

class LegacyKeyMigrationEdgeCasesTest {

    private val cheap = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)

    @Test
    fun `no migration is needed when there is neither a vault nor a legacy key`() = runTest {
        val migration = LegacyKeyMigration(KeyVault(InMemoryVaultStore(), cheap), { null }, {})
        assertFalse(migration.needsMigration())
    }

    @Test
    fun `migrating without a legacy key fails and does not delete anything`() = runTest {
        val store = InMemoryVaultStore()
        var deleted = false
        val migration = LegacyKeyMigration(KeyVault(store, cheap), { null }, { deleted = true })

        assertFailsWith<VaultException> { migration.migrate("correct horse battery staple".toCharArray()) }
        assertFalse(deleted, "the keystore key must not be deleted when nothing was migrated")
        assertNull(store.read())
    }

    @Test
    fun `the keystore key is kept when writing the vault fails`() = runTest {
        val failingStore = object : VaultStore {
            override suspend fun read(): VaultFile? = null
            override suspend fun write(vault: VaultFile) = throw java.io.IOException("disk full")
            override suspend fun deleteVault() {}
        }
        var deleted = false
        val migration = LegacyKeyMigration(KeyVault(failingStore, cheap), { "legacyKey==" }, { deleted = true })

        assertFailsWith<java.io.IOException> { migration.migrate("correct horse battery staple".toCharArray()) }
        assertFalse(deleted, "deleting the only copy of the DB key after a failed write would lose the data")
    }
}
