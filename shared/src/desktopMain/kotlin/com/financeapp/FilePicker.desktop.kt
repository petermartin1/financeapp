package com.financeapp

import java.awt.FileDialog
import java.awt.Frame
import java.io.File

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
        val file = File(directory, filename)
        val maxSize = 100 * 1024 * 1024L // 100 MB limit
        if (file.length() > maxSize) {
            throw IllegalArgumentException("File too large (${file.length()} bytes). Maximum allowed: $maxSize bytes.")
        }
        val content = file.readText()
        onFileContent(content)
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

actual fun chooseOpenPath(title: String, extension: String): String? {
    val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.lowercase().endsWith(".$extension") }
    dialog.isVisible = true
    val directory = dialog.directory ?: return null
    val filename = dialog.file ?: return null
    return File(directory, filename).absolutePath
}
