package com.financeapp.data.backup

import com.financeapp.data.fileimport.OfxParser
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.ExportFormat
import com.financeapp.domain.model.ExportOptions
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExportRepositoryTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
    }

    @AfterTest
    fun teardown() = database.clearAllTables()

    private fun exportOfx(accountId: Long) =
        ExportRepository(database).exportTransactions(ExportOptions(format = ExportFormat.OFX, accountId = accountId)).first

    @Test
    fun `a credit card exports as an OFX credit-card statement, not an invalid bank ACCTTYPE`() = runBlocking {
        val card = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Visa", type = AccountType.CREDIT_CARD))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = card, amount = -2_500))

        val ofx = exportOfx(card)

        assertTrue(ofx.contains("<CREDITCARDMSGSRSV1>") && ofx.contains("<CCACCTFROM>"), ofx)
        assertFalse(ofx.contains("<ACCTTYPE>CREDIT_CARD"), "CREDIT_CARD is not a valid OFX ACCTTYPE")
    }

    @Test
    fun `bank account types map to valid OFX ACCTTYPE values`() = runBlocking {
        val cash = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Wallet", type = AccountType.CASH))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = cash, amount = -500))

        val ofx = exportOfx(cash)

        val acctType = Regex("<ACCTTYPE>([A-Z]+)").find(ofx)?.groupValues?.get(1)
        assertTrue(acctType in setOf("CHECKING", "SAVINGS", "MONEYMRKT", "CREDITLINE"), "got $acctType")
    }

    @Test
    fun `an imported transaction keeps its bank FITID so re-importing the export deduplicates`() = runBlocking {
        val checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking", type = AccountType.CHECKING))
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = checking, amount = -900, importId = "BANK-FIT-77"))

        val parsed = OfxParser().parse(exportOfx(checking)).getOrThrow()

        assertEquals(listOf("BANK-FIT-77"), parsed.transactions.map { it.fitId })
    }
}
