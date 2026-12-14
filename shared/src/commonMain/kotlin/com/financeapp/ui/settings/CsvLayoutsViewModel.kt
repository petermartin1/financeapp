package com.financeapp.ui.settings

import com.financeapp.data.fileimport.SavedCsvLayout
import com.financeapp.domain.model.Account
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.CsvLayoutRepository
import com.financeapp.ui.supervisedViewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** One saved CSV layout as Settings lists it. */
data class CsvLayoutItem(val id: Long, val title: String, val columns: String)

/** "<account name> (<institution>)" and the file's header names, most recently used first. */
fun csvLayoutItems(layouts: List<SavedCsvLayout>, accounts: List<Account>): List<CsvLayoutItem> {
    val byId = accounts.associateBy { it.id }
    return layouts.map { layout ->
        val account = byId[layout.accountId]
        val name = account?.name ?: "Deleted account"
        val institution = account?.institution?.trim()?.takeIf { it.isNotEmpty() }
        CsvLayoutItem(
            id = layout.id,
            title = if (institution != null) "$name ($institution)" else name,
            columns = layout.headers.filter { it.isNotBlank() }.joinToString(", ")
        )
    }
}

/** The saved CSV layouts listed in Settings, each deletable. */
class CsvLayoutsViewModel(
    private val repository: CsvLayoutRepository,
    accountRepository: AccountRepository
) {
    private val scope = supervisedViewModelScope()
    private val _items = MutableStateFlow<List<CsvLayoutItem>>(emptyList())
    val items: StateFlow<List<CsvLayoutItem>> = _items.asStateFlow()

    init {
        scope.launch {
            combine(repository.observeLayouts(), accountRepository.getAllAccounts()) { layouts, accounts ->
                csvLayoutItems(layouts, accounts)
            }.collect { _items.value = it }
        }
    }

    fun delete(id: Long) {
        scope.launch { repository.deleteLayout(id) }
    }
}
