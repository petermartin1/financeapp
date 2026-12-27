package com.financeapp.domain.repository

import com.financeapp.data.fileimport.FileRecord
import com.financeapp.data.fileimport.SeenFile
import kotlinx.coroutines.flow.Flow

/** The watched folder, what was decided about each bank file, and which account a source's files go to (TODO 5.10). */
interface ImportedFileRepository {
    /** Emits on collection and again after each change. */
    val changes: Flow<Long>

    /** The watched folder's path; null when the feature is off. */
    suspend fun folder(): String?

    /** Watches [path] from now on. The [existing] files in it are never offered, unless something is already known about them. */
    suspend fun setFolder(path: String, existing: List<SeenFile>)

    suspend fun clearFolder()

    /** Every decided file, by fingerprint. */
    suspend fun records(): Map<String, FileRecord>

    suspend fun ignore(fingerprint: String, name: String)

    /**
     * Records that account [section] of the file's [sections] was imported into [accountId], with
     * [refusedRows] rows that couldn't be applied. [sourceKey]'s next files are for that account too.
     */
    suspend fun recordImport(
        fingerprint: String, name: String?, sourceKey: String?, accountId: Long, section: Int, sections: Int, refusedRows: Int
    )

    /** The account the files of [sourceKey] were last imported into; null when unknown. */
    suspend fun accountForSource(sourceKey: String): Long?
}
