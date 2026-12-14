package com.financeapp.data.repository

import com.financeapp.data.fileimport.CsvColumnRef
import com.financeapp.data.fileimport.CsvHeaders
import com.financeapp.data.fileimport.DateFormat
import com.financeapp.data.fileimport.SavedCsvLayout
import com.financeapp.db.schema.CsvLayouts
import com.financeapp.domain.repository.CsvLayoutRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update

class CsvLayoutRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : CsvLayoutRepository {
    private val changes = MutableStateFlow(0L)

    override fun observeLayouts(): Flow<List<SavedCsvLayout>> = changes.map { readAll() }.flowOn(ioDispatcher)

    override suspend fun getLayouts(): List<SavedCsvLayout> = withContext(ioDispatcher) { readAll() }

    private fun readAll(): List<SavedCsvLayout> = transaction(database) {
        CsvLayouts.selectAll().map { it.toDomain() }
    }.sortedWith(compareByDescending<SavedCsvLayout> { it.lastUsedAt }.thenByDescending { it.id })

    override suspend fun saveLayout(layout: SavedCsvLayout): Long {
        val id = withContext(ioDispatcher) {
            transaction(database) {
                // The signature is TEXT, so it is compared here rather than in SQL.
                val existing = CsvLayouts.selectAll()
                    .where { CsvLayouts.accountId eq layout.accountId.toInt() }
                    .firstOrNull { it[CsvLayouts.headerSignature] == layout.headerSignature }
                    ?.get(CsvLayouts.id)?.value
                if (existing != null) {
                    CsvLayouts.update({ CsvLayouts.id eq existing }) { it.fill(layout) }
                    existing.toLong()
                } else {
                    CsvLayouts.insertAndGetId { it.fill(layout) }.value.toLong()
                }
            }
        }
        changes.value++
        return id
    }

    override suspend fun deleteLayout(id: Long) {
        withContext(ioDispatcher) {
            transaction(database) { CsvLayouts.deleteWhere { CsvLayouts.id eq id.toInt() } }
        }
        changes.value++
    }

    private fun UpdateBuilder<*>.fill(layout: SavedCsvLayout) {
        this[CsvLayouts.accountId] = layout.accountId.toInt()
        this[CsvLayouts.headerSignature] = layout.headerSignature
        this[CsvLayouts.headers] = layout.headers.joinToString(CsvHeaders.SEPARATOR)
        this[CsvLayouts.dateHeader] = layout.date.header
        this[CsvLayouts.dateIndex] = layout.date.index
        this[CsvLayouts.descriptionHeader] = layout.description.header
        this[CsvLayouts.descriptionIndex] = layout.description.index
        put(CsvLayouts.amountHeader, CsvLayouts.amountIndex, layout.amount)
        put(CsvLayouts.debitHeader, CsvLayouts.debitIndex, layout.debit)
        put(CsvLayouts.creditHeader, CsvLayouts.creditIndex, layout.credit)
        put(CsvLayouts.memoHeader, CsvLayouts.memoIndex, layout.memo)
        this[CsvLayouts.splitDebitCredit] = layout.splitDebitCredit
        this[CsvLayouts.dateFormat] = layout.dateFormat.name
        this[CsvLayouts.flipSigns] = layout.flipSigns
        this[CsvLayouts.lastUsedAt] = layout.lastUsedAt
    }

    private fun UpdateBuilder<*>.put(header: Column<String?>, index: Column<Int?>, ref: CsvColumnRef?) {
        this[header] = ref?.header
        this[index] = ref?.index
    }

    private fun ResultRow.ref(header: Column<String?>, index: Column<Int?>): CsvColumnRef? {
        val h = this[header] ?: return null
        val i = this[index] ?: return null
        return CsvColumnRef(h, i)
    }

    private fun ResultRow.toDomain() = SavedCsvLayout(
        id = this[CsvLayouts.id].value.toLong(),
        accountId = this[CsvLayouts.accountId].value.toLong(),
        headerSignature = this[CsvLayouts.headerSignature],
        headers = this[CsvLayouts.headers].split(CsvHeaders.SEPARATOR),
        date = CsvColumnRef(this[CsvLayouts.dateHeader], this[CsvLayouts.dateIndex]),
        description = CsvColumnRef(this[CsvLayouts.descriptionHeader], this[CsvLayouts.descriptionIndex]),
        amount = ref(CsvLayouts.amountHeader, CsvLayouts.amountIndex),
        debit = ref(CsvLayouts.debitHeader, CsvLayouts.debitIndex),
        credit = ref(CsvLayouts.creditHeader, CsvLayouts.creditIndex),
        memo = ref(CsvLayouts.memoHeader, CsvLayouts.memoIndex),
        splitDebitCredit = this[CsvLayouts.splitDebitCredit],
        dateFormat = runCatching { DateFormat.valueOf(this[CsvLayouts.dateFormat]) }.getOrDefault(DateFormat.MM_DD_YYYY),
        flipSigns = this[CsvLayouts.flipSigns],
        lastUsedAt = this[CsvLayouts.lastUsedAt]
    )
}
