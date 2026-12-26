package com.financeapp.di

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import com.financeapp.domain.repository.TemplateRepository
import com.financeapp.domain.repository.ScheduledTransactionRepository
import com.financeapp.domain.repository.PayeeRepository
import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.domain.repository.GoalRepository
import com.financeapp.domain.model.TransactionTemplate
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.Holding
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

    /** Whether [flow], already being watched, re-emits something matching [until] after [change]. */
    private suspend fun <T> refreshes(flow: Flow<T>, until: (T) -> Boolean, change: suspend () -> Unit): Boolean = coroutineScope {
        val started = CompletableDeferred<Unit>()
        val seen = async(Dispatchers.IO) {
            withTimeoutOrNull(3_000) { flow.onEach { started.complete(Unit) }.first(until); true } ?: false
        }
        started.await()
        change()
        seen.await()
    }

    @Test
    fun `deleting an account refreshes its holdings, schedules, templates and goals`() = runBlocking<Unit> {
        val koin = start()
        val accounts = koin.get<AccountRepository>()
        suspend fun check(what: String, setup: suspend (Long) -> Flow<Boolean>) {
            val id = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Old $what"))
            val gone = setup(id)
            assertTrue(refreshes(gone, { it }) { accounts.deleteAccount(id) }, "$what kept showing the deleted account")
        }
        val investments = koin.get<InvestmentRepository>()
        check("Portfolio") { id ->
            investments.insertHolding(Holding(accountId = id, symbol = "VTI", name = null, shares = 1.0, costBasis = 5_000_000))
            investments.getPortfolio().map { list -> list.none { it.holding.accountId == id } }
        }
        val schedules = koin.get<ScheduledTransactionRepository>()
        check("Schedules") { id ->
            schedules.insertScheduledTransaction(
                TestDataFactory.createTestScheduledTransaction(accountId = id, payeeId = null, categoryId = null)
            )
            schedules.getAllScheduledTransactions().map { list -> list.none { it.scheduled.accountId == id } }
        }
        val templates = koin.get<TemplateRepository>()
        check("Templates") { id ->
            templates.insertTemplate(TransactionTemplate(name = "Rent", accountId = id))
            templates.getAllTemplates().map { list -> list.none { it.template.accountId == id } }
        }
        val goals = koin.get<GoalRepository>()
        check("Goals") { id ->
            goals.createGoal("Trip", 100_000, id, null)
            goals.getGoalsWithProgress().map { list -> list.none { it.goal.accountId == id } }
        }
    }

    @Test
    fun `templates and payees follow payee merges and category deletes`() = runBlocking<Unit> {
        val koin = start()
        val payees = koin.get<PayeeRepository>()
        val categories = koin.get<CategoryRepository>()
        val templates = koin.get<TemplateRepository>()
        val source = payees.insertPayee(Payee(name = "NETFLIX.COM"))
        val target = payees.insertPayee(Payee(name = "Netflix"))
        val category = categories.insertCategory(TestDataFactory.createTestCategory(name = "Old"))
        val payee = payees.insertPayee(Payee(name = "Shop", defaultCategoryId = category))
        templates.insertTemplate(TransactionTemplate(name = "Sub", payeeId = source, categoryId = category))

        assertTrue(refreshes(templates.getAllTemplates(), { it.single().template.payeeId == target }) { payees.mergePayees(source, target) })
        assertTrue(refreshes(
            combine(templates.getAllTemplates(), payees.getAllPayees()) { t, p ->
                t.single().template.categoryId == null && p.first { it.id == payee }.defaultCategoryId == null
            }, { it }
        ) { categories.deleteCategory(category) })
        assertTrue(refreshes(templates.getAllTemplates(), { it.single().template.payeeId == null }) { payees.deletePayee(target) })
    }

    @Test
    fun `renaming a payee or category refreshes the register`() = runBlocking<Unit> {
        val koin = start()
        val payees = koin.get<PayeeRepository>()
        val categories = koin.get<CategoryRepository>()
        val transactions = koin.get<TransactionRepository>()
        val account = koin.get<AccountRepository>().insertAccount(TestDataFactory.createTestAccount())
        val category = categories.insertCategory(TestDataFactory.createTestCategory(name = "Shoping"))
        val payee = payees.insertPayee(Payee(name = "AMZN MKTP"))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = account, payeeId = payee, categoryId = category))
        val register = transactions.getTransactionsWithDetailsByAccount(account)

        assertTrue(refreshes(register, { it.single().payeeName == "Amazon" }) { payees.updatePayee(Payee(payee, "Amazon")) })
        assertTrue(refreshes(register, { it.single().categoryName == "Shopping" }) {
            categories.updateCategory(categories.getCategoryById(category)!!.copy(name = "Shopping"))
        })
    }

    @Test
    fun `payee transaction counts follow transaction changes`() = runBlocking<Unit> {
        val koin = start()
        val payees = koin.get<PayeeRepository>()
        val transactions = koin.get<TransactionRepository>()
        val account = koin.get<AccountRepository>().insertAccount(TestDataFactory.createTestAccount())
        val payee = payees.insertPayee(Payee(name = "Shell"))
        val txn = transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = account, payeeId = payee))

        assertTrue(refreshes(payees.getPayeesWithStats(), { it.single().transactionCount == 0L }) { transactions.deleteTransaction(txn) })
    }
}
