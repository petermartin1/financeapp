package com.financeapp.di

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.PreferencesStore
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.CategoryRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.security.vault.Argon2Params
import com.financeapp.security.vault.InMemoryVaultStore
import com.financeapp.security.vault.KeyVault
import com.financeapp.security.vault.VaultStore
import com.financeapp.test.MapPreferencesStore
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.Module
import org.koin.dsl.module
import kotlin.test.*

/**
 * Resolves the real Koin graph (shared + desktop platform modules) with only the true externals
 * replaced: an in-memory database, in-memory preferences and vault file, and a cheap KDF.
 */
@OptIn(ExperimentalCoroutinesApi::class, org.koin.core.annotation.KoinInternalApi::class)
class KoinGraphTest {

    private val cheap = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)
    private val vaultStore = InMemoryVaultStore()

    @BeforeTest fun setUp() {
        // View models launch their loading on Main; a dispatcher that never runs keeps this a pure wiring test.
        Dispatchers.setTestMain(StandardTestDispatcher())
    }

    @AfterTest fun tearDown() {
        runCatching { org.koin.core.context.GlobalContext.getOrNull()?.getOrNull<HttpClient>()?.close() }
        stopKoin()
        Dispatchers.resetTestMain()
    }

    private fun overrides(withDatabase: Boolean) = module {
        if (withDatabase) single<Database> { createTestDatabase() }
        single<PreferencesStore> { MapPreferencesStore() }
        single<VaultStore> { vaultStore }
        single { KeyVault(get(), cheap) }
    }

    private fun start(withDatabase: Boolean = true): Koin = startKoin {
        allowOverride(true)
        modules(appModules() + overrides(withDatabase))
    }.koin

    private fun definitions(vararg modules: Module) =
        modules.flatMap { m -> m.mappings.values.map { it.beanDefinition } }.distinctBy { it.primaryType to it.qualifier }

    @Test
    fun `every definition in the app's modules resolves`() {
        val koin = start()
        runBlocking { koin.get<KeyVault>().setUp("correct horse battery staple".toCharArray()) }

        val defs = definitions(platformModule(), sharedModule)
        assertTrue(defs.size > 40, "expected the full graph, found ${defs.size} definitions")
        val failures = defs.mapNotNull { def ->
            runCatching { koin.get<Any>(def.primaryType, def.qualifier, null) }
                .exceptionOrNull()?.let { "${def.primaryType.simpleName}: ${generateSequence(it) { e -> e.cause }.last().message}" }
        }
        assertEquals(emptyList(), failures)
    }

    // --- TODO 0.48: quitting must never open the database or throw ---

    @Test
    fun `quitting before unlock opens nothing and does not throw`() {
        val koin = start(withDatabase = false)
        shutdownAppServices(koin)   // the old quit resolved PriceRefreshService -> Database and threw
    }

    @Test
    fun `quitting after unlock stops the background services that were started`() {
        val koin = start()
        runBlocking { koin.get<KeyVault>().setUp("correct horse battery staple".toCharArray()) }
        val prices = koin.get<com.financeapp.domain.service.PriceRefreshService>()
        val snapshots = koin.get<com.financeapp.domain.service.SnapshotScheduler>()
        assertFalse(prices.isShutDown)
        assertFalse(snapshots.isShutDown)

        shutdownAppServices(koin)

        assertTrue(prices.isShutDown)
        assertTrue(snapshots.isShutDown)
    }

    @Test
    fun `the database cannot be opened before the vault is unlocked`() {
        val koin = start(withDatabase = false)
        val error = assertFails { koin.get<Database>() }
        val messages = generateSequence<Throwable>(error) { it.cause }.map { it.message.orEmpty() }.toList()
        assertTrue(messages.any { "Database accessed before the vault was unlocked" in it }, messages.joinToString(" | "))
    }

    @Test
    fun `repositories share one transaction repository, so deleting a category refreshes transaction views`() = runBlocking<Unit> {
        val koin = start()
        val transactions = koin.get<TransactionRepository>()
        val categories = koin.get<CategoryRepository>()
        val id = categories.insertCategory(TestDataFactory.createTestCategory(name = "Old"))
        val before = transactions.transactionChanges.first()

        categories.deleteCategory(id)

        assertNotEquals(before, transactions.transactionChanges.first())
    }

    @Test
    fun `deleting an account refreshes transaction views through the same wiring`() = runBlocking<Unit> {
        val koin = start()
        val transactions = koin.get<TransactionRepository>()
        val accounts = koin.get<AccountRepository>()
        val id = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Old"))
        val before = transactions.transactionChanges.first()

        accounts.deleteAccount(id)

        assertNotEquals(before, transactions.transactionChanges.first())
    }
}
