package com.financeapp.ui.categories

import com.financeapp.data.categorize.ColdStartKnowledge
import com.financeapp.data.repository.AppLockRepositoryImpl
import com.financeapp.data.repository.BulkCategoryRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.categorize.CategoryModelStore
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.repository.CategoryRepository
import com.financeapp.security.vault.Argon2Params
import com.financeapp.security.vault.InMemoryVaultStore
import com.financeapp.security.vault.KeyVault
import com.financeapp.security.vault.LegacyKeyMigration
import com.financeapp.test.MapPreferencesStore
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import com.financeapp.ui.VaultGate
import com.financeapp.ui.VaultViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TODO 5.1 security follow-up: an open auto-categorize review must not keep the vault unlocked
 * forever. Only scanning/applying holds off the idle auto-lock, and locking dismisses the review.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoCategorizeAutoLockTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private var clock = 0L
    private val timeoutMs = 1_000L
    /** Completed to let the scan finish; until then the review is "scanning". */
    private val scanGate = CompletableDeferred<Unit>()

    @BeforeTest fun setUp() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
    }

    @AfterTest fun tearDown() {
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private suspend fun unlockedVault(): VaultViewModel {
        val cheap = Argon2Params(1024, 1, 1)
        val store = InMemoryVaultStore()
        val password = "correct horse battery staple"
        KeyVault(store, cheap).setUp(password.toCharArray())
        val vault = VaultViewModel(
            KeyVault(store, cheap),
            LegacyKeyMigration(KeyVault(store, cheap), legacyKeyProvider = { null }, onMigrated = {}),
            AppLockRepositoryImpl(MapPreferencesStore()) { clock },
            idleTimeoutMs = timeoutMs, now = { clock }
        )
        assertTrue(vault.attemptUnlock(password.toCharArray()))
        return vault
    }

    /**
     * Unlocks before the test body runs: the KDF hops threads, and an unconfined test body resumed
     * on that thread would no longer run the review and the link inline.
     */
    private fun withUnlockedVault(body: suspend TestScope.(VaultViewModel) -> Unit) {
        val vault = runBlocking { unlockedVault() }
        runTest(dispatcher) { body(vault) }
    }

    private fun review(): AutoCategorizeViewModel {
        val transactions = TransactionRepositoryImpl(database, dispatcher)
        val real = CategoryRepositoryImpl(database, dispatcher)
        val slowCategories = object : CategoryRepository by real {
            override fun getAllCategories() = flow { scanGate.await(); emitAll(real.getAllCategories()) }
        }
        return AutoCategorizeViewModel(
            transactions, slowCategories,
            CategoryPredictionService(CategoryModelStore({ emptyList() }), ColdStartKnowledge("sicCode,categoryName\n", "keyword,categoryName\n")),
            BulkCategoryRepositoryImpl(database, transactions, dispatcher)
        )
    }

    @Test
    fun `an open review left idle still auto-locks, and the lock dismisses the review`() = withUnlockedVault { vault ->
        val review = review()
        backgroundScope.launch(dispatcher) { linkAutoCategorizeToVault(review, vault) }
        scanGate.complete(Unit)
        review.start()
        assertTrue(review.uiState.value.isOpen)
        assertFalse(review.uiState.value.isScanning)

        clock += timeoutMs
        vault.checkAutoLock()

        assertEquals(VaultGate.Locked, vault.gate.value, "an open review must not hold the vault unlocked")
        assertFalse(review.uiState.value.isOpen, "locking dismisses the review")
        review.cleanup()
    }

    @Test
    fun `scanning holds off the auto-lock until it finishes`() = withUnlockedVault { vault ->
        val review = review()
        backgroundScope.launch(dispatcher) { linkAutoCategorizeToVault(review, vault) }
        review.start()
        assertTrue(review.uiState.value.isScanning)

        clock += timeoutMs
        vault.checkAutoLock()
        assertEquals(VaultGate.Unlocked, vault.gate.value, "no lock mid-scan")

        scanGate.complete(Unit)
        assertFalse(review.uiState.value.isScanning)
        clock += timeoutMs
        vault.checkAutoLock()
        assertEquals(VaultGate.Locked, vault.gate.value, "the idle timer runs again once the scan is done")
        review.cleanup()
    }

    @Test
    fun `leaving the unlocked app ends the review`() = withUnlockedVault { vault ->
        val review = review()
        val link = backgroundScope.launch(dispatcher) { linkAutoCategorizeToVault(review, vault) }
        scanGate.complete(Unit)
        review.start()

        link.cancel()

        assertFalse(review.uiState.value.isOpen)
        review.cleanup()
    }
}
