package com.financeapp.domain.repository

import com.financeapp.data.fileimport.SavedCsvLayout
import kotlinx.coroutines.flow.Flow

/** Saved CSV column layouts, one per (account, header signature), kept in the encrypted database. */
interface CsvLayoutRepository {
    /** Every saved layout, most recently used first; emits on collection and again after each change. */
    fun observeLayouts(): Flow<List<SavedCsvLayout>>

    /** Every saved layout, most recently used first. */
    suspend fun getLayouts(): List<SavedCsvLayout>

    /**
     * Stores [layout]; one already saved for the same account and header signature is replaced.
     * Returns the stored layout's id.
     */
    suspend fun saveLayout(layout: SavedCsvLayout): Long

    suspend fun deleteLayout(id: Long)
}
