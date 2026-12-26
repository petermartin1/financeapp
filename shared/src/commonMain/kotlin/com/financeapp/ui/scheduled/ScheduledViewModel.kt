package com.financeapp.ui.scheduled

import com.financeapp.ui.supervisedViewModelScope

import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.ScheduledTransactionWithDetails
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.model.Payee
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.LoanRepository
import com.financeapp.domain.repository.PayeeRepository
import com.financeapp.domain.repository.ScheduledTransactionRepository
import com.financeapp.domain.repository.TransactionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlinx.datetime.*

class ScheduledViewModel(
    private val scheduledTransactionRepository: ScheduledTransactionRepository,
    private val transactionRepository: TransactionRepository,
    private val accountRepository: AccountRepository,
    private val payeeRepository: PayeeRepository,
    // Enters schedules that pay a loan (TODO 2.9). Without it such schedules are left untouched
    // rather than posted as one unsplit amount.
    private val loanRepository: LoanRepository? = null
) {
    private val scope = supervisedViewModelScope()

    private val _uiState = MutableStateFlow(ScheduledUiState())
    val uiState: StateFlow<ScheduledUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            scheduledTransactionRepository.getAllScheduledTransactions()
                .collect { scheduled ->
                    _uiState.value = _uiState.value.copy(
                        scheduledTransactions = scheduled,
                        isLoading = false
                    )
                }
        }
        scope.launch {
            payeeRepository.getAllPayees().collect { payees ->
                _uiState.value = _uiState.value.copy(payees = payees)
            }
        }
    }

    fun loadScheduledTransactions() {
        // No longer needed - Flow automatically updates
        // Kept for compatibility in case called from UI
    }

    fun addScheduledTransaction(
        accountId: Long,
        payeeId: Long?,
        categoryId: Long?,
        amount: Long,
        memo: String?,
        frequency: TransactionFrequency,
        nextDate: LocalDate,
        endDate: LocalDate?,
        payeeName: String? = null
    ) {
        scope.launch {
            // A typed payee name resolves to the existing payee (ignoring case and spaces) or a new one,
            // so posted entries carry a payee and the already-imported check (H12) can apply.
            val resolvedPayeeId = payeeId
                ?: payeeName?.trim()?.takeIf { it.isNotEmpty() }?.let { payeeRepository.insertPayee(Payee(name = it)) }
            val scheduledTransaction = ScheduledTransaction(
                id = 0,
                accountId = accountId,
                payeeId = resolvedPayeeId,
                categoryId = categoryId,
                amount = amount,
                memo = memo,
                frequency = frequency,
                nextDate = nextDate,
                endDate = endDate,
                isActive = true
            )
            scheduledTransactionRepository.insertScheduledTransaction(scheduledTransaction)
        }
    }

    fun deleteScheduledTransaction(id: Long) {
        scope.launch {
            scheduledTransactionRepository.deleteScheduledTransaction(id)
        }
    }

    fun skipNextOccurrence(id: Long) {
        scope.launch {
            val scheduled = scheduledTransactionRepository.getScheduledTransactionById(id)
                ?: return@launch

            val anchorDay = scheduled.dayOfMonth ?: scheduled.nextDate.dayOfMonth
            val newDate = nextScheduledDate(scheduled.nextDate, scheduled.frequency, anchorDay)
            val newDateMillis = newDate.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

            // Check if past end date
            val endDateMillis = scheduled.endDate?.atStartOfDayIn(TimeZone.UTC)?.toEpochMilliseconds()
            if (endDateMillis != null && newDateMillis > endDateMillis) {
                scheduledTransactionRepository.updateScheduledTransactionActive(id, false)
            } else {
                scheduledTransactionRepository.updateScheduledTransactionNextDate(id, newDateMillis)
            }
        }
    }

    // Serializes catch-up runs: two overlapping runs (e.g. a double-click) would otherwise both read
    // "nothing posted yet" before either inserts, posting every occurrence twice. The second run
    // waits, then re-reads the schedules the first run already advanced.
    private val enterDueMutex = Mutex()

    fun enterDueTransactions(): Job =
        scope.launch { enterDueMutex.withLock {
            val today = Clock.System.now()
                .toLocalDateTime(TimeZone.currentSystemDefault()).date
            val todayMillis = today.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

            val dueTransactions = scheduledTransactionRepository.getDueScheduledTransactions(todayMillis)

            // Plan the catch-up for each schedule, then look up which occurrences are already
            // posted. Each occurrence has a deterministic import id, so a catch-up that crashed
            // part-way can be re-run without double-posting the occurrences it already entered (N4).
            val plans = dueTransactions.associateWith { computeDueEntries(it, today, emptySet()) }
            // Import-id dedup is scoped per account, so group each schedule's candidate ids by the
            // account it posts into before checking which are already present.
            val existingImportIds = dueTransactions
                .flatMap { sched -> plans.getValue(sched).occurrences.map { sched.accountId to it.importId } }
                .groupBy({ it.first }, { it.second })
                .flatMap { (accountId, ids) -> transactionRepository.getExistingImportIds(accountId, ids) }
                .toSet()

            // Real (e.g. bank-imported) transactions per account, so an occurrence the import already
            // recorded isn't posted a second time (H12). All schedules are matched together, so two
            // similar bills can't both claim one charge. A loan's own rows tell its transfers apart.
            val existing = dueTransactions.flatMap { listOfNotNull(it.accountId, it.loanAccountId) }.distinct()
                .flatMap { transactionRepository.getTransactionsByAccount(it).first() }
            val recorded = matchRecordedOccurrences(
                dueTransactions.map { s -> s to plans.getValue(s).occurrences.filter { it.importId !in existingImportIds } },
                existing
            )

            var entered = 0
            for (scheduled in dueTransactions) {
                val plan = plans.getValue(scheduled)
                val toPost = plan.occurrences.filter { it.importId !in existingImportIds }

                val loanAccountId = scheduled.loanAccountId
                if (loanAccountId != null) {
                    val loans = loanRepository ?: continue
                    // Each occurrence splits itself by the amortization as of its own date; the
                    // paying line carries the occurrence's import id, so a re-run never pays twice.
                    var paidOff = false
                    for (occurrence in toPost) {
                        val bankRow = recorded[occurrence.importId]
                        val payment = if (bankRow != null) {
                            loans.recordImportedPayment(loanAccountId, bankRow.id) ?: continue
                        } else {
                            loans.recordScheduledPayment(loanAccountId, scheduled.accountId, occurrence.date, occurrence.importId)
                        }
                        if (payment != null) entered++
                        // Nothing owed on that date: paid off, or (before the loan started) not owed yet.
                        else if (loans.isPaidOff(loanAccountId)) { paidOff = true; break }
                    }
                    if (paidOff || plan.deactivate) {
                        scheduledTransactionRepository.updateScheduledTransactionActive(scheduled.id, false)
                    } else {
                        scheduledTransactionRepository.updateScheduledTransactionNextDate(scheduled.id, plan.newNextDateMillis)
                    }
                    continue
                }
                for (occurrence in toPost) {
                    if (occurrence.importId in recorded) continue // the bank import brought it in

                    val now = Clock.System.now()
                    transactionRepository.insertTransaction(
                        Transaction(
                            accountId = scheduled.accountId,
                            date = occurrence.date,
                            amount = scheduled.amount,
                            payeeId = scheduled.payeeId,
                            categoryId = scheduled.categoryId,
                            memo = scheduled.memo,
                            isCleared = false,
                            importId = occurrence.importId,
                            createdAt = now,
                            updatedAt = now
                        )
                    )
                    entered++
                }

                if (plan.deactivate) {
                    scheduledTransactionRepository.updateScheduledTransactionActive(scheduled.id, false)
                } else {
                    scheduledTransactionRepository.updateScheduledTransactionNextDate(scheduled.id, plan.newNextDateMillis)
                }
            }
            if (entered > 0) {
                accountRepository.notifyBalancesChanged()
            }
            _uiState.value = _uiState.value.copy(lastEnteredCount = entered)
        } }

    fun clearEnteredCount() {
        _uiState.value = _uiState.value.copy(lastEnteredCount = null)
    }

    fun cleanup() {
        scope.cancel()
    }
}

data class ScheduledUiState(
    val scheduledTransactions: List<ScheduledTransactionWithDetails> = emptyList(),
    val payees: List<Payee> = emptyList(),
    val isLoading: Boolean = true,
    val lastEnteredCount: Int? = null
)
