package com.financeapp.ui.transactions

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.MAX_ATTACHMENT_BYTES
import com.financeapp.domain.model.TransactionAttachment
import com.financeapp.domain.model.formatFileSize
import com.financeapp.domain.model.isPreviewableImage
import com.financeapp.ui.components.ConfirmDeleteDialog

/** The Edit Transaction dialog's attachments list (TODO 5.5). */
@Composable
fun AttachmentsSection(viewModel: AttachmentsViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.uiState.collectAsState()
    var toRemove by remember { mutableStateOf<TransactionAttachment?>(null) }

    // Files dragged in from Finder or Explorer are attached here (TODO 5.1).
    val dropShape = MaterialTheme.shapes.small
    Column(
        modifier = modifier
            .fillMaxWidth()
            .fileDropTarget(
                onHoverChange = viewModel::setDropHover,
                onFiles = { files -> viewModel.attachFiles(files.map { it.absolutePath }) }
            )
            .background(
                if (state.isDropHover) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent,
                dropShape
            )
            .border(2.dp, if (state.isDropHover) MaterialTheme.colorScheme.primary else Color.Transparent, dropShape),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text("Attachments", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.attachments.forEach { attachment ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(attachment.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        formatFileSize(attachment.sizeBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isPreviewableImage(attachment.fileName)) {
                    IconButton(onClick = { viewModel.openPreview(attachment) }) {
                        Icon(Icons.Default.Visibility, contentDescription = "Preview ${attachment.fileName}")
                    }
                }
                IconButton(onClick = { viewModel.saveCopy(attachment) }) {
                    Icon(Icons.Default.Download, contentDescription = "Save a copy of ${attachment.fileName}")
                }
                IconButton(onClick = { toRemove = attachment }) {
                    Icon(Icons.Default.Close, contentDescription = "Remove ${attachment.fileName}")
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { viewModel.attach() }, enabled = !state.isLoading) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Attach file")
            }
            Text(
                when {
                    state.isDropHover -> "Drop to attach"
                    state.isAdding -> "Attaching..."
                    else -> "or drop files here"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            "Up to ${formatFileSize(MAX_ATTACHMENT_BYTES)} per file. Stored encrypted in your database and included in backups.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        state.error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        state.message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }

    state.preview?.let { AttachmentPreviewDialog(it, onClose = viewModel::closePreview) }

    toRemove?.let { attachment ->
        ConfirmDeleteDialog(
            title = "Remove attachment?",
            message = "${attachment.fileName} will be deleted from this transaction. Save a copy first if you still need it.",
            onConfirm = { viewModel.remove(attachment); toRemove = null },
            onDismiss = { toRemove = null }
        )
    }
}
