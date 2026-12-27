package com.financeapp.data.repository

import com.financeapp.data.fileimport.FileOutcome
import com.financeapp.data.fileimport.FileRecord
import com.financeapp.data.fileimport.SeenFile
import com.financeapp.db.schema.ImportSources
import com.financeapp.db.schema.ImportedFiles
import com.financeapp.db.schema.WatchedFolders
import com.financeapp.domain.repository.ImportedFileRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock

class ImportedFileRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ImportedFileRepository {
    private val changeCount = MutableStateFlow(0L)
    override val changes: Flow<Long> = changeCount

    private suspend fun write(block: () -> Unit) {
        withContext(ioDispatcher) { transaction(database) { block() } }
        changeCount.value++
    }

    override suspend fun folder(): String? = withContext(ioDispatcher) {
        transaction(database) { WatchedFolders.selectAll().firstOrNull()?.get(WatchedFolders.path) }
    }

    override suspend fun setFolder(path: String, existing: List<SeenFile>) = write {
        WatchedFolders.deleteAll()
        WatchedFolders.insert { it[WatchedFolders.path] = path }
        val known = readRecords().keys
        for (file in existing.distinctBy { it.fingerprint }) {
            if (file.fingerprint !in known) save(file.fingerprint, file.name, FileRecord(FileOutcome.EXISTING))
        }
    }

    override suspend fun clearFolder() = write { WatchedFolders.deleteAll() }

    override suspend fun records(): Map<String, FileRecord> = withContext(ioDispatcher) {
        transaction(database) { readRecords() }
    }

    override suspend fun ignore(fingerprint: String, name: String) = write {
        save(fingerprint, name, (find(fingerprint) ?: FileRecord(FileOutcome.IGNORED)).copy(outcome = FileOutcome.IGNORED))
    }

    override suspend fun recordImport(
        fingerprint: String, name: String?, sourceKey: String?, accountId: Long, section: Int, sections: Int, refusedRows: Int
    ) = write {
        val before = find(fingerprint)?.sectionsDone.orEmpty()
        val done = if (refusedRows == 0) before + section else before - section
        val outcome = if (done.size >= sections) FileOutcome.IMPORTED else FileOutcome.PARTIAL
        save(fingerprint, name, FileRecord(outcome, done, sections, refusedRows))
        if (sourceKey != null) {
            val updated = ImportSources.update({ ImportSources.sourceKey eq sourceKey }) { it[ImportSources.accountId] = accountId.toInt() }
            if (updated == 0) ImportSources.insert {
                it[ImportSources.sourceKey] = sourceKey
                it[ImportSources.accountId] = accountId.toInt()
            }
        }
    }

    override suspend fun accountForSource(sourceKey: String): Long? = withContext(ioDispatcher) {
        transaction(database) {
            ImportSources.selectAll().where { ImportSources.sourceKey eq sourceKey }.firstOrNull()
                ?.get(ImportSources.accountId)?.value?.toLong()
        }
    }

    private fun readRecords(): Map<String, FileRecord> =
        ImportedFiles.selectAll().associate { it[ImportedFiles.fingerprint] to it.toRecord() }

    private fun find(fingerprint: String): FileRecord? =
        ImportedFiles.selectAll().where { ImportedFiles.fingerprint eq fingerprint }.firstOrNull()?.toRecord()

    private fun save(fingerprint: String, name: String?, record: FileRecord) {
        val done = record.sectionsDone.sorted().joinToString(",")
        val now = Clock.System.now().toEpochMilliseconds()
        val updated = ImportedFiles.update({ ImportedFiles.fingerprint eq fingerprint }) {
            if (name != null) it[ImportedFiles.name] = name
            it[ImportedFiles.outcome] = record.outcome.name
            it[ImportedFiles.sectionsDone] = done
            it[ImportedFiles.sectionCount] = record.sectionCount
            it[ImportedFiles.refusedRows] = record.refusedRows
            it[ImportedFiles.decidedAt] = now
        }
        if (updated == 0) ImportedFiles.insert {
            it[ImportedFiles.fingerprint] = fingerprint
            it[ImportedFiles.name] = name
            it[ImportedFiles.outcome] = record.outcome.name
            it[ImportedFiles.sectionsDone] = done
            it[ImportedFiles.sectionCount] = record.sectionCount
            it[ImportedFiles.refusedRows] = record.refusedRows
            it[ImportedFiles.decidedAt] = now
        }
    }

    private fun ResultRow.toRecord() = FileRecord(
        outcome = FileOutcome.valueOf(this[ImportedFiles.outcome]),
        sectionsDone = this[ImportedFiles.sectionsDone].split(',').mapNotNull { it.toIntOrNull() }.toSet(),
        sectionCount = this[ImportedFiles.sectionCount],
        refusedRows = this[ImportedFiles.refusedRows]
    )
}
