package com.financeapp.ui.reconcile

import com.financeapp.ui.supervisedViewModelScope
import com.financeapp.ui.launchReporting

import com.financeapp.ui.transactions.transactionDisplayTitle
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.domain.repository.AccountRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlinx.datetime.*

class ReconcileViewModel(
    private val transactionRepository: TransactionRepository,
    private val accountRepository: AccountRepository
) {
    private val scope = supervisedViewModelScope()

    private val _uiState = MutableStateFlow(ReconcileUiState())
    val uiState: StateFlow<ReconcileUiState> = _uiState.asStateFlow()

    private var lastSessionId = 0

    // The open session's load; replaced or cancelled with it, so it can never fill another session.
    private var loadJob: Job? = null

    fun startReconciliation(accountId: Long, statementDate: LocalDate, statementBalance: Long) {
        // Start from a fresh state: the view model outlives a session, so copying the previous
        // state would carry over isCompleted (closing the new session at once) and stale rows.
        _uiState.value = ReconcileUiState(
            accountId = accountId,
            statementDate = statementDate,
            statementBalance = statementBalance,
            sessionId = ++lastSessionId,
            isActive = true
        )
        loadTransactions(accountId)
    }

    /** Loads the account's open rows, ticking those in [selectedIds]. */
    private fun loadTransactions(accountId: Long, selectedIds: Set<Long> = emptySet()) {
        loadJob?.cancel()
        _uiState.value = _uiState.value.copy(isLoading = true)
        loadJob = scope.launchReporting(
            "load the transactions to reconcile",
            onError = { _uiState.value = _uiState.value.copy(isLoading = false) }
        ) {
            // Get last reconciled balance (sum of reconciled transactions only)
            val reconciledBalance = accountRepository.getReconciledBalance(accountId)

            // Get unreconciled transactions
            val allTransactions = transactionRepository.getTransactionsWithDetailsByAccount(accountId).first()
            val transactions = allTransactions
                .filter { !it.transaction.isReconciled }
                .map { details ->
                    val txn = details.transaction
                    val title = transactionDisplayTitle(details.payeeName, txn.importedName, txn.memo)
                    ReconcileTransaction(
                        id = txn.id,
                        date = txn.date,
                        amount = txn.amount,
                        payeeId = txn.payeeId,
                        title = title,
                        memo = txn.memo?.takeIf { it.isNotBlank() && it != title },
                        isSelected = txn.id in selectedIds
                    )
                }

            _uiState.value = _uiState.value.copy(
                reconciledBalance = reconciledBalance,
                transactions = transactions,
                isLoading = false
            )
            updateDifference()
        }
    }

    fun toggleTransaction(transactionId: Long) =
        select { if (it.id == transactionId) !it.isSelected else it.isSelected }

    fun selectAll() = select { true }

    fun selectNone() = select { false }

    /** Ticks each row for which [isSelected] says so. Ignored while the session is being saved. */
    private fun select(isSelected: (ReconcileTransaction) -> Boolean) {
        val state = _uiState.value
        if (state.isSaving) return
        _uiState.value = state.copy(transactions = state.transactions.map { it.copy(isSelected = isSelected(it)) })
        updateDifference()
    }

    private fun updateDifference() {
        val state = _uiState.value
        val selectedTotal = state.transactions
            .filter { it.isSelected }
            .sumOf { it.amount }
        val clearedBalance = state.reconciledBalance + selectedTotal
        val difference = state.statementBalance - clearedBalance

        _uiState.value = state.copy(
            clearedBalance = clearedBalance,
            difference = difference
        )
    }

    fun completeReconciliation() {
        val state = _uiState.value
        if (!state.isActive || state.isLoading || state.isSaving || state.difference != 0L) return
        val reconciledIds = state.transactions.filter { it.isSelected }.map { it.id }
        fun stillOpen() = _uiState.value.sessionId == state.sessionId

        _uiState.value = state.copy(isSaving = true)
        scope.launchReporting(
            "complete the reconciliation",
            onError = {
                // Something changed underneath: show the rows as they are now, keeping the ticks.
                if (stillOpen()) {
                    _uiState.value = _uiState.value.copy(isSaving = false)
                    loadTransactions(state.accountId, selectedIds = reconciledIds.toSet())
                }
            }
        ) {
            // Mark the selected transactions reconciled and record the session atomically (R24).
            accountRepository.completeReconciliation(
                accountId = state.accountId,
                statementDate = state.statementDate,
                statementBalance = state.statementBalance,
                transactionIds = reconciledIds
            )
            transactionRepository.notifyTransactionsChanged()

            if (stillOpen()) _uiState.value = ReconcileUiState(isCompleted = true)
        }
    }

    fun cancelReconciliation() {
        loadJob?.cancel()
        _uiState.value = ReconcileUiState()
    }

    fun cleanup() {
        scope.cancel()
    }
}

data class ReconcileUiState(
    /** Tells one session from the next, even for the same account; 0 when there is none. */
    val sessionId: Int = 0,
    val accountId: Long = 0,
    val statementDate: LocalDate = Clock.System.now()
        .toLocalDateTime(TimeZone.currentSystemDefault()).date,
    val statementBalance: Long = 0,
    val reconciledBalance: Long = 0,
    val clearedBalance: Long = 0,
    val difference: Long = 0,
    val transactions: List<ReconcileTransaction> = emptyList(),
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val isActive: Boolean = false,
    val isCompleted: Boolean = false
)

data class ReconcileTransaction(
    val id: Long,
    val date: LocalDate,
    val amount: Long,
    val payeeId: Long?,
    /** Payee, else the bank's text, else the memo, as in the register. */
    val title: String,
    /** Null when it is already the [title]. */
    val memo: String?,
    val isSelected: Boolean
)
