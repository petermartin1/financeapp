package com.financeapp.data.repository

import com.financeapp.db.schema.DetectedSubscriptions
import com.financeapp.db.schema.PayeeAliases
import com.financeapp.db.schema.Payees
import com.financeapp.db.schema.ScheduledTransactions
import com.financeapp.db.schema.TransactionTemplates
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.PayeeWithStats
import com.financeapp.domain.repository.PayeeRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class PayeeRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    // Called after writes that rewrite transaction rows (delete/merge), so transaction-derived
    // views refresh instead of showing stale names/categories (M18). Wired to
    // TransactionRepository.notifyTransactionsChanged in Koin.
    private val onTransactionsChanged: () -> Unit = {}
) : PayeeRepository {

    // Trigger for reactive payee updates
    private val payeeRefreshTrigger = MutableStateFlow(0L)

    override fun notifyPayeesChanged() {
        payeeRefreshTrigger.value += 1
    }

    override fun getAllPayees(): Flow<List<Payee>> =
        payeeRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    Payees.selectAll()
                        .orderBy(Payees.name to SortOrder.ASC)
                        .map { it.toDomain() }
                }
            }
        }

    override fun getPayeesWithStats(): Flow<List<PayeeWithStats>> =
        payeeRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    val transactionCount = Transactions.id.count()

                    Payees
                        .leftJoin(Transactions, { Payees.id }, { Transactions.payeeId })
                        .select(Payees.columns + transactionCount)
                        .groupBy(Payees.id)
                        .orderBy(Payees.name to SortOrder.ASC)
                        .map { row ->
                            PayeeWithStats(
                                payee = Payee(
                                    id = row[Payees.id].value.toLong(),
                                    name = row[Payees.name],
                                    defaultCategoryId = row[Payees.defaultCategoryId]?.value?.toLong()
                                ),
                                transactionCount = row[transactionCount]
                            )
                        }
                }
            }
        }

    override suspend fun getPayeeById(id: Long): Payee? = withContext(ioDispatcher) {
        transaction(database) {
            Payees.selectAll().where { Payees.id eq id.toInt() }
                .singleOrNull()
                ?.toDomain()
        }
    }

    // Names are unique ignoring case and surrounding spaces (TODO 0.34). Older databases may still
    // hold variants until PayeeNameUniqueMigration merges them, so the lowest id wins deterministically.
    override suspend fun getPayeeByName(name: String): Payee? = withContext(ioDispatcher) {
        transaction(database) { findPayeeByNameKey(name)?.toDomain() }
    }

    override suspend fun getPayeesByNames(names: List<String>): Map<String, Payee> = withContext(ioDispatcher) {
        if (names.isEmpty()) return@withContext emptyMap()

        transaction(database) {
            val lowercaseNames = names.map { it.lowercase() }
            Payees
                .selectAll().where { Payees.name.lowerCase() inList lowercaseNames }
                .map { it.toDomain() }
                .associateBy { it.name.lowercase() }
        }
    }

    /** Inserts [payee], or returns the id of the payee that already has its name ignoring case and spaces. */
    override suspend fun insertPayee(payee: Payee): Long = withContext(ioDispatcher) {
        val id = transaction(database) { insertOrFindPayee(payee) }
        notifyPayeesChanged()
        id
    }

    private fun insertOrFindPayee(payee: Payee): Long =
        findPayeeByNameKey(clipPayeeName(payee.name))?.let { it[Payees.id].value.toLong() }
            ?: Payees.insert {
                it[name] = clipPayeeName(payee.name)
                it[defaultCategoryId] = payee.defaultCategoryId?.toInt()
            }[Payees.id].value.toLong()

    private fun findPayeeByNameKey(name: String): ResultRow? =
        Payees.selectAll().where { Payees.name.trim().lowerCase() eq payeeNameKey(name) }
            .orderBy(Payees.id to SortOrder.ASC)
            .firstOrNull()

    override suspend fun batchInsertPayees(payees: List<Payee>): Map<String, Long> = withContext(ioDispatcher) {
        if (payees.isEmpty()) return@withContext emptyMap()

        val result = transaction(database) {
            payees.associate { payee -> payee.name.lowercase() to insertOrFindPayee(payee) }
        }
        notifyPayeesChanged()
        result
    }

    override suspend fun updatePayee(payee: Payee): Unit = withContext(ioDispatcher) {
        transaction(database) {
            val clash = Payees.selectAll().where {
                (Payees.name.trim().lowerCase() eq payeeNameKey(payee.name)) and (Payees.id neq payee.id.toInt())
            }.firstOrNull()
            if (clash != null) throw DuplicatePayeeNameException(clash[Payees.name])
            Payees.update({ Payees.id eq payee.id.toInt() }) {
                it[name] = payee.name.trim()
                it[defaultCategoryId] = payee.defaultCategoryId?.toInt()
            }
        }
        notifyPayeesChanged()
    }

    override suspend fun deletePayee(id: Long): Unit = withContext(ioDispatcher) {
        transaction(database) {
            // Nullify payee references in transactions
            Transactions.update({ Transactions.payeeId eq id.toInt() }) {
                it[payeeId] = null
            }
            // Nullify payee references in scheduled transactions
            ScheduledTransactions.update({ ScheduledTransactions.payeeId eq id.toInt() }) {
                it[payeeId] = null
            }
            // Nullify payee references in templates
            TransactionTemplates.update({ TransactionTemplates.payeeId eq id.toInt() }) {
                it[payeeId] = null
            }
            // Delete payee aliases
            PayeeAliases.deleteWhere { PayeeAliases.canonicalPayeeId eq id.toInt() }
            // Nullify payee references in detected subscriptions (name-keyed rows survive independently)
            DetectedSubscriptions.update({ DetectedSubscriptions.payeeId eq id.toInt() }) {
                it[payeeId] = null
            }
            // Delete the payee
            Payees.deleteWhere { Payees.id eq id.toInt() }
        }
        notifyPayeesChanged()
        onTransactionsChanged()
    }

    override suspend fun mergePayees(sourceId: Long, targetId: Long): Unit = withContext(ioDispatcher) {
        // Merging a payee into itself would reassign references and then delete the payee.
        if (sourceId == targetId) return@withContext
        transaction(database) { mergePayeeRows(sourceId.toInt(), targetId.toInt()) }
        notifyPayeesChanged()
        onTransactionsChanged()
    }

    private fun ResultRow.toDomain(): Payee {
        return Payee(
            id = this[Payees.id].value.toLong(),
            name = this[Payees.name],
            defaultCategoryId = this[Payees.defaultCategoryId]?.value?.toLong()
        )
    }
}

/** The most characters a payee's name can have (its column's size). */
private const val MAX_PAYEE_NAME_LENGTH = 255

/** [name] as it is stored for a new payee: trimmed, and cut to what the database can hold. */
fun clipPayeeName(name: String): String = name.trim().take(MAX_PAYEE_NAME_LENGTH).trim()

/** The key payee names are unique by: case and surrounding spaces don't count (TODO 0.34). */
fun payeeNameKey(name: String): String = name.trim().lowercase()

/** Thrown when a payee would be renamed to a name another payee already has (ignoring case and spaces). */
class DuplicatePayeeNameException(existingName: String) :
    IllegalArgumentException("A payee named \"$existingName\" already exists. Use Merge to combine them.")

/**
 * Repoints every reference from payee [sourceId] to [targetId] and deletes the source. Must run
 * inside a transaction; used by [PayeeRepositoryImpl.mergePayees] and PayeeNameUniqueMigration.
 */
internal fun mergePayeeRows(sourceId: Int, targetId: Int) {
    // Update all transactions from source payee to target payee
    Transactions.update({ Transactions.payeeId eq sourceId }) {
        it[payeeId] = targetId
    }
    // Update scheduled transactions
    ScheduledTransactions.update({ ScheduledTransactions.payeeId eq sourceId }) {
        it[payeeId] = targetId
    }
    // Update transaction templates
    TransactionTemplates.update({ TransactionTemplates.payeeId eq sourceId }) {
        it[payeeId] = targetId
    }
    // Update payee aliases to point to target payee
    PayeeAliases.update({ PayeeAliases.canonicalPayeeId eq sourceId }) {
        it[canonicalPayeeId] = targetId
    }
    // Detected subscriptions FK-reference the payee and are keyed "payee:<id>". If the target
    // already has one, it wins and the source's row is dropped; otherwise the source's row is
    // re-keyed onto the target so the user's confirm/dismiss/bridge state survives the merge.
    val targetHasSubscription = DetectedSubscriptions
        .selectAll().where { DetectedSubscriptions.payeeId eq targetId }
        .any()
    if (targetHasSubscription) {
        DetectedSubscriptions.deleteWhere { DetectedSubscriptions.payeeId eq sourceId }
    } else {
        DetectedSubscriptions.update({ DetectedSubscriptions.payeeId eq sourceId }) {
            it[payeeId] = targetId
            it[matchKey] = "payee:$targetId"
        }
    }
    // Delete source payee
    Payees.deleteWhere { Payees.id eq sourceId }
}
