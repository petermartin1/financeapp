package com.financeapp.ui.transactions

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.AttachmentRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.MAX_ATTACHMENT_BYTES
import com.financeapp.domain.model.formatFileSize
import com.financeapp.domain.model.isPreviewableImage
import com.financeapp.domain.repository.AttachmentRepository
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import com.financeapp.ui.error.CrashLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.Database
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TODO 5.5: attaching, saving a copy of, and removing a transaction's attachments. */
@OptIn(ExperimentalCoroutinesApi::class)
class AttachmentsViewModelTest {
    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private lateinit var repo: AttachmentRepositoryImpl
    private lateinit var dir: File
    private var pickedPath: String? = null
    private var savePath: String? = null
    private val suggestedNames = mutableListOf<String>()
    private lateinit var vm: AttachmentsViewModel
    private var txnId = 0L

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(Dispatchers.Unconfined)
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, Dispatchers.Unconfined)
        val transactions = TransactionRepositoryImpl(database, Dispatchers.Unconfined)
        repo = AttachmentRepositoryImpl(database, Dispatchers.Unconfined)
        dir = Files.createTempDirectory("attachments-test").toFile()
        txnId = runBlocking {
            val acct = accounts.insertAccount(TestDataFactory.createTestAccount())
            transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = acct))
        }
        vm = AttachmentsViewModel(
            repo,
            chooseFile = { pickedPath },
            chooseSavePath = { suggested -> suggestedNames += suggested; savePath },
            ioDispatcher = Dispatchers.Unconfined
        )
        vm.load(txnId)
    }

    @AfterTest
    fun teardown() {
        vm.cleanup()
        accounts.cleanup()
        database.clearAllTables()
        dir.deleteRecursively()
        Dispatchers.resetTestMain()
    }

    private fun file(name: String, bytes: ByteArray) = File(dir, name).apply { writeBytes(bytes) }

    @Test
    fun `attaching a picked file stores it and lists it`() {
        val receipt = file("receipt.jpg", ByteArray(1500) { 7 })
        pickedPath = receipt.absolutePath

        vm.attach()

        val s = vm.uiState.value
        assertNull(s.error)
        assertEquals(listOf("receipt.jpg"), s.attachments.map { it.fileName })
        assertEquals(1500L, s.attachments.single().sizeBytes)
        assertContentEquals(receipt.readBytes(), runBlocking { repo.getAttachmentData(s.attachments.single().id) })
    }

    @Test
    fun `cancelling the file picker changes nothing`() {
        pickedPath = null
        vm.attach()
        assertTrue(vm.uiState.value.attachments.isEmpty())
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `a file over the cap is refused with its size and the cap, and is never read`() {
        val big = File(dir, "scan.pdf")
        RandomAccessFile(big, "rw").use { it.setLength(MAX_ATTACHMENT_BYTES + 1) }
        pickedPath = big.absolutePath

        vm.attach()

        val s = vm.uiState.value
        assertTrue(s.attachments.isEmpty())
        val error = assertNotNull(s.error)
        assertTrue(error.contains("scan.pdf") && error.contains("10 MB"), error)
    }

    @Test
    fun `a file that can't be read reports an error`() {
        pickedPath = File(dir, "missing.pdf").absolutePath
        vm.attach()
        assertTrue(vm.uiState.value.attachments.isEmpty())
        assertNotNull(vm.uiState.value.error)
    }

    @Test
    fun `saving a copy writes the original bytes where the user chose`() {
        val bytes = ByteArray(300) { it.toByte() }
        pickedPath = file("receipt.pdf", bytes).absolutePath
        vm.attach()
        val target = File(dir, "copy.pdf")
        savePath = target.absolutePath

        vm.saveCopy(vm.uiState.value.attachments.single())

        assertEquals(listOf("receipt.pdf"), suggestedNames)
        assertContentEquals(bytes, target.readBytes())
        assertTrue(vm.uiState.value.message!!.contains("copy.pdf"))
    }

    @Test
    fun `cancelling the save dialog writes nothing`() {
        pickedPath = file("receipt.pdf", byteArrayOf(1)).absolutePath
        vm.attach()
        savePath = null
        vm.saveCopy(vm.uiState.value.attachments.single())
        assertFalse(vm.uiState.value.message.orEmpty().startsWith("Saved"))
        assertEquals(setOf("receipt.pdf"), dir.list()!!.toSet())
    }

    @Test
    fun `removing an attachment deletes it from the list and the database`() {
        pickedPath = file("a.pdf", byteArrayOf(1)).absolutePath
        vm.attach()
        pickedPath = file("b.pdf", byteArrayOf(2)).absolutePath
        vm.attach()
        val a = vm.uiState.value.attachments.first { it.fileName == "a.pdf" }

        vm.remove(a)

        assertEquals(listOf("b.pdf"), vm.uiState.value.attachments.map { it.fileName })
        assertNull(runBlocking { repo.getAttachmentData(a.id) })
    }

    @Test
    fun `loading shows what is already attached`() {
        runBlocking { repo.addAttachment(txnId, "existing.png", byteArrayOf(1, 2)) }
        vm.load(txnId)
        val s = vm.uiState.value
        assertFalse(s.isLoading)
        assertEquals(listOf("existing.png"), s.attachments.map { it.fileName })
    }

    @Test
    fun `file sizes read naturally`() {
        assertEquals("512 B", formatFileSize(512))
        assertEquals("1.5 KB", formatFileSize(1536))
        assertEquals("10 MB", formatFileSize(MAX_ATTACHMENT_BYTES))
        assertEquals("2.3 MB", formatFileSize(2_400_000))
    }

    // TODO 5.1: in-app image preview.
    @Test
    fun `only common image types are previewable in the app`() {
        listOf("a.png", "b.JPG", "c.jpeg", "d.gif", "e.bmp", "f.webp").forEach { assertTrue(isPreviewableImage(it), it) }
        listOf("a.pdf", "b.txt", "png", "c.png.exe", "").forEach { assertFalse(isPreviewableImage(it), it) }
    }

    @Test
    fun `opening a preview loads the attachment's bytes and closing it clears them`() = runBlocking {
        val bytes = ByteArray(64) { it.toByte() }
        val id = repo.addAttachment(txnId, "receipt.png", bytes)
        vm.load(txnId)
        val attachment = vm.uiState.value.attachments.single { it.id == id }

        vm.openPreview(attachment)
        val preview = assertNotNull(vm.uiState.value.preview)
        assertEquals(attachment, preview.attachment)
        assertContentEquals(bytes, preview.bytes)

        vm.closePreview()
        assertNull(vm.uiState.value.preview)
    }

    @Test
    fun `previewing a file that was removed explains and refreshes the list`() = runBlocking {
        val id = repo.addAttachment(txnId, "receipt.png", ByteArray(8) { 1 })
        vm.load(txnId)
        val attachment = vm.uiState.value.attachments.single { it.id == id }
        repo.deleteAttachment(id)

        vm.openPreview(attachment)
        assertNull(vm.uiState.value.preview)
        assertEquals("receipt.png is no longer attached.", vm.uiState.value.error)
        assertTrue(vm.uiState.value.attachments.isEmpty())
    }

    @Test
    fun `a non-image is never previewed in the app`() = runBlocking {
        val id = repo.addAttachment(txnId, "statement.pdf", ByteArray(8) { 1 })
        vm.load(txnId)
        vm.openPreview(vm.uiState.value.attachments.single { it.id == id })
        assertNull(vm.uiState.value.preview)
    }

    // TODO 5.1: files dropped onto the attachments area.
    @Test
    fun `dropping several files attaches the good ones and names each refused one`() {
        val a = file("a.pdf", byteArrayOf(1))
        val folder = File(dir, "Receipts").apply { mkdir() }
        val big = File(dir, "scan.pdf")
        RandomAccessFile(big, "rw").use { it.setLength(MAX_ATTACHMENT_BYTES + 1) }
        val empty = file("empty.pdf", ByteArray(0))
        val b = file("b.jpg", byteArrayOf(2))

        vm.attachFiles(listOf(a, folder, big, File(dir, "gone.pdf"), empty, b).map { it.absolutePath })

        val s = vm.uiState.value
        assertEquals(listOf("a.pdf", "b.jpg"), s.attachments.map { it.fileName })
        assertEquals("Attached a.pdf, b.jpg", s.message)
        assertEquals(
            listOf(
                "Receipts is a folder. Attach the files inside it instead.",
                "scan.pdf is over the 10 MB limit. Try a smaller scan or photo.",
                "Couldn't read gone.pdf.",
                "empty.pdf is empty."
            ),
            s.error!!.lines()
        )
        assertFalse(s.isAdding)
    }

    @Test
    fun `a file with no read permission is reported`() {
        val locked = file("locked.pdf", byteArrayOf(1)).apply { setReadable(false) }
        if (locked.canRead()) return // running as a user who can read anything

        vm.attachFiles(listOf(locked.absolutePath))

        assertEquals("Couldn't read locked.pdf.", vm.uiState.value.error)
        assertTrue(vm.uiState.value.attachments.isEmpty())
    }

    @Test
    fun `an unexpected failure on one file does not stop the rest`() {
        val failing = object : AttachmentRepository by repo {
            override suspend fun addAttachment(transactionId: Long, fileName: String, data: ByteArray): Long {
                if (fileName == "bad.pdf") throw IllegalStateException("boom")
                return repo.addAttachment(transactionId, fileName, data)
            }
        }
        val other = AttachmentsViewModel(failing, chooseFile = { null }, ioDispatcher = Dispatchers.Unconfined)
        other.load(txnId)

        other.attachFiles(listOf(file("bad.pdf", byteArrayOf(1)), file("good.pdf", byteArrayOf(2))).map { it.absolutePath })

        assertEquals(listOf("good.pdf"), other.uiState.value.attachments.map { it.fileName })
        assertTrue(other.uiState.value.error!!.startsWith("Couldn't attach bad.pdf."), other.uiState.value.error)
        other.cleanup()
    }

    @Test
    fun `an attachment's name and path never reach the error log`() {
        val logged = mutableListOf<String>()
        val sink = CrashLog.sink
        CrashLog.sink = { logged += it }
        try {
            val secret = file("divorce-lawyer-invoice.pdf", byteArrayOf(1))
            val failing = object : AttachmentRepository by repo {
                // Like an IO failure: the exception's own message carries the whole path.
                override suspend fun addAttachment(transactionId: Long, fileName: String, data: ByteArray): Long =
                    throw java.io.IOException("${secret.absolutePath} (Operation not permitted)", RuntimeException(fileName))
            }
            val other = AttachmentsViewModel(failing, chooseFile = { null }, ioDispatcher = Dispatchers.Unconfined)
            other.load(txnId)

            other.attachFiles(listOf(secret.absolutePath))
            // Refusals are only shown on screen.
            val folder = File(dir, "divorce-lawyer-folder").apply { mkdir() }
            other.attachFiles(listOf(folder.absolutePath, File(dir, "divorce-lawyer-gone.pdf").absolutePath))

            assertEquals(1, logged.size, logged.toString())
            val entry = logged.single()
            assertFalse(entry.contains("divorce"), entry)
            assertFalse(entry.contains(dir.absolutePath), entry)
            assertTrue(entry.contains("java.io.IOException"), entry)
            assertTrue(other.uiState.value.error!!.contains("divorce-lawyer-gone.pdf"))
            other.cleanup()
        } finally {
            CrashLog.sink = sink
        }
    }

    @Test
    fun `a failed unexpected add still names the file on screen`() {
        val sink = CrashLog.sink
        CrashLog.sink = { }
        try {
            val failing = object : AttachmentRepository by repo {
                override suspend fun addAttachment(transactionId: Long, fileName: String, data: ByteArray): Long =
                    throw IllegalStateException("boom")
            }
            val other = AttachmentsViewModel(failing, chooseFile = { null }, ioDispatcher = Dispatchers.Unconfined)
            other.load(txnId)
            other.attachFiles(listOf(file("seen.pdf", byteArrayOf(1)).absolutePath))
            assertTrue(other.uiState.value.error!!.startsWith("Couldn't attach seen.pdf."), other.uiState.value.error)
            other.cleanup()
        } finally {
            CrashLog.sink = sink
        }
    }

    /** A view model whose first add waits for [gate], with a count of auto-lock holds. */
    private inner class Slow {
        val gate = CompletableDeferred<Unit>()
        var holds = 0
        var begun = 0
        private val slow = object : AttachmentRepository by repo {
            override suspend fun addAttachment(transactionId: Long, fileName: String, data: ByteArray): Long {
                gate.await()
                return repo.addAttachment(transactionId, fileName, data)
            }
        }
        val vm = AttachmentsViewModel(
            slow, chooseFile = { null }, ioDispatcher = Dispatchers.Unconfined,
            beginBusy = { holds++; begun++ }, endBusy = { holds-- }
        ).also { it.load(txnId) }
    }

    @Test
    fun `a drop while an add is running waits its turn and both are reported`() {
        val slow = Slow()
        slow.vm.attachFiles(listOf(file("a.pdf", byteArrayOf(1)).absolutePath, File(dir, "gone.pdf").absolutePath))
        assertTrue(slow.vm.uiState.value.isAdding)
        assertEquals(1, slow.holds)

        slow.vm.attachFiles(listOf(file("b.pdf", byteArrayOf(2)).absolutePath))
        slow.gate.complete(Unit)

        val s = slow.vm.uiState.value
        assertEquals(listOf("a.pdf", "b.pdf"), s.attachments.map { it.fileName })
        assertEquals("Attached a.pdf, b.pdf", s.message)
        assertEquals("Couldn't read gone.pdf.", s.error)
        assertFalse(s.isAdding)
        assertEquals(0, slow.holds)
        assertEquals(1, slow.begun)
        slow.vm.cleanup()
    }

    @Test
    fun `closing the dialog mid-add still attaches every dropped file and then releases the auto-lock`() = runBlocking {
        val slow = Slow()
        slow.vm.attachFiles(listOf(file("a.pdf", byteArrayOf(1)), file("b.pdf", byteArrayOf(2))).map { it.absolutePath })

        slow.vm.cleanup()
        assertEquals(1, slow.holds)
        slow.gate.complete(Unit)

        assertEquals(listOf("a.pdf", "b.pdf"), repo.getAttachments(txnId).map { it.fileName })
        assertEquals(0, slow.holds)
    }

    @Test
    fun `nothing is attached after the dialog is closed`() = runBlocking {
        vm.cleanup()
        vm.attachFiles(listOf(file("late.pdf", byteArrayOf(1)).absolutePath))
        assertTrue(repo.getAttachments(txnId).isEmpty())
    }
}
