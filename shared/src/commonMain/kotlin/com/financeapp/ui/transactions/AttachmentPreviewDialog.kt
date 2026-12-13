package com.financeapp.ui.transactions

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

/** Decodes image bytes for display, or null if they aren't a readable image. */
internal fun decodeImageOrNull(bytes: ByteArray): ImageBitmap? =
    runCatching { org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

/**
 * In-app preview of an image attachment (TODO 5.1). It is a viewer, not a long task, so it does not
 * hold the vault busy: the idle auto-lock still applies and tears the preview down with the screen.
 */
@Composable
fun AttachmentPreviewDialog(preview: AttachmentPreview, onClose: () -> Unit) {
    val image = remember(preview) { decodeImageOrNull(preview.bytes) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(preview.attachment.fileName, maxLines = 1) },
        text = {
            if (image != null) {
                Box {
                    Image(
                        bitmap = image,
                        contentDescription = "Preview of ${preview.attachment.fileName}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.widthIn(max = 640.dp).heightIn(max = 480.dp)
                    )
                }
            } else {
                Text(
                    "Can't preview this image. Save a copy to open it in another app.",
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } }
    )
}
