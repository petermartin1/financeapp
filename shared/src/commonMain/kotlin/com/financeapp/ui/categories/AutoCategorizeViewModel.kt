package com.financeapp.ui.categories

import com.financeapp.domain.categorize.AutoCategorizer
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.categorize.CategorySuggestion
import com.financeapp.domain.repository.BulkCategoryRepository
import com.financeapp.domain.repository.CategoryRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.ui.launchReporting
import com.financeapp.ui.supervisedViewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * State of the bulk auto-categorize review (TODO 5.1). [isOpen] while the review is showing;
 * [selected] holds the transaction ids whose suggestion will be applied.
 */
data class AutoCategorizeUiState(
    val isOpen: Boolean = false,
    val isScanning: Boolean = false,
    val isApplying: Boolean = false,
    val suggestions: List<CategorySuggestion> = emptyList(),
    val selected: Set<Long> = emptySet(),
    /** How many transactions the last apply categorized; shown once the review closes. */
    val appliedCount: Int? = null
)

/**
 * Suggests categories for existing uncategorized transactions with the category predictor, lets
 * the user review them (confident ones preselected), and applies the chosen ones in one DB
 * transaction. Nothing is written until [apply].
 */
class AutoCategorizeViewModel(
    private val transactionRepository: TransactionRepository,
    private val categoryRepository: CategoryRepository,
    private val predictionService: CategoryPredictionService,
    private val bulkCategoryRepository: BulkCategoryRepository
) {
    private val scope = supervisedViewModelScope()
    private val autoCategorizer = AutoCategorizer(predictionService)

    private val _uiState = MutableStateFlow(AutoCategorizeUiState())
    val uiState: StateFlow<AutoCategorizeUiState> = _uiState
    private var scanJob: Job? = null

    /** Opens the review and scans every uncategorized transaction for a suggestion. */
    fun start() {
        if (_uiState.value.isOpen) return
        _uiState.value = AutoCategorizeUiState(isOpen = true, isScanning = true)
        scanJob = scope.launchReporting("suggest categories", onError = { _uiState.value = AutoCategorizeUiState() }) {
            val suggestions = autoCategorizer.suggest(
                transactionRepository.getAllTransactionsWithDetails().first(),
                categoryRepository.getAllCategories().first()
            )
            _uiState.update {
                it.copy(
                    isScanning = false,
                    suggestions = suggestions,
                    selected = suggestions.filter { s -> s.autoApply }.map { s -> s.transactionId }.toSet()
                )
            }
        }
    }

    fun toggle(transactionId: Long) = _uiState.update {
        it.copy(selected = if (transactionId in it.selected) it.selected - transactionId else it.selected + transactionId)
    }

    fun selectAll() = _uiState.update { it.copy(selected = it.suggestions.map { s -> s.transactionId }.toSet()) }

    fun selectNone() = _uiState.update { it.copy(selected = emptySet()) }

    /** Writes the selected suggestions in one DB transaction, then closes the review. */
    fun apply() {
        val state = _uiState.value
        if (!state.isOpen || state.isScanning || state.isApplying || state.selected.isEmpty()) return
        val assignments = state.suggestions
            .filter { it.transactionId in state.selected }
            .associate { it.transactionId to it.categoryId }
        _uiState.value = state.copy(isApplying = true)
        scope.launchReporting("categorize the transactions", onError = { _uiState.update { it.copy(isApplying = false) } }) {
            val count = bulkCategoryRepository.applyCategories(assignments)
            // The learned model trains on categorized history, so retrain before the next prediction.
            predictionService.invalidate()
            _uiState.value = AutoCategorizeUiState(appliedCount = count)
        }
    }

    /** Closes the review without writing anything. */
    fun dismiss() {
        scanJob?.cancel()
        _uiState.value = AutoCategorizeUiState()
    }

    fun clearResult() = _uiState.update { it.copy(appliedCount = null) }

    fun cleanup() {
        scope.cancel()
    }
}
