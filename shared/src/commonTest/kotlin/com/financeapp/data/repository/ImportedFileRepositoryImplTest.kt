package com.financeapp.data.repository

import com.financeapp.data.fileimport.FileOutcome
import com.financeapp.data.fileimport.SeenFile
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class ImportedFileRepositoryImplTest {
    private lateinit var repo: ImportedFileRepositoryImpl
    private lateinit var accounts: AccountRepositoryImpl

    @BeforeTest
    fun setup() {
        val db = createTestDatabase()
        repo = ImportedFileRepositoryImpl(db, Dispatchers.Unconfined)
        accounts = AccountRepositoryImpl(db, Dispatchers.Unconfined)
    }

    private suspend fun account(name: String) = accounts.insertAccount(TestDataFactory.createTestAccount(name = name))
    private suspend fun outcome(fingerprint: String) = repo.records()[fingerprint]?.outcome

    @Test
    fun `choosing a folder marks the files already in it, but keeps what is known about a file`() = runTest {
        repo.recordImport("a", "a.csv", null, account("Checking"), section = 0, sections = 1, refusedRows = 2)

        repo.setFolder("/bank", listOf(SeenFile("a", "a.csv"), SeenFile("b", "b.csv"), SeenFile("b", "copy of b.csv")))

        assertEquals("/bank", repo.folder())
        assertEquals(FileOutcome.PARTIAL, outcome("a"))
        assertEquals(FileOutcome.EXISTING, outcome("b"))
        repo.setFolder("/other", emptyList())
        assertEquals("/other", repo.folder())
        repo.clearFolder()
        assertNull(repo.folder())
        assertEquals(FileOutcome.EXISTING, outcome("b"))
    }

    @Test
    fun `a file with several accounts is done once each has been imported`() = runTest {
        val checking = account("Checking")
        repo.recordImport("f", "f.ofx", null, checking, section = 1, sections = 2, refusedRows = 0)
        repo.recordImport("f", "f.ofx", null, checking, section = 1, sections = 2, refusedRows = 0)
        assertEquals(FileOutcome.PARTIAL, outcome("f"))
        assertEquals(setOf(1), repo.records().getValue("f").sectionsDone)

        repo.recordImport("f", "f.ofx", null, checking, section = 0, sections = 2, refusedRows = 0)

        assertEquals(FileOutcome.IMPORTED, outcome("f"))
    }

    @Test
    fun `a file with refused rows is done once they apply`() = runTest {
        val broker = account("Broker")
        repo.recordImport("f", "f.ofx", null, broker, section = 0, sections = 1, refusedRows = 3)
        assertEquals(FileOutcome.PARTIAL, outcome("f"))
        assertEquals(3, repo.records().getValue("f").refusedRows)

        repo.recordImport("f", "f.ofx", null, broker, section = 0, sections = 1, refusedRows = 0)

        assertEquals(FileOutcome.IMPORTED, outcome("f"))
        assertEquals(0, repo.records().getValue("f").refusedRows)
    }

    @Test
    fun `ignoring a file is remembered and announced`() = runTest {
        val before = repo.changes.first()
        repo.ignore("f", "f.csv")
        assertEquals(FileOutcome.IGNORED, outcome("f"))
        assertNotEquals(before, repo.changes.first())
    }

    @Test
    fun `a source goes to the account it was last imported into until that account is deleted`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        repo.recordImport("1", null, "number:1234", checking, section = 0, sections = 1, refusedRows = 0)
        assertEquals(checking, repo.accountForSource("number:1234"))
        repo.recordImport("2", null, "number:1234", savings, section = 0, sections = 1, refusedRows = 0)
        assertEquals(savings, repo.accountForSource("number:1234"))
        assertNull(repo.accountForSource("number:9999"))

        accounts.deleteAccount(savings)

        assertNull(repo.accountForSource("number:1234"))
        assertEquals(FileOutcome.IMPORTED, outcome("2"))
    }
}
