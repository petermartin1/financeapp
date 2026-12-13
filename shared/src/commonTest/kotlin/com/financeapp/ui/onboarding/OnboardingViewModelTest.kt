package com.financeapp.ui.onboarding

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.PreferencesRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.test.MapPreferencesStore
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** First-launch onboarding (TODO 7.3), over a real account repository and in-memory preferences. */
class OnboardingViewModelTest {

    private val database = createTestDatabase()
    private val accounts = AccountRepositoryImpl(database, Dispatchers.Unconfined)
    private val store = MapPreferencesStore()
    private val prefs = PreferencesRepositoryImpl(store)
    private var vm: OnboardingViewModel? = null

    @BeforeTest fun setUp() { Dispatchers.setTestMain(Dispatchers.Unconfined) }

    @AfterTest fun tearDown() {
        vm?.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun start() = OnboardingViewModel(accounts, prefs).also { vm = it }

    private suspend fun OnboardingViewModel.awaitStep(step: OnboardingStep) =
        withTimeout(10_000) { uiState.first { it.step == step } }

    private suspend fun eventually(what: String, check: suspend () -> Boolean) {
        withTimeout(10_000) { while (!check()) delay(10) }
        assertTrue(check(), what)
    }

    @Test
    fun `a first launch with no accounts shows the welcome step`() = runBlocking<Unit> {
        start().awaitStep(OnboardingStep.WELCOME)
    }

    @Test
    fun `an existing user with accounts never sees onboarding`() = runBlocking<Unit> {
        accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val vm = start()
        eventually("existing users are marked onboarded") { prefs.isOnboardingDone() }
        assertEquals(OnboardingStep.HIDDEN, vm.uiState.value.step)
    }

    @Test
    fun `once finished it is not shown again even with no accounts`() = runBlocking<Unit> {
        prefs.markOnboardingDone()
        val vm = start()
        delay(200)
        assertEquals(OnboardingStep.HIDDEN, vm.uiState.value.step)
    }

    @Test
    fun `skipping hides onboarding and remembers it`() = runBlocking<Unit> {
        val vm = start()
        vm.awaitStep(OnboardingStep.WELCOME)
        vm.skip()
        assertEquals(OnboardingStep.HIDDEN, vm.uiState.value.step)
        eventually("skip is remembered") { prefs.isOnboardingDone() }
        assertEquals(OnboardingStep.HIDDEN, start().also { delay(200) }.uiState.value.step)
    }

    @Test
    fun `adding the first account saves its opening balance and offers an import`() = runBlocking<Unit> {
        val vm = start()
        vm.awaitStep(OnboardingStep.WELCOME)
        vm.addFirstAccount("Everyday", AccountType.CHECKING, "Chase", null, 123_456)

        val state = vm.awaitStep(OnboardingStep.IMPORT)
        val id = assertNotNull(state.accountId)
        assertEquals("Everyday", state.accountName)
        assertEquals("Everyday", accounts.getAccountById(id)?.name)
        assertEquals(123_456L, accounts.getAccountBalance(id))
    }

    @Test
    fun `finishing after the account step hides onboarding for good`() = runBlocking<Unit> {
        val vm = start()
        vm.awaitStep(OnboardingStep.WELCOME)
        vm.addFirstAccount("Everyday", AccountType.SAVINGS, null, null, 0)
        vm.awaitStep(OnboardingStep.IMPORT)
        vm.finish()
        assertEquals(OnboardingStep.HIDDEN, vm.uiState.value.step)
        eventually("finish is remembered") { prefs.isOnboardingDone() }
    }
}
