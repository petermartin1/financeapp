package com.financeapp.data.repository

import com.financeapp.data.fileimport.CsvColumnRef
import com.financeapp.data.fileimport.CsvHeaders
import com.financeapp.data.fileimport.DateFormat
import com.financeapp.data.fileimport.SavedCsvLayout
import com.financeapp.db.schema.CsvLayouts
import com.financeapp.domain.model.AccountType
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Saved CSV column layouts in the encrypted database (header-based CSV mapping). */
class CsvLayoutRepositoryImplTest {
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var repo: CsvLayoutRepositoryImpl
    private var checking = 0L
    private var visa = 0L

    private val chaseHeaders = listOf("Transaction Date", "Post Date", "Description", "Category", "Type", "Amount", "Memo")
    private val citiHeaders = listOf("Status", "Date", "Description", "Debit", "Credit")

    @BeforeTest
    fun setup() = runTest {
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, Dispatchers.Unconfined)
        repo = CsvLayoutRepositoryImpl(database, Dispatchers.Unconfined)
        checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking", type = AccountType.CHECKING))
        visa = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Visa", type = AccountType.CREDIT_CARD))
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private fun chase(accountId: Long, flip: Boolean = false, lastUsedAt: Long = 1) = SavedCsvLayout(
        accountId = accountId,
        headerSignature = CsvHeaders.signature(chaseHeaders),
        headers = chaseHeaders,
        date = CsvColumnRef("Transaction Date", 0),
        description = CsvColumnRef("Description", 2),
        amount = CsvColumnRef("Amount", 5),
        memo = CsvColumnRef("Memo", 6),
        dateFormat = DateFormat.MM_DD_YYYY,
        flipSigns = flip,
        lastUsedAt = lastUsedAt
    )

    private fun citi(accountId: Long, lastUsedAt: Long = 1) = SavedCsvLayout(
        accountId = accountId,
        headerSignature = CsvHeaders.signature(citiHeaders),
        headers = citiHeaders,
        date = CsvColumnRef("Date", 1),
        description = CsvColumnRef("Description", 2),
        debit = CsvColumnRef("Debit", 3),
        credit = CsvColumnRef("Credit", 4),
        splitDebitCredit = true,
        dateFormat = DateFormat.DD_MM_YYYY,
        flipSigns = false,
        lastUsedAt = lastUsedAt
    )

    @Test
    fun `a saved layout reads back as it was saved`() = runTest {
        val id = repo.saveLayout(citi(visa, lastUsedAt = 42))
        assertEquals(listOf(citi(visa, lastUsedAt = 42).copy(id = id)), repo.getLayouts())
    }

    @Test
    fun `saving the same account and headers again replaces the layout`() = runTest {
        val first = repo.saveLayout(chase(visa, flip = false, lastUsedAt = 1))
        val second = repo.saveLayout(chase(visa, flip = true, lastUsedAt = 2))
        assertEquals(first, second)
        assertEquals(listOf(chase(visa, flip = true, lastUsedAt = 2).copy(id = first)), repo.getLayouts())
    }

    @Test
    fun `the same headers are kept separately per account, most recently used first`() = runTest {
        repo.saveLayout(chase(visa, lastUsedAt = 1))
        repo.saveLayout(chase(checking, lastUsedAt = 5))
        repo.saveLayout(citi(visa, lastUsedAt = 3))
        assertEquals(listOf(checking to 5L, visa to 3L, visa to 1L), repo.getLayouts().map { it.accountId to it.lastUsedAt })
        assertEquals(3, repo.observeLayouts().first().size)
    }

    @Test
    fun `a layout can be deleted`() = runTest {
        val id = repo.saveLayout(chase(visa))
        repo.saveLayout(citi(visa))
        repo.deleteLayout(id)
        assertEquals(listOf(citi(visa).headerSignature), repo.getLayouts().map { it.headerSignature })
    }

    @Test
    fun `deleting an account deletes its saved layouts`() = runTest {
        repo.saveLayout(chase(visa))
        repo.saveLayout(citi(visa))
        repo.saveLayout(chase(checking))

        accounts.deleteAccount(visa)

        assertEquals(1L, transaction(database) { CsvLayouts.selectAll().count() })
        assertEquals(listOf(checking), repo.getLayouts().map { it.accountId })
    }
}
