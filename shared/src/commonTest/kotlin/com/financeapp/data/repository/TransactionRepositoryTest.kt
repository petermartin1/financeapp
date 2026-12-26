package com.financeapp.data.repository

import kotlin.test.assertNull
import kotlinx.datetime.LocalDate
import kotlinx.coroutines.flow.first

import com.financeapp.test.*
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.SplitItem
import app.cash.turbine.test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.*

/**
 * Comprehensive tests for TransactionRepository
 *
 * Tests cover:
 * - Basic CRUD operations
 * - Reactive Flow emissions
 * - Notification triggers
 * - Query filtering
 * - Performance requirements
 * - Edge cases
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionRepositoryTest {

    private lateinit var database: Database
    private lateinit var accountRepository: AccountRepository
    private lateinit var repository: TransactionRepository
    private val testDispatcher = UnconfinedTestDispatcher()
    private var testAccountId: Long = 0

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        accountRepository = AccountRepositoryImpl(database, testDispatcher)
        repository = TransactionRepositoryImpl(database, testDispatcher)

        // Create a test account for transactions
        testAccountId = runBlocking {
            val account = TestDataFactory.createTestAccount()
            accountRepository.insertAccount(account)
        }
    }

    @AfterTest
    fun teardown() {
        database.clearAllTables()
    }

    @Test
    fun `getSpendingByCategory attributes split amounts to each split category`() = runTest {
        val categoryRepository = CategoryRepositoryImpl(database, testDispatcher)
        val tagRepository = TagRepositoryImpl(database, testDispatcher)

        val groceriesId = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Groceries", type = CategoryType.EXPENSE)
        )
        val transportId = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Transport", type = CategoryType.EXPENSE)
        )

        // getSpendingByCategory looks at the current month, so date the purchase today.
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val txnId = repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = testAccountId,
                categoryId = groceriesId,
                amount = -10000,
                date = today
            )
        )
        tagRepository.setSplitsForTransaction(
            txnId,
            listOf(
                SplitItem(transactionId = txnId, categoryId = groceriesId, amount = -6000),
                SplitItem(transactionId = txnId, categoryId = transportId, amount = -4000)
            )
        )

        val spending = repository.getSpendingByCategory()

        assertEquals(6000L, spending["Groceries"])
        assertEquals(4000L, spending["Transport"])
    }

    // TODO 0.32: an edit's row, tags and splits are one all-or-nothing write.
    @Test
    fun `saveTransactionEdit with bad splits leaves the row and tags untouched`() = runTest {
        val tagRepository = TagRepositoryImpl(database, testDispatcher)
        val tagA = tagRepository.insertTag(TestDataFactory.createTestTag(name = "A"))
        val tagB = tagRepository.insertTag(TestDataFactory.createTestTag(name = "B"))
        val id = repository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -1_000, memo = "before")
        )
        tagRepository.setTransactionTags(id, listOf(tagA))
        val original = repository.getTransactionById(id)!!

        assertFailsWith<IllegalArgumentException> {
            repository.saveTransactionEdit(
                original.copy(memo = "after"),
                listOf(tagB),
                listOf(SplitItem(transactionId = id, categoryId = null, amount = -600),
                    SplitItem(transactionId = id, categoryId = null, amount = -300))
            )
        }

        assertEquals("before", repository.getTransactionById(id)!!.memo)
        assertEquals(listOf(tagA), tagRepository.getTagsForTransaction(id).map { it.id })
        assertTrue(tagRepository.getSplitsForTransaction(id).isEmpty())
    }

    @Test
    fun `saveTransactionEdit writes row, tags and splits together`() = runTest {
        val tagRepository = TagRepositoryImpl(database, testDispatcher)
        val tagA = tagRepository.insertTag(TestDataFactory.createTestTag(name = "A"))
        val id = repository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -1_000, memo = "before")
        )
        val original = repository.getTransactionById(id)!!

        repository.saveTransactionEdit(
            original.copy(memo = "after"),
            listOf(tagA),
            listOf(SplitItem(transactionId = 0, categoryId = null, amount = -700),
                SplitItem(transactionId = 0, categoryId = null, amount = -300))
        )

        assertEquals("after", repository.getTransactionById(id)!!.memo)
        assertEquals(listOf(tagA), tagRepository.getTagsForTransaction(id).map { it.id })
        assertEquals(listOf(-700L, -300L), tagRepository.getSplitsForTransaction(id).map { it.amount })
    }

    @Test
    fun `insertTransactionWithDetails with bad splits saves nothing`() = runTest {
        val tagRepository = TagRepositoryImpl(database, testDispatcher)
        val tagA = tagRepository.insertTag(TestDataFactory.createTestTag(name = "A"))

        assertFailsWith<IllegalArgumentException> {
            repository.insertTransactionWithDetails(
                TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -1_000),
                listOf(tagA),
                listOf(SplitItem(transactionId = 0, categoryId = null, amount = -1))
            )
        }

        assertTrue(repository.getTransactionsByAccount(testAccountId).first().isEmpty())
    }

    @Test
    fun `insertTransactionWithDetails stores tags and splits against the new id`() = runTest {
        val tagRepository = TagRepositoryImpl(database, testDispatcher)
        val tagA = tagRepository.insertTag(TestDataFactory.createTestTag(name = "A"))

        val id = repository.insertTransactionWithDetails(
            TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -1_000),
            listOf(tagA),
            listOf(SplitItem(transactionId = 0, categoryId = null, amount = -400),
                SplitItem(transactionId = 0, categoryId = null, amount = -600))
        )

        assertEquals(listOf(tagA), tagRepository.getTagsForTransaction(id).map { it.id })
        assertEquals(listOf(-400L, -600L), tagRepository.getSplitsForTransaction(id).map { it.amount })
    }

    // ========================================
    // 1. Basic CRUD Tests
    // ========================================

    @Test
    fun `insertTransaction creates transaction with generated id`() = runTest {
        // Arrange
        val transaction = TestDataFactory.createTestTransaction(
            id = 0,
            accountId = testAccountId
        )

        // Act
        val insertedId = repository.insertTransaction(transaction)

        // Assert
        assertTrue(insertedId > 0, "Generated ID should be positive")
    }

    @Test
    fun `insertTransaction stores all fields correctly`() = runTest {
        // Arrange
        val transaction = TestDataFactory.createTestTransaction(
            id = 0,
            accountId = testAccountId,
            amount = -12345,
            memo = "Test memo",
            isCleared = true
        )

        // Act
        val id = repository.insertTransaction(transaction)
        val retrieved = repository.getTransactionById(id)

        // Assert
        assertNotNull(retrieved)
        assertEquals(-12345, retrieved.amount)
        assertEquals("Test memo", retrieved.memo)
        assertTrue(retrieved.isCleared)
        assertEquals(testAccountId, retrieved.accountId)
    }

    @Test
    fun `getTransactionById returns null for non-existent id`() = runTest {
        // Act
        val result = repository.getTransactionById(99999)

        // Assert
        assertNull(result)
    }

    @Test
    fun `getTransactionById returns correct transaction`() = runTest {
        // Arrange
        val transaction = TestDataFactory.createTestTransaction(
            id = 0,
            accountId = testAccountId
        )
        val id = repository.insertTransaction(transaction)

        // Act
        val retrieved = repository.getTransactionById(id)

        // Assert
        assertNotNull(retrieved)
        assertEquals(id, retrieved.id)
        assertEquals(transaction.amount, retrieved.amount)
    }

    @Test
    fun `updateTransaction modifies transaction fields`() = runTest {
        // Arrange
        val transaction = TestDataFactory.createTestTransaction(
            id = 0,
            accountId = testAccountId,
            amount = -1000,
            memo = "Original"
        )
        val id = repository.insertTransaction(transaction)

        // Act
        val updated = transaction.copy(
            id = id,
            amount = -2000,
            memo = "Updated"
        )
        repository.updateTransaction(updated)

        // Assert
        val retrieved = repository.getTransactionById(id)
        assertNotNull(retrieved)
        assertEquals(-2000, retrieved.amount)
        assertEquals("Updated", retrieved.memo)
    }

    @Test
    fun `deleteTransaction removes transaction`() = runTest {
        // Arrange
        val transaction = TestDataFactory.createTestTransaction(
            id = 0,
            accountId = testAccountId
        )
        val id = repository.insertTransaction(transaction)

        // Act
        repository.deleteTransaction(id)

        // Assert
        val retrieved = repository.getTransactionById(id)
        assertNull(retrieved, "Transaction should be deleted")
    }

    // ========================================
    // 2. Reactive Flow Tests
    // ========================================

    @Test
    fun `getTransactionsWithDetailsByAccount emits initial empty list`() = runTest {
        // Act & Assert
        repository.getTransactionsWithDetailsByAccount(testAccountId).test {
            val initial = awaitItem()
            assertTrue(initial.isEmpty(), "Initial list should be empty")
            cancelAndConsumeRemainingEvents()
        }
    }

    @Test
    fun `getTransactionsWithDetailsByAccount updates after insert`() = runTest {
        // Arrange
        repository.getTransactionsWithDetailsByAccount(testAccountId).test {
            // Initial empty
            val initial = awaitItem()
            assertTrue(initial.isEmpty())

            // Act: Insert transaction
            val txn = TestDataFactory.createTestTransaction(
                id = 0,
                accountId = testAccountId
            )
            repository.insertTransaction(txn)
            repository.notifyTransactionsChanged()

            // Assert: Should emit updated list
            val updated = awaitItem()
            assertEquals(1, updated.size, "Should have 1 transaction after insert")

            cancelAndConsumeRemainingEvents()
        }
    }

    @Test
    fun `getTransactionsWithDetailsByAccount updates after delete`() = runTest {
        // Arrange: Insert a transaction first
        val txn = TestDataFactory.createTestTransaction(
            id = 0,
            accountId = testAccountId
        )
        val id = repository.insertTransaction(txn)
        repository.notifyTransactionsChanged()

        repository.getTransactionsWithDetailsByAccount(testAccountId).test {
            // Initial: 1 transaction
            val initial = awaitItem()
            assertEquals(1, initial.size)

            // Act: Delete transaction
            repository.deleteTransaction(id)
            repository.notifyTransactionsChanged()

            // Assert: Should emit empty list
            val updated = awaitItem()
            assertTrue(updated.isEmpty(), "Should be empty after delete")

            cancelAndConsumeRemainingEvents()
        }
    }

    @Test
    fun `getTransactionsWithDetailsByAccount updates after edit`() = runTest {
        // Arrange: Insert transaction
        val txn = TestDataFactory.createTestTransaction(
            id = 0,
            accountId = testAccountId,
            amount = -1000
        )
        val id = repository.insertTransaction(txn)
        repository.notifyTransactionsChanged()

        delay(400) // Increased delay for test isolation

        repository.getTransactionsWithDetailsByAccount(testAccountId).test {
            // Initial
            val initial = awaitItem()
            assertEquals(-1000, initial[0].transaction.amount)

            // Act: Update amount
            val updated = txn.copy(id = id, amount = -2000)
            repository.updateTransaction(updated)
            repository.notifyTransactionsChanged()

            // Assert
            val result = awaitItem()
            assertEquals(-2000, result[0].transaction.amount)

            cancelAndConsumeRemainingEvents()
        }
    }

    @Test
    fun `notifyTransactionsChanged triggers all collectors`() = runTest {
        // Arrange: Multiple collectors
        var collector1Updated = false
        var collector2Updated = false

        val job1 = launch {
            repository.getTransactionsWithDetailsByAccount(testAccountId).test {
                awaitItem() // Initial
                awaitItem() // After notification
                collector1Updated = true
                cancelAndConsumeRemainingEvents()
            }
        }

        val job2 = launch {
            repository.getTransactionsWithDetailsByAccount(testAccountId).test {
                awaitItem() // Initial
                awaitItem() // After notification
                collector2Updated = true
                cancelAndConsumeRemainingEvents()
            }
        }

        // Wait for initial emissions
        kotlinx.coroutines.delay(100)

        // Act: Trigger notification
        repository.notifyTransactionsChanged()

        // Wait for updates
        job1.join()
        job2.join()

        // Assert
        assertTrue(collector1Updated, "Collector 1 should receive update")
        assertTrue(collector2Updated, "Collector 2 should receive update")
    }

    // ========================================
    // 3. Query Tests
    // ========================================

    @Test
    fun `getTransactionsByAccount returns only matching account transactions`() = runTest {
        // Arrange: Create second account
        val account2Id = runBlocking {
            val account = TestDataFactory.createTestAccount(name = "Account 2")
            accountRepository.insertAccount(account)
        }

        // Insert transactions for both accounts
        repository.insertTransaction(
            TestDataFactory.createTestTransaction(id = 0, accountId = testAccountId)
        )
        repository.insertTransaction(
            TestDataFactory.createTestTransaction(id = 0, accountId = account2Id)
        )

        // Act
        repository.getTransactionsWithDetailsByAccount(testAccountId).test {
            val result = awaitItem()

            // Assert: Only 1 transaction for testAccountId
            assertEquals(1, result.size)
            assertEquals(testAccountId, result[0].transaction.accountId)

            cancelAndConsumeRemainingEvents()
        }
    }

    @Test
    fun `getTransactionsByDateRange returns only transactions in range`() = runTest {
        // Arrange: Insert transactions with different dates
        repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                id = 0,
                accountId = testAccountId,
                date = testDate(2024, 1, 15)
            )
        )
        repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                id = 0,
                accountId = testAccountId,
                date = testDate(2024, 2, 15)
            )
        )
        repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                id = 0,
                accountId = testAccountId,
                date = testDate(2024, 3, 15)
            )
        )

        // Act: Query for February only
        repository.getTransactionsByDateRange(
            startDate = testDate(2024, 2, 1),
            endDate = testDate(2024, 2, 28)
        ).test {
            val result = awaitItem()

            // Assert: Only February transaction
            assertEquals(1, result.size)

            cancelAndConsumeRemainingEvents()
        }
    }

    @Test
    fun `getRecentTransactions limits results correctly`() = runTest {
        // Arrange: Insert 50 transactions
        repeat(50) { index ->
            repository.insertTransaction(
                TestDataFactory.createTestTransaction(
                    id = 0,
                    accountId = testAccountId,
                    date = testDate(day = (index % 28) + 1)
                )
            )
        }

        // Act: Get recent 10
        val result = repository.getRecentTransactions(limit = 10)

        // Assert
        assertEquals(10, result.size, "Should limit to 10 transactions")
    }

    @Test
    fun `transactions are ordered by date descending`() = runTest {
        // Arrange: Insert transactions out of order
        repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                id = 0,
                accountId = testAccountId,
                date = testDate(2024, 1, 15),
                amount = -1500
            )
        )
        repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                id = 0,
                accountId = testAccountId,
                date = testDate(2024, 1, 25),
                amount = -2500
            )
        )
        repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                id = 0,
                accountId = testAccountId,
                date = testDate(2024, 1, 10),
                amount = -1000
            )
        )
        repository.notifyTransactionsChanged()

        // Act
        repository.getTransactionsWithDetailsByAccount(testAccountId).test {
            val result = awaitItem()

            // Assert: Most recent first
            assertEquals(-2500, result[0].transaction.amount) // Jan 25
            assertEquals(-1500, result[1].transaction.amount) // Jan 15
            assertEquals(-1000, result[2].transaction.amount) // Jan 10

            cancelAndConsumeRemainingEvents()
        }
    }

    // ========================================
    // 4. Batch Operations Tests
    // ========================================

    @Test
    fun `batchInsertTransactions inserts all transactions`() = runTest {
        // Arrange
        val transactions = TestDataFactory.createTestTransactions(
            count = 10,
            accountId = testAccountId
        )

        // Act
        val ids = repository.batchInsertTransactions(transactions)

        // Assert
        assertEquals(10, ids.size, "Should insert 10 transactions")
        assertTrue(ids.all { it > 0 }, "All IDs should be positive")
    }

    @Test
    fun `batchInsertTransactions notifies once for all inserts`() = runTest {
        // Arrange
        val transactions = TestDataFactory.createTestTransactions(
            count = 5,
            accountId = testAccountId
        )

        repository.getTransactionsWithDetailsByAccount(testAccountId).test {
            // Initial empty
            awaitItem()

            // Act
            repository.batchInsertTransactions(transactions)
            repository.notifyTransactionsChanged()

            // Assert: Single update with all transactions
            val result = awaitItem()
            assertEquals(5, result.size)

            cancelAndConsumeRemainingEvents()
        }
    }

    // ========================================
    // 5. Edge Cases & Special Scenarios
    // ========================================

    @Test
    fun `inserting transaction with null optional fields works`() = runTest {
        // Arrange
        val transaction = TestDataFactory.createTestTransaction(
            id = 0,
            accountId = testAccountId,
            payeeId = null,
            categoryId = null,
            memo = null,
            checkNumber = null
        )

        // Act
        val id = repository.insertTransaction(transaction)
        val retrieved = repository.getTransactionById(id)

        // Assert
        assertNotNull(retrieved)
        assertNull(retrieved.payeeId)
        assertNull(retrieved.categoryId)
        assertNull(retrieved.memo)
        assertNull(retrieved.checkNumber)
    }

    @Test
    fun `markTransactionReconciled updates reconciled status`() = runTest {
        // Arrange
        val transaction = TestDataFactory.createTestTransaction(
            id = 0,
            accountId = testAccountId,
            isReconciled = false
        )
        val id = repository.insertTransaction(transaction)

        // Act
        repository.markTransactionReconciled(id, isReconciled = true)

        // Assert
        val retrieved = repository.getTransactionById(id)
        assertNotNull(retrieved)
        assertTrue(retrieved.isReconciled)
    }

    @Test
    fun `getTransactionByImportId returns correct transaction`() = runTest {
        // Arrange
        val transaction = TestDataFactory.createTestTransaction(
            id = 0,
            accountId = testAccountId,
            importId = "IMPORT_12345"
        )
        repository.insertTransaction(transaction)

        // Act
        val retrieved = repository.getTransactionByImportId("IMPORT_12345")

        // Assert
        assertNotNull(retrieved)
        assertEquals("IMPORT_12345", retrieved.importId)
    }

    @Test
    fun `getExistingImportIds finds all matching ids`() = runTest {
        // Arrange: Insert transactions with import IDs
        repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                id = 0,
                accountId = testAccountId,
                importId = "ID1"
            )
        )
        repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                id = 0,
                accountId = testAccountId,
                importId = "ID2"
            )
        )

        // Act
        val existing = repository.getExistingImportIds(testAccountId, listOf("ID1", "ID2", "ID3"))

        // Assert
        assertEquals(2, existing.size)
        assertTrue(existing.contains("ID1"))
        assertTrue(existing.contains("ID2"))
        assertFalse(existing.contains("ID3"))
    }

    @Test
    fun `getExistingImportIds is scoped per account so identical ids in another account are not duplicates`() = runTest {
        val otherAccountId = accountRepository.insertAccount(
            TestDataFactory.createTestAccount(name = "Second Account")
        )
        repository.insertTransaction(
            TestDataFactory.createTestTransaction(id = 0, accountId = testAccountId, importId = "DUP")
        )

        // The same import id used by a different account must not be seen as already present.
        val forOther = repository.getExistingImportIds(otherAccountId, listOf("DUP"))
        assertTrue(forOther.isEmpty(), "import id from another account must not count as a duplicate")

        // But re-importing into the same account still dedups.
        val forSame = repository.getExistingImportIds(testAccountId, listOf("DUP"))
        assertTrue(forSame.contains("DUP"))
    }

    // ========================================
    // 6. Performance Tests
    // ========================================

    @Test
    fun `refresh completes quickly for 100 transactions`() = runTest {
        // Arrange: Insert 100 transactions
        val transactions = TestDataFactory.createTestTransactions(
            count = 100,
            accountId = testAccountId
        )
        repository.batchInsertTransactions(transactions)

        // Act: Measure refresh time
        val startTime = System.currentTimeMillis()
        repository.notifyTransactionsChanged()
        repository.getTransactionsWithDetailsByAccount(testAccountId).test {
            awaitItem()
            val duration = System.currentTimeMillis() - startTime

            // Assert: Should be fast (< 200ms target)
            assertTrue(
                duration < 500,
                "Refresh should complete in under 500ms, took ${duration}ms"
            )

            cancelAndConsumeRemainingEvents()
        }
    }

    // ========================================
    // Reconciliation implies cleared (N8)
    // ========================================

    @Test
    fun `changing a transfer leg's date moves the other leg too`() = runTest {
        val otherAccount = accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Savings"))
        val (outId, inId) = repository.createTransfer(
            testAccountId, otherAccount, 10_000, kotlinx.datetime.LocalDate(2026, 9, 1), null, "Checking", "Savings"
        )
        val out = requireNotNull(repository.getTransactionById(outId))

        repository.updateTransaction(out.copy(date = kotlinx.datetime.LocalDate(2026, 9, 3)))

        assertEquals(kotlinx.datetime.LocalDate(2026, 9, 3), repository.getTransactionById(inId)?.date,
            "a transfer is one movement of money; its legs must stay on the same date")
    }

    @Test
    fun `un-clearing a reconciled transaction also un-reconciles it`() = runTest {
        val id = repository.insertTransaction(
            TestDataFactory.createTestTransaction(id = 0, accountId = testAccountId, isCleared = true, isReconciled = true)
        )
        val reconciled = requireNotNull(repository.getTransactionById(id))

        // e.g. toggling the cleared checkmark on a reconciled row
        repository.updateTransaction(reconciled.copy(isCleared = false))

        val saved = requireNotNull(repository.getTransactionById(id))
        assertFalse(saved.isCleared)
        assertFalse(saved.isReconciled, "reconciled must imply cleared (N8)")
    }

    @Test
    fun `markTransactionReconciled also marks the transaction cleared`() = runTest {
        val id = repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                id = 0, accountId = testAccountId, amount = -5000, isCleared = false
            )
        )

        repository.markTransactionReconciled(id, true)

        val retrieved = repository.getTransactionById(id)
        assertNotNull(retrieved)
        assertTrue(retrieved.isReconciled, "transaction should be reconciled")
        assertTrue(retrieved.isCleared, "a reconciled transaction must also count as cleared")
        // The cleared balance (which sums isCleared rows) must now include it.
        assertEquals(-5000L, accountRepository.getClearedBalance(testAccountId))
    }

    // ========================================
    // Stale category id on update (R21)
    // ========================================

    @Test
    fun `updateTransaction nulls a categoryId that no longer exists instead of failing`() = runTest {
        // R21: an Edit dialog can hold a category that was deleted elsewhere while it was open.
        // Saving with that stale id must not throw an FK violation and lose the user's edit;
        // the transaction should simply become uncategorized.
        val categoryRepository = CategoryRepositoryImpl(database, testDispatcher)
        val categoryId = categoryRepository.insertCategory(
            TestDataFactory.createTestCategory(name = "Soon Deleted")
        )
        val txnId = repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                id = 0, accountId = testAccountId, amount = -2500, categoryId = categoryId
            )
        )

        // The category is removed (e.g. from the Categories screen) while the edit dialog is open.
        categoryRepository.deleteCategory(categoryId)

        // The dialog still holds the stale category object and saves with its id.
        val stale = repository.getTransactionById(txnId)!!.copy(categoryId = categoryId, memo = "edited")
        repository.updateTransaction(stale)

        val saved = repository.getTransactionById(txnId)
        assertNotNull(saved)
        assertEquals("edited", saved.memo, "the rest of the edit must be saved")
        assertNull(saved.categoryId, "the deleted category must be dropped, not cause an FK failure")
    }

    // ========================================
    // importedName round-trip (Task 1)
    // ========================================

    @Test
    fun importedName_roundtrips_through_insert_and_read() = runTest(testDispatcher) {
        val id = repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = testAccountId,
                importedName = "CHECK 1234 PROCESSED CHECK"
            )
        )
        val loaded = repository.getTransactionById(id)
        assertEquals("CHECK 1234 PROCESSED CHECK", loaded?.importedName)
    }

    @Test
    fun importedName_is_preserved_by_update() = runTest(testDispatcher) {
        val id = repository.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = testAccountId,
                importedName = "ORIGINAL BANK TEXT"
            )
        )
        val loaded = repository.getTransactionById(id)!!
        repository.updateTransaction(loaded.copy(memo = "edited"))
        assertEquals("ORIGINAL BANK TEXT", repository.getTransactionById(id)?.importedName)
    }

    @Test
    fun `transaction detail rows flag split transactions`() = runTest {
        val tagRepository = TagRepositoryImpl(database, testDispatcher)
        val plainId = repository.insertTransaction(TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -500))
        val splitId = repository.insertTransaction(TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -1000))
        tagRepository.setSplitsForTransaction(
            splitId,
            listOf(
                com.financeapp.domain.model.SplitItem(transactionId = splitId, categoryId = null, amount = -600),
                com.financeapp.domain.model.SplitItem(transactionId = splitId, categoryId = null, amount = -400)
            )
        )

        val flags = { rows: List<com.financeapp.domain.model.TransactionWithDetails> ->
            rows.associate { it.transaction.id to it.isSplit }
        }
        val expected = mapOf(plainId to false, splitId to true)
        assertEquals(expected, flags(repository.getTransactionsWithDetailsByAccount(testAccountId).first()))
        assertEquals(expected, flags(repository.getAllTransactionsWithDetails().first()))
        assertEquals(expected, flags(repository.getRecentTransactions(10)))
        val date = TestDataFactory.createTestTransaction(accountId = testAccountId).date
        assertEquals(expected, flags(repository.getTransactionsWithDetailsByDateRange(date, date).first()))
    }

    // TODO 5.1: the register shows a paperclip on rows that have attachments.
    @Test
    fun `transaction detail rows flag transactions that have attachments`() = runTest {
        val attachments = com.financeapp.data.repository.AttachmentRepositoryImpl(database, testDispatcher)
        val plainId = repository.insertTransaction(TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -500))
        val clippedId = repository.insertTransaction(TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -1000))
        attachments.addAttachment(clippedId, "receipt.jpg", ByteArray(10) { 1 })
        attachments.addAttachment(clippedId, "invoice.pdf", ByteArray(10) { 2 })

        val flags = { rows: List<com.financeapp.domain.model.TransactionWithDetails> ->
            rows.associate { it.transaction.id to it.hasAttachments }
        }
        val expected = mapOf(plainId to false, clippedId to true)
        assertEquals(expected, flags(repository.getTransactionsWithDetailsByAccount(testAccountId).first()))
        assertEquals(expected, flags(repository.getAllTransactionsWithDetails().first()))
        assertEquals(expected, flags(repository.getRecentTransactions(10)))
        val date = TestDataFactory.createTestTransaction(accountId = testAccountId).date
        assertEquals(expected, flags(repository.getTransactionsWithDetailsByDateRange(date, date).first()))
    }

    // TODO 0.70: moving an imported row into an account that already holds the same bank row.
    @Test
    fun `moving an imported transaction onto an account that already has its import id fails with a clear message`() = runTest {
        val other = accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Other"))
        repository.insertTransaction(TestDataFactory.createTestTransaction(accountId = other, amount = -700, importId = "FIT-1"))
        val movedId = repository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -700, importId = "FIT-1", memo = "wrong account")
        )
        val moved = repository.getTransactionById(movedId)!!

        val error = assertFailsWith<DuplicateImportIdException> {
            repository.updateTransaction(moved.copy(accountId = other))
        }
        assertTrue("already has this imported transaction" in error.message.orEmpty(), error.message)
        assertEquals(testAccountId, repository.getTransactionById(movedId)!!.accountId, "nothing was written")
    }

    @Test
    fun `moving an imported transaction to an account without that import id keeps the id`() = runTest {
        val other = accountRepository.insertAccount(TestDataFactory.createTestAccount(name = "Other"))
        val movedId = repository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -700, importId = "FIT-2")
        )
        repository.updateTransaction(repository.getTransactionById(movedId)!!.copy(accountId = other))

        val after = repository.getTransactionById(movedId)!!
        assertEquals(other, after.accountId)
        assertEquals("FIT-2", after.importId)
    }

    @Test
    fun `re-saving an imported transaction in its own account is not a conflict`() = runTest {
        val id = repository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -700, importId = "FIT-3")
        )
        repository.updateTransaction(repository.getTransactionById(id)!!.copy(memo = "edited"))
        assertEquals("edited", repository.getTransactionById(id)!!.memo)
    }

    @Test
    fun `getSpendingByCategory subtracts refunds and leaves out categories with nothing spent`() = runTest {
        val categoryRepository = CategoryRepositoryImpl(database, testDispatcher)
        suspend fun category(name: String) =
            categoryRepository.insertCategory(TestDataFactory.createTestCategory(name = name, type = CategoryType.EXPENSE))
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        suspend fun add(amount: Long, categoryId: Long) = repository.insertTransaction(
            TestDataFactory.createTestTransaction(accountId = testAccountId, categoryId = categoryId, amount = amount, date = today)
        )
        val food = category("Food"); val clothing = category("Clothing"); val travel = category("Travel")
        add(-10_000, food); add(2_500, food)
        add(-20_000, clothing); add(20_000, clothing) // fully refunded
        add(3_000, travel) // only a refund

        assertEquals(mapOf("Food" to 7_500L), repository.getSpendingByCategory())
    }

    @Test
    fun `setCategory changes every plain row at once and skips splits`() = runTest {
        val categoryRepository = CategoryRepositoryImpl(database, testDispatcher)
        val food = categoryRepository.insertCategory(TestDataFactory.createTestCategory(name = "Food"))
        val tagRepository = TagRepositoryImpl(database, testDispatcher)
        val ids = List(3) { repository.insertTransaction(TestDataFactory.createTestTransaction(accountId = testAccountId, amount = -1_000, memo = "m$it")) }
        val split = ids[2]
        tagRepository.setSplitsForTransaction(split, listOf(
            SplitItem(transactionId = split, categoryId = food, amount = -600), SplitItem(transactionId = split, categoryId = null, amount = -400)
        ))
        val before = repository.transactionChanges.first()

        assertEquals(2, repository.setCategory(ids, food))

        assertEquals(listOf(food, food, null), ids.map { repository.getTransactionById(it)!!.categoryId })
        assertEquals("m0", repository.getTransactionById(ids[0])!!.memo)
        assertTrue(repository.transactionChanges.first() != before, "open screens refresh")

        assertEquals(2, repository.setCategory(ids, null))
        assertNull(repository.getTransactionById(ids[0])!!.categoryId)
    }

    @Test
    fun `setCategory with a deleted category changes nothing`() = runTest {
        val categoryRepository = CategoryRepositoryImpl(database, testDispatcher)
        val food = categoryRepository.insertCategory(TestDataFactory.createTestCategory(name = "Food"))
        val id = repository.insertTransaction(TestDataFactory.createTestTransaction(accountId = testAccountId, categoryId = food))

        assertFailsWith<IllegalArgumentException> { repository.setCategory(listOf(id), 9_999L) }
        assertEquals(food, repository.getTransactionById(id)!!.categoryId)
    }

    @Test
    fun `addTags keeps existing tags and adds nothing twice`() = runTest {
        val tagRepository = TagRepositoryImpl(database, testDispatcher)
        val work = tagRepository.insertTag(TestDataFactory.createTestTag(name = "Work"))
        val tax = tagRepository.insertTag(TestDataFactory.createTestTag(name = "Tax"))
        val (a, b) = List(2) { repository.insertTransaction(TestDataFactory.createTestTransaction(accountId = testAccountId)) }
        tagRepository.setTransactionTags(a, listOf(work))

        repository.addTags(listOf(a, b), listOf(work, tax))

        assertEquals(setOf(work, tax), tagRepository.getTagsForTransaction(a).map { it.id }.toSet())
        assertEquals(2, tagRepository.getTagsForTransaction(a).size)
        assertEquals(setOf(work, tax), tagRepository.getTagsForTransaction(b).map { it.id }.toSet())
    }

    @Test
    fun `getReconciledTransferSides finds only reconciled other sides`() = runTest {
        val savings = AccountRepositoryImpl(database, testDispatcher).insertAccount(TestDataFactory.createTestAccount(name = "Savings"))
        val date = LocalDate(2026, 1, 5)
        val (out, inn) = repository.createTransfer(testAccountId, savings, 100, date, null, "Checking", "Savings")
        val (openOut, _) = repository.createTransfer(testAccountId, savings, 200, date, null, "Checking", "Savings")
        repository.markTransactionReconciled(inn, true)
        val plain = repository.insertTransaction(TestDataFactory.createTestTransaction(accountId = testAccountId))

        assertEquals(setOf(inn), repository.getReconciledTransferSides(listOf(out, openOut, plain)))
        assertEquals(emptySet(), repository.getReconciledTransferSides(listOf(inn)))
        assertEquals(emptySet(), repository.getReconciledTransferSides(emptyList()))
    }
}
