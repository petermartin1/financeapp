package com.financeapp.ui.transactions

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.TransactionWithDetails
import com.financeapp.test.TestDataFactory
import com.financeapp.ui.UiTestEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import java.awt.Point
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TODO 5.1: dragging files onto the Edit Transaction dialog. The dialog is composed in a real scene
 * and fed the events AWT would send it, at points across the window; a real OS drag can't be made here.
 */
@OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class AttachmentsDropUiTest {
    private val env = UiTestEnv()
    private val dir: File = Files.createTempDirectory("attachments-drop").toFile()
    private val realTransferable = dragTransferable
    private val realLocation = dragLocation

    private val txn: TransactionWithDetails = env.db {
        val account = env.accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking"))
        val id = env.transactions.insertTransaction(TestDataFactory.createTestTransaction(accountId = account, memo = "Lunch"))
        env.transactions.getTransactionsWithDetailsByAccount(account).first().single { it.transaction.id == id }
    }

    private var scene: ComposeScene? = null
    private var frame = 0L

    @BeforeTest
    fun setUp() {
        dragTransferable = { (it.nativeEvent as FakeDrag).data }
        dragLocation = { (it.nativeEvent as FakeDrag).at }
    }

    @AfterTest
    fun tearDown() {
        scene?.close()
        dragTransferable = realTransferable
        dragLocation = realLocation
        env.close()
        dir.deleteRecursively()
    }

    private fun show(height: Int, content: @Composable () -> Unit): ComposeScene {
        // Dialogs centre themselves in the window, so the scene has to say how big it is.
        val window = object : WindowInfo {
            override val isWindowFocused = true
            override val containerSize = IntSize(WIDTH, height)
        }
        val platform = object : PlatformContext by PlatformContext.Empty() {
            override val windowInfo: WindowInfo = window
        }
        val created = CanvasLayersComposeScene(
            density = Density(density), size = IntSize(WIDTH, height), platformContext = platform
        )
        scene = created
        created.setContent { MaterialTheme { content() } }
        repeat(5) { render(created, height) }
        return created
    }

    private fun render(scene: ComposeScene, height: Int) =
        scene.render(Canvas(ImageBitmap(WIDTH, height)), ++frame * 16_000_000)

    private fun dialog() = @Composable {
        EditTransactionDialog(transaction = txn, onDismiss = {}, onSave = { _, _, _, _, _, _, _ -> }, onDelete = {})
    }

    private fun fileList(vararg files: File) = object : Transferable {
        override fun getTransferDataFlavors() = arrayOf(DataFlavor.javaFileListFlavor)
        override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.javaFileListFlavor
        override fun getTransferData(flavor: DataFlavor): Any = files.toList()
    }

    /** Stands in for the AWT event: what is dragged, and where the pointer is in AWT's window units. */
    private class FakeDrag(val data: Transferable, val at: Point)

    private var density = 1f

    private fun event(data: Transferable, y: Int) = DragAndDropEvent(
        action = null,
        nativeEvent = FakeDrag(data, Point((WIDTH / 2 / density).toInt(), (y / density).toInt())),
        positionInRootImpl = Offset(WIDTH / 2f, y.toFloat())
    )

    /** Drags [data] in at height [y], as AWT's enter and over events do; false when nothing wants it. */
    private fun dragTo(scene: ComposeScene, data: Transferable, y: Int): Boolean {
        val root = scene.rootDragAndDropNode
        val event = event(data, y)
        if (!root.acceptDragAndDropTransfer(event)) return false
        root.onStarted(event)
        root.onEntered(event)
        root.onMoved(event)
        return true
    }

    private fun drop(scene: ComposeScene, data: Transferable, y: Int): Boolean {
        if (!dragTo(scene, data, y)) return false
        val event = event(data, y)
        return scene.rootDragAndDropNode.onDrop(event).also { scene.rootDragAndDropNode.onEnded(event) }
    }

    private fun attached() = env.db { env.attachments.getAttachments(txn.transaction.id) }.map { it.fileName }

    private fun receipt(name: String = "receipt.pdf") = File(dir, name).apply { writeBytes(byteArrayOf(1, 2, 3)) }

    @Test
    fun `files dropped on the dialog's attachments area are attached`() {
        val scene = show(TALL, dialog())
        val files = fileList(receipt("a.pdf"), receipt("b.pdf"))

        val taken = (0 until TALL step STEP).firstOrNull { drop(scene, files, it) }

        assertTrue(taken != null, "no point of the dialog took the drop")
        assertEquals(listOf("a.pdf", "b.pdf"), attached())
    }

    @Test
    fun `a drag over the open dialog never reaches the window underneath`() {
        var reachedWindow = false
        val scene = show(TALL) {
            Box(Modifier.fillMaxSize().fileDropTarget(onHoverChange = {}, onFiles = { reachedWindow = true })) { dialog()() }
        }
        val files = fileList(receipt())

        for (y in 0 until TALL step STEP) drop(scene, files, y)

        assertFalse(reachedWindow, "the window's import target got a drop made on the dialog")
    }

    @Test
    fun `dragged text is ignored everywhere`() {
        val scene = show(TALL, dialog())
        for (y in 0 until TALL step STEP) assertFalse(dragTo(scene, StringSelection("hello"), y))
        assertEquals(emptyList(), attached())
    }

    @Test
    fun `an attachments area scrolled out of sight takes no drops`() {
        val scene = show(SHORT, dialog())
        val files = fileList(receipt())

        for (y in 0 until SHORT * 3 step STEP) drop(scene, files, y)

        assertEquals(emptyList(), attached())
    }

    @Test
    fun `the area is highlighted only while files are over it`() {
        val viewModel = AttachmentsViewModel(env.attachments, chooseFile = { null }, ioDispatcher = Dispatchers.Unconfined)
        viewModel.load(txn.transaction.id)
        val scene = show(TALL) { AttachmentsSection(viewModel) }
        val files = fileList(receipt())
        val inside = 20
        fun hovering() = viewModel.uiState.value.isDropHover
        assertFalse(hovering())

        assertTrue(dragTo(scene, files, inside))
        assertTrue(hovering())
        scene.rootDragAndDropNode.onMoved(event(files, TALL - 1))
        assertFalse(hovering(), "moved off the area")
        scene.rootDragAndDropNode.onMoved(event(files, inside))
        assertTrue(hovering())
        scene.rootDragAndDropNode.onExited(event(files, inside))
        scene.rootDragAndDropNode.onEnded(event(files, inside))
        assertFalse(hovering(), "drag left the window")
        assertEquals(emptyList(), attached())

        assertTrue(drop(scene, files, inside))
        assertFalse(hovering())
        viewModel.cleanup()
    }

    @Test
    fun `the pointer's position is read in AWT units on a scaled screen`() {
        density = 2f
        val viewModel = AttachmentsViewModel(env.attachments, chooseFile = { null }, ioDispatcher = Dispatchers.Unconfined)
        viewModel.load(txn.transaction.id)
        val scene = show(TALL) { Column { Spacer(Modifier.height(300.dp)); AttachmentsSection(viewModel) } }

        // 300dp of space is 600 pixels here, so this is inside the area only if the units are converted.
        assertTrue(drop(scene, fileList(receipt()), 640))

        assertEquals(listOf("receipt.pdf"), attached())
        viewModel.cleanup()
    }

    private companion object {
        const val WIDTH = 800
        const val TALL = 1600
        const val SHORT = 360
        const val STEP = 8
    }
}
