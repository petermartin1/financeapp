package com.financeapp

import com.financeapp.ui.UI_WAIT_MS
import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.data.repository.PreferencesStore
import com.financeapp.di.sharedModule
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.CategoryRepository
import com.financeapp.domain.repository.PayeeRepository
import com.financeapp.domain.repository.TemplateRepository
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.TransactionTemplate
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.test.TestDataFactory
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
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Rule
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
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
        Dispatchers.setTestMain(Dispatchers.Unconfined)   // headless: no Swing Main dispatcher
        CrashLog.sink = {}
    }

    @After fun tearDown() {
        runCatching { koin.get<PriceRefreshService>().shutdown() }
        runCatching { koin.get<SnapshotScheduler>().shutdown() }
        runCatching { koin.get<HttpClient>().close() }
        stopKoin()
        Dispatchers.resetTestMain()
    }

    /** [onboarded] false leaves the first-launch onboarding (TODO 7.3) to be shown on an empty database. */
    private fun startApp(
        legacyKey: String? = null,
        onboarded: Boolean = true,
        legacyKeyProvider: () -> String? = { legacyKey }
    ) {
        val prefs = MapPreferencesStore().apply { if (onboarded) values["onboarding_done"] = "true" }
        val testPlatform = module {
            single<VaultStore> { vaultStore }
            single { KeyVault(get(), cheap) }
            single { LegacyKeyMigration(get(), legacyKeyProvider = legacyKeyProvider, onMigrated = {}) }
            single<Database> { createTestDatabase() }
            single<PreferencesStore> { prefs }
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
        compose.waitUntil(UI_WAIT_MS) { appShown() }
    }

    @Test
    fun `a first launch creates the vault, shows the recovery key once, then opens the app`() {
        startApp(onboarded = false)
        compose.waitUntil(UI_WAIT_MS) { shown("Create your master password") }
        field("Master password").performTextInput(password)
        field("Confirm password").performTextInput(password)
        button("Create").performClick()

        compose.waitUntil(UI_WAIT_MS) { shown("Save your recovery key") }
        compose.onNode(isToggleable()).performClick()
        button("Done").performClick()
        compose.onNodeWithText("Save your recovery key").assertDoesNotExist()

        // With no accounts yet, onboarding guides the next steps; skipping it opens the app.
        compose.waitUntil(UI_WAIT_MS) { shown("Add your first account") }
        button("Skip for now").performClick()
        compose.waitUntil(UI_WAIT_MS) { appShown() }
        railItem("Accounts").assertIsSelected()

        // Post-unlock bootstrap ran against the new database.
        val categories = koin.get<CategoryRepository>()
        compose.waitUntil(UI_WAIT_MS) { runBlocking { categories.getAllCategories().first().isNotEmpty() } }
    }

    @Test
    fun `onboarding adds the first account and opens Import for it`() {
        startApp(onboarded = false)
        compose.waitUntil(UI_WAIT_MS) { shown("Create your master password") }
        field("Master password").performTextInput(password)
        field("Confirm password").performTextInput(password)
        button("Create").performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Save your recovery key") }
        compose.onNode(isToggleable()).performClick()
        button("Done").performClick()

        compose.waitUntil(UI_WAIT_MS) { shown("Add your first account") }
        button("Add your first account").performClick()
        field("Account Name").performTextInput("Everyday")
        button("Add").performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Import a file") }
        button("Import a file").performClick()

        compose.waitUntil(UI_WAIT_MS) { appShown() }
        railItem("Import").assertIsSelected()
        val accounts = runBlocking { koin.get<AccountRepository>().getAllAccounts().first() }
        assertEquals(listOf("Everyday"), accounts.map { it.name })
    }

    @Test
    fun `an existing vault asks for the password and rejects a wrong one`() {
        existingVault()
        startApp()
        compose.waitUntil(UI_WAIT_MS) { shown("Enter your master password") }
        field("Master password").performTextInput("not the password")
        button("Unlock").performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Incorrect password.") }
        assertTrue(!appShown(), "the app must be hidden while locked")

        field("Master password").performTextClearance()
        unlock()
        railItem("Accounts").assertIsSelected()
    }

    @Test
    fun `a keystore that can't be read shows why instead of offering Setup`() {
        startApp(legacyKeyProvider = { throw IllegalStateException("Keychain access denied") })
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("Setup is blocked", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(!shown("Create your master password"), "Setup must not be offered over an existing database")
    }

    @Test
    fun `an install with an old keystore key is asked to migrate`() {
        startApp(legacyKey = "legacyKey==")
        compose.waitUntil(UI_WAIT_MS) { shown("Secure your data") }
        field("Master password").performTextInput(password)
        field("Confirm password").performTextInput(password)
        button("Secure").performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Save your recovery key") }
        assertTrue(koin.get<KeyVault>().currentDek() == "legacyKey==", "the old database key must be kept")
    }

    @Test
    fun `locking returns to the unlock screen and hides the app`() {
        existingVault()
        startApp()
        compose.waitUntil(UI_WAIT_MS) { shown("Enter your master password") }
        unlock()
        koin.get<VaultViewModel>().lock()
        compose.waitUntil(UI_WAIT_MS) { shown("Enter your master password") }
        assertTrue(!appShown(), "the app must be hidden while locked")
    }

    @Test
    fun `the navigation rail opens each top-level screen`() {
        existingVault()
        startApp()
        compose.waitUntil(UI_WAIT_MS) { shown("Enter your master password") }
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
        compose.waitUntil(UI_WAIT_MS) { shown("Enter your master password") }
        unlock()
        railItem("Backup").performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Export Transactions") }
        compose.onNodeWithText("Full Backup").assertDoesNotExist()   // no FullBackup in this graph
    }

    /** A checking account with one uncleared -$50.00 transaction; returns the account id. */
    private fun seedChecking(): Long = runBlocking {
        val id = koin.get<AccountRepository>().insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        koin.get<TransactionRepository>().insertTransaction(
            TestDataFactory.createTestTransaction(accountId = id, amount = -5_000, memo = "Groceries run")
        )
        id
    }

    private fun reconcileFromMenu(balance: String, expectRow: String = "Groceries run") {
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNode(hasClickAction() and hasText("Reconcile")).performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Start Reconciliation") }
        compose.onNode(hasSetTextAction() and hasText("Statement Ending Balance")).performTextInput(balance)
        button("Start").performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Reconcile: Checking") && shown(expectRow) }
    }

    @Test
    fun `an account opens its register, and reconciling from there marks the matched transaction`() {
        existingVault()
        startApp()
        val checking = seedChecking()
        compose.waitUntil(UI_WAIT_MS) { shown("Enter your master password") }
        unlock()

        compose.waitUntil(UI_WAIT_MS) { shown("Checking") }
        compose.onAllNodes(hasClickAction() and hasText("Checking"))[0].performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Groceries run") }

        reconcileFromMenu("-50.00")
        compose.onNodeWithText("Groceries run").performClick()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodes(hasClickAction() and hasText("Finish") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        button("Finish").performClick()

        // Finishing returns to the register, and the transaction is now reconciled.
        compose.waitUntil(UI_WAIT_MS) { !shown("Reconcile: Checking") }
        val txn = runBlocking { koin.get<TransactionRepository>().getTransactionsByAccount(checking).first().single() }
        assertTrue(txn.isReconciled)
    }

    @Test
    fun `a second reconciliation in the same session opens normally`() {
        // Regression (TODO 0.29): after one Finish, the next reconcile closed itself at once.
        existingVault()
        startApp()
        val checking = seedChecking()
        runBlocking {
            koin.get<TransactionRepository>().insertTransaction(
                TestDataFactory.createTestTransaction(accountId = checking, amount = -1_000, memo = "Second item")
            )
        }
        compose.waitUntil(UI_WAIT_MS) { shown("Enter your master password") }
        unlock()
        compose.waitUntil(UI_WAIT_MS) { shown("Checking") }
        compose.onAllNodes(hasClickAction() and hasText("Checking"))[0].performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Groceries run") }

        reconcileFromMenu("-50.00")
        compose.onNodeWithText("Groceries run").performClick()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodes(hasClickAction() and hasText("Finish") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        button("Finish").performClick()
        compose.waitUntil(UI_WAIT_MS) { !shown("Reconcile: Checking") }

        reconcileFromMenu("-60.00", expectRow = "Second item")
        compose.waitForIdle()
        assertTrue(shown("Reconcile: Checking"), "the second session must stay open")
        compose.onNodeWithText("Second item").assertExists()
    }

    @Test
    fun `the search button opens transaction search`() {
        existingVault()
        startApp()
        compose.waitUntil(UI_WAIT_MS) { shown("Enter your master password") }
        unlock()
        compose.onNodeWithContentDescription("Search transactions").performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Search Transactions") }
    }

    @Test
    fun `using a template opens Add Transaction pre-filled, and adding saves it to the template's account`() {
        // Regression (TODO 0.38): "Use" only switched to the register; nothing was pre-filled.
        existingVault()
        startApp()
        val checking = seedChecking()
        runBlocking {
            val payeeId = koin.get<PayeeRepository>().insertPayee(Payee(name = "Landlord"))
            val categoryId = koin.get<CategoryRepository>().insertCategory(TestDataFactory.createTestCategory(name = "Flat Rent"))
            koin.get<TemplateRepository>().insertTemplate(
                TransactionTemplate(
                    name = "Rent", accountId = checking, payeeId = payeeId, categoryId = categoryId,
                    amount = -95_050, memo = "Monthly rent"
                )
            )
        }
        compose.waitUntil(10_000) { shown("Enter your master password") }
        unlock()

        railItem("Templates").performClick()
        compose.waitUntil(10_000) { shown("Rent") }
        compose.onAllNodes(hasClickAction() and hasText("Rent"))[0].performClick()
        compose.waitUntil(10_000) { shown("Add Transaction") }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasSetTextAction() and hasText("Payee") and hasText("Landlord")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("Category") and hasText("Flat Rent")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction() and hasText("Amount") and hasText("950.50")).assertExists()
        compose.onNode(hasSetTextAction() and hasText("Memo (optional)") and hasText("Monthly rent")).assertExists()

        button("Add").performClick()
        compose.waitUntil(10_000) { !shown("Add Transaction") }
        val txns = koin.get<TransactionRepository>()
        compose.waitUntil(10_000) { runBlocking { txns.getTransactionsByAccount(checking).first().size == 2 } }
        val added = runBlocking { txns.getTransactionsByAccount(checking).first() }.single { it.memo == "Monthly rent" }
        assertEquals(-95_050L, added.amount)
    }

    @Test
    fun `the dashboard can be customised`() {
        existingVault()
        startApp()
        compose.waitUntil(UI_WAIT_MS) { shown("Enter your master password") }
        unlock()
        railItem("Dashboard").performClick()
        compose.waitForIdle()
        compose.onNode(hasClickAction() and (hasText("Customize") or hasContentDescription("Customize"))).performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Customize Dashboard") }
    }

    private fun openAnyAccountTemplate() {
        runBlocking { koin.get<TemplateRepository>().insertTemplate(TransactionTemplate(name = "Lunch", amount = -1_200)) }
        compose.waitUntil(UI_WAIT_MS) { shown("Enter your master password") }
        unlock()
        railItem("Templates").performClick()
        compose.waitUntil(UI_WAIT_MS) { shown("Lunch") }
        compose.onAllNodes(hasClickAction() and hasText("Lunch"))[0].performClick()
    }

    @Test
    fun `using an any-account template asks for the account when no register was opened`() {
        existingVault()
        startApp()
        seedChecking()
        openAnyAccountTemplate()
        compose.waitUntil(UI_WAIT_MS) { shown("Which account?") }
        button("Checking").performClick()

        compose.waitUntil(UI_WAIT_MS) { shown("Add Transaction") }
        compose.onNode(hasSetTextAction() and hasText("Amount") and hasText("12.00")).assertExists()
    }

    @Test
    fun `using a template without any account says to add one`() {
        existingVault()
        startApp()
        openAnyAccountTemplate()
        compose.waitUntil(UI_WAIT_MS) { shown("Add an account first, then use this template.") }
        button("Cancel").performClick()
        compose.onNodeWithText("Which account?").assertDoesNotExist()
    }
}
