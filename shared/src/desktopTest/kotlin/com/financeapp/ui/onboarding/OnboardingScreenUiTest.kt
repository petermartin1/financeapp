package com.financeapp.ui.onboarding

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.PreferencesRepositoryImpl
import com.financeapp.test.MapPreferencesStore
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import com.financeapp.ui.UI_WAIT_MS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Headless first-launch onboarding flow (TODO 7.3). */
class OnboardingScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val database = createTestDatabase()
    private val accounts = AccountRepositoryImpl(database, Dispatchers.Unconfined)
    private val store = MapPreferencesStore()
    private val prefs = PreferencesRepositoryImpl(store)
    private lateinit var vm: OnboardingViewModel
    private val imports = mutableListOf<Long>()

    @Before fun setUp() {
        Dispatchers.setTestMain(Dispatchers.Unconfined)
        vm = OnboardingViewModel(accounts, prefs)
    }

    @After fun tearDown() {
        vm.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun show() = compose.setContent {
        MaterialTheme { OnboardingScreen(viewModel = vm, onImportFile = { imports += it }) }
    }

    private fun waitForText(text: String) =
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun `adding a first account with an opening balance then choosing import opens import for it`() {
        show()
        waitForText("Add your first account")
        compose.onNodeWithText("Add your first account").performClick()

        compose.onNode(hasSetTextAction() and hasText("Account Name")).performTextInput("Everyday")
        compose.onNode(hasSetTextAction() and hasText("opening balance", substring = true, ignoreCase = true))
            .performTextInput("1234.56")
        compose.onNode(hasClickAction() and hasText("Add")).performClick()

        waitForText("Import a file")
        compose.onNodeWithText("Everyday", substring = true).assertExists()
        compose.onNodeWithText("Import a file").performClick()

        val saved = runBlocking { accounts.getAllAccounts().first() }.single()
        assertEquals(listOf(saved.id), imports)
        assertEquals(123_456L, runBlocking { accounts.getAccountBalance(saved.id) })
        assertEquals(OnboardingStep.HIDDEN, vm.uiState.value.step)
    }

    @Test
    fun `skip for now leaves onboarding and does not create an account`() {
        show()
        waitForText("Skip for now")
        compose.onNodeWithText("Skip for now").performClick()

        compose.waitUntil(UI_WAIT_MS) { runBlocking { prefs.isOnboardingDone() } }
        assertEquals(OnboardingStep.HIDDEN, vm.uiState.value.step)
        assertTrue(runBlocking { accounts.getAllAccounts().first() }.isEmpty())
        assertTrue(imports.isEmpty())
    }

    @Test
    fun `not now after adding the account finishes without importing`() {
        show()
        waitForText("Add your first account")
        compose.onNodeWithText("Add your first account").performClick()
        compose.onNode(hasSetTextAction() and hasText("Account Name")).performTextInput("Wallet")
        compose.onNode(hasClickAction() and hasText("Add")).performClick()

        waitForText("Not now")
        compose.onNodeWithText("Not now").performClick()

        compose.waitUntil(UI_WAIT_MS) { runBlocking { prefs.isOnboardingDone() } }
        assertTrue(imports.isEmpty())
        assertEquals(OnboardingStep.HIDDEN, vm.uiState.value.step)
    }
}
