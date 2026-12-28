package com.financeapp.ui.transactions

import com.financeapp.domain.model.MAX_ATTACHMENT_BYTES
import com.financeapp.domain.model.TransactionAttachment
import com.financeapp.domain.model.formatFileSize
import com.financeapp.domain.model.isPreviewableImage
import com.financeapp.domain.repository.AttachmentRepository
import com.financeapp.ui.error.AppErrorBus
import com.financeapp.ui.error.ErrorMessages
import com.financeapp.ui.launchReporting
import com.financeapp.ui.supervisedViewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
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
    val preview: AttachmentPreview? = null,
    /** A file drag is over the attachments area (TODO 5.1). */
    val isDropHover: Boolean = false,
    /** Files are being attached, from the button or a drop. */
    val isAdding: Boolean = false
)

/**
 * One transaction's attachments, e.g. receipts (TODO 5.5): attach a file, save a copy, remove one.
 * The file dialogs are injected so tests never open a window.
 */
class AttachmentsViewModel(
    private val repository: AttachmentRepository,
    private val chooseFile: () -> String? = { com.financeapp.chooseAttachmentPath() },
    private val chooseSavePath: (suggestedName: String) -> String? = { com.financeapp.chooseSavePath("Save Attachment", it) },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Hold off and release the idle auto-lock: a drop from another app is not "activity" to the timer. */
    private val beginBusy: () -> Unit = {},
    private val endBusy: () -> Unit = {}
) {
    private val scope = supervisedViewModelScope()
    private val _uiState = MutableStateFlow(AttachmentsUiState())
    val uiState: StateFlow<AttachmentsUiState> = _uiState.asStateFlow()

    private class PendingFile(val transactionId: Long, val path: String)
    private val pending = ArrayDeque<PendingFile>()
    private var loading: Job? = null
    private var closed = false

    fun load(transactionId: Long) {
        _uiState.value = AttachmentsUiState(transactionId = transactionId)
        loading = scope.launchReporting("load the attachments") { refresh() }
    }

    private suspend fun refresh(message: String? = null) {
        val list = repository.getAttachments(_uiState.value.transactionId)
        _uiState.update { it.copy(isLoading = false, attachments = list, message = message) }
    }

    private fun fail(message: String) = _uiState.update { it.copy(error = message, message = null) }

    /** Asks for a file and attaches it. */
    fun attach() {
        val path = chooseFile() ?: return
        attachFiles(listOf(path))
    }

    /**
     * Attaches the files at [paths] one at a time, from the button or a drop (TODO 5.1). Files that
     * arrive while others are still being added wait their turn, and one report covers them all: what
     * was attached, and a line for each file that was refused.
     */
    fun attachFiles(paths: List<String>) {
        if (paths.isEmpty() || closed) return
        val transactionId = _uiState.value.transactionId
        paths.forEach { pending.addLast(PendingFile(transactionId, it)) }
        if (_uiState.value.isAdding) return
        beginBusy()
        _uiState.update { it.copy(isAdding = true, error = null, message = null) }
        scope.launchReporting("attach the file") {
            loading?.join()
            val attached = mutableListOf<String>()
            val refused = mutableListOf<String>()
            while (pending.isNotEmpty()) {
                val next = pending.removeFirst()
                val name = File(next.path).name
                val refusal = attachOne(next.transactionId, File(next.path))
                if (refusal != null) {
                    refused += refusal
                } else {
                    attached += name
                    refresh()
                }
            }
            _uiState.update { state ->
                state.copy(
                    message = if (attached.isEmpty()) state.message else "Attached ${attached.joinToString(", ")}",
                    error = if (refused.isEmpty()) state.error else refused.joinToString("\n")
                )
            }
        }.invokeOnCompletion {
            pending.clear()
            _uiState.update { it.copy(isAdding = false) }
            endBusy()
            if (closed) scope.cancel()
        }
    }

    /** Attaches one file; null when it was stored, otherwise why it wasn't. Big files are refused unread. */
    private suspend fun attachOne(transactionId: Long, file: File): String? {
        val name = file.name
        val couldNotAttach = "Couldn't attach $name. Check that the file exists and isn't open elsewhere, then try again."
        return try {
            var refusal: String? = null
            val bytes: ByteArray? = withContext(ioDispatcher) {
                when {
                    file.isDirectory -> {
                        refusal = "$name is a folder. Attach the files inside it instead."
                        null
                    }
                    !file.isFile -> null
                    file.length() > MAX_ATTACHMENT_BYTES -> {
                        refusal = "$name is over the ${formatFileSize(MAX_ATTACHMENT_BYTES)} limit. Try a smaller scan or photo."
                        null
                    }
                    else -> runCatching { file.readBytes() }.getOrNull()
                }
            }
            if (bytes == null) return refusal ?: "Couldn't read $name."
            repository.addAttachment(transactionId, name, bytes)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            ErrorMessages.describe(e, couldNotAttach)
        } catch (e: Exception) {
            // Also reported like any other failure, so it reaches the crash log. That log is plain text:
            // it gets the failure's type and stack only, never a message, which may hold the file's
            // name or path.
            val reason = ErrorMessages.describe(e, "Please try again.")
            AppErrorBus.report("Couldn't attach a file. Please try again.", Exception(e.javaClass.name).also { it.stackTrace = e.stackTrace })
            "Couldn't attach $name. $reason"
        }
    }

    fun setDropHover(over: Boolean) = _uiState.update { it.copy(isDropHover = over) }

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

    /** The dialog is gone. Files already handed over are still attached before the scope stops. */
    fun cleanup() {
        closed = true
        if (!_uiState.value.isAdding) scope.cancel()
    }
}
