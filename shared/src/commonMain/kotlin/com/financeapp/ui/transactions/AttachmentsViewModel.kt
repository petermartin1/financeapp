package com.financeapp.ui.transactions

import com.financeapp.domain.model.MAX_ATTACHMENT_BYTES
import com.financeapp.domain.model.TransactionAttachment
import com.financeapp.domain.model.formatFileSize
import com.financeapp.domain.model.isPreviewableImage
import com.financeapp.domain.repository.AttachmentRepository
import com.financeapp.ui.launchReporting
import com.financeapp.ui.supervisedViewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File

/** An attachment opened in the in-app preview (TODO 5.1), with its original bytes. */
class AttachmentPreview(val attachment: TransactionAttachment, val bytes: ByteArray)

data class AttachmentsUiState(
    val transactionId: Long = 0,
    val isLoading: Boolean = true,
    val attachments: List<TransactionAttachment> = emptyList(),
    val error: String? = null,
    val message: String? = null,
    val preview: AttachmentPreview? = null
)

/**
 * One transaction's attachments, e.g. receipts (TODO 5.5): attach a file, save a copy, remove one.
 * The file dialogs are injected so tests never open a window.
 */
class AttachmentsViewModel(
    private val repository: AttachmentRepository,
    private val chooseFile: () -> String? = { com.financeapp.chooseAttachmentPath() },
    private val chooseSavePath: (suggestedName: String) -> String? = { com.financeapp.chooseSavePath("Save Attachment", it) },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val scope = supervisedViewModelScope()
    private val _uiState = MutableStateFlow(AttachmentsUiState())
    val uiState: StateFlow<AttachmentsUiState> = _uiState.asStateFlow()

    fun load(transactionId: Long) {
        _uiState.value = AttachmentsUiState(transactionId = transactionId)
        scope.launchReporting("load the attachments") { refresh() }
    }

    private suspend fun refresh(message: String? = null) {
        val list = repository.getAttachments(_uiState.value.transactionId)
        _uiState.update { it.copy(isLoading = false, attachments = list, message = message) }
    }

    private fun fail(message: String) = _uiState.update { it.copy(error = message, message = null) }

    /** Asks for a file and attaches it, refusing files over [MAX_ATTACHMENT_BYTES] before reading them. */
    fun attach() {
        val path = chooseFile() ?: return
        val transactionId = _uiState.value.transactionId
        _uiState.update { it.copy(error = null, message = null) }
        scope.launchReporting("attach the file") {
            val file = File(path)
            val name = file.name
            val bytes: ByteArray = withContext(ioDispatcher) {
                when {
                    !file.isFile -> null
                    file.length() > MAX_ATTACHMENT_BYTES -> {
                        fail("$name is over the ${formatFileSize(MAX_ATTACHMENT_BYTES)} limit. Try a smaller scan or photo.")
                        return@withContext null
                    }
                    else -> runCatching { file.readBytes() }.getOrNull()
                }
            } ?: run {
                if (_uiState.value.error == null) fail("Couldn't read $name.")
                return@launchReporting
            }
            try {
                repository.addAttachment(transactionId, name, bytes)
            } catch (e: IllegalArgumentException) {
                fail(com.financeapp.ui.error.ErrorMessages.describe(e, "Couldn't attach $name. Check that the file exists and isn't open elsewhere, then try again."))
                return@launchReporting
            }
            refresh(message = "Attached $name")
        }
    }

    /** Asks where to save, then writes the attachment's original bytes there (unencrypted, by the user's choice). */
    fun saveCopy(attachment: TransactionAttachment) {
        val target = chooseSavePath(attachment.fileName) ?: return
        _uiState.update { it.copy(error = null, message = null) }
        scope.launchReporting("save the attachment") {
            val bytes = repository.getAttachmentData(attachment.id)
            if (bytes == null) {
                fail("${attachment.fileName} is no longer attached.")
                refresh()
                return@launchReporting
            }
            val out = File(target)
            val written = withContext(ioDispatcher) { runCatching { out.writeBytes(bytes) }.isSuccess }
            if (written) _uiState.update { it.copy(message = "Saved a copy as ${out.name}") }
            else fail("Couldn't save ${out.name}.")
        }
    }

    /** Opens an image attachment in the in-app preview. Other file types are only ever saved out. */
    fun openPreview(attachment: TransactionAttachment) {
        if (!isPreviewableImage(attachment.fileName)) return
        _uiState.update { it.copy(error = null, message = null) }
        scope.launchReporting("open the attachment") {
            val bytes = repository.getAttachmentData(attachment.id)
            if (bytes == null) {
                fail("${attachment.fileName} is no longer attached.")
                refresh()
                return@launchReporting
            }
            _uiState.update { it.copy(preview = AttachmentPreview(attachment, bytes)) }
        }
    }

    fun closePreview() = _uiState.update { it.copy(preview = null) }

    fun remove(attachment: TransactionAttachment) {
        _uiState.update { it.copy(error = null, message = null) }
        scope.launchReporting("remove the attachment") {
            repository.deleteAttachment(attachment.id)
            refresh(message = "Removed ${attachment.fileName}")
        }
    }

    fun cleanup() {
        scope.cancel()
    }
}
