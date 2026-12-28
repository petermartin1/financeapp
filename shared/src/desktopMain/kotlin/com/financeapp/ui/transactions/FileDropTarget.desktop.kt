package com.financeapp.ui.transactions

import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import com.financeapp.ui.fileimport.droppedFiles
import java.awt.datatransfer.DataFlavor
import java.awt.Point
import java.awt.datatransfer.Transferable
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.io.File

/** How a drag's data is read off its event; replaced by tests, which have no AWT drag to read. */
@OptIn(ExperimentalComposeUiApi::class)
internal var dragTransferable: (DragAndDropEvent) -> Transferable = { it.awtTransferable }

/** Where the pointer is, in AWT's window units; replaced by tests too. */
@OptIn(ExperimentalComposeUiApi::class)
internal var dragLocation: (DragAndDropEvent) -> Point? = { event ->
    when (val native = event.nativeEvent) {
        is DropTargetDragEvent -> native.location
        is DropTargetDropEvent -> native.location
        else -> null
    }
}

private fun carriesFiles(event: DragAndDropEvent): Boolean =
    runCatching { dragTransferable(event).isDataFlavorSupported(DataFlavor.javaFileListFlavor) }.getOrDefault(false)

@Composable
actual fun Modifier.fileDropTarget(onHoverChange: (Boolean) -> Unit, onFiles: (List<File>) -> Unit): Modifier {
    val hover by rememberUpdatedState(onHoverChange)
    val receive by rememberUpdatedState(onFiles)
    val density by rememberUpdatedState(LocalDensity.current.density)
    val area = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val target = remember {
        object : DragAndDropTarget {
            // Compose hit-tests an area's full size, even the part a scroll has hidden under
            // something else, so check the pointer against what is actually on screen.
            private fun isOverVisiblePart(event: DragAndDropEvent): Boolean {
                val at = dragLocation(event) ?: return false
                val coordinates = area[0]?.takeIf { it.isAttached } ?: return false
                return coordinates.boundsInRoot().contains(Offset(at.x * density, at.y * density))
            }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                hover(false)
                if (!isOverVisiblePart(event)) return false
                val files = runCatching { droppedFiles(dragTransferable(event)) }.getOrDefault(emptyList())
                if (files.isEmpty()) return false
                receive(files)
                return true
            }

            override fun onEntered(event: DragAndDropEvent) = hover(isOverVisiblePart(event))
            override fun onMoved(event: DragAndDropEvent) = hover(isOverVisiblePart(event))
            override fun onExited(event: DragAndDropEvent) = hover(false)
            override fun onEnded(event: DragAndDropEvent) = hover(false)
        }
    }
    return onGloballyPositioned { area[0] = it }.dragAndDropTarget(shouldStartDragAndDrop = ::carriesFiles, target = target)
}
