package com.financeapp.test

import com.financeapp.data.fileimport.ImportRepository
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.PayeeMatchingRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.PreferencesRepositoryImpl
import com.financeapp.data.repository.PreferencesStore
import com.financeapp.data.repository.ScheduledTransactionRepositoryImpl
import com.financeapp.data.repository.SubscriptionRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.db.schema.PayeeAliases
import com.financeapp.db.schema.Payees
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.TransactionTags
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.matching.PayeeMatcher
import com.financeapp.domain.service.SubscriptionScanService
import com.financeapp.domain.subscriptions.SubscriptionDetector
import kotlinx.coroutines.CoroutineDispatcher
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/** In-memory [PreferencesStore] for tests. */
class InMemoryPreferencesStore : PreferencesStore {
    private val map = mutableMapOf<String, String>()
    override suspend fun getString(key: String): String? = map[key]
    override suspend fun putString(key: String, value: String) { map[key] = value }
    override suspend fun remove(key: String) { map.remove(key) }
}

/**
 * The real import stack (repositories + [ImportRepository]) over [database], with every repository
 * running on [dispatcher] so tests driven by a test dispatcher are deterministic.
 */
class ImportTestStack(val database: Database, dispatcher: CoroutineDispatcher) {
    val transactionRepository = TransactionRepositoryImpl(database, dispatcher)
    val payeeRepository = PayeeRepositoryImpl(database, dispatcher)
    val accountRepository = AccountRepositoryImpl(database, dispatcher)
    val categoryRepository = CategoryRepositoryImpl(database, dispatcher)
    val tagRepository = TagRepositoryImpl(database, dispatcher)
    val payeeMatcher = PayeeMatcher()
    val payeeMatchingRepository = PayeeMatchingRepositoryImpl(database, payeeMatcher, dispatcher)
    val subscriptionRepository = SubscriptionRepositoryImpl(
        database,
        transactionRepository,
        ScheduledTransactionRepositoryImpl(database, dispatcher),
        SubscriptionDetector(),
        dispatcher
    )
    val importRepository = ImportRepository(
        transactionRepository = transactionRepository,
        payeeRepository = payeeRepository,
        accountRepository = accountRepository,
        payeeMatchingRepository = payeeMatchingRepository,
        tagRepository = tagRepository,
        database = database,
        subscriptionScanService = SubscriptionScanService(
            subscriptionRepository,
            PreferencesRepositoryImpl(InMemoryPreferencesStore())
        ),
        payeeMatcher = payeeMatcher,
        ioDispatcher = dispatcher
    )
}

/** A stored transaction row as tests need to see it (read straight from the table). */
data class StoredTxn(
    val id: Long,
    val accountId: Long,
    val amount: Long,
    val payeeName: String?,
    val categoryId: Long?,
    val memo: String?,
    val checkNumber: String?,
    val importedName: String?,
    val importId: String?
)

fun Database.storedTransactions(): List<StoredTxn> = transaction(this) {
    val payeeNames = Payees.selectAll().associate { it[Payees.id].value.toLong() to it[Payees.name] }
    Transactions.selectAll().orderBy(Transactions.id).map {
        StoredTxn(
            id = it[Transactions.id].value.toLong(),
            accountId = it[Transactions.accountId].value.toLong(),
            amount = it[Transactions.amount],
            payeeName = it[Transactions.payeeId]?.value?.toLong()?.let { id -> payeeNames[id] },
            categoryId = it[Transactions.categoryId]?.value?.toLong(),
            memo = it[Transactions.memo],
            checkNumber = it[Transactions.checkNumber],
            importedName = it[Transactions.importedName],
            importId = it[Transactions.importId]
        )
    }
}

fun Database.payeeNames(): List<String> = transaction(this) {
    Payees.selectAll().map { it[Payees.name] }.sorted()
}

fun Database.aliasNames(): List<String> = transaction(this) {
    PayeeAliases.selectAll().map { it[PayeeAliases.aliasName] }.sorted()
}

fun Database.splitAmounts(transactionId: Long): List<Long> = transaction(this) {
    SplitItems.selectAll().where { SplitItems.transactionId eq transactionId.toInt() }.map { it[SplitItems.amount] }
}

fun Database.tagIdsOf(transactionId: Long): List<Long> = transaction(this) {
    TransactionTags.selectAll().where { TransactionTags.transactionId eq transactionId.toInt() }
        .map { it[TransactionTags.tagId].value.toLong() }.sorted()
}
