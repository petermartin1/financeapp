package com.financeapp.ui.payees

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.*
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import com.financeapp.domain.matching.PayeeMatcher
import com.financeapp.domain.model.MatchType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.PayeeAlias
import com.financeapp.domain.model.SplitItem
import kotlin.time.Clock

/** The payee detail panel: which transactions are listed for the selected payee. */
@OptIn(ExperimentalCoroutinesApi::class)
class PayeeTransactionsViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var tags: TagRepositoryImpl
    private lateinit var matching: PayeeMatchingRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var vm: PayeeManagementViewModel
    private var accountId = 0L

    /** Waits (event-driven, no sleeps) for the flow to emit a value matching [predicate]. */
    private suspend fun <T> Flow<T>.await(predicate: (T) -> Boolean): T = withTimeout(5.seconds) { first(predicate) }

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        payees = PayeeRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        accounts = AccountRepositoryImpl(database, dispatcher)
        tags = TagRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
        matching = PayeeMatchingRepositoryImpl(database, PayeeMatcher(), dispatcher)
        accountId = runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount()) }
        vm = PayeeManagementViewModel(payees, categories, transactions, tags, matching)
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private suspend fun txn(payeeId: Long?, amount: Long, transferId: Long? = null, type: String? = null) =
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = accountId, payeeId = payeeId, amount = amount, transferId = transferId, transactionType = type
            )
        )

    private suspend fun shownAmounts(predicate: (List<Long>) -> Boolean): List<Long> =
        vm.transactionsUiState.await { s -> predicate(s.transactions.map { it.transaction.amount }) }
            .transactions.map { it.transaction.amount }.sorted()

    @Test
    fun `nothing is listed until a payee is selected`() = runBlocking<Unit> {
        val p = payees.insertPayee(Payee(name = "Grocer"))
        txn(p, -1_000)

        assertTrue(vm.transactionsUiState.value.transactions.isEmpty())
    }

    @Test
    fun `selecting a payee lists only that payee's transactions`() = runBlocking<Unit> {
        val grocer = payees.insertPayee(Payee(name = "Grocer"))
        val other = payees.insertPayee(Payee(name = "Other"))
        txn(grocer, -1_000)
        txn(grocer, -2_500)
        txn(other, -9_999)
        txn(null, -7_777)

        vm.selectPayee(grocer)

        assertEquals(listOf(-2_500L, -1_000L), shownAmounts { it.size == 2 })
    }

    @Test
    fun `transfers are excluded whether linked or only typed as transfer`() = runBlocking<Unit> {
        val p = payees.insertPayee(Payee(name = "Bank"))
        val normal = txn(p, -1_000)
        txn(p, -2_000, transferId = normal)
        txn(p, -3_000, type = "TRANSFER")

        vm.selectPayee(p)

        assertEquals(listOf(-1_000L), shownAmounts { it.isNotEmpty() })
    }

    @Test
    fun `split transactions are excluded`() = runBlocking<Unit> {
        val p = payees.insertPayee(Payee(name = "Costco"))
        val split = txn(p, -10_000)
        tags.setSplitsForTransaction(
            split,
            listOf(
                SplitItem(transactionId = split, categoryId = null, amount = -6_000, memo = null),
                SplitItem(transactionId = split, categoryId = null, amount = -4_000, memo = null)
            )
        )
        txn(p, -500)

        vm.selectPayee(p)

        assertEquals(listOf(-500L), shownAmounts { it.isNotEmpty() })
    }

    @Test
    fun `transactions under an alias payee are included with the canonical payee`() = runBlocking<Unit> {
        val amazon = payees.insertPayee(Payee(name = "Amazon"))
        val raw = payees.insertPayee(Payee(name = "AMZN Mktp"))
        matching.batchInsertAliases(
            listOf(PayeeAlias(aliasName = "amzn mktp", canonicalPayeeId = amazon, matchType = MatchType.MANUAL, confidence = null, createdAt = Clock.System.now()))
        )
        txn(amazon, -1_000)
        txn(raw, -2_000)

        vm.selectPayee(amazon)

        assertEquals(listOf(-2_000L, -1_000L), shownAmounts { it.size == 2 })
    }

    @Test
    fun `deselecting clears the list`() = runBlocking<Unit> {
        val p = payees.insertPayee(Payee(name = "Grocer"))
        txn(p, -1_000)
        vm.selectPayee(p)
        shownAmounts { it.isNotEmpty() }

        vm.selectPayee(null)

        assertTrue(shownAmounts { it.isEmpty() }.isEmpty())
    }

    @Test
    fun `a new transaction for the selected payee appears in the list`() = runBlocking<Unit> {
        val p = payees.insertPayee(Payee(name = "Grocer"))
        txn(p, -1_000)
        vm.selectPayee(p)
        shownAmounts { it.size == 1 }

        txn(p, -4_200)

        assertEquals(listOf(-4_200L, -1_000L), shownAmounts { it.size == 2 })
    }

    @Test
    fun `getCategoryName says Unknown for a category id that no longer exists`() = runBlocking<Unit> {
        val food = categories.insertCategory(TestDataFactory.createTestCategory(name = "Food"))
        vm.uiState.await { it.categories.isNotEmpty() }

        assertEquals("Food", vm.getCategoryName(food))
        assertEquals("Unknown", vm.getCategoryName(food + 100))
        assertEquals("None", vm.getCategoryName(null))
    }

    @Test
    fun `updatePayee writes the whole payee`() = runBlocking<Unit> {
        val food = categories.insertCategory(TestDataFactory.createTestCategory(name = "Food"))
        val p = payees.insertPayee(Payee(name = "Grocer"))

        vm.updatePayee(Payee(id = p, name = "Grocery Co", defaultCategoryId = food))

        val saved = payees.getAllPayees().await { list -> list.any { it.name == "Grocery Co" } }.single()
        assertEquals(food, saved.defaultCategoryId)
    }
}
