package com.financeapp.ui.accounts

import com.financeapp.domain.loans.Amortization
import com.financeapp.domain.loans.PayoffProjection
import com.financeapp.domain.loans.parseRateMilliPercent
import com.financeapp.domain.model.Account
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.LoanRateChange
import com.financeapp.domain.model.LoanTerms
import com.financeapp.domain.model.ScheduledLoanPayment
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.LoanRepository
import com.financeapp.ui.components.formatCurrency
import com.financeapp.ui.launchReporting
import com.financeapp.ui.supervisedViewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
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
    /** Adjustable-rate changes, oldest first (TODO 2.9). */
    val rateChanges: List<LoanRateChange> = emptyList(),
    /** The schedule paying this loan each month, if any (TODO 2.9). */
    val scheduledPayment: ScheduledLoanPayment? = null,
    val error: String? = null,
    val message: String? = null,
    /** A payment is being, or was just, recorded; "Record payment" is off so a double-click pays once. */
    val isRecordingPayment: Boolean = false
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
        val rateChanges = loanRepository.getRateChanges(accountId)
        val scheduled = loanRepository.getScheduledPayment(accountId)
        _uiState.update { current ->
            withProjections(
                current.copy(
                    isLoading = false,
                    accountId = accountId,
                    accountName = account?.name.orEmpty(),
                    owedCents = owed,
                    terms = terms,
                    rateChanges = rateChanges,
                    scheduledPayment = scheduled,
                    paymentAccounts = all.filter { it.id != accountId && it.isActive && it.type != AccountType.LOAN },
                    message = message
                )
            )
        }
    }

    private fun withProjections(state: LoanUiState): LoanUiState {
        val terms = state.terms ?: return state.copy(projection = null, extraProjection = null)
        val first = Amortization.nextPaymentDate(today(), terms.paymentDayOfMonth)
        val changes = state.rateChanges.map { it.toRateChange() }
        fun project(extra: Long) =
            Amortization.project(state.owedCents, terms.annualRateMilliPercent, terms.monthlyPaymentCents, first, extra, changes, terms.paymentDayOfMonth)
        return state.copy(
            projection = project(0),
            extraProjection = if (state.extraPrincipalCents > 0) project(state.extraPrincipalCents) else null
        )
    }

    /**
     * Validates and saves the terms. When [termMonthsText] gives the months remaining, the payment is
     * calculated from them and the amount owed, whatever [paymentText] says. [escrowText] is the monthly
     * tax/insurance escrow on top of the payment (blank = none). Returns false (with [LoanUiState.error]
     * set) if anything is invalid, including a payment that doesn't cover the monthly interest.
     */
    fun saveTerms(
        rateText: String,
        paymentText: String,
        termMonthsText: String,
        paymentDayText: String,
        escrowText: String = ""
    ): Boolean {
        val state = _uiState.value
        fun fail(msg: String): Boolean { _uiState.update { it.copy(error = msg) }; return false }

        val rate = parseRateMilliPercent(rateText)
            ?: return fail("Enter the interest rate as a percentage, e.g. 6.125")
        val day = paymentDayText.trim().toIntOrNull()?.takeIf { it in 1..31 }
            ?: return fail("Enter the payment day of the month (1-31)")
        val payment = if (termMonthsText.isBlank() && paymentText.isNotBlank()) {
            com.financeapp.ui.components.parseDecimalToCents(paymentText)?.takeIf { it > 0 }
                ?: return fail("Enter the monthly payment, e.g. 1,199.10")
        } else {
            val months = termMonthsText.trim().toIntOrNull()?.takeIf { it in 1..Amortization.MAX_PAYMENTS }
                ?: return fail("Enter the monthly payment, or the months left to calculate it")
            if (state.owedCents == 0L) return fail("Nothing is owed, so enter the monthly payment instead of the months left")
            Amortization.paymentFor(state.owedCents, rate, months)
        }
        val escrow = if (escrowText.isBlank()) 0L else
            com.financeapp.ui.components.parseDecimalToCents(escrowText)?.takeIf { it >= 0 }
                ?: return fail("Enter the monthly escrow (taxes, insurance), e.g. 450.00, or leave it blank")
        val interest = Amortization.monthlyInterest(state.owedCents, rate)
        if (state.owedCents > 0 && payment <= interest) {
            return fail("A payment of ${formatCurrency(payment)} doesn't cover the ${formatCurrency(interest)} monthly interest, so the loan would never be paid off")
        }
        val terms = LoanTerms(state.accountId, rate, payment, day, escrowCents = escrow)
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
     * owed now goes to "Loan Interest", any escrow to "Loan Escrow", and the rest reduces the loan.
     * The final payment is only what is still owed plus its interest (and the escrow). Ignored while
     * a payment is being recorded and for a moment after, so a double-click never pays twice.
     */
    fun recordNextPayment(fromAccountId: Long) {
        val state = _uiState.value
        val row = state.projection?.rows?.firstOrNull() ?: return
        val escrow = state.terms?.escrowCents ?: 0L
        if (state.isRecordingPayment) return
        _uiState.update { it.copy(isRecordingPayment = true) }
        scope.launchReporting("record the loan payment") {
            try {
                loanRepository.recordPayment(
                    loanAccountId = state.accountId,
                    fromAccountId = fromAccountId,
                    date = today(),
                    paymentCents = row.paymentCents,
                    interestCents = row.interestCents,
                    escrowCents = escrow
                )
                accountRepository.notifyBalancesChanged()
                val escrowPart = if (escrow > 0) ", ${formatCurrency(escrow)} escrow" else ""
                refresh(
                    state.accountId,
                    message = "Recorded ${formatCurrency(row.paymentCents + escrow)}: ${formatCurrency(row.principalCents)} principal, ${formatCurrency(row.interestCents)} interest$escrowPart"
                )
                delay(DOUBLE_CLICK_MS)
            } finally {
                _uiState.update { it.copy(isRecordingPayment = false) }
            }
        }
    }

    /**
     * Adds an adjustable-rate change (TODO 2.9): from [dateText] (YYYY-MM-DD) on, payments use the
     * rate in [rateText] and, if [paymentText] isn't blank, that principal + interest payment.
     * Returns false (with [LoanUiState.error] set) if anything is invalid.
     */
    fun addRateChange(dateText: String, rateText: String, paymentText: String): Boolean {
        val state = _uiState.value
        fun fail(msg: String): Boolean { _uiState.update { it.copy(error = msg) }; return false }
        val date = runCatching { LocalDate.parse(dateText.trim()) }.getOrNull()
            ?: return fail("Enter the date the new rate starts as YYYY-MM-DD, e.g. 2027-03-01")
        val rate = parseRateMilliPercent(rateText)
            ?: return fail("Enter the new interest rate as a percentage, e.g. 7.25")
        val payment = if (paymentText.isBlank()) null else
            com.financeapp.ui.components.parseDecimalToCents(paymentText)?.takeIf { it > 0 }
                ?: return fail("Enter the new monthly payment, or leave it blank to keep the current one")
        if (state.rateChanges.any { it.effectiveDate == date }) return fail("There is already a rate change on that date")
        val change = LoanRateChange(accountId = state.accountId, effectiveDate = date, annualRateMilliPercent = rate, monthlyPaymentCents = payment)
        _uiState.update { withProjections(it.copy(rateChanges = (it.rateChanges + change).sortedBy { c -> c.effectiveDate }, error = null)) }
        scope.launchReporting("save the rate change") {
            loanRepository.addRateChange(change)
            refresh(state.accountId)
        }
        return true
    }

    fun deleteRateChange(id: Long) {
        val accountId = _uiState.value.accountId
        _uiState.update { withProjections(it.copy(rateChanges = it.rateChanges.filterNot { c -> c.id == id })) }
        scope.launchReporting("delete the rate change") {
            loanRepository.deleteRateChange(id)
            refresh(accountId)
        }
    }

    /**
     * Schedules the monthly payment from [fromAccountId] (TODO 2.9). It starts at the first payment
     * day after today, since today's payment may already have been recorded by hand. When entered
     * from the Scheduled screen, each payment splits itself by the amortization.
     */
    fun schedulePayments(fromAccountId: Long) {
        val state = _uiState.value
        val terms = state.terms ?: return
        val first = Amortization.nextPaymentDate(today().plus(1, DateTimeUnit.DAY), terms.paymentDayOfMonth)
        scope.launchReporting("schedule the loan payment") {
            loanRepository.schedulePayment(state.accountId, fromAccountId, first)
            refresh(state.accountId, message = "Scheduled monthly from ${formatDateShort(first)}")
        }
    }

    fun cancelScheduledPayments() {
        val accountId = _uiState.value.accountId
        scope.launchReporting("stop the loan payment schedule") {
            loanRepository.cancelScheduledPayment(accountId)
            refresh(accountId, message = "Payment schedule stopped")
        }
    }

    fun cleanup() {
        scope.cancel()
    }

    private companion object {
        /** Saving can finish between the two clicks of a double-click, so recording stays off this long after. */
        const val DOUBLE_CLICK_MS = 1_000L
    }
}

private val SHORT_MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "Jan 1, 2027", as the loan dialog shows dates. */
internal fun formatDateShort(date: LocalDate): String = "${SHORT_MONTHS[date.monthNumber - 1]} ${date.dayOfMonth}, ${date.year}"
