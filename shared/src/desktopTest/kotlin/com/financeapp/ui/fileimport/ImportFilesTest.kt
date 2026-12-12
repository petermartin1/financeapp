package com.financeapp.ui.fileimport

import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Files dropped onto the window to import (TODO 5.3): format by extension, size limit, AWT file lists. */
class ImportFilesTest {

    private val dir = Files.createTempDirectory("import-files").toFile()

    @AfterTest fun cleanUp() { dir.deleteRecursively() }

    @Test
    fun `the extension picks the format, case-insensitively`() {
        assertEquals(ImportFormat.OFX_QFX, importFormatForFileName("bank.ofx", ImportFormat.QIF))
        assertEquals(ImportFormat.OFX_QFX, importFormatForFileName("Checking.QFX", ImportFormat.QIF))
        assertEquals(ImportFormat.QIF, importFormatForFileName("export.qif", ImportFormat.OFX_QFX))
    }

    @Test
    fun `a csv keeps the chosen csv mapping, otherwise falls back to the generic one`() {
        assertEquals(ImportFormat.CSV_CHASE, importFormatForFileName("activity.csv", ImportFormat.CSV_CHASE))
        assertEquals(ImportFormat.CSV_CUSTOM, importFormatForFileName("activity.CSV", ImportFormat.CSV_CUSTOM))
        assertEquals(ImportFormat.CSV_GENERIC, importFormatForFileName("activity.csv", ImportFormat.OFX_QFX))
    }

    @Test
    fun `other files have no import format`() {
        assertNull(importFormatForFileName("receipt.pdf", ImportFormat.OFX_QFX))
        assertNull(importFormatForFileName("ofx", ImportFormat.OFX_QFX))
        assertNull(importFormatForFileName("notes.ofx.txt", ImportFormat.OFX_QFX))
    }

    @Test
    fun `an import file is read as text`() {
        val file = File(dir, "a.qif").apply { writeText("!Type:Bank\n") }
        assertEquals("!Type:Bank\n", readImportFile(file))
    }

    @Test
    fun `a file over the size limit is refused before it is read`() {
        val file = File(dir, "huge.csv")
        RandomAccessFile(file, "rw").use { it.setLength(MAX_IMPORT_FILE_BYTES + 1) }   // sparse: no real disk use
        val e = assertFailsWith<IllegalArgumentException> { readImportFile(file) }
        assertTrue(e.message!!.contains("too large"), e.message)
    }

    @Test
    fun `the files of a dropped file list are returned in order`() {
        val a = File(dir, "a.ofx")
        val b = File(dir, "b.csv")
        assertEquals(listOf(a, b), droppedFiles(fileList(listOf(a, b))))
    }

    @Test
    fun `a drop that carries no files yields an empty list`() {
        assertEquals(emptyList(), droppedFiles(StringSelection("just text")))
    }

    @Test
    fun `the drop target hands the dropped files on and reports hovering`() {
        val a = File(dir, "a.ofx")
        var got: List<File>? = null
        val hovering = mutableListOf<Boolean>()
        val target = ImportDropTarget(onFiles = { got = it }, onHoverChange = { hovering += it })

        target.hover(true)
        val accepted = target.drop(fileList(listOf(a)))

        assertTrue(accepted)
        assertEquals(listOf(a), got)
        assertEquals(listOf(true, false), hovering)
    }

    @Test
    fun `the drop target refuses a drop without files`() {
        var called = false
        val target = ImportDropTarget(onFiles = { called = true }, onHoverChange = {})

        assertEquals(false, target.drop(StringSelection("text")))
        assertEquals(false, called)
    }

    private fun fileList(files: List<File>) = object : Transferable {
        override fun getTransferDataFlavors() = arrayOf(DataFlavor.javaFileListFlavor)
        override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.javaFileListFlavor
        override fun getTransferData(flavor: DataFlavor): Any = files
    }
}
