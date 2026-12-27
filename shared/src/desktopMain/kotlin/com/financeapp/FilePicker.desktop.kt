package com.financeapp

import com.financeapp.ui.fileimport.readImportFile
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser

actual fun pickFile(onFileContent: (String) -> Unit) {
    val dialog = FileDialog(null as Frame?, "Select File to Import", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name ->
        name.lowercase().endsWith(".ofx") ||
        name.lowercase().endsWith(".qfx") ||
        name.lowercase().endsWith(".qif") ||
        name.lowercase().endsWith(".csv")
    }
    dialog.isVisible = true

    val directory = dialog.directory
    val filename = dialog.file

    if (directory != null && filename != null) {
        onFileContent(readImportFile(File(directory, filename)))
    }
}

actual fun saveFile(content: String, suggestedFilename: String): SaveOutcome {
    val dialog = FileDialog(null as Frame?, "Save File", FileDialog.SAVE)
    dialog.file = suggestedFilename
    dialog.isVisible = true

    val directory = dialog.directory ?: return SaveOutcome.CANCELLED
    val filename = dialog.file ?: return SaveOutcome.CANCELLED
    return try {
        File(directory, filename).writeText(content)
        SaveOutcome.SAVED
    } catch (e: Exception) {
        SaveOutcome.FAILED
    }
}

actual fun chooseSavePath(title: String, suggestedFilename: String): String? {
    val dialog = FileDialog(null as Frame?, title, FileDialog.SAVE)
    dialog.file = suggestedFilename
    dialog.isVisible = true
    val directory = dialog.directory ?: return null
    val filename = dialog.file ?: return null
    return File(directory, filename).absolutePath
}

actual fun chooseAttachmentPath(): String? {
    val dialog = FileDialog(null as Frame?, "Attach File", FileDialog.LOAD)
    dialog.isVisible = true
    val directory = dialog.directory ?: return null
    val filename = dialog.file ?: return null
    return File(directory, filename).absolutePath
}

actual fun chooseFolderPath(title: String): String? {
    if (!System.getProperty("os.name").orEmpty().startsWith("Mac")) {
        val chooser = JFileChooser().apply { dialogTitle = title; fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }
        return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile.absolutePath else null
    }
    // The Mac's own dialog picks folders instead of files while this property is set.
    System.setProperty(MAC_FOLDER_DIALOG, "true")
    try {
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        dialog.isVisible = true
        val directory = dialog.directory ?: return null
        val name = dialog.file ?: return null
        return File(directory, name).absolutePath
    } finally {
        System.clearProperty(MAC_FOLDER_DIALOG)
    }
}

private const val MAC_FOLDER_DIALOG = "apple.awt.fileDialogForDirectories"

actual fun chooseOpenPath(title: String, extension: String): String? {
    val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.lowercase().endsWith(".$extension") }
    dialog.isVisible = true
    val directory = dialog.directory ?: return null
    val filename = dialog.file ?: return null
    return File(directory, filename).absolutePath
}
