package com.financeapp.domain.model

import java.util.Locale

/** The largest file that can be attached to a transaction (TODO 5.5): keeps the database and backups small. */
const val MAX_ATTACHMENT_BYTES: Long = 10L * 1024 * 1024

/** A file attached to a transaction, e.g. a receipt. The bytes are read separately, on demand. */
data class TransactionAttachment(
    val id: Long,
    val transactionId: Long,
    val fileName: String,
    val sizeBytes: Long,
    /** Epoch millis. */
    val createdAt: Long
)

private val PREVIEWABLE_IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "bmp", "webp")

/** True for image files the app can show in its own preview (TODO 5.1); anything else is save-a-copy only. */
fun isPreviewableImage(fileName: String): Boolean {
    val dot = fileName.lastIndexOf('.')
    if (dot < 0) return false
    return fileName.substring(dot + 1).lowercase() in PREVIEWABLE_IMAGE_EXTENSIONS
}

/** A byte count for people: "512 B", "1.5 KB", "10 MB" (binary units, one decimal, no trailing ".0"). */
fun formatFileSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.size - 1) {
        value /= 1024
        unit++
    }
    val text = String.format(Locale.ROOT, "%.1f", value).removeSuffix(".0")
    return "$text ${units[unit]}"
}
