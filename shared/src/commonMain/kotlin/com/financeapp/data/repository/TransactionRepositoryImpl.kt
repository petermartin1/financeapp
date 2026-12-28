package com.financeapp.data.repository

import com.financeapp.domain.time.toCalendarDate
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.db.schema.Accounts
import com.financeapp.db.tradeMemoSymbol
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.DeletedTradeRows
import com.financeapp.db.schema.LotSales
import com.financeapp.db.schema.Payees
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.TransactionAttachments
import com.financeapp.db.schema.Tags
import com.financeapp.db.schema.TransactionTags
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.AmountEditContext
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionWithDetails
import com.financeapp.domain.reporting.expandSpendingLines
import com.financeapp.domain.repository.TransactionRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlinx.datetime.DateTimeUnit
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class TransactionRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : TransactionRepository {

    // Trigger for reactive transaction updates
    private val transactionRefreshTrigger = MutableStateFlow(0L)

    override fun notifyTransactionsChanged() {
        transactionRefreshTrigger.value += 1
    }

    override val transactionChanges: Flow<Long> get() = transactionRefreshTrigger

    override fun getTransactionsByAccount(accountId: Long): Flow<List<Transaction>> =
        transactionRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    Transactions
                        .selectAll().where { Transactions.accountId eq accountId.toInt() }
                        .orderBy(Transactions.date to SortOrder.DESC, Transactions.id to SortOrder.DESC)
                        .map { it.toDomain() }
                }
            }
        }

    override fun getTransactionsWithDetailsByAccount(accountId: Long): Flow<List<TransactionWithDetails>> =
        transactionRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    // Fetch everything in a single transaction for speed
                    val transactions = Transactions
                        .selectAll().where { Transactions.accountId eq accountId.toInt() }
                        .orderBy(Transactions.date to SortOrder.DESC, Transactions.id to SortOrder.DESC)
                        .map { it.toDomain() }

                    // Fetch lookup tables once
                    val payees = Payees.selectAll().associate { it[Payees.id].value.toLong() to it[Payees.name] }
                    val categories = Categories.selectAll().associate { it[Categories.id].value.toLong() to it[Categories.name] }
                    val splits = splitCategoryNames()
                    val attachedIds = attachedTransactionIds()
                    val accountName = Accounts.selectAll().where { Accounts.id eq accountId.toInt() }
                        .singleOrNull()
                        ?.get(Accounts.name) ?: ""

                    // Map to details
                    transactions.map { txn ->
                        TransactionWithDetails(
                            transaction = txn,
                            payeeName = txn.payeeId?.let { payees[it] },
                            categoryName = txn.categoryId?.let { categories[it] },
                            accountName = accountName,
                            isSplit = txn.id in splits,
                            splitCategoryNames = splits[txn.id].orEmpty(),
                            hasAttachments = txn.id in attachedIds
                        )
                    }
                }
            }
        }

    override fun getAllTransactionsWithDetails(): Flow<List<TransactionWithDetails>> =
        transactionRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    // Fetch all transactions
                    val transactions = Transactions
                        .selectAll()
                        .orderBy(Transactions.date to SortOrder.DESC, Transactions.id to SortOrder.DESC)
                        .map { it.toDomain() }

                    // Fetch lookup tables once
                    val payees = Payees.selectAll().associate { it[Payees.id].value.toLong() to it[Payees.name] }
                    val categories = Categories.selectAll().associate { it[Categories.id].value.toLong() to it[Categories.name] }
                    val splits = splitCategoryNames()
                    val attachedIds = attachedTransactionIds()
                    val accounts = Accounts.selectAll().associate { it[Accounts.id].value.toLong() to it[Accounts.name] }

                    // Map to details
                    transactions.map { txn ->
                        TransactionWithDetails(
                            transaction = txn,
                            payeeName = txn.payeeId?.let { payees[it] },
                            categoryName = txn.categoryId?.let { categories[it] },
                            accountName = accounts[txn.accountId] ?: "",
                            isSplit = txn.id in splits,
                            splitCategoryNames = splits[txn.id].orEmpty(),
                            hasAttachments = txn.id in attachedIds
                        )
                    }
                }
            }
        }

    override fun getTransactionsByDateRange(
        startDate: LocalDate,
        endDate: LocalDate
    ): Flow<List<Transaction>> = transactionRefreshTrigger.map { _ ->
        val startMillis = startDate.toStoredMillis()
        val endMillis = endDate.plus(1, DateTimeUnit.DAY).toStoredMillis() - 1

        withContext(ioDispatcher) {
            transaction(database) {
                Transactions
                    .selectAll().where { (Transactions.date greaterEq startMillis) and (Transactions.date lessEq endMillis) }
                    .orderBy(Transactions.date to SortOrder.DESC, Transactions.id to SortOrder.DESC)
                    .map { it.toDomain() }
            }
        }
    }

    override fun getTransactionsWithDetailsByDateRange(
        startDate: LocalDate,
        endDate: LocalDate
    ): Flow<List<TransactionWithDetails>> = transactionRefreshTrigger.map { _ ->
        val startMillis = startDate.toStoredMillis()
        val endMillis = endDate.plus(1, DateTimeUnit.DAY).toStoredMillis() - 1

        withContext(ioDispatcher) {
            transaction(database) {
                val transactions = Transactions
                    .selectAll().where { (Transactions.date greaterEq startMillis) and (Transactions.date lessEq endMillis) }
                    .orderBy(Transactions.date to SortOrder.DESC, Transactions.id to SortOrder.DESC)
                    .map { it.toDomain() }

                val payees = Payees.selectAll().associate { it[Payees.id].value.toLong() to it[Payees.name] }
                val categories = Categories.selectAll().associate { it[Categories.id].value.toLong() to it[Categories.name] }
                val splits = splitCategoryNames()
                val attachedIds = attachedTransactionIds()
                val accounts = Accounts.selectAll().associate { it[Accounts.id].value.toLong() to it[Accounts.name] }

                transactions.map { txn ->
                    TransactionWithDetails(
                        transaction = txn,
                        payeeName = txn.payeeId?.let { payees[it] },
                        categoryName = txn.categoryId?.let { categories[it] },
                        accountName = accounts[txn.accountId] ?: "",
                        isSplit = txn.id in splits,
                        splitCategoryNames = splits[txn.id].orEmpty(),
                        hasAttachments = txn.id in attachedIds
                    )
                }
            }
        }
    }

    override fun getTransactionsByCategory(categoryId: Long): Flow<List<Transaction>> =
        transactionRefreshTrigger.map { _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    Transactions
                        .selectAll().where { Transactions.categoryId eq categoryId.toInt() }
                        .orderBy(Transactions.date to SortOrder.DESC)
                        .map { it.toDomain() }
                }
            }
        }

    override suspend fun getTransactionById(id: Long): Transaction? = withContext(ioDispatcher) {
        transaction(database) {
            Transactions.selectAll().where { Transactions.id eq id.toInt() }
                .singleOrNull()
                ?.toDomain()
        }
    }

    override suspend fun insertTransaction(transaction: Transaction): Long = withContext(ioDispatcher) {
        val id = org.jetbrains.exposed.v1.jdbc.transactions.transaction(database) { insertRow(transaction, Clock.System.now().toEpochMilliseconds()) }
        notifyTransactionsChanged()
        id
    }

    override suspend fun insertTransactionWithDetails(
        transaction: Transaction,
        tagIds: List<Long>,
        splits: List<SplitItem>
    ): Long = withContext(ioDispatcher) {
        val id = org.jetbrains.exposed.v1.jdbc.transactions.transaction(database) {
            val id = insertRow(transaction, Clock.System.now().toEpochMilliseconds())
            if (tagIds.isNotEmpty()) writeTransactionTags(id, tagIds)
            if (splits.isNotEmpty()) writeTransactionSplits(id, splits.map { it.copy(transactionId = id) })
            id
        }
        notifyTransactionsChanged()
        id
    }

    private fun insertRow(transaction: Transaction, now: Long): Long {
        val dateMillis = transaction.date.toStoredMillis()
        return Transactions.insert {
            it[accountId] = transaction.accountId.toInt()
            it[date] = dateMillis
            it[amount] = transaction.amount
            it[payeeId] = transaction.payeeId?.toInt()
            it[categoryId] = transaction.categoryId?.toInt()
            it[memo] = transaction.memo
            it[checkNumber] = transaction.checkNumber
            it[importedName] = transaction.importedName
            it[isCleared] = transaction.isCleared
            it[isReconciled] = transaction.isReconciled
            it[transferId] = transaction.transferId?.toInt()
            it[importId] = transaction.importId
            it[transactionType] = transaction.transactionType
            it[sic] = transaction.sic
            it[createdAt] = now
            it[updatedAt] = now
        }[Transactions.id].value.toLong()
    }

    override suspend fun batchInsertTransactions(transactions: List<Transaction>): List<Long> = withContext(ioDispatcher) {
        if (transactions.isEmpty()) return@withContext emptyList()

        val now = Clock.System.now().toEpochMilliseconds()

        val ids = transaction(database) {
            transactions.map { transaction ->
                try {
                    val dateMillis = transaction.date.toStoredMillis()

                    Transactions.insert {
                        it[accountId] = transaction.accountId.toInt()
                        it[date] = dateMillis
                        it[amount] = transaction.amount
                        it[payeeId] = transaction.payeeId?.toInt()
                        it[categoryId] = transaction.categoryId?.toInt()
                        it[memo] = transaction.memo
                        it[checkNumber] = transaction.checkNumber
                        it[importedName] = transaction.importedName
                        it[isCleared] = transaction.isCleared
                        it[isReconciled] = transaction.isReconciled
                        it[transferId] = transaction.transferId?.toInt()
                        it[importId] = transaction.importId
                        it[transactionType] = transaction.transactionType
                        it[sic] = transaction.sic
                        it[createdAt] = now
                        it[updatedAt] = now
                    }[Transactions.id].value.toLong()
                } catch (e: Exception) {
                    println("Failed to insert transaction with importId=${transaction.importId}: ${e.message}")
                    throw e
                }
            }
        }
        notifyTransactionsChanged()
        ids
    }

    override suspend fun updateTransaction(transaction: Transaction): Unit = withContext(ioDispatcher) {
        org.jetbrains.exposed.v1.jdbc.transactions.transaction(database) { updateRow(transaction) }
        notifyTransactionsChanged()
    }

    override suspend fun saveTransactionEdit(
        transaction: Transaction,
        tagIds: List<Long>,
        splits: List<SplitItem>?
    ): Unit = withContext(ioDispatcher) {
        org.jetbrains.exposed.v1.jdbc.transactions.transaction(database) {
            updateRow(transaction, splitsReplaced = splits != null)
            writeTransactionTags(transaction.id, tagIds)
            splits?.let { lines -> writeTransactionSplits(transaction.id, lines.map { it.copy(transactionId = transaction.id) }) }
        }
        notifyTransactionsChanged()
    }

    /**
     * Writes [transaction]'s row; must run inside an open DB transaction. A changed amount follows
     * the TODO 0.44c rules: never zero, never on the cash side of an investment trade, a split row
     * only when [splitsReplaced] (the caller writes new lines, which must add up), a reconciled row
     * drops to cleared-but-not-reconciled, and a transfer's other side moves to the opposite amount
     * (dropping to cleared too if it was reconciled). Any failure throws before anything is written.
     */
    private fun updateRow(transaction: Transaction, splitsReplaced: Boolean = false) {
        val now = Clock.System.now().toEpochMilliseconds()
        val dateMillis = transaction.date.toStoredMillis()

        val stored = Transactions.selectAll().where { Transactions.id eq transaction.id.toInt() }.singleOrNull()
        val amountChanged = stored != null && stored[Transactions.amount] != transaction.amount
        val counterpart = if (!amountChanged) null else transaction.transferId?.let { counterpartId ->
            Transactions.selectAll().where { Transactions.id eq counterpartId.toInt() }.singleOrNull()
        }
        if (amountChanged) {
            require(transaction.amount != 0L) { "A transaction's amount can't be zero." }
            amountLockReason(stored!!)?.let { throw IllegalArgumentException(it) }
            require(splitsReplaced || !hasSplits(transaction.id)) {
                "This transaction is split. Change its amount together with its split lines so they still add up."
            }
            counterpart?.let { other -> counterpartLockReason(other)?.let { throw IllegalArgumentException(it) } }
        }

        // R21: the edit dialog may hold a category that was deleted elsewhere while it was
        // open. Drop a categoryId that no longer references a live category so the rest of
        // the user's edit still saves instead of failing with an FK violation.
        val safeCategoryId = transaction.categoryId?.takeIf { id ->
            Categories.selectAll().where { Categories.id eq id.toInt() }.any()
        }

        // An imported row moved into an account that already holds the same bank row would trip
        // the unique (account, import id) index with a raw DB error (TODO 0.70); say why instead.
        transaction.importId?.let { importId ->
            val clash = Transactions.selectAll().where {
                (Transactions.accountId eq transaction.accountId.toInt()) and
                    (Transactions.importId eq importId) and
                    (Transactions.id neq transaction.id.toInt())
            }.any()
            if (clash) throw DuplicateImportIdException()
        }

        Transactions.update({ Transactions.id eq transaction.id.toInt() }) {
            it[accountId] = transaction.accountId.toInt()
            it[date] = dateMillis
            it[amount] = transaction.amount
            it[payeeId] = transaction.payeeId?.toInt()
            it[categoryId] = safeCategoryId?.toInt()
            it[memo] = transaction.memo
            it[checkNumber] = transaction.checkNumber
            it[importedName] = transaction.importedName
            it[isCleared] = transaction.isCleared
            // Reconciled implies cleared (N8): un-clearing a reconciled transaction is an
            // explicit un-reconcile, never a reconciled-but-uncleared row (M13).
            it[isReconciled] = transaction.isReconciled && transaction.isCleared &&
                // A new amount no longer matches the statement it was reconciled to (0.44c).
                !amountChanged
            it[transferId] = transaction.transferId?.toInt()
            it[importId] = transaction.importId
            it[transactionType] = transaction.transactionType
            it[sic] = transaction.sic
            it[updatedAt] = now
        }

        // A transfer is one movement of money: the other side moves to the matching amount, and
        // if it was reconciled it is now cleared-but-not-reconciled like this side (0.44c).
        counterpart?.let { other ->
            val wasCleared = other[Transactions.isCleared] || other[Transactions.isReconciled]
            Transactions.update({ Transactions.id eq other[Transactions.id] }) {
                it[amount] = -transaction.amount
                it[isCleared] = wasCleared
                it[isReconciled] = false
                it[updatedAt] = now
            }
        }

        // A transfer is one movement of money: keep the counterpart leg on the same date (M21).
        transaction.transferId?.let { counterpartId ->
            Transactions.update({ Transactions.id eq counterpartId.toInt() }) {
                it[date] = dateMillis
                it[updatedAt] = now
            }
            // A loan payment's interest and escrow rows were charged with it, so they move too.
            val legs = listOf(transaction.id.toInt(), counterpartId.toInt())
            Transactions.update({ (Transactions.loanPaymentId inList legs) and (Transactions.date neq dateMillis) }) {
                it[date] = dateMillis
                it[updatedAt] = now
            }
        }
    }

    override suspend fun getAmountEditContext(transactionId: Long): AmountEditContext = withContext(ioDispatcher) {
        org.jetbrains.exposed.v1.jdbc.transactions.transaction(database) {
            val row = Transactions.selectAll().where { Transactions.id eq transactionId.toInt() }.singleOrNull()
                ?: return@transaction AmountEditContext()
            val counterpart = row[Transactions.transferId]?.let { counterpartId ->
                Transactions.selectAll().where { Transactions.id eq counterpartId }.singleOrNull()
            }
            AmountEditContext(
                lockedReason = amountLockReason(row) ?: counterpart?.let { counterpartLockReason(it) },
                transferAccountName = counterpart?.let { accountName(it[Transactions.accountId].value) },
                transferReconciled = counterpart?.get(Transactions.isReconciled) ?: false
            )
        }
    }

    /**
     * Why [row]'s amount can't be edited, or null when it can (0.44c). The cash side of an
     * investment trade is owned by its lots and sales, and a reinvested dividend by the shares it
     * bought; changing it here would leave them disagreeing. Call inside a DB transaction.
     */
    private fun amountLockReason(row: ResultRow): String? {
        val id = row[Transactions.id].value
        val type = row[Transactions.transactionType]
        val ownedByTrade = type in INVESTMENT_TRADE_TYPES ||
            LotSales.selectAll().where { LotSales.cashTransactionId eq id }.any()
        if (ownedByTrade) {
            return "This is the cash side of an investment trade, so its amount comes from the trade's " +
                "lots and sales. Change the trade in Investments instead."
        }
        val importId = row[Transactions.importId]
        if (type == "INCOME" && importId != null) {
            val reinvested = Transactions.selectAll().where {
                (Transactions.accountId eq row[Transactions.accountId]) and
                    (Transactions.importId eq importId + REINVEST_BUY_SUFFIX)
            }.any()
            if (reinvested) {
                return "This dividend was reinvested, so its amount is tied to the shares it bought. " +
                    "Change the reinvestment in Investments instead."
            }
        }
        return null
    }

    /** Why a transfer's other side [other] can't follow a new amount, or null when it can (0.44c). */
    private fun counterpartLockReason(other: ResultRow): String? {
        if (amountLockReason(other) != null) {
            return "The other side of this transfer is the cash side of an investment trade, so its " +
                "amount comes from the trade. Change the trade in Investments instead."
        }
        if (hasSplits(other[Transactions.id].value.toLong())) {
            val where = accountName(other[Transactions.accountId].value) ?: "the other account"
            return "The other side of this transfer, in ${where}, is split. Change the amount from that " +
                "account, where its split lines can be adjusted to match."
        }
        return null
    }

    private fun hasSplits(transactionId: Long): Boolean =
        SplitItems.selectAll().where { SplitItems.transactionId eq transactionId.toInt() }.any()

    private fun accountName(accountId: Int): String? =
        Accounts.selectAll().where { Accounts.id eq accountId }.singleOrNull()?.get(Accounts.name)

    override suspend fun getReconciledTransferSides(ids: List<Long>): Set<Long> = withContext(ioDispatcher) {
        org.jetbrains.exposed.v1.jdbc.transactions.transaction(database) {
            val otherSides = Transactions.select(Transactions.transferId)
                .where { (Transactions.id inList ids.map { it.toInt() }) and Transactions.transferId.isNotNull() }
                .mapNotNull { it[Transactions.transferId]?.value }
            Transactions.select(Transactions.id)
                .where { (Transactions.id inList otherSides) and (Transactions.isReconciled eq true) }
                .map { it[Transactions.id].value.toLong() }
                .toSet()
        }
    }

    override suspend fun setCategory(ids: List<Long>, categoryId: Long?): Int {
        val changed = withContext(ioDispatcher) {
            org.jetbrains.exposed.v1.jdbc.transactions.transaction(database) {
                require(categoryId == null || Categories.selectAll().where { Categories.id eq categoryId.toInt() }.any()) {
                    "That category no longer exists"
                }
                val txnIds = ids.map { it.toInt() }
                val splitIds = SplitItems.select(SplitItems.transactionId)
                    .where { SplitItems.transactionId inList txnIds }
                    .map { it[SplitItems.transactionId].value }
                    .toSet()
                val now = Clock.System.now().toEpochMilliseconds()
                Transactions.update({ Transactions.id inList (txnIds - splitIds) }) {
                    it[Transactions.categoryId] = categoryId?.toInt()
                    it[updatedAt] = now
                }
            }
        }
        notifyTransactionsChanged()
        return changed
    }

    override suspend fun addTags(ids: List<Long>, tagIds: List<Long>) {
        withContext(ioDispatcher) {
            org.jetbrains.exposed.v1.jdbc.transactions.transaction(database) {
                // Rows and tags deleted meanwhile are skipped; the foreign keys would reject them.
                val txnIds = Transactions.select(Transactions.id)
                    .where { Transactions.id inList ids.map { it.toInt() } }.map { it[Transactions.id].value }
                val liveTags = Tags.select(Tags.id).where { Tags.id inList tagIds.map { it.toInt() } }.map { it[Tags.id].value }
                val existing = TransactionTags.selectAll()
                    .where { TransactionTags.transactionId inList txnIds }
                    .map { it[TransactionTags.transactionId].value to it[TransactionTags.tagId].value }
                    .toSet()
                for (txnId in txnIds) for (newTag in liveTags) {
                    if (txnId to newTag !in existing) TransactionTags.insert {
                        it[transactionId] = txnId
                        it[tagId] = newTag
                    }
                }
            }
        }
        notifyTransactionsChanged()
    }

    override suspend fun deleteTransaction(id: Long): Unit = withContext(ioDispatcher) {
        org.jetbrains.exposed.v1.jdbc.transactions.transaction(database) {
            val txn = Transactions.selectAll()
                .where { Transactions.id eq id.toInt() }
                .singleOrNull()

            val counterpartId = txn?.get(Transactions.transferId)?.value?.toLong()

            if (counterpartId != null) {
                // Break the bidirectional link first so neither delete trips an FK.
                Transactions.update({ Transactions.id eq id.toInt() }) {
                    it[Transactions.transferId] = null
                }
                Transactions.update({ Transactions.id eq counterpartId.toInt() }) {
                    it[Transactions.transferId] = null
                }
            }

            // A loan payment's interest and escrow rows go with it; left behind, they would add to
            // what is owed. They reference its loan-side leg, so they are deleted first (FK on).
            val legIds = listOfNotNull(id, counterpartId)
            val chargeIds = Transactions.select(Transactions.id)
                .where { (Transactions.loanPaymentId inList legIds.map { it.toInt() }) and Transactions.transferId.isNull() }
                .map { it[Transactions.id].value.toLong() }
            // One the user has since made a transfer of its own stays.
            Transactions.update({ (Transactions.loanPaymentId inList legIds.map { it.toInt() }) and Transactions.transferId.isNotNull() }) {
                it[loanPaymentId] = null
            }
            (chargeIds + legIds).forEach(::deleteTransactionRow)
        }
        notifyTransactionsChanged()
    }

    /** Deletes one row and its tags, splits and attachments (FK on). Call inside a DB transaction. */
    private fun deleteTransactionRow(id: Long) {
        val row = Transactions.selectAll().where { Transactions.id eq id.toInt() }.singleOrNull()
        val tradeImportId = row?.get(Transactions.importId)?.takeIf { row[Transactions.transactionType] in INVESTMENT_TRADE_TYPES }
        if (tradeImportId != null) {
            // The trade's shares stay, so a later import must still know it has been applied (TODO 7.8).
            DeletedTradeRows.insert {
                it[accountId] = row[Transactions.accountId]
                it[importId] = tradeImportId
                it[transactionId] = id.toInt()
                it[symbol] = tradeMemoSymbol(row[Transactions.transactionType], row[Transactions.memo])
            }
        }
        TransactionTags.deleteWhere { TransactionTags.transactionId eq id.toInt() }
        SplitItems.deleteWhere { SplitItems.transactionId eq id.toInt() }
        deleteTransactionAttachments(id)
        Transactions.deleteWhere { Transactions.id eq id.toInt() }
    }

    override suspend fun getRecentTransactions(limit: Int): List<TransactionWithDetails> = withContext(ioDispatcher) {
        transaction(database) {
            // Get recent transactions
            val transactions = Transactions
                .selectAll()
                .orderBy(Transactions.date to SortOrder.DESC, Transactions.id to SortOrder.DESC)
                .limit(limit)
                .map { it.toDomain() }

            // Fetch lookup tables
            val payees = Payees.selectAll().associate { it[Payees.id].value.toLong() to it[Payees.name] }
            val categories = Categories.selectAll().associate { it[Categories.id].value.toLong() to it[Categories.name] }
            val splits = splitCategoryNames()
            val attachedIds = attachedTransactionIds()
            val accounts = Accounts.selectAll().associate { it[Accounts.id].value.toLong() to it[Accounts.name] }

            transactions.map { txn ->
                val payeeName = txn.payeeId?.let { payees[it] }
                val categoryName = txn.categoryId?.let { categories[it] }
                val accountName = accounts[txn.accountId] ?: ""

                TransactionWithDetails(
                    transaction = txn,
                    payeeName = payeeName,
                    categoryName = categoryName,
                    accountName = accountName,
                    isSplit = txn.id in splits,
                    splitCategoryNames = splits[txn.id].orEmpty(),
                    hasAttachments = txn.id in attachedIds
                )
            }
        }
    }

    override suspend fun getTransactionByImportId(importId: String): Transaction? = withContext(ioDispatcher) {
        transaction(database) {
            Transactions
                .selectAll().where { Transactions.importId eq importId }
                .singleOrNull()
                ?.toDomain()
        }
    }

    override suspend fun getExistingImportIds(accountId: Long, importIds: List<String>): Set<String> = withContext(ioDispatcher) {
        if (importIds.isEmpty()) return@withContext emptySet()

        transaction(database) {
            Transactions
                .select(Transactions.importId)
                .where {
                    (Transactions.accountId eq accountId.toInt()) and
                        (Transactions.importId inList importIds)
                }
                .mapNotNull { it[Transactions.importId] }
                .toSet()
        }
    }

    override suspend fun getSplitsByTransactionIds(transactionIds: List<Long>): Map<Long, List<SplitItem>> =
        withContext(ioDispatcher) {
            if (transactionIds.isEmpty()) return@withContext emptyMap()
            transaction(database) { splitsByTransactionIds(transactionIds) }
        }

    override suspend fun getSpendingByCategory(): Map<String, Long> = withContext(ioDispatcher) {
        transaction(database) {
            // Get current month's date range
            val now = Clock.System.now()
            val currentDate = now.toLocalDateTime(TimeZone.currentSystemDefault()).date
            val startOfMonth = LocalDate(currentDate.year, currentDate.monthNumber, 1)
            val startMillis = startOfMonth.toStoredMillis()
            // Through the end of the month: a transaction dated today is stored at UTC midnight,
            // which east of UTC is later than "now".
            val endMillis = startOfMonth.plus(1, DateTimeUnit.MONTH).toStoredMillis() - 1

            // Get expense categories only (not income or transfer categories)
            val categoryRows = Categories.selectAll().toList()
            val nameOf = categoryRows.associate { it[Categories.id].value.toLong() to it[Categories.name] }
            val parentOf = categoryRows.associate { it[Categories.id].value.toLong() to it[Categories.parentId]?.value?.toLong() }
            // Subcategories are labeled with their full path ("Auto > Insurance"), so two children
            // with the same name under different parents stay apart (TODO 0.24).
            fun pathOf(id: Long): String {
                val names = mutableListOf<String>()
                var current: Long? = id
                val seen = HashSet<Long>()
                while (current != null && seen.add(current)) {
                    names += nameOf[current] ?: break
                    current = parentOf[current]
                }
                return names.asReversed().joinToString(" > ")
            }
            val expenseCategories = categoryRows
                .filter { it[Categories.type] == "EXPENSE" }
                .associate { it[Categories.id].value.toLong() to pathOf(it[Categories.id].value.toLong()) }

            // Load this month's non-transfer transactions, then expand any split transactions into
            // their per-category lines so spending reflects how the money was actually allocated.
            val transactions = Transactions
                .selectAll().where {
                    (Transactions.date greaterEq startMillis) and
                    (Transactions.date lessEq endMillis) and
                    (Transactions.transferId.isNull())
                }
                .map { it.toDomain() }

            val splitsByTransactionId = splitsByTransactionIds(transactions.map { it.id })

            // Expense-category lines only, refunds subtracted as in budgets and reports. A category
            // refunded in full (or more) has no spending to show. Uncategorized and income/transfer-typed
            // lines are excluded here, matching the dashboard's long-standing behavior.
            expandSpendingLines(transactions, splitsByTransactionId)
                .filter { it.categoryId != null && expenseCategories.containsKey(it.categoryId) }
                // Group by label and add, so even two identical labels never drop an amount.
                .groupBy { expenseCategories.getValue(it.categoryId!!) }
                .mapValues { (_, lines) -> -lines.sumOf { it.amount } }
                .filterValues { it > 0 }
        }
    }

    // Split lookup used inside an existing transaction(database) block (no dispatcher/transaction
    // wrapping, unlike the public getSplitsByTransactionIds).
    private fun splitsByTransactionIds(transactionIds: List<Long>): Map<Long, List<SplitItem>> =
        loadSplitItems(transactionIds)

    override suspend fun markTransactionReconciled(id: Long, isReconciled: Boolean): Unit = withContext(ioDispatcher) {
        val now = Clock.System.now().toEpochMilliseconds()
        transaction(database) {
            Transactions.update({ Transactions.id eq id.toInt() }) {
                it[Transactions.isReconciled] = isReconciled
                // Reconciling implies cleared, otherwise getClearedBalance (which sums
                // isCleared rows) would exclude reconciled transactions (N8). Un-reconciling
                // leaves the cleared flag untouched.
                if (isReconciled) it[Transactions.isCleared] = true
                it[Transactions.updatedAt] = now
            }
        }
        notifyTransactionsChanged()
    }

    override suspend fun createTransfer(
        fromAccountId: Long,
        toAccountId: Long,
        amount: Long,
        date: LocalDate,
        memo: String?,
        fromAccountName: String,
        toAccountName: String
    ): Pair<Long, Long> = withContext(ioDispatcher) {
        val now = Clock.System.now().toEpochMilliseconds()
        val dateMillis = date.toStoredMillis()
        val transferMemo = memo ?: "Transfer"

        val (outgoingId, incomingId) = transaction(database) {
            // Create outgoing transaction (negative amount from source)
            val outId = Transactions.insert {
                it[accountId] = fromAccountId.toInt()
                it[Transactions.date] = dateMillis
                it[Transactions.amount] = -amount
                it[payeeId] = null
                it[categoryId] = null
                it[Transactions.memo] = "$transferMemo to $toAccountName"
                it[checkNumber] = null
                it[importedName] = null
                it[isCleared] = false
                it[isReconciled] = false
                it[transferId] = null  // Will update after creating incoming
                it[importId] = null
                it[transactionType] = null
                it[sic] = null
                it[createdAt] = now
                it[updatedAt] = now
            }[Transactions.id].value.toLong()

            // Create incoming transaction (positive amount to destination)
            val inId = Transactions.insert {
                it[accountId] = toAccountId.toInt()
                it[Transactions.date] = dateMillis
                it[Transactions.amount] = amount
                it[payeeId] = null
                it[categoryId] = null
                it[Transactions.memo] = "$transferMemo from $fromAccountName"
                it[checkNumber] = null
                it[importedName] = null
                it[isCleared] = false
                it[isReconciled] = false
                it[transferId] = outId.toInt()
                it[importId] = null
                it[transactionType] = null
                it[sic] = null
                it[createdAt] = now
                it[updatedAt] = now
            }[Transactions.id].value.toLong()

            // Link outgoing to incoming
            Transactions.update({ Transactions.id eq outId.toInt() }) {
                it[transferId] = inId.toInt()
            }

            Pair(outId, inId)
        }

        notifyTransactionsChanged()
        Pair(outgoingId, incomingId)
    }

    private fun ResultRow.toDomain(): Transaction {
        val localDate = this[Transactions.date].toCalendarDate()

        return Transaction(
            id = this[Transactions.id].value.toLong(),
            accountId = this[Transactions.accountId].value.toLong(),
            date = localDate,
            amount = this[Transactions.amount],
            payeeId = this[Transactions.payeeId]?.value?.toLong(),
            categoryId = this[Transactions.categoryId]?.value?.toLong(),
            memo = this[Transactions.memo],
            checkNumber = this[Transactions.checkNumber],
            importedName = this[Transactions.importedName],
            isCleared = this[Transactions.isCleared],
            isReconciled = this[Transactions.isReconciled],
            transferId = this[Transactions.transferId]?.value?.toLong(),
            importId = this[Transactions.importId],
            transactionType = this[Transactions.transactionType],
            sic = this[Transactions.sic],
            createdAt = Instant.fromEpochMilliseconds(this[Transactions.createdAt]),
            updatedAt = Instant.fromEpochMilliseconds(this[Transactions.updatedAt])
        )
    }

    /** Ids of transactions that have attached files (TODO 5.1). Call inside a DB transaction. */
    private fun attachedTransactionIds(): Set<Long> =
        TransactionAttachments.select(TransactionAttachments.transactionId).withDistinct()
            .map { it[TransactionAttachments.transactionId].value.toLong() }
            .toSet()

    /** The split lines' category names (possibly none), by transaction that has split lines. Call inside a DB transaction. */
    private fun splitCategoryNames(): Map<Long, List<String>> =
        (SplitItems leftJoin Categories).select(SplitItems.transactionId, Categories.name)
            .groupBy({ it[SplitItems.transactionId].value.toLong() }, { it.getOrNull(Categories.name) })
            .mapValues { (_, names) -> names.filterNotNull().distinct() }
}

/** Transaction types of the cash rows investment trades write; the trade owns their amounts (0.44c). */
private val INVESTMENT_TRADE_TYPES = setOf("BUY", "SELL", "SHORT", "COVER", "SPLIT", "RETOFCAP", "SHRSIN", "SHRSOUT", "JOURNAL")

/** Import id suffix of a reinvestment's Buy row; the income row carries the statement's FITID itself. */
internal const val REINVEST_BUY_SUFFIX = ":reinvest-buy"

/** Thrown when an edit would put an imported row into an account that already has that bank row (TODO 0.70). */
class DuplicateImportIdException : IllegalStateException(
    "That account already has this imported transaction, so moving it there would duplicate it. " +
        "Delete one of the two copies instead."
)
