package com.financeapp.ui.accounts

import com.financeapp.domain.loans.Amortization
import com.financeapp.domain.loans.PayoffProjection
import com.financeapp.domain.loans.parseRateMilliPercent
import com.financeapp.domain.model.Account
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.LoanTerms
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.LoanRepository
import com.financeapp.ui.components.formatCurrency
import com.financeapp.ui.launchReporting
import com.financeapp.ui.supervisedViewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock

data class LoanUiState(
    val isLoading: Boolean = true,
    val accountId: Long = 0,
    val accountName: String = "",
    /** What is still owed, as a positive amount (the account balance negated; 0 if paid off). */
    val owedCents: Long = 0,
    val terms: LoanTerms? = null,
    /** Payments from the next payment date to payoff; null without terms or if it never pays off. */
    val projection: PayoffProjection? = null,
    val extraPrincipalCents: Long = 0,
    val extraProjection: PayoffProjection? = null,
    /** Accounts a payment can come from (active, not loans). */
    val paymentAccounts: List<Account> = emptyList(),
    val error: String? = null,
    val message: String? = null
) {
    val interestSavedCents: Long
        get() = if (projection != null && extraProjection != null)
            projection.totalInterestCents - extraProjection.totalInterestCents else 0
}

/** Loan details: terms entry, the amortization/payoff projection, and recording payments (TODO 2.3). */
class LoanViewModel(
    private val loanRepository: LoanRepository,
    private val accountRepository: AccountRepository,
    private val today: () -> LocalDate = { Clock.System.todayIn(TimeZone.currentSystemDefault()) }
) {
    private val scope = supervisedViewModelScope()
    private val _uiState = MutableStateFlow(LoanUiState())
    val uiState: StateFlow<LoanUiState> = _uiState.asStateFlow()

    fun load(accountId: Long) {
        _uiState.value = LoanUiState(isLoading = true, accountId = accountId)
        scope.launchReporting("load the loan") { refresh(accountId) }
    }

    private suspend fun refresh(accountId: Long, message: String? = null) {
        val all = accountRepository.getAllAccounts().first()
        val account = all.firstOrNull { it.id == accountId } ?: accountRepository.getAccountById(accountId)
        val owed = (-accountRepository.getAccountBalance(accountId)).coerceAtLeast(0)
        val terms = loanRepository.getTerms(accountId)
        _uiState.update { current ->
            withProjections(
                current.copy(
                    isLoading = false,
                    accountId = accountId,
                    accountName = account?.name.orEmpty(),
                    owedCents = owed,
                    terms = terms,
                    paymentAccounts = all.filter { it.id != accountId && it.isActive && it.type != AccountType.LOAN },
                    message = message
                )
            )
        }
    }

    private fun withProjections(state: LoanUiState): LoanUiState {
        val terms = state.terms ?: return state.copy(projection = null, extraProjection = null)
        val first = Amortization.nextPaymentDate(today(), terms.paymentDayOfMonth)
        fun project(extra: Long) =
            Amortization.project(state.owedCents, terms.annualRateMilliPercent, terms.monthlyPaymentCents, first, extra)
        return state.copy(
            projection = project(0),
            extraProjection = if (state.extraPrincipalCents > 0) project(state.extraPrincipalCents) else null
        )
    }

    /**
     * Validates and saves the terms. The payment may be left blank when [termMonthsText] gives the
     * months remaining; it is then calculated from the amount owed. Returns false (with [LoanUiState.error]
     * set) if anything is invalid, including a payment that doesn't cover the monthly interest.
     */
    fun saveTerms(rateText: String, paymentText: String, termMonthsText: String, paymentDayText: String): Boolean {
        val state = _uiState.value
        fun fail(msg: String): Boolean { _uiState.update { it.copy(error = msg) }; return false }

        val rate = parseRateMilliPercent(rateText)
            ?: return fail("Enter the interest rate as a percentage, e.g. 6.125")
        val day = paymentDayText.trim().toIntOrNull()?.takeIf { it in 1..31 }
            ?: return fail("Enter the payment day of the month (1-31)")
        val payment = if (paymentText.isNotBlank()) {
            com.financeapp.ui.components.parseDecimalToCents(paymentText)?.takeIf { it > 0 }
                ?: return fail("Enter the monthly payment, e.g. 1,199.10")
        } else {
            val months = termMonthsText.trim().toIntOrNull()?.takeIf { it in 1..Amortization.MAX_PAYMENTS }
                ?: return fail("Enter the monthly payment, or the months left to calculate it")
            Amortization.paymentFor(state.owedCents, rate, months)
        }
        val interest = Amortization.monthlyInterest(state.owedCents, rate)
        if (state.owedCents > 0 && payment <= interest) {
            return fail("A payment of ${formatCurrency(payment)} doesn't cover the ${formatCurrency(interest)} monthly interest, so the loan would never be paid off")
        }
        val terms = LoanTerms(state.accountId, rate, payment, day)
        _uiState.update { withProjections(it.copy(terms = terms, error = null)) }
        scope.launchReporting("save the loan terms") { loanRepository.saveTerms(terms) }
        return true
    }

    /** Extra principal added to every payment, for the "pay it off sooner" projection. Blank clears it. */
    fun setExtraPrincipal(text: String) {
        val cents = if (text.isBlank()) 0L
        else com.financeapp.ui.components.parseDecimalToCents(text)?.takeIf { it >= 0 } ?: return
        _uiState.update { withProjections(it.copy(extraPrincipalCents = cents)) }
    }

    /**
     * Records the next scheduled payment, dated today, from [fromAccountId]: the interest on what is
     * owed now goes to "Loan Interest" and the rest reduces the loan. The final payment is only
     * what is still owed plus its interest.
     */
    fun recordNextPayment(fromAccountId: Long) {
        val state = _uiState.value
        val row = state.projection?.rows?.firstOrNull() ?: return
        scope.launchReporting("record the loan payment") {
            loanRepository.recordPayment(
                loanAccountId = state.accountId,
                fromAccountId = fromAccountId,
                date = today(),
                paymentCents = row.paymentCents,
                interestCents = row.interestCents
            )
            accountRepository.notifyBalancesChanged()
            refresh(
                state.accountId,
                message = "Recorded ${formatCurrency(row.paymentCents)}: ${formatCurrency(row.principalCents)} principal, ${formatCurrency(row.interestCents)} interest"
            )
        }
    }

    fun cleanup() {
        scope.cancel()
    }
}
