package com.financeapp.ui.transactions

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.AttachmentRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.model.MAX_ATTACHMENT_BYTES
import com.financeapp.domain.model.formatFileSize
import com.financeapp.domain.model.isPreviewableImage
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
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
}
