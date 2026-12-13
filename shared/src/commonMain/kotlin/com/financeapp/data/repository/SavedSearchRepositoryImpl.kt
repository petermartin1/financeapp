package com.financeapp.data.repository

import com.financeapp.db.schema.SavedSearches
import com.financeapp.domain.model.SavedSearch
import com.financeapp.domain.repository.SavedSearchRepository
import com.financeapp.domain.time.toCalendarDate
import com.financeapp.domain.time.toStoredMillis
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update

class SavedSearchRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : SavedSearchRepository {
    private val changes = MutableStateFlow(0L)

    override fun observeSavedSearches(): Flow<List<SavedSearch>> = changes.map {
        transaction(database) {
            SavedSearches.selectAll().map { it.toDomain() }.sortedBy { it.name.lowercase() }
        }
    }.flowOn(ioDispatcher)

    override suspend fun saveSearch(search: SavedSearch): Long {
        val name = search.name.trim()
        require(name.isNotEmpty()) { "A saved search needs a name" }
        require(name.length <= SavedSearch.MAX_NAME_LENGTH) {
            "A saved search name can be at most ${SavedSearch.MAX_NAME_LENGTH} characters"
        }
        val id = withContext(ioDispatcher) {
            transaction(database) {
                val existing = SavedSearches.selectAll()
                    .firstOrNull { it[SavedSearches.name].equals(name, ignoreCase = true) }
                    ?.get(SavedSearches.id)?.value
                if (existing != null) {
                    SavedSearches.update({ SavedSearches.id eq existing }) { it.fill(search, name) }
                    existing.toLong()
                } else {
                    SavedSearches.insertAndGetId { it.fill(search, name) }.value.toLong()
                }
            }
        }
        changes.value++
        return id
    }

    override suspend fun deleteSearch(id: Long) {
        withContext(ioDispatcher) {
            transaction(database) { SavedSearches.deleteWhere { SavedSearches.id eq id.toInt() } }
        }
        changes.value++
    }

    private fun UpdateBuilder<*>.fill(search: SavedSearch, name: String) {
        this[SavedSearches.name] = name
        this[SavedSearches.query] = search.query
        this[SavedSearches.categoryId] = search.categoryId
        this[SavedSearches.showCleared] = search.showCleared
        this[SavedSearches.showUncleared] = search.showUncleared
        this[SavedSearches.minAmount] = search.minAmount
        this[SavedSearches.maxAmount] = search.maxAmount
        this[SavedSearches.startDate] = search.startDate?.toStoredMillis()
        this[SavedSearches.endDate] = search.endDate?.toStoredMillis()
    }

    private fun ResultRow.toDomain() = SavedSearch(
        id = this[SavedSearches.id].value.toLong(),
        name = this[SavedSearches.name],
        query = this[SavedSearches.query],
        categoryId = this[SavedSearches.categoryId],
        showCleared = this[SavedSearches.showCleared],
        showUncleared = this[SavedSearches.showUncleared],
        minAmount = this[SavedSearches.minAmount],
        maxAmount = this[SavedSearches.maxAmount],
        startDate = this[SavedSearches.startDate]?.toCalendarDate(),
        endDate = this[SavedSearches.endDate]?.toCalendarDate()
    )
}
