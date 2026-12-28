package com.financeapp.ui.accounts

import com.financeapp.ui.supervisedViewModelScope

import com.financeapp.domain.model.Account
import com.financeapp.domain.model.AccountDeletionSummary
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.Positions
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.domain.reporting.computeNetWorth
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Clock

data class AccountsUiState(
    val accounts: List<AccountWithBalance> = emptyList(),
    val isLoading: Boolean = true,
    val totalBalance: Long = 0
)

class AccountsViewModel(
    private val accountRepository: AccountRepository,
    private val investmentRepository: InvestmentRepository? = null
) {
    private val scope = supervisedViewModelScope()

    // Net worth includes investment holdings, not just transaction balances (H8).
    val uiState: StateFlow<AccountsUiState> = combine(
        accountRepository.getAccountsWithBalances(),
        investmentRepository?.getPositions() ?: flowOf(Positions(emptyList()))
    ) { accounts, positions ->
            AccountsUiState(
                accounts = accounts,
                isLoading = false,
                totalBalance = computeNetWorth(accounts, positions.holdings, positions.shorts)
            )
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.Lazily,
            initialValue = AccountsUiState()
        )

    fun addAccount(
        name: String,
        type: AccountType,
        institution: String?,
        accountNumber: String?,
        openingBalanceCents: Long = 0,
        isTaxAdvantaged: Boolean = false
    ) {
        scope.launch {
            val now = Clock.System.now()
            val account = Account(
                name = name,
                type = type,
                institution = institution,
                accountNumber = accountNumber,
                isTaxAdvantaged = isTaxAdvantaged,
                createdAt = now,
                updatedAt = now
            )
            accountRepository.insertAccountWithOpeningBalance(account, openingBalanceCents, openingDate = null)
        }
    }

    fun updateAccount(account: Account) {
        scope.launch {
            accountRepository.updateAccount(
                account.copy(updatedAt = Clock.System.now())
            )
        }
    }

    /** What deleting the account would delete with it, for the confirmation. */
    suspend fun getDeletionSummary(id: Long): AccountDeletionSummary = accountRepository.getDeletionSummary(id)

    fun deleteAccount(id: Long) {
        scope.launch {
            accountRepository.deleteAccount(id)
        }
    }

    /**
     * Cleanup method to cancel all background coroutines.
     * Should be called when the ViewModel is no longer needed (e.g., in tests).
     */
    fun cleanup() {
        scope.cancel()
    }
}
