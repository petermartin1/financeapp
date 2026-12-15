package com.financeapp.ui.onboarding

import com.financeapp.domain.model.Account
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.PreferencesRepository
import com.financeapp.ui.launchReporting
import com.financeapp.ui.supervisedViewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Clock

/** Where first-launch onboarding is (TODO 7.3). HIDDEN means the normal app is shown. */
enum class OnboardingStep { HIDDEN, WELCOME, IMPORT }

data class OnboardingUiState(
    val step: OnboardingStep = OnboardingStep.HIDDEN,
    /** The account added in the WELCOME step, offered as the import target. */
    val accountId: Long? = null,
    val accountName: String? = null
)

/**
 * Guides a new user through the steps after creating the master password: add a first account
 * (with its opening balance), then optionally import a file into it. Shown only on a first launch,
 * i.e. when there are no accounts and onboarding was never finished or skipped; existing users
 * with accounts are marked as onboarded without seeing it.
 */
class OnboardingViewModel(
    private val accountRepository: AccountRepository,
    private val preferencesRepository: PreferencesRepository
) {
    private val scope = supervisedViewModelScope()

    private val _uiState = MutableStateFlow(OnboardingUiState())
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            if (preferencesRepository.isOnboardingDone()) return@launch
            if (accountRepository.getAllAccounts().first().isNotEmpty()) {
                preferencesRepository.markOnboardingDone()
            } else {
                _uiState.value = OnboardingUiState(step = OnboardingStep.WELCOME)
            }
        }
    }

    fun addFirstAccount(
        name: String,
        type: AccountType,
        institution: String?,
        accountNumber: String?,
        openingBalanceCents: Long,
        isTaxAdvantaged: Boolean = false
    ) {
        scope.launchReporting("add the account") {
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
            val id = accountRepository.insertAccountWithOpeningBalance(account, openingBalanceCents, openingDate = null)
            _uiState.value = OnboardingUiState(step = OnboardingStep.IMPORT, accountId = id, accountName = name)
        }
    }

    /** Leaves onboarding now; it is not shown again. */
    fun skip() = finish()

    /** Leaves onboarding now (the app shows at once) and remembers it for later launches. */
    fun finish() {
        _uiState.value = OnboardingUiState(step = OnboardingStep.HIDDEN)
        scope.launchReporting("save the onboarding status") { preferencesRepository.markOnboardingDone() }
    }

    fun cleanup() {
        scope.cancel()
    }
}
