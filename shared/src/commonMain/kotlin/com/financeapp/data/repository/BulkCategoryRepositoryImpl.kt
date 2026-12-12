package com.financeapp.data.repository

import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.repository.BulkCategoryRepository
import com.financeapp.domain.repository.TransactionRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class BulkCategoryRepositoryImpl(
    private val database: Database,
    private val transactionRepository: TransactionRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : BulkCategoryRepository {

    override suspend fun applyCategories(assignments: Map<Long, Long>): Int {
        if (assignments.isEmpty()) return 0
        val changed = withContext(ioDispatcher) {
            transaction(database) {
                val txnIds = assignments.keys.map { it.toInt() }
                val liveCategories = Categories.select(Categories.id)
                    .where { Categories.id inList assignments.values.distinct().map { it.toInt() } }
                    .map { it[Categories.id].value.toLong() }
                    .toSet()
                val splitTxns = SplitItems.select(SplitItems.transactionId)
                    .where { SplitItems.transactionId inList txnIds }
                    .map { it[SplitItems.transactionId].value.toLong() }
                    .toSet()
                val now = Clock.System.now().toEpochMilliseconds()
                var count = 0
                for ((txnId, categoryId) in assignments) {
                    if (categoryId !in liveCategories || txnId in splitTxns) continue
                    count += Transactions.update({
                        (Transactions.id eq txnId.toInt()) and
                            Transactions.categoryId.isNull() and
                            Transactions.transferId.isNull()
                    }) {
                        it[Transactions.categoryId] = categoryId.toInt()
                        it[Transactions.updatedAt] = now
                    }
                }
                count
            }
        }
        if (changed > 0) transactionRepository.notifyTransactionsChanged()
        return changed
    }
}
