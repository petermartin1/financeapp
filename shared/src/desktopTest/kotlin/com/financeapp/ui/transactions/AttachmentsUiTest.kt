package com.financeapp.ui.transactions

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.financeapp.domain.model.MAX_ATTACHMENT_BYTES
import com.financeapp.domain.model.TransactionWithDetails
import com.financeapp.test.TestDataFactory
import com.financeapp.ui.UI_WAIT_MS
import com.financeapp.ui.UiTestEnv
import kotlinx.coroutines.flow.first
import org.junit.Rule
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TODO 5.5: attaching a receipt from the Edit Transaction dialog, headless. */
class AttachmentsUiTest {
    @get:Rule
    val compose = createComposeRule()
    private val env = UiTestEnv()
    private val dir: File = Files.createTempDirectory("attachments-ui").toFile()

    @AfterTest
    fun tearDown() {
        env.close()
        dir.deleteRecursively()
    }

    private val txn: TransactionWithDetails = env.db {
        val account = env.accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val id = env.transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = account, memo = "Lunch"))
        env.transactions.getTransactionsWithDetailsByAccount(account).first().single { it.transaction.id == id }
    }

    private fun show() {
        compose.setContent {
            MaterialTheme {
                EditTransactionDialog(transaction = txn, onDismiss = {}, onSave = { _, _, _, _, _, _, _ -> }, onDelete = {})
            }
        }
        waitForText("Attach file")
    }

    private fun waitForText(text: String, substring: Boolean = false) = compose.waitUntil(UI_WAIT_MS) {
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
    }

    private fun attached() = env.db { env.attachments.getAttachments(txn.transaction.id) }

    @Test
    fun `the dialog states the size cap`() {
        show()
        compose.onNodeWithText("Up to 10 MB per file", substring = true).assertExists()
    }

    @Test
    fun `attaching a receipt lists it, saving a copy writes it out, and removing it asks first`() {
        val bytes = ByteArray(2048) { 3 }
        val receipt = File(dir, "receipt.jpg").apply { writeBytes(bytes) }
        env.pickAttachment = { receipt.absolutePath }
        val copy = File(dir, "copy.jpg")
        env.saveAttachmentTo = { copy.absolutePath }
        show()

        compose.onNodeWithText("Attach file").performScrollTo().performClick()
        waitForText("receipt.jpg")
        compose.onNodeWithText("2 KB", substring = true).assertExists()
        assertEquals(listOf("receipt.jpg"), attached().map { it.fileName })

        compose.onNodeWithContentDescription("Save a copy of receipt.jpg").performScrollTo().performClick()
        compose.waitUntil(UI_WAIT_MS) { copy.exists() }
        assertContentEquals(bytes, copy.readBytes())

        compose.onNodeWithContentDescription("Remove receipt.jpg").performScrollTo().performClick()
        waitForText("Remove attachment?")
        compose.onNodeWithText("Delete").performClick()
        compose.waitUntil(UI_WAIT_MS) { attached().isEmpty() }
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithText("receipt.jpg").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun `a file over the cap shows why it was refused`() {
        val big = File(dir, "scan.pdf")
        RandomAccessFile(big, "rw").use { it.setLength(MAX_ATTACHMENT_BYTES + 1) }
        env.pickAttachment = { big.absolutePath }
        show()

        compose.onNodeWithText("Attach file").performScrollTo().performClick()
        waitForText("is over the 10 MB limit", substring = true)
        assertTrue(attached().isEmpty())
    }

    private fun png(): ByteArray {
        val image = java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val out = java.io.ByteArrayOutputStream()
        javax.imageio.ImageIO.write(image, "png", out)
        return out.toByteArray()
    }

    // TODO 5.1: deleting the transaction while files are still going into it would lose them with an error.
    @Test
    fun `the transaction can't be deleted while files are still being attached`() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : com.financeapp.domain.repository.AttachmentRepository by env.attachments {
            override suspend fun addAttachment(transactionId: Long, fileName: String, data: ByteArray): Long {
                gate.await()
                return env.attachments.addAttachment(transactionId, fileName, data)
            }
        }
        org.koin.core.context.loadKoinModules(org.koin.dsl.module {
            factory {
                AttachmentsViewModel(slow, chooseFile = { env.pickAttachment() }, ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined)
            }
        })
        val receipt = File(dir, "receipt.jpg").apply { writeBytes(ByteArray(8) { 1 }) }
        env.pickAttachment = { receipt.absolutePath }
        show()

        compose.onNodeWithText("Attach file").performScrollTo().performClick()
        waitForText("Attaching...")
        compose.onNodeWithText("Delete Transaction").assertIsNotEnabled()

        gate.complete(Unit)
        waitForText("Attached receipt.jpg")
        compose.onNodeWithText("Delete Transaction").assertIsEnabled()
    }

    // TODO 5.1
    @Test
    fun `an image attachment previews in the app and a PDF only offers save a copy`() {
        env.db {
            kotlinx.coroutines.runBlocking {
                env.attachments.addAttachment(txn.transaction.id, "receipt.png", png())
                env.attachments.addAttachment(txn.transaction.id, "statement.pdf", ByteArray(32) { 1 })
            }
        }
        show()
        waitForText("receipt.png")
        compose.onNodeWithContentDescription("Preview statement.pdf").assertDoesNotExist()

        compose.onNodeWithContentDescription("Preview receipt.png").performScrollTo().performClick()
        compose.waitUntil(UI_WAIT_MS) {
            compose.onAllNodesWithContentDescription("Preview of receipt.png").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Close").performClick()
        compose.waitUntil(UI_WAIT_MS) {
            compose.onAllNodesWithContentDescription("Preview of receipt.png").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun `an image that cannot be decoded says so instead of crashing`() {
        env.db { kotlinx.coroutines.runBlocking { env.attachments.addAttachment(txn.transaction.id, "broken.png", ByteArray(32) { 7 }) } }
        show()
        waitForText("broken.png")
        compose.onNodeWithContentDescription("Preview broken.png").performScrollTo().performClick()
        waitForText("Can't preview this image", substring = true)
    }
}
