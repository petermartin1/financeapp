package com.financeapp.data.repository

import com.financeapp.domain.model.MAX_ATTACHMENT_BYTES
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.testDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TODO 5.5: receipts and other files attached to a transaction, stored in the encrypted database. */
@OptIn(ExperimentalCoroutinesApi::class)
class AttachmentRepositoryTest {
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var transactions: TransactionRepositoryImpl
    private lateinit var attachments: AttachmentRepositoryImpl
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, dispatcher)
        transactions = TransactionRepositoryImpl(database, dispatcher)
        attachments = AttachmentRepositoryImpl(database, dispatcher)
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private fun account(name: String = "Checking") = runBlocking {
        accounts.insertAccount(TestDataFactory.createTestAccount(name = name))
    }

    private fun txn(accountId: Long) = runBlocking {
        transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = accountId))
    }

    @Test
    fun `an attached file is listed with its name and size and reads back byte for byte`() = runBlocking {
        val t = txn(account())
        val bytes = ByteArray(2048) { (it % 251).toByte() }
        val id = attachments.addAttachment(t, "receipt.pdf", bytes)

        val listed = attachments.getAttachments(t).single()
        assertEquals(id, listed.id)
        assertEquals(t, listed.transactionId)
        assertEquals("receipt.pdf", listed.fileName)
        assertEquals(2048L, listed.sizeBytes)
        assertContentEquals(bytes, attachments.getAttachmentData(id))
    }

    @Test
    fun `attachments are listed in the order they were added and only for their transaction`() = runBlocking {
        val acct = account()
        val t1 = txn(acct)
        val t2 = txn(acct)
        attachments.addAttachment(t1, "a.jpg", byteArrayOf(1))
        attachments.addAttachment(t2, "other.png", byteArrayOf(2))
        attachments.addAttachment(t1, "b.jpg", byteArrayOf(3))

        assertEquals(listOf("a.jpg", "b.jpg"), attachments.getAttachments(t1).map { it.fileName })
        assertEquals(listOf("other.png"), attachments.getAttachments(t2).map { it.fileName })    }

    @Test
    fun `a file over the size cap is refused and nothing is stored`() = runBlocking {
        val t = txn(account())
        val e = assertFailsWith<IllegalArgumentException> {
            attachments.addAttachment(t, "huge.pdf", ByteArray((MAX_ATTACHMENT_BYTES + 1).toInt()))
        }
        assertTrue(e.message!!.contains("10 MB"), e.message)
        assertTrue(attachments.getAttachments(t).isEmpty())
    }

    @Test
    fun `a file exactly at the size cap is accepted`() = runBlocking {
        val t = txn(account())
        attachments.addAttachment(t, "max.pdf", ByteArray(MAX_ATTACHMENT_BYTES.toInt()))
        assertEquals(MAX_ATTACHMENT_BYTES, attachments.getAttachments(t).single().sizeBytes)
    }

    @Test
    fun `an empty file or a blank name is refused`() = runBlocking {
        val t = txn(account())
        assertFailsWith<IllegalArgumentException> { attachments.addAttachment(t, "empty.txt", ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { attachments.addAttachment(t, "  ", byteArrayOf(1)) }
        assertTrue(attachments.getAttachments(t).isEmpty())
    }

    @Test
    fun `removing an attachment deletes it`() = runBlocking {
        val t = txn(account())
        val keep = attachments.addAttachment(t, "keep.pdf", byteArrayOf(1))
        val gone = attachments.addAttachment(t, "gone.pdf", byteArrayOf(2))
        attachments.deleteAttachment(gone)
        assertEquals(listOf(keep), attachments.getAttachments(t).map { it.id })
        assertNull(attachments.getAttachmentData(gone))
    }

    @Test
    fun `deleting a transaction deletes its attachments`() = runBlocking {
        val acct = account()
        val t = txn(acct)
        val other = txn(acct)
        val a = attachments.addAttachment(t, "receipt.pdf", byteArrayOf(1))
        attachments.addAttachment(other, "other.pdf", byteArrayOf(2))

        transactions.deleteTransaction(t) // FK on: must not fail

        assertNull(attachments.getAttachmentData(a))
        assertEquals(1, attachments.getAttachments(other).size)
    }

    @Test
    fun `deleting one side of a transfer deletes the attachments on both sides`() = runBlocking {
        val from = account("Checking")
        val to = account("Savings")
        val (out, inc) = transactions.createTransfer(from, to, 10_000, testDate(2026, 1, 5), null, "Checking", "Savings")
        val a = attachments.addAttachment(out, "out.pdf", byteArrayOf(1))
        val b = attachments.addAttachment(inc, "in.pdf", byteArrayOf(2))

        transactions.deleteTransaction(out)

        assertNull(attachments.getAttachmentData(a))
        assertNull(attachments.getAttachmentData(b))
    }

    @Test
    fun `deleting an account deletes the attachments of its transactions`() = runBlocking {
        val gone = account("Old card")
        val kept = account("Checking")
        val a = attachments.addAttachment(txn(gone), "old.pdf", byteArrayOf(1))
        val keptTxn = txn(kept)
        attachments.addAttachment(keptTxn, "kept.pdf", byteArrayOf(2))

        accounts.deleteAccount(gone) // FK on: must not fail

        assertNull(attachments.getAttachmentData(a))
        assertEquals(1, attachments.getAttachments(keptTxn).size)
    }

    // TODO 5.1: the register's paperclip must refresh when attachments change.
    @Test
    fun `adding and deleting an attachment tells the register to refresh`() = runBlocking {
        var changes = 0
        val notifying = AttachmentRepositoryImpl(database, dispatcher, onChanged = { changes++ })
        val t = txn(account())
        val id = notifying.addAttachment(t, "a.jpg", ByteArray(4) { 1 })
        assertEquals(1, changes)
        notifying.deleteAttachment(id)
        assertEquals(2, changes)
    }
}
