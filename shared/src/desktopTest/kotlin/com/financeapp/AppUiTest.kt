package com.financeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.data.repository.PreferencesStore
import com.financeapp.di.sharedModule
import com.financeapp.domain.repository.CategoryRepository
import com.financeapp.domain.service.PriceRefreshService
import com.financeapp.domain.service.SnapshotScheduler
import com.financeapp.security.vault.Argon2Params
import com.financeapp.security.vault.InMemoryVaultStore
import com.financeapp.security.vault.KeyVault
import com.financeapp.security.vault.LegacyKeyMigration
import com.financeapp.security.vault.VaultStore
import com.financeapp.test.MapPreferencesStore
import com.financeapp.test.createTestDatabase
import com.financeapp.ui.VaultViewModel
import com.financeapp.ui.error.CrashLog
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Rule
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The whole app composition: the unlock gate in front, then the main app with its navigation,
 * wired through the real shared Koin module. Only the externals are replaced: an in-memory
 * database, preferences and vault file, a cheap KDF, and a fixed legacy-key answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val cheap = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)
    private val password = "correct horse battery staple"
    private val vaultStore = InMemoryVaultStore()
    private lateinit var koin: Koin

    init {
        Dispatchers.setMain(Dispatchers.Unconfined)   // headless: no Swing Main dispatcher
        CrashLog.sink = {}
    }

    @After fun tearDown() {
        runCatching { koin.get<PriceRefreshService>().shutdown() }
        runCatching { koin.get<SnapshotScheduler>().shutdown() }
        runCatching { koin.get<HttpClient>().close() }
        stopKoin()
        Dispatchers.resetMain()
    }

    private fun startApp(legacyKey: String? = null) {
        val testPlatform = module {
            single<VaultStore> { vaultStore }
            single { KeyVault(get(), cheap) }
            single { LegacyKeyMigration(get(), legacyKeyProvider = { legacyKey }, onMigrated = {}) }
            single<Database> { createTestDatabase() }
            single<PreferencesStore> { MapPreferencesStore() }
        }
        koin = startKoin { allowOverride(true); modules(sharedModule, testPlatform) }.koin
        // A small density lets the whole navigation rail fit the 768px test window.
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(0.5f)
            ) { App() }
        }
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))
    private fun button(text: String) = compose.onNode(hasClickAction() and hasText(text))
    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private val isTab = SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)
    private fun railItem(label: String) = compose.onNode(isTab and hasText(label))
    private fun appShown() = compose.onAllNodes(isTab and hasText("Backup")).fetchSemanticsNodes().isNotEmpty()

    private fun existingVault() = runBlocking { KeyVault(vaultStore, cheap).setUp(password.toCharArray()) }

    private fun unlock() {
        field("Master password").performTextInput(password)
        button("Unlock").performClick()
        compose.waitUntil(10_000) { appShown() }
    }

    @Test
    fun `a first launch creates the vault, shows the recovery key once, then opens the app`() {
        startApp()
        compose.waitUntil(10_000) { shown("Create your master password") }
        field("Master password").performTextInput(password)
        field("Confirm password").performTextInput(password)
        button("Create").performClick()

        compose.waitUntil(10_000) { shown("Save your recovery key") }
        compose.onNode(isToggleable()).performClick()
        button("Done").performClick()
        compose.onNodeWithText("Save your recovery key").assertDoesNotExist()
        railItem("Accounts").assertIsSelected()

        // Post-unlock bootstrap ran against the new database.
        val categories = koin.get<CategoryRepository>()
        compose.waitUntil(10_000) { runBlocking { categories.getAllCategories().first().isNotEmpty() } }
    }

    @Test
    fun `an existing vault asks for the password and rejects a wrong one`() {
        existingVault()
        startApp()
        compose.waitUntil(10_000) { shown("Enter your master password") }
        field("Master password").performTextInput("not the password")
        button("Unlock").performClick()
        compose.waitUntil(10_000) { shown("Incorrect password.") }
        assertTrue(!appShown(), "the app must be hidden while locked")

        field("Master password").performTextClearance()
        unlock()
        railItem("Accounts").assertIsSelected()
    }

    @Test
    fun `an install with an old keystore key is asked to migrate`() {
        startApp(legacyKey = "legacyKey==")
        compose.waitUntil(10_000) { shown("Secure your data") }
        field("Master password").performTextInput(password)
        field("Confirm password").performTextInput(password)
        button("Secure").performClick()
        compose.waitUntil(10_000) { shown("Save your recovery key") }
        assertTrue(koin.get<KeyVault>().currentDek() == "legacyKey==", "the old database key must be kept")
    }

    @Test
    fun `locking returns to the unlock screen and hides the app`() {
        existingVault()
        startApp()
        compose.waitUntil(10_000) { shown("Enter your master password") }
        unlock()
        koin.get<VaultViewModel>().lock()
        compose.waitUntil(10_000) { shown("Enter your master password") }
        assertTrue(!appShown(), "the app must be hidden while locked")
    }

    @Test
    fun `the navigation rail opens each top-level screen`() {
        existingVault()
        startApp()
        compose.waitUntil(10_000) { shown("Enter your master password") }
        unlock()
        for (label in listOf(
            "Dashboard", "Budget", "Reports", "Scheduled", "Subscriptions", "Goals", "Templates",
            "Categories", "Payees", "Tags", "Investments", "Import", "Connections", "Backup", "Settings", "Accounts"
        )) {
            runCatching { railItem(label).performScrollTo() }   // the rail scrolls on short windows
            railItem(label).performClick()
            compose.waitForIdle()
            railItem(label).assertIsSelected()
        }
    }

    @Test
    fun `the backup screen is reachable and can export after unlock`() {
        existingVault()
        startApp()
        compose.waitUntil(10_000) { shown("Enter your master password") }
        unlock()
        railItem("Backup").performClick()
        compose.waitUntil(10_000) { shown("Export Transactions") }
        compose.onNodeWithText("Full Backup").assertDoesNotExist()   // no FullBackup in this graph
    }
}
