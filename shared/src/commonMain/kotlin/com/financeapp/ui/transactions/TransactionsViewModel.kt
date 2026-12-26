package com.financeapp.ui.transactions

import com.financeapp.domain.model.SplitItem
import com.financeapp.ui.supervisedViewModelScope
import com.financeapp.ui.launchReporting

import com.financeapp.domain.model.Account
import com.financeapp.domain.model.SavedSearch
import com.financeapp.domain.repository.SavedSearchRepository
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionWithDetails
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.CategoryRepository
import com.financeapp.domain.repository.PayeeRepository
import com.financeapp.domain.repository.TagRepository
import com.financeapp.domain.repository.TransactionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

data class TransactionFilter(
    val searchQuery: String = "",
    val categoryId: Long? = null,
    val showCleared: Boolean = true,
    val showUncleared: Boolean = true,
    val minAmount: Long? = null,
    val maxAmount: Long? = null,
    /** Inclusive date range (TODO 5.4); null leaves that end open. */
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null
)

/** The register filter a saved search stands for. */
fun SavedSearch.toFilter() = TransactionFilter(
    searchQuery = query, categoryId = categoryId, showCleared = showCleared, showUncleared = showUncleared,
    minAmount = minAmount, maxAmount = maxAmount, startDate = startDate, endDate = endDate
)

/** [filter] saved under [name]. */
fun savedSearchOf(name: String, filter: TransactionFilter) = SavedSearch(
    name = name, query = filter.searchQuery, categoryId = filter.categoryId,
    showCleared = filter.showCleared, showUncleared = filter.showUncleared,
    minAmount = filter.minAmount, maxAmount = filter.maxAmount,
    startDate = filter.startDate, endDate = filter.endDate
)

data class TransactionsUiState(
    val transactions: List<TransactionWithDetails> = emptyList(),
    val filteredTransactions: List<TransactionWithDetails> = emptyList(),
    val accountName: String = "",
    val accountBalance: Long = 0,
    val isLoading: Boolean = true,
    val filter: TransactionFilter = TransactionFilter(),
    val isFilterActive: Boolean = false,
    val accounts: List<Account> = emptyList(),
    val savedSearches: List<SavedSearch> = emptyList()
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class TransactionsViewModel(
    private val transactionRepository: TransactionRepository,
    private val accountRepository: AccountRepository,
    private val categoryRepository: CategoryRepository,
    private val payeeRepository: PayeeRepository,
    private val tagRepository: TagRepository,
    private val savedSearchRepository: SavedSearchRepository
) {
    private val scope = supervisedViewModelScope()

    private val _selectedAccountId = MutableStateFlow(0L)
    private val _filter = MutableStateFlow(TransactionFilter())

    var currentAccountId: Long = 0
        private set

    // Transactions are queried by account only. Filter/search changes must NOT re-subscribe
    // this DB query (N10) — the filter is applied in-memory downstream instead.
    private val transactionsForAccount: Flow<List<TransactionWithDetails>> =
        _selectedAccountId.flatMapLatest { accountId ->
            if (accountId == 0L) flowOf(emptyList())
            else transactionRepository.getTransactionsWithDetailsByAccount(accountId)
        }

    val uiState: StateFlow<TransactionsUiState> = combine(
        _selectedAccountId,
        transactionsForAccount,
        accountRepository.getAccountsWithBalances(),
        // R23: debounce so rapid typing in search doesn't refilter on every keystroke.
        _filter.debounce(SEARCH_DEBOUNCE_MS),
        savedSearchRepository.observeSavedSearches()
    ) { accountId, transactions, accountsWithBalances, filter, savedSearches ->
        if (accountId == 0L) {
            TransactionsUiState(savedSearches = savedSearches)
        } else {
            val accountInfo = accountsWithBalances.firstOrNull { it.account.id == accountId }
            val accountName = accountInfo?.account?.name ?: ""
            val accountBalance = accountInfo?.balance ?: 0L
            // A split transaction matches a category filter through any of its lines.
            val splitCategoryIds = if (filter.categoryId == null) emptyMap() else {
                val splitIds = transactions.filter { it.isSplit }.map { it.transaction.id }
                if (splitIds.isEmpty()) emptyMap()
                else transactionRepository.getSplitsByTransactionIds(splitIds)
                    .mapValues { (_, lines) -> lines.mapNotNull { it.categoryId }.toSet() }
            }
            val filtered = applyFilterToTransactions(transactions, filter, splitCategoryIds)
            val isActive = isFilterActive(filter)

            TransactionsUiState(
                transactions = transactions,
                filteredTransactions = filtered,
                accountName = accountName,
                accountBalance = accountBalance,
                isLoading = false,
                filter = filter,
                isFilterActive = isActive,
                accounts = accountsWithBalances.map { it.account },
                savedSearches = savedSearches
            )
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.Lazily,
        initialValue = TransactionsUiState()
    )

    fun loadTransactions(accountId: Long) {
        currentAccountId = accountId
        _selectedAccountId.value = accountId
    }

    fun updateSearchQuery(query: String) {
        _filter.value = _filter.value.copy(searchQuery = query)
    }

    fun updateFilter(filter: TransactionFilter) {
        _filter.value = filter
    }

    fun clearFilter() {
        _filter.value = TransactionFilter()
    }

    /** Saves [filter] as a named search (replacing one of the same name) and applies it (TODO 5.4). */
    fun saveSearch(name: String, filter: TransactionFilter) {
        _filter.value = filter
        scope.launchReporting("save the search") {
            savedSearchRepository.saveSearch(savedSearchOf(name, filter))
        }
    }

    /** Applies a saved search; a category deleted since it was saved is dropped from it. */
    fun applySavedSearch(search: SavedSearch) {
        scope.launchReporting("apply the saved search") {
            val categoryId = search.categoryId?.takeIf { categoryRepository.getCategoryById(it) != null }
            _filter.value = search.toFilter().copy(categoryId = categoryId)
        }
    }

    fun deleteSavedSearch(id: Long) {
        scope.launchReporting("delete the saved search") {
            savedSearchRepository.deleteSearch(id)
        }
    }

    private fun applyFilterToTransactions(
        transactions: List<TransactionWithDetails>,
        filter: TransactionFilter,
        splitCategoryIds: Map<Long, Set<Long>> = emptyMap()
    ): List<TransactionWithDetails> {
        return transactions.filter { txn ->
            // Search query - check payee, category, memo, amount
            val matchesSearch = if (filter.searchQuery.isBlank()) {
                true
            } else {
                val query = filter.searchQuery.lowercase()
                val payeeMatch = txn.payeeName?.lowercase()?.contains(query) == true
                val categoryMatch = txn.categoryName?.lowercase()?.contains(query) == true
                val memoMatch = txn.transaction.memo?.lowercase()?.contains(query) == true
                val amountMatch = formatAmount(txn.transaction.amount).contains(query)
                payeeMatch || categoryMatch || memoMatch || amountMatch
            }

            // Category filter
            val matchesCategory = filter.categoryId == null ||
                txn.transaction.categoryId == filter.categoryId ||
                splitCategoryIds[txn.transaction.id]?.contains(filter.categoryId) == true

            // Cleared status
            // If both showCleared and showUncleared are false, show all (prevent empty results)
            val matchesCleared = when {
                !filter.showCleared && !filter.showUncleared -> true
                txn.transaction.isCleared -> filter.showCleared
                else -> filter.showUncleared
            }

            // Amount range
            val matchesAmount = run {
                val amount = kotlin.math.abs(txn.transaction.amount)
                val minOk = filter.minAmount == null || amount >= filter.minAmount
                val maxOk = filter.maxAmount == null || amount <= filter.maxAmount
                minOk && maxOk
            }

            // Date range (inclusive)
            val date = txn.transaction.date
            val matchesDate = (filter.startDate == null || date >= filter.startDate) &&
                (filter.endDate == null || date <= filter.endDate)

            matchesSearch && matchesCategory && matchesCleared && matchesAmount && matchesDate
        }
    }

    private fun isFilterActive(filter: TransactionFilter): Boolean {
        // If both showCleared and showUncleared are false, treat as if both true (no filter)
        val clearedFilterActive = (filter.showCleared xor filter.showUncleared)
        return filter.searchQuery.isNotBlank() ||
            filter.categoryId != null ||
            clearedFilterActive ||
            filter.minAmount != null ||
            filter.maxAmount != null ||
            filter.startDate != null ||
            filter.endDate != null
    }

    private fun formatAmount(cents: Long): String {
        val absCents = kotlin.math.abs(cents)
        val wholeDollars = absCents / 100
        val centsPart = absCents % 100
        return "$wholeDollars.${centsPart.toString().padStart(2, '0')}"
    }

    fun addTransaction(
        amount: Long,
        payeeName: String?,
        categoryId: Long?,
        memo: String?,
        date: LocalDate,
        isCleared: Boolean,
        tagIds: List<Long> = emptyList(),
        splits: List<SplitItem> = emptyList()
    ) {
        val accountId = currentAccountId // another account may be opened before the save runs
        scope.launchReporting("save the transaction") {
            // Get or create payee
            val payeeId = payeeName?.let { name ->
                val existing = payeeRepository.getPayeeByName(name)
                existing?.id ?: payeeRepository.insertPayee(
                    com.financeapp.domain.model.Payee(name = name, defaultCategoryId = categoryId)
                )
            }

            val now = Clock.System.now()
            val transaction = Transaction(
                accountId = accountId,
                date = date,
                amount = amount,
                payeeId = payeeId,
                categoryId = categoryId,
                memo = memo,
                isCleared = isCleared,
                createdAt = now,
                updatedAt = now
            )
            // Row, tags and splits in one DB transaction: a bad split saves nothing (0.32).
            transactionRepository.insertTransactionWithDetails(transaction, tagIds, splits)

            // Notify transaction list and account list to refresh
            transactionRepository.notifyTransactionsChanged()
            accountRepository.notifyBalancesChanged()
        }
    }

    fun deleteTransaction(id: Long) {
        scope.launchReporting("delete the transaction") {
            transactionRepository.deleteTransaction(id)

            // Notify transaction list and account list to refresh
            transactionRepository.notifyTransactionsChanged()
            accountRepository.notifyBalancesChanged()
        }
    }

    /** Sets the category of all of [ids] (null = none), all or nothing; split transactions keep their lines' categories. */
    fun setCategory(ids: Collection<Long>, categoryId: Long?) {
        scope.launchReporting("categorize the transactions") { transactionRepository.setCategory(ids.toList(), categoryId) }
    }

    /** Adds [tagIds] to all of [ids], all or nothing, keeping the tags they have. */
    fun addTags(ids: Collection<Long>, tagIds: List<Long>) {
        scope.launchReporting("tag the transactions") { transactionRepository.addTags(ids.toList(), tagIds) }
    }

    fun toggleCleared(transaction: Transaction) {
        scope.launchReporting("update the transaction") {
            transactionRepository.updateTransaction(
                transaction.copy(
                    isCleared = !transaction.isCleared,
                    updatedAt = Clock.System.now()
                )
            )
            // Notify transaction list and account balances to refresh
            transactionRepository.notifyTransactionsChanged()
            accountRepository.notifyBalancesChanged()
        }
    }

    fun setCleared(transaction: Transaction, cleared: Boolean) {
        scope.launchReporting("update the transaction") {
            transactionRepository.updateTransaction(
                transaction.copy(
                    isCleared = cleared,
                    updatedAt = Clock.System.now()
                )
            )
            transactionRepository.notifyTransactionsChanged()
            accountRepository.notifyBalancesChanged()
        }
    }

    fun editTransaction(
        transaction: Transaction,
        categoryId: Long?,
        memo: String?,
        date: LocalDate,
        isCleared: Boolean,
        tagIds: List<Long>,
        /** New split lines; empty clears the split, null (bulk edits) leaves existing splits alone. */
        splits: List<SplitItem>? = null,
        /** Signed cents. A change follows the 0.44c rules in the repository (reconciled, transfers, splits). */
        amount: Long = transaction.amount
    ) {
        scope.launchReporting("save your changes") {
            // Row, tags and splits in one DB transaction: a bad split leaves no half-applied edit (0.32).
            transactionRepository.saveTransactionEdit(
                transaction.copy(
                    amount = amount,
                    categoryId = categoryId,
                    memo = memo,
                    date = date,
                    isCleared = isCleared,
                    updatedAt = Clock.System.now()
                ),
                tagIds,
                splits
            )

            // Notify that transactions changed (triggers transaction list refresh)
            transactionRepository.notifyTransactionsChanged()

            // Notify that balances changed (triggers account balance refresh)
            accountRepository.notifyBalancesChanged()
        }
    }

    suspend fun getSplitsForTransaction(transactionId: Long): List<SplitItem> =
        transactionRepository.getSplitsByTransactionIds(listOf(transactionId))[transactionId].orEmpty()

    suspend fun getTagsForTransaction(transactionId: Long): List<Long> {
        return tagRepository.getTagsForTransaction(transactionId).map { it.id }
    }

    fun addTransfer(
        amount: Long,
        toAccountId: Long,
        memo: String?,
        date: LocalDate
    ) {
        val fromAccountId = currentAccountId // another account may be opened before the save runs
        scope.launchReporting("create the transfer") {
            // Get account names for memo
            val fromAccount = accountRepository.getAccountById(fromAccountId)
            val toAccount = accountRepository.getAccountById(toAccountId)

            // Create transfer atomically in a single DB transaction
            transactionRepository.createTransfer(
                fromAccountId = fromAccountId,
                toAccountId = toAccountId,
                amount = amount,
                date = date,
                memo = memo,
                fromAccountName = fromAccount?.name ?: "account",
                toAccountName = toAccount?.name ?: "account"
            )

            accountRepository.notifyBalancesChanged()
        }
    }

    /**
     * Cleanup method to cancel all background coroutines.
     * Should be called when the ViewModel is no longer needed (e.g., in tests).
     */
    fun cleanup() {
        scope.cancel()
    }

    private companion object {
        // Debounce window for search/filter changes so the in-memory filter isn't recomputed
        // on every keystroke (R23). Short enough to feel instant.
        private const val SEARCH_DEBOUNCE_MS = 200L
    }
}
