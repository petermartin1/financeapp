package com.financeapp.ui.connections

import com.financeapp.ui.supervisedViewModelScope

import com.financeapp.data.ofx.BankConfigs
import com.financeapp.data.ofx.BankConnectionInfo
import com.financeapp.data.ofx.OfxRepository
import com.financeapp.data.ofx.SyncSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime

class ConnectionsViewModel(
    private val ofxRepository: OfxRepository,
    // Test seam: "today" for the sync window. Production uses the system clock and zone.
    private val today: () -> LocalDate = {
        Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    }
) {
    private val scope = supervisedViewModelScope()

    private val _uiState = MutableStateFlow(ConnectionsUiState())
    val uiState: StateFlow<ConnectionsUiState> = _uiState.asStateFlow()

    init {
        loadConnections()
    }

    private fun loadConnections() {
        scope.launch {
            ofxRepository.getAllConnections().collect { connections ->
                _uiState.value = _uiState.value.copy(connections = connections)
            }
        }
    }

    fun addConnection(bankName: String, userId: String, password: String) {
        _uiState.value = _uiState.value.copy(isLoading = true, error = null)

        scope.launch {
            val result = ofxRepository.addConnection(bankName, userId, password)

            if (result.isSuccess) {
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    showAddDialog = false
                )
            } else {
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    error = com.financeapp.ui.error.ErrorMessages.describe(result.exceptionOrNull(), "Couldn't add the connection. Check the bank URL and your login details, then try again.")
                )
            }
        }
    }

    fun syncConnection(connectionId: Long) {
        if (connectionId in _uiState.value.syncingConnectionIds) return // already running
        _uiState.value = _uiState.value.copy(
            syncingConnectionIds = _uiState.value.syncingConnectionIds + connectionId,
            error = null
        )

        scope.launch {
            val now = today()
            // Reach back to the last sync (with an overlap; fitId dedup drops repeats) so a gap
            // longer than the default 30-day window doesn't silently lose transactions.
            val defaultStart = now.minus(DEFAULT_SYNC_DAYS, DateTimeUnit.DAY)
            val lastSyncedDate = ofxRepository.getConnectionById(connectionId)?.lastSynced
                ?.toLocalDateTime(TimeZone.currentSystemDefault())?.date
            val startDate = lastSyncedDate
                ?.minus(SYNC_OVERLAP_DAYS, DateTimeUnit.DAY)
                ?.let { minOf(it, defaultStart) }
                ?: defaultStart

            val result = ofxRepository.syncConnection(connectionId, startDate, now)

            if (result.isSuccess) {
                _uiState.value = _uiState.value.copy(
                    syncingConnectionIds = _uiState.value.syncingConnectionIds - connectionId,
                    lastSyncSummary = result.getOrNull()
                )
            } else {
                _uiState.value = _uiState.value.copy(
                    syncingConnectionIds = _uiState.value.syncingConnectionIds - connectionId,
                    error = com.financeapp.ui.error.ErrorMessages.describe(result.exceptionOrNull(), "Couldn't sync with the bank. Check your internet connection and login details, then try again.")
                )
            }
        }
    }

    fun deleteConnection(connectionId: Long) {
        scope.launch {
            ofxRepository.deleteConnection(connectionId)
        }
    }

    fun showAddDialog() {
        _uiState.value = _uiState.value.copy(showAddDialog = true, error = null)
    }

    fun hideAddDialog() {
        _uiState.value = _uiState.value.copy(showAddDialog = false, error = null)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    fun clearSyncSummary() {
        _uiState.value = _uiState.value.copy(lastSyncSummary = null)
    }

    fun cleanup() {
        scope.cancel()
    }

    private companion object {
        const val DEFAULT_SYNC_DAYS = 30
        const val SYNC_OVERLAP_DAYS = 7
    }
}

data class ConnectionsUiState(
    val connections: List<BankConnectionInfo> = emptyList(),
    val availableBanks: List<String> = BankConfigs.ALL_BANKS.map { it.name },
    val isLoading: Boolean = false,
    /** Connections being synced right now; several can run at once. */
    val syncingConnectionIds: Set<Long> = emptySet(),
    val showAddDialog: Boolean = false,
    val lastSyncSummary: SyncSummary? = null,
    val error: String? = null
)
