package com.financeapp.domain.repository

import com.financeapp.domain.model.TransactionAttachment

/** Files attached to transactions (TODO 5.5), stored in the encrypted database. */
interface AttachmentRepository {
    /** The transaction's attachments, oldest first, without their bytes. */
    suspend fun getAttachments(transactionId: Long): List<TransactionAttachment>

    /**
     * Stores [data] as an attachment of the transaction and returns its id. Throws
     * IllegalArgumentException for an empty file, a blank name, or a file over MAX_ATTACHMENT_BYTES.
     */
    suspend fun addAttachment(transactionId: Long, fileName: String, data: ByteArray): Long

    /** The attachment's bytes, or null if it no longer exists. */
    suspend fun getAttachmentData(id: Long): ByteArray?

    suspend fun deleteAttachment(id: Long)
}
