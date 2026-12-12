package com.financeapp.ui.categories

import com.financeapp.ui.supervisedViewModelScope

import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.CategoryUsage
import com.financeapp.domain.repository.CategoryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CategoriesUiState(
    val categories: List<Category> = emptyList(),
    val isLoading: Boolean = true
)

/** A delete waiting for the user to confirm, with what the category is still used by. */
data class PendingCategoryDelete(
    val category: Category,
    val usage: CategoryUsage
)

class CategoriesViewModel(
    private val categoryRepository: CategoryRepository
) {
    private val scope = supervisedViewModelScope()

    val uiState: StateFlow<CategoriesUiState> = categoryRepository.getAllCategories()
        .map { categories ->
            CategoriesUiState(
                categories = categories,
                isLoading = false
            )
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.Lazily,
            initialValue = CategoriesUiState()
        )

    fun addCategory(
        name: String,
        type: CategoryType,
        parentId: Long?,
        icon: String?,
        color: String?
    ) {
        scope.launch {
            val category = Category(
                name = name,
                type = type,
                parentId = parentId,
                icon = icon,
                color = color
            )
            categoryRepository.insertCategory(category)
        }
    }

    /** Marks [category] as tax-related or not, for the tax summary report (TODO 2.4). */
    fun setTaxRelated(category: Category, taxRelated: Boolean) {
        scope.launch {
            categoryRepository.updateCategory(category.copy(isTaxRelated = taxRelated))
        }
    }

    private val _pendingDelete = MutableStateFlow<PendingCategoryDelete?>(null)
    val pendingDelete: StateFlow<PendingCategoryDelete?> = _pendingDelete

    fun deleteCategory(id: Long) {
        scope.launch {
            categoryRepository.deleteCategory(id)
        }
    }

    /** Opens the delete confirmation with the category's usage counts; nothing is deleted yet. */
    fun requestDelete(category: Category) {
        scope.launch {
            _pendingDelete.value = PendingCategoryDelete(category, categoryRepository.getCategoryUsage(category.id))
        }
    }

    fun cancelDelete() {
        _pendingDelete.value = null
    }

    /** Deletes the pending category, moving its references to [reassignTo] (null: leave uncategorized). */
    fun confirmDelete(reassignTo: Long?) {
        val pending = _pendingDelete.value ?: return
        _pendingDelete.value = null
        scope.launch {
            categoryRepository.deleteCategory(pending.category.id, reassignTo)
        }
    }

    fun getCategoriesByType(type: CategoryType): List<Category> {
        return uiState.value.categories.filter { it.type == type }
    }

    /**
     * Cleanup method to cancel all background coroutines.
     * Should be called when the ViewModel is no longer needed (e.g., in tests).
     */
    fun cleanup() {
        scope.cancel()
        // No need to wait - cancellation will be processed by test dispatcher
    }
}
