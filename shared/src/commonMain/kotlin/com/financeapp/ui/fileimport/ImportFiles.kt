package com.financeapp.ui.fileimport

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File

/** Largest file the importer will read into memory. */
const val MAX_IMPORT_FILE_BYTES = 100L * 1024 * 1024

/** The file types the importer reads, as listed to the user. */
const val IMPORT_FILE_TYPES = ".ofx, .qfx, .qif or .csv"

/**
 * The format to read a file named [fileName] with, from its extension; null for a type the importer
 * can't read. A CSV keeps the CSV mapping already chosen ([current]), since the extension can't tell
 * one bank's columns from another's.
 */
fun importFormatForFileName(fileName: String, current: ImportFormat): ImportFormat? =
    when (fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()) {
        "ofx", "qfx" -> ImportFormat.OFX_QFX
        "qif" -> ImportFormat.QIF
        "csv" -> if (current.name.startsWith("CSV_")) current else ImportFormat.CSV_GENERIC
        else -> null
    }

/** Reads an import file as text, refusing one over [MAX_IMPORT_FILE_BYTES] before reading it. */
fun readImportFile(file: File): String {
    val size = file.length()
    require(size <= MAX_IMPORT_FILE_BYTES) {
        "File too large ($size bytes). Maximum allowed: $MAX_IMPORT_FILE_BYTES bytes."
    }
    return file.readText()
}

/** The files carried by a drag from the desktop or file manager; empty when it carries none. */
fun droppedFiles(transferable: Transferable): List<File> {
    if (!transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return emptyList()
    val data = runCatching { transferable.getTransferData(DataFlavor.javaFileListFlavor) }.getOrNull()
    return (data as? List<*>).orEmpty().filterIsInstance<File>()
}

/**
 * Receives files dropped onto the window (TODO 5.3). [onFiles] gets the dropped files;
 * [onHoverChange] says whether a drag is over the window, to show the drop hint.
 */
class ImportDropTarget(
    private val onFiles: (List<File>) -> Unit,
    private val onHoverChange: (Boolean) -> Unit
) : DragAndDropTarget {

    /** Hands the files of [transferable] to [onFiles]; false (nothing done) when there are none. */
    fun drop(transferable: Transferable): Boolean {
        hover(false)
        val files = droppedFiles(transferable)
        if (files.isEmpty()) return false
        onFiles(files)
        return true
    }

    fun hover(over: Boolean) = onHoverChange(over)

    // Modifier.dragAndDropTarget is stable; reading the AWT data off its event is still experimental.
    @OptIn(ExperimentalComposeUiApi::class)
    override fun onDrop(event: DragAndDropEvent): Boolean =
        runCatching { drop(event.awtTransferable) }.getOrDefault(false)

    override fun onEntered(event: DragAndDropEvent) = hover(true)
    override fun onExited(event: DragAndDropEvent) = hover(false)
    override fun onEnded(event: DragAndDropEvent) = hover(false)
}
