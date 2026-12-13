package com.financeapp.domain.repository

import com.financeapp.domain.model.SavedSearch
import kotlinx.coroutines.flow.Flow

/** Named register searches (TODO 5.4), kept in the encrypted database. */
interface SavedSearchRepository {
    /** Every saved search, sorted by name; emits on collection and again after each change. */
    fun observeSavedSearches(): Flow<List<SavedSearch>>

    /**
     * Stores [search] under its trimmed name; a search already saved under the same name (ignoring
     * case) is replaced. Returns the stored search's id. Throws if the name is blank or too long.
     */
    suspend fun saveSearch(search: SavedSearch): Long

    suspend fun deleteSearch(id: Long)
}
