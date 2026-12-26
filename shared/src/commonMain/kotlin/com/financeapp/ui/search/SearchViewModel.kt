package com.financeapp.ui.search

import com.financeapp.ui.launchReporting
import com.financeapp.ui.supervisedViewModelScope

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.financeapp.domain.model.TransactionWithDetails
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.domain.repository.TagRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

data class SearchUiState(
    val allTransactions: List<TransactionWithDetails> = emptyList(),
    val filteredTransactions: List<TransactionWithDetails> = emptyList(),
    val isLoading: Boolean = false
)

class SearchViewModel(
    private val transactionRepository: TransactionRepository,
    private val tagRepository: TagRepository,
    private val accountRepository: AccountRepository
) {
    // Supervised like every other VM (N6): failures surface via AppErrorBus instead of vanishing.
    private val viewModelScope = supervisedViewModelScope()

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    var searchQuery by mutableStateOf("")
        private set

    init {
        loadAllTransactions()
    }

    private fun loadAllTransactions() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true)
            transactionRepository.getAllTransactionsWithDetails().collect { transactions ->
                _uiState.value = _uiState.value.copy(
                    allTransactions = transactions,
                    filteredTransactions = filterTransactions(transactions, searchQuery),
                    isLoading = false
                )
            }
        }
    }

    /** Stops the background loader; the screen that owned this view model is gone. */
    fun cleanup() {
        viewModelScope.cancel()
    }

    fun updateSearchQuery(query: String) {
        searchQuery = query
        val filtered = filterTransactions(_uiState.value.allTransactions, query)
        _uiState.value = _uiState.value.copy(filteredTransactions = filtered)
    }

    private fun filterTransactions(
        transactions: List<TransactionWithDetails>,
        query: String
    ): List<TransactionWithDetails> {
        if (query.isBlank()) {
            return transactions
        }

        val lowerQuery = query.lowercase()
        return transactions.filter { txn ->
            // Search in payee name
            txn.payeeName?.lowercase()?.contains(lowerQuery) == true ||
            // Search in memo
            txn.transaction.memo?.lowercase()?.contains(lowerQuery) == true ||
            // Search in category
            txn.categoryName?.lowercase()?.contains(lowerQuery) == true ||
            // Search in account name
            txn.accountName.lowercase().contains(lowerQuery) ||
            // Search in amount (formatted as dollars)
            formatAmount(txn.transaction.amount).contains(lowerQuery)
        }
    }

    private fun formatAmount(amountCents: Long): String {
        val absCents = kotlin.math.abs(amountCents)
        val wholeDollars = absCents / 100
        val centsPart = absCents % 100
        return "$wholeDollars.${centsPart.toString().padStart(2, '0')}"
    }

    fun deleteTransaction(id: Long) {
        viewModelScope.launchReporting("delete the transaction") {
            transactionRepository.deleteTransaction(id)
            accountRepository.notifyBalancesChanged()
        }
    }

    fun editTransaction(
        txn: com.financeapp.domain.model.Transaction,
        categoryId: Long?,
        memo: String?,
        date: kotlinx.datetime.LocalDate,
        isCleared: Boolean,
        tagIds: List<Long>,
        splits: List<com.financeapp.domain.model.SplitItem>? = null,
        /** Signed cents; a change follows the 0.44c rules in the repository. */
        amount: Long = txn.amount
    ) {
        viewModelScope.launchReporting("save the transaction") {
            val updated = txn.copy(
                amount = amount,
                categoryId = categoryId,
                memo = memo?.ifBlank { null },
                date = date,
                isCleared = isCleared
            )
            // Row, tags and splits in one DB transaction; observers are notified once it commits (0.32).
            transactionRepository.saveTransactionEdit(updated, tagIds, splits)

            // Refresh account balances
            accountRepository.notifyBalancesChanged()
        }
    }

    suspend fun getTagsForTransaction(transactionId: Long): List<Long> {
        return tagRepository.getTagsForTransaction(transactionId).map { it.id }
    }

    fun dispose() {
        viewModelScope.cancel()
    }
}
