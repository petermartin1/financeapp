package com.financeapp.data.repository

import com.financeapp.domain.time.toStoredMillis
import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.AlertThresholds
import com.financeapp.db.schema.AppliedShareEvents
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.CsvLayouts
import com.financeapp.db.schema.DeletedTradeRows
import com.financeapp.db.schema.DetectedSubscriptions
import com.financeapp.db.schema.DividendEvents
import com.financeapp.db.schema.Holdings
import com.financeapp.db.schema.HoldingLots
import com.financeapp.db.schema.ImportSources
import com.financeapp.db.schema.LotSales
import com.financeapp.db.schema.HoldingSnapshots
import com.financeapp.db.schema.LoanRateChanges
import com.financeapp.db.schema.LoanTermsTable
import com.financeapp.db.schema.OtherGains
import com.financeapp.db.schema.ReconciliationSessions
import com.financeapp.db.schema.SavingsGoals
import com.financeapp.db.schema.ScheduledTransactions
import com.financeapp.db.schema.ShortSales
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.TransactionTags
import com.financeapp.db.schema.TransactionTemplates
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.Account
import com.financeapp.domain.model.AccountDeletionSummary
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.repository.AccountRepository
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlinx.datetime.*
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class AccountRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    // Called after writes that rewrite transaction rows (delete/merge), so transaction-derived
    // views refresh instead of showing stale names/categories (M18). Wired to
    // TransactionRepository.notifyTransactionsChanged in Koin.
    private val onTransactionsChanged: () -> Unit = {},
    // Called after an account is deleted along with (or unlinked from) its holdings, schedules,
    // templates and goals, so those lists refresh too. Wired in Koin.
    private val onAccountDeleted: () -> Unit = {}
) : AccountRepository {
    // On ioDispatcher like every other DB read here, so a test that injects a test dispatcher
    // controls the init refresh too instead of racing it on a real IO thread (TODO 0.69).
    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())

    companion object {
        const val OPENING_BALANCE_MEMO = "Opening Balance"
    }
    private val accountsFlow = MutableStateFlow<List<Account>>(emptyList())
    private val balanceRefreshTrigger = MutableStateFlow(0L)
    // Serializes read+publish so an older refresh (e.g. the one launched from init) can't read the
    // table before a write and publish after the write's own refresh, leaving the flow stale.
    // Declared before init {} so the init-launched refresh never sees it uninitialized.
    private val refreshMutex = Mutex()

    init {
        scope.launch {
            refreshAccounts()
        }
    }

    private suspend fun refreshAccounts() = refreshMutex.withLock {
        val accounts = withContext(ioDispatcher) {
            transaction(database) {
                Accounts.selectAll().where { Accounts.isActive eq true }
                    .orderBy(Accounts.name to SortOrder.ASC)
                    .map { it.toDomain() }
            }
        }
        accountsFlow.value = accounts
    }

    override fun getAllAccounts(): Flow<List<Account>> = accountsFlow

    override fun getAccountsWithBalances(): Flow<List<AccountWithBalance>> = flow {
        // Combine both account changes AND balance refresh trigger
        kotlinx.coroutines.flow.combine(
            getAllAccounts(),
            balanceRefreshTrigger
        ) { accounts, _ ->
            withContext(ioDispatcher) {
                transaction(database) {
                    accounts.map { account ->
                        // Calculate balance for this account
                        val balance = Transactions
                            .select(Transactions.amount.sum())
                            .where { Transactions.accountId eq account.id.toInt() }
                            .singleOrNull()
                            ?.get(Transactions.amount.sum()) ?: 0L

                        // Calculate cleared balance
                        val clearedBalance = Transactions
                            .select(Transactions.amount.sum())
                            .where {
                                (Transactions.accountId eq account.id.toInt()) and
                                (Transactions.isCleared eq true)
                            }
                            .singleOrNull()
                            ?.get(Transactions.amount.sum()) ?: 0L

                        AccountWithBalance(
                            account = account,
                            balance = balance,
                            clearedBalance = clearedBalance
                        )
                    }
                }
            }
        }.collect { accountsWithBalances ->
            emit(accountsWithBalances)
        }
    }

    override suspend fun getAccountById(id: Long): Account? = withContext(ioDispatcher) {
        transaction(database) {
            Accounts.selectAll().where { Accounts.id eq id.toInt() }
                .singleOrNull()
                ?.toDomain()
        }
    }

    override suspend fun insertAccount(account: Account): Long =
        insertAccountWithOpeningBalance(account, openingBalanceCents = 0, openingDate = null)

    override suspend fun insertAccountWithOpeningBalance(
        account: Account,
        openingBalanceCents: Long,
        openingDate: LocalDate?
    ): Long = withContext(ioDispatcher) {
        val now = Clock.System.now().toEpochMilliseconds()
        val id = transaction(database) {
            val accountId = insertAccountRow(account, now)
            if (openingBalanceCents != 0L) {
                // One cleared, uncategorized row, so the balance (and the cleared balance the
                // first reconcile starts from) begins at what the bank says (TODO 0.44).
                val date = openingDate ?: Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
                Transactions.insert {
                    it[Transactions.accountId] = accountId.toInt()
                    it[Transactions.date] = date.toStoredMillis()
                    it[Transactions.amount] = openingBalanceCents
                    it[Transactions.memo] = OPENING_BALANCE_MEMO
                    it[Transactions.isCleared] = true
                    it[Transactions.createdAt] = now
                    it[Transactions.updatedAt] = now
                }
            }
            accountId
        }
        refreshAccounts()
        notifyBalancesChanged()
        if (openingBalanceCents != 0L) onTransactionsChanged()
        id
    }

    private fun insertAccountRow(account: Account, now: Long): Long =
            Accounts.insert {
                it[name] = account.name
                it[type] = account.type.name
                it[institution] = account.institution
                it[accountNumber] = account.accountNumber
                it[currency] = account.currency
                it[isActive] = account.isActive
                it[isTaxAdvantaged] = account.isTaxAdvantaged
                it[createdAt] = now
                it[updatedAt] = now
            }[Accounts.id].value.toLong()

    override suspend fun updateAccount(account: Account): Unit = withContext(ioDispatcher) {
        val now = Clock.System.now().toEpochMilliseconds()
        transaction(database) {
            Accounts.update({ Accounts.id eq account.id.toInt() }) {
                it[name] = account.name
                it[type] = account.type.name
                it[institution] = account.institution
                it[accountNumber] = account.accountNumber
                it[currency] = account.currency
                it[isActive] = account.isActive
                it[isTaxAdvantaged] = account.isTaxAdvantaged
                it[updatedAt] = now
            }
        }
        refreshAccounts()
        notifyBalancesChanged()
    }

    override suspend fun deleteAccount(id: Long): Unit = withContext(ioDispatcher) {
        transaction(database) {
            // Get all transaction IDs in this account
            val transactionIds = Transactions
                .select(Transactions.id)
                .where { Transactions.accountId eq id.toInt() }
                .map { it[Transactions.id].value }

            // Counterpart legs in OTHER accounts point at transactions being deleted. Clear the
            // dangling transferId, but keep them out of income/expense: an uncategorized surviving
            // leg gets the TRANSFER-type "Account Transfer" category (TODO 0.9).
            if (transactionIds.isNotEmpty()) {
                val survivingLegs = Transactions
                    .select(Transactions.id, Transactions.categoryId)
                    .where { (Transactions.transferId inList transactionIds) and (Transactions.accountId neq id.toInt()) }
                    .toList()
                val uncategorizedLegs = survivingLegs.filter { it[Transactions.categoryId] == null }.map { it[Transactions.id].value }
                if (uncategorizedLegs.isNotEmpty()) {
                    val transferCategory = transferCategoryId()
                    Transactions.update({ Transactions.id inList uncategorizedLegs }) {
                        it[categoryId] = transferCategory
                    }
                }
                Transactions.update({
                    Transactions.transferId inList transactionIds
                }) {
                    it[transferId] = null
                }
                // Interest and escrow rows reference their loan payment, even from another account.
                Transactions.update({ Transactions.loanPaymentId inList transactionIds }) {
                    it[loanPaymentId] = null
                }
            }

            // Delete transaction tags and split items for transactions in this account
            for (txnId in transactionIds) {
                TransactionTags.deleteWhere { TransactionTags.transactionId eq txnId }
                SplitItems.deleteWhere { SplitItems.transactionId eq txnId }
                deleteTransactionAttachments(txnId.toLong())
            }

            // Delete all transactions for this account
            Transactions.deleteWhere { Transactions.accountId eq id.toInt() }

            // Delete holding-related records for holdings in this account.
            // HoldingSnapshots and DividendEvents both FK-reference Holdings, so they
            // must be removed first or the Holdings delete fails with an FK violation.
            val holdingIds = Holdings
                .select(Holdings.id)
                .where { Holdings.accountId eq id.toInt() }
                .map { it[Holdings.id].value }

            for (holdingId in holdingIds) {
                HoldingLots.deleteWhere { HoldingLots.holdingId eq holdingId }
                HoldingSnapshots.deleteWhere { HoldingSnapshots.holdingId eq holdingId }
                DividendEvents.deleteWhere { DividendEvents.holdingId eq holdingId }
            }

            // Delete holdings and their recorded sales for this account
            Holdings.deleteWhere { Holdings.accountId eq id.toInt() }
            LotSales.deleteWhere { LotSales.accountId eq id.toInt() }
            deleteShortTradesOf(id.toInt())
            ImportSources.deleteWhere { ImportSources.accountId eq id.toInt() }
            // Symbols now held nowhere lose their manual-price flag (TODO 0.44a).
            pruneOrphanManualPrices()

            // Delete scheduled transactions for this account. A detected subscription bridged to one
            // of them FK-references it, so unlink the bridge first (the subscription itself survives,
            // mirroring ScheduledTransactionRepository.deleteScheduledTransaction).
            val scheduledIds = ScheduledTransactions
                .select(ScheduledTransactions.id)
                // Including the schedule paying this account as a loan (TODO 2.9): it FK-references it too.
                .where { (ScheduledTransactions.accountId eq id.toInt()) or (ScheduledTransactions.loanAccountId eq id.toInt()) }
                .map { it[ScheduledTransactions.id].value }
            if (scheduledIds.isNotEmpty()) {
                DetectedSubscriptions.update({ DetectedSubscriptions.scheduledTransactionId inList scheduledIds }) {
                    it[scheduledTransactionId] = null
                }
            }
            if (scheduledIds.isNotEmpty()) {
                ScheduledTransactions.deleteWhere { ScheduledTransactions.id inList scheduledIds }
            }

            // Nullify account references in templates (don't delete templates entirely)
            TransactionTemplates.update({ TransactionTemplates.accountId eq id.toInt() }) {
                it[accountId] = null
            }

            // Delete reconciliation sessions for this account
            ReconciliationSessions.deleteWhere { ReconciliationSessions.accountId eq id.toInt() }

            // Unlink savings goals pointing at this account (never silently delete a goal —
            // the Goals screen shows them as "needs an account" for relinking).
            SavingsGoals.update({ SavingsGoals.accountId eq id.toInt() }) {
                it[accountId] = null
            }

            // A loan's repayment terms FK-reference the account (TODO 2.3).
            LoanTermsTable.deleteWhere { LoanTermsTable.accountId eq id.toInt() }
            LoanRateChanges.deleteWhere { LoanRateChanges.accountId eq id.toInt() }

            // So does a low-balance alert threshold (TODO 4.7).
            AlertThresholds.deleteWhere { AlertThresholds.accountId eq id.toInt() }

            // And its saved CSV column layouts.
            CsvLayouts.deleteWhere { CsvLayouts.accountId eq id.toInt() }
            DeletedTradeRows.deleteWhere { DeletedTradeRows.accountId eq id.toInt() }
            AppliedShareEvents.deleteWhere { AppliedShareEvents.accountId eq id.toInt() }

            // Finally delete the account
            Accounts.deleteWhere { Accounts.id eq id.toInt() }
        }
        refreshAccounts()
        notifyBalancesChanged()
        onTransactionsChanged()
        onAccountDeleted()
    }

    override suspend fun getDeletionSummary(id: Long): AccountDeletionSummary = withContext(ioDispatcher) {
        transaction(database) {
            val account = id.toInt()
            AccountDeletionSummary(
                transactions = Transactions.selectAll().where { Transactions.accountId eq account }.count().toInt(),
                holdings = Holdings.selectAll().where { Holdings.accountId eq account }.count().toInt(),
                purchaseLots = (HoldingLots innerJoin Holdings).select(HoldingLots.id)
                    .where { Holdings.accountId eq account }.count().toInt(),
                // One sale is a row per lot it drew on, sharing a group id (none on old sales).
                recordedSales = LotSales.select(LotSales.id, LotSales.saleGroupId).where { LotSales.accountId eq account }
                    .map { it[LotSales.saleGroupId] ?: it[LotSales.id].value }.distinct().size,
                shortTrades = ShortSales.selectAll().where { ShortSales.accountId eq account }.count().toInt() +
                    OtherGains.select(OtherGains.groupId)
                        .where { (OtherGains.accountId eq account) and (OtherGains.kind eq "COVER") }.map { it[OtherGains.groupId] }.distinct().size,
                scheduledTransactions = ScheduledTransactions.selectAll()
                    .where { (ScheduledTransactions.accountId eq account) or (ScheduledTransactions.loanAccountId eq account) }
                    .count().toInt()
            )
        }
    }

    override suspend fun getAccountBalance(id: Long): Long = withContext(ioDispatcher) {
        transaction(database) {
            Transactions
                .select(Transactions.amount.sum())
                .where { Transactions.accountId eq id.toInt() }
                .singleOrNull()
                ?.get(Transactions.amount.sum()) ?: 0L
        }
    }

    override suspend fun getClearedBalance(id: Long): Long = withContext(ioDispatcher) {
        transaction(database) {
            Transactions
                .select(Transactions.amount.sum())
                .where {
                    (Transactions.accountId eq id.toInt()) and (Transactions.isCleared eq true)
                }
                .singleOrNull()
                ?.get(Transactions.amount.sum()) ?: 0L
        }
    }

    override suspend fun getReconciledBalance(id: Long): Long = withContext(ioDispatcher) {
        transaction(database) {
            Transactions
                .select(Transactions.amount.sum())
                .where {
                    (Transactions.accountId eq id.toInt()) and (Transactions.isReconciled eq true)
                }
                .singleOrNull()
                ?.get(Transactions.amount.sum()) ?: 0L
        }
    }

    override suspend fun insertReconciliation(accountId: Long, statementDate: LocalDate, statementBalance: Long, isCompleted: Boolean): Long = withContext(ioDispatcher) {
        val now = Clock.System.now().toEpochMilliseconds()
        val statementDateMillis = statementDate.toStoredMillis()
        val completedAtMillis = if (isCompleted) now else null

        transaction(database) {
            ReconciliationSessions.insert {
                it[ReconciliationSessions.accountId] = accountId.toInt()
                it[ReconciliationSessions.statementDate] = statementDateMillis
                it[ReconciliationSessions.statementBalance] = statementBalance
                it[ReconciliationSessions.isCompleted] = isCompleted
                it[ReconciliationSessions.completedAt] = completedAtMillis
                it[ReconciliationSessions.createdAt] = now
            }[ReconciliationSessions.id].value.toLong()
        }
    }

    override suspend fun completeReconciliation(
        accountId: Long,
        statementDate: LocalDate,
        statementBalance: Long,
        transactionIds: List<Long>
    ): Long = withContext(ioDispatcher) {
        val now = Clock.System.now().toEpochMilliseconds()
        val statementDateMillis = statementDate.toStoredMillis()

        // Mark the transactions reconciled (and cleared, per N8) AND record the session in one
        // transaction, so a failure can't leave a half-finished reconciliation (R24).
        val sessionId = transaction(database) {
            // The rows may have changed since they were ticked: check them again as they are now.
            val ids = transactionIds.map { it.toInt() }.distinct()
            val open = Transactions.select(Transactions.amount).where {
                (Transactions.id inList ids) and (Transactions.accountId eq accountId.toInt()) and (Transactions.isReconciled eq false)
            }.map { it[Transactions.amount] }
            val reconciled = Transactions.select(Transactions.amount.sum()).where {
                (Transactions.accountId eq accountId.toInt()) and (Transactions.isReconciled eq true)
            }.single()[Transactions.amount.sum()] ?: 0L
            check(open.size == ids.size && reconciled + open.sum() == statementBalance) {
                "The account changed since you ticked these transactions, so they no longer match the statement. " +
                    "Check them and finish again."
            }

            if (ids.isNotEmpty()) {
                Transactions.update({ Transactions.id inList ids }) {
                    it[Transactions.isReconciled] = true
                    it[Transactions.isCleared] = true
                    it[Transactions.updatedAt] = now
                }
            }

            ReconciliationSessions.insert {
                it[ReconciliationSessions.accountId] = accountId.toInt()
                it[ReconciliationSessions.statementDate] = statementDateMillis
                it[ReconciliationSessions.statementBalance] = statementBalance
                it[ReconciliationSessions.isCompleted] = true
                it[ReconciliationSessions.completedAt] = now
                it[ReconciliationSessions.createdAt] = now
            }[ReconciliationSessions.id].value.toLong()
        }
        notifyBalancesChanged()
        sessionId
    }

    override fun notifyBalancesChanged() {
        balanceRefreshTrigger.value += 1
    }

    fun cleanup() {
        scope.cancel()
    }

    private fun ResultRow.toDomain(): Account {
        return Account(
            id = this[Accounts.id].value.toLong(),
            name = this[Accounts.name],
            type = AccountType.valueOf(this[Accounts.type]),
            institution = this[Accounts.institution],
            accountNumber = this[Accounts.accountNumber],
            currency = this[Accounts.currency],
            isActive = this[Accounts.isActive],
            isTaxAdvantaged = this[Accounts.isTaxAdvantaged],
            createdAt = Instant.fromEpochMilliseconds(this[Accounts.createdAt]),
            updatedAt = Instant.fromEpochMilliseconds(this[Accounts.updatedAt])
        )
    }
}

private const val TRANSFER_CATEGORY_NAME = "Account Transfer"

/**
 * The TRANSFER-type "Account Transfer" category (a default category), created if missing. Call
 * inside a transaction. Used for money moves that are neither income nor expense.
 */
internal fun transferCategoryId() =
    Categories.select(Categories.id)
        .where { (Categories.name eq TRANSFER_CATEGORY_NAME) and (Categories.type eq "TRANSFER") and Categories.parentId.isNull() }
        .firstOrNull()?.get(Categories.id)
        ?: Categories.insertAndGetId {
            it[Categories.name] = TRANSFER_CATEGORY_NAME
            it[Categories.type] = "TRANSFER"
            it[Categories.icon] = "sync_alt"
        }
