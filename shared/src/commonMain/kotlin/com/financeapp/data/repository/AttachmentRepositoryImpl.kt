package com.financeapp.data.repository

import com.financeapp.db.schema.TransactionAttachments
import com.financeapp.domain.model.MAX_ATTACHMENT_BYTES
import com.financeapp.domain.model.TransactionAttachment
import com.financeapp.domain.model.formatFileSize
import com.financeapp.domain.repository.AttachmentRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.api.ExposedBlob
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Clock

class AttachmentRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Called after an attachment is added or removed, so the register's paperclips refresh (TODO 5.1). */
    private val onChanged: () -> Unit = {}
) : AttachmentRepository {

    override suspend fun getAttachments(transactionId: Long): List<TransactionAttachment> = withContext(ioDispatcher) {
        transaction(database) {
            TransactionAttachments
                .select(
                    TransactionAttachments.id, TransactionAttachments.transactionId, TransactionAttachments.fileName,
                    TransactionAttachments.sizeBytes, TransactionAttachments.createdAt
                )
                .where { TransactionAttachments.transactionId eq transactionId.toInt() }
                .orderBy(TransactionAttachments.id to SortOrder.ASC)
                .map {
                    TransactionAttachment(
                        id = it[TransactionAttachments.id].value.toLong(),
                        transactionId = it[TransactionAttachments.transactionId].value.toLong(),
                        fileName = it[TransactionAttachments.fileName],
                        sizeBytes = it[TransactionAttachments.sizeBytes],
                        createdAt = it[TransactionAttachments.createdAt]
                    )
                }
        }
    }

    override suspend fun addAttachment(transactionId: Long, fileName: String, data: ByteArray): Long {
        val name = fileName.trim().take(255)
        require(name.isNotEmpty()) { "An attachment needs a file name." }
        require(data.isNotEmpty()) { "$name is empty." }
        require(data.size <= MAX_ATTACHMENT_BYTES) { "$name is over the ${formatFileSize(MAX_ATTACHMENT_BYTES)} limit." }
        val id = withContext(ioDispatcher) {
            transaction(database) {
                TransactionAttachments.insertAndGetId {
                    it[TransactionAttachments.transactionId] = transactionId.toInt()
                    it[TransactionAttachments.fileName] = name
                    it[TransactionAttachments.sizeBytes] = data.size.toLong()
                    it[TransactionAttachments.data] = ExposedBlob(data)
                    it[TransactionAttachments.createdAt] = Clock.System.now().toEpochMilliseconds()
                }.value.toLong()
            }
        }
        onChanged()
        return id
    }

    override suspend fun getAttachmentData(id: Long): ByteArray? = withContext(ioDispatcher) {
        transaction(database) {
            TransactionAttachments.select(TransactionAttachments.data)
                .where { TransactionAttachments.id eq id.toInt() }
                .singleOrNull()
                ?.get(TransactionAttachments.data)
                ?.bytes
        }
    }

    override suspend fun deleteAttachment(id: Long) {
        withContext(ioDispatcher) {
            transaction(database) {
                TransactionAttachments.deleteWhere { TransactionAttachments.id eq id.toInt() }
            }
        }
        onChanged()
    }
}
