package com.financeapp.ui.fileimport

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/** Largest file the importer will read into memory. */
const val MAX_IMPORT_FILE_BYTES = 100L * 1024 * 1024

/** The file types the importer reads, as listed to the user. */
const val IMPORT_FILE_TYPES = ".ofx, .qfx, .qif or .csv"

/**
 * The format to read a file named [fileName] with, from its extension; null for a type the importer
 * can't read. A CSV's columns are then mapped from its own header row.
 */
fun importFormatForFileName(fileName: String): ImportFormat? =
    when (fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()) {
        "ofx", "qfx" -> ImportFormat.OFX_QFX
        "qif" -> ImportFormat.QIF
        "csv" -> ImportFormat.CSV
        else -> null
    }

/** Reads an import file as text, refusing one over [MAX_IMPORT_FILE_BYTES] before reading it. */
fun readImportFile(file: File): String {
    val size = file.length()
    require(size <= MAX_IMPORT_FILE_BYTES) {
        "File too large ($size bytes). Maximum allowed: $MAX_IMPORT_FILE_BYTES bytes."
    }
    return decodeImportFile(file.readBytes())
}

private val UTF_8_MARK = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
private val UTF_16LE_MARK = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
private val UTF_16BE_MARK = byteArrayOf(0xFE.toByte(), 0xFF.toByte())

/** The code page an OFX header names, e.g. "CHARSET:1252". */
private val ofxCharset = Regex("CHARSET:\\s*(\\d{3,5})", RegexOption.IGNORE_CASE)

/**
 * The text of an import file: by its byte-order mark (left out of the text), else UTF-8 when it is
 * valid UTF-8 (whatever an OFX header says, since some banks get it wrong), else the Windows code
 * page its OFX header names, else Windows-1252, which older bank and Quicken files are written in.
 */
internal fun decodeImportFile(bytes: ByteArray): String {
    fun startsWith(mark: ByteArray) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it] }
    fun after(mark: ByteArray, charset: Charset) = String(bytes, mark.size, bytes.size - mark.size, charset)
    if (startsWith(UTF_8_MARK)) return after(UTF_8_MARK, Charsets.UTF_8)
    if (startsWith(UTF_16LE_MARK)) return after(UTF_16LE_MARK, Charsets.UTF_16LE)
    if (startsWith(UTF_16BE_MARK)) return after(UTF_16BE_MARK, Charsets.UTF_16BE)
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) {
        val header = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1).substringBefore('<')
        val named = ofxCharset.find(header)?.let { runCatching { charset("windows-${it.groupValues[1]}") }.getOrNull() }
        String(bytes, named ?: charset("windows-1252"))
    }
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
