package com.financeapp.data.repository

import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.DetectedSubscriptions
import com.financeapp.db.schema.LoanRateChanges
import com.financeapp.db.schema.LoanTermsTable
import com.financeapp.db.schema.ScheduledTransactions
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.loans.Amortization
import com.financeapp.domain.loans.PaymentSplit
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.LoanRateChange
import com.financeapp.domain.model.LoanTerms
import com.financeapp.domain.model.RecordedLoanPayment
import com.financeapp.domain.model.ScheduledLoanPayment
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.repository.LoanRepository
import com.financeapp.domain.time.toCalendarDate
import com.financeapp.domain.time.toStoredMillis
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock

const val LOAN_INTEREST_CATEGORY_NAME = "Loan Interest"
const val LOAN_ESCROW_CATEGORY_NAME = "Loan Escrow"

class LoanRepositoryImpl(
    private val database: Database,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    // Wired in Koin to refresh account balances and transaction views after a payment.
    private val onChanged: () -> Unit = {}
) : LoanRepository {

    override suspend fun getTerms(accountId: Long): LoanTerms? = withContext(ioDispatcher) {
        transaction(database) {
            LoanTermsTable.selectAll()
                .where { LoanTermsTable.accountId eq accountId.toInt() }
                .singleOrNull()
                ?.let {
                    LoanTerms(
                        accountId = accountId,
                        annualRateMilliPercent = it[LoanTermsTable.annualRateMilliPercent],
                        monthlyPaymentCents = it[LoanTermsTable.monthlyPayment],
                        paymentDayOfMonth = it[LoanTermsTable.paymentDay],
                        escrowCents = it[LoanTermsTable.escrowPayment]
                    )
                }
        }
    }

    override suspend fun saveTerms(terms: LoanTerms): Unit = withContext(ioDispatcher) {
        require(terms.annualRateMilliPercent in 0..100_000) { "The interest rate must be between 0% and 100%" }
        require(terms.monthlyPaymentCents > 0) { "The monthly payment must be positive" }
        require(terms.paymentDayOfMonth in 1..31) { "The payment day must be 1 to 31" }
        require(terms.escrowCents >= 0) { "The escrow can't be negative" }
        transaction(database) {
            val updated = LoanTermsTable.update({ LoanTermsTable.accountId eq terms.accountId.toInt() }) {
                it[annualRateMilliPercent] = terms.annualRateMilliPercent
                it[monthlyPayment] = terms.monthlyPaymentCents
                it[paymentDay] = terms.paymentDayOfMonth
                it[escrowPayment] = terms.escrowCents
            }
            if (updated == 0) {
                LoanTermsTable.insert {
                    it[accountId] = terms.accountId.toInt()
                    it[annualRateMilliPercent] = terms.annualRateMilliPercent
                    it[monthlyPayment] = terms.monthlyPaymentCents
                    it[paymentDay] = terms.paymentDayOfMonth
                    it[escrowPayment] = terms.escrowCents
                }
            }
            syncLoanSchedule(terms.accountId.toInt())
        }
        onChanged()
    }

    override suspend fun recordPayment(
        loanAccountId: Long,
        fromAccountId: Long,
        date: LocalDate,
        paymentCents: Long,
        interestCents: Long,
        escrowCents: Long,
        importId: String?
    ): Unit = withContext(ioDispatcher) {
        transaction(database) { insertPayment(loanAccountId, fromAccountId, date, paymentCents, interestCents, escrowCents, importId) }
        onChanged()
    }

    /** Writes one payment's rows (see [LoanRepository.recordPayment]). Call inside a transaction. */
    private fun insertPayment(
        loanAccountId: Long,
        fromAccountId: Long,
        date: LocalDate,
        paymentCents: Long,
        interestCents: Long,
        escrowCents: Long,
        importId: String?,
        /** A row already in the paying account to use as the paying side instead of adding one. */
        existingRowId: Int? = null
    ) {
        require(paymentCents > 0) { "The payment must be positive" }
        require(interestCents in 0..paymentCents) { "The interest must be between zero and the payment" }
        require(escrowCents >= 0) { "The escrow can't be negative" }
        require(loanAccountId != fromAccountId) { "Pay the loan from a different account" }
        val now = Clock.System.now().toEpochMilliseconds()
        val dateMillis = date.toStoredMillis()
        val names = Accounts.select(Accounts.id, Accounts.name)
            .where { (Accounts.id eq loanAccountId.toInt()) or (Accounts.id eq fromAccountId.toInt()) }
            .associate { it[Accounts.id].value.toLong() to it[Accounts.name] }
        val loanName = requireNotNull(names[loanAccountId]) { "Loan account $loanAccountId not found" }
        val fromName = requireNotNull(names[fromAccountId]) { "Account $fromAccountId not found" }

        fun insertRow(accountId: Long, amount: Long, memo: String, categoryId: Int?, transferId: Int?, rowImportId: String? = null, paymentId: Int? = null) =
            Transactions.insert {
                it[Transactions.accountId] = accountId.toInt()
                it[Transactions.date] = dateMillis
                it[Transactions.amount] = amount
                it[Transactions.memo] = memo
                it[Transactions.categoryId] = categoryId
                it[Transactions.transferId] = transferId
                it[Transactions.isCleared] = false
                it[Transactions.importId] = rowImportId
                it[loanPaymentId] = paymentId
                it[Transactions.createdAt] = now
                it[Transactions.updatedAt] = now
            }[Transactions.id].value

        // Same shape as TransactionRepository.createTransfer: two linked, uncategorized legs. The
        // whole outlay (principal + interest + escrow) moves, so the paying account shows one line.
        val total = paymentCents + escrowCents
        val outId = existingRowId ?: insertRow(fromAccountId, -total, "Loan payment to $loanName", null, null, importId)
        val inId = insertRow(loanAccountId, total, "Loan payment from $fromName", null, outId)
        Transactions.update({ Transactions.id eq outId }) {
            it[transferId] = inId
            it[categoryId] = null
            it[updatedAt] = now
        }

        if (interestCents > 0) {
            insertRow(loanAccountId, -interestCents, "Interest", expenseCategoryId(LOAN_INTEREST_CATEGORY_NAME), null, paymentId = inId)
        }
        if (escrowCents > 0) {
            insertRow(loanAccountId, -escrowCents, "Escrow", expenseCategoryId(LOAN_ESCROW_CATEGORY_NAME), null, paymentId = inId)
        }
    }

    override suspend fun getRateChanges(accountId: Long): List<LoanRateChange> = withContext(ioDispatcher) {
        transaction(database) {
            LoanRateChanges.selectAll()
                .where { LoanRateChanges.accountId eq accountId.toInt() }
                .orderBy(LoanRateChanges.effectiveDate)
                .map {
                    LoanRateChange(
                        id = it[LoanRateChanges.id].value.toLong(),
                        accountId = accountId,
                        effectiveDate = it[LoanRateChanges.effectiveDate].toCalendarDate(),
                        annualRateMilliPercent = it[LoanRateChanges.annualRateMilliPercent],
                        monthlyPaymentCents = it[LoanRateChanges.monthlyPayment]
                    )
                }
        }
    }

    override suspend fun addRateChange(change: LoanRateChange): Long = withContext(ioDispatcher) {
        require(change.annualRateMilliPercent in 0..100_000) { "The interest rate must be between 0% and 100%" }
        require(change.monthlyPaymentCents == null || change.monthlyPaymentCents > 0) { "The new payment must be positive" }
        val millis = change.effectiveDate.toStoredMillis()
        val id = transaction(database) {
            val clash = LoanRateChanges.selectAll()
                .where { (LoanRateChanges.accountId eq change.accountId.toInt()) and (LoanRateChanges.effectiveDate eq millis) }
                .count() > 0
            require(!clash) { "There is already a rate change on that date" }
            LoanRateChanges.insertAndGetId {
                it[accountId] = change.accountId.toInt()
                it[effectiveDate] = millis
                it[annualRateMilliPercent] = change.annualRateMilliPercent
                it[monthlyPayment] = change.monthlyPaymentCents
            }.value.toLong().also { syncLoanSchedule(change.accountId.toInt()) }
        }
        onChanged()
        id
    }

    override suspend fun deleteRateChange(id: Long): Unit = withContext(ioDispatcher) {
        transaction(database) {
            val loanId = LoanRateChanges.select(LoanRateChanges.accountId).where { LoanRateChanges.id eq id.toInt() }
                .singleOrNull()?.get(LoanRateChanges.accountId)?.value
            LoanRateChanges.deleteWhere { LoanRateChanges.id eq id.toInt() }
            loanId?.let(::syncLoanSchedule)
        }
        onChanged()
    }

    override suspend fun schedulePayment(loanAccountId: Long, fromAccountId: Long, firstDate: LocalDate): Long =
        withContext(ioDispatcher) {
            require(loanAccountId != fromAccountId) { "Pay the loan from a different account" }
            val id = transaction(database) {
                val terms = LoanTermsTable.selectAll()
                    .where { LoanTermsTable.accountId eq loanAccountId.toInt() }
                    .singleOrNull()
                requireNotNull(terms) { "Enter the loan's terms before scheduling its payment" }
                require(activeSchedule(loanAccountId) == null) { "This loan's payment is already scheduled" }
                val loanName = Accounts.select(Accounts.name).where { Accounts.id eq loanAccountId.toInt() }.single()[Accounts.name]
                ScheduledTransactions.insertAndGetId {
                    it[accountId] = fromAccountId.toInt()
                    it[amount] = -(terms[LoanTermsTable.monthlyPayment] + terms[LoanTermsTable.escrowPayment])
                    it[memo] = "Loan payment to $loanName"
                    it[frequency] = TransactionFrequency.MONTHLY.name
                    it[nextDate] = firstDate.toStoredMillis()
                    it[isActive] = true
                    it[dayOfMonth] = terms[LoanTermsTable.paymentDay]
                    it[ScheduledTransactions.loanAccountId] = loanAccountId.toInt()
                }.value.toLong().also { syncLoanSchedule(loanAccountId.toInt()) }
            }
            onChanged()
            id
        }

    override suspend fun getScheduledPayment(loanAccountId: Long): ScheduledLoanPayment? = withContext(ioDispatcher) {
        transaction(database) {
            val row = activeSchedule(loanAccountId) ?: return@transaction null
            val fromId = row[ScheduledTransactions.accountId].value
            ScheduledLoanPayment(
                scheduledId = row[ScheduledTransactions.id].value.toLong(),
                fromAccountId = fromId.toLong(),
                fromAccountName = Accounts.select(Accounts.name).where { Accounts.id eq fromId }.single()[Accounts.name],
                nextDate = row[ScheduledTransactions.nextDate].toCalendarDate()
            )
        }
    }

    override suspend fun cancelScheduledPayment(loanAccountId: Long): Unit = withContext(ioDispatcher) {
        transaction(database) {
            val ids = ScheduledTransactions.select(ScheduledTransactions.id)
                .where { ScheduledTransactions.loanAccountId eq loanAccountId.toInt() }
                .map { it[ScheduledTransactions.id].value }
            if (ids.isNotEmpty()) {
                // A detected subscription bridged to a schedule FK-references it.
                DetectedSubscriptions.update({ DetectedSubscriptions.scheduledTransactionId inList ids }) {
                    it[scheduledTransactionId] = null
                }
                ScheduledTransactions.deleteWhere { ScheduledTransactions.id inList ids }
            }
        }
        onChanged()
    }

    override suspend fun recordScheduledPayment(
        loanAccountId: Long,
        fromAccountId: Long,
        date: LocalDate,
        importId: String
    ): RecordedLoanPayment? = withContext(ioDispatcher) {
        val recorded = transaction(database) {
            val terms = LoanTermsTable.selectAll()
                .where { LoanTermsTable.accountId eq loanAccountId.toInt() }
                .singleOrNull() ?: return@transaction null
            val changes = loadRateChanges(loanAccountId.toInt())
            val split = Amortization.splitPayment(
                owedOn(loanAccountId, date),
                Amortization.rateOn(date, terms[LoanTermsTable.annualRateMilliPercent], changes),
                Amortization.paymentOn(date, terms[LoanTermsTable.monthlyPayment], changes)
            )
            if (split.totalCents <= 0) return@transaction null
            val escrow = terms[LoanTermsTable.escrowPayment]
            insertPayment(loanAccountId, fromAccountId, date, split.totalCents, split.interestCents, escrow, importId)
            RecordedLoanPayment(split, escrow)
        }
        if (recorded != null) onChanged()
        recorded
    }

    override suspend fun recordImportedPayment(loanAccountId: Long, transactionId: Long): RecordedLoanPayment? = withContext(ioDispatcher) {
        val recorded = transaction(database) {
            val row = Transactions.selectAll().where { Transactions.id eq transactionId.toInt() }.singleOrNull()
                ?: return@transaction null
            val isSplit = SplitItems.selectAll().where { SplitItems.transactionId eq transactionId.toInt() }.any()
            if (isSplit || row[Transactions.transferId] != null) return@transaction null
            val terms = LoanTermsTable.selectAll()
                .where { LoanTermsTable.accountId eq loanAccountId.toInt() }
                .singleOrNull() ?: return@transaction null
            val date = row[Transactions.date].toCalendarDate()
            val owed = owedOn(loanAccountId, date)
            val escrow = terms[LoanTermsTable.escrowPayment]
            // The bank's amount is what was paid; the interest comes out of it first.
            val payment = -row[Transactions.amount] - escrow
            if (owed <= 0 || payment <= 0) return@transaction null
            val rate = Amortization.rateOn(date, terms[LoanTermsTable.annualRateMilliPercent], loadRateChanges(loanAccountId.toInt()))
            val interest = minOf(Amortization.monthlyInterest(owed, rate), payment)
            insertPayment(
                loanAccountId, row[Transactions.accountId].value.toLong(), date, payment, interest, escrow,
                importId = null, existingRowId = transactionId.toInt()
            )
            RecordedLoanPayment(PaymentSplit(interest, payment - interest), escrow)
        }
        if (recorded != null) onChanged()
        recorded
    }

    override suspend fun isPaidOff(loanAccountId: Long): Boolean = withContext(ioDispatcher) {
        transaction(database) {
            val sum = Transactions.amount.sum()
            val balance = Transactions.select(sum).where { Transactions.accountId eq loanAccountId.toInt() }.single()[sum]
            balance != null && balance >= 0
        }
    }

    /**
     * What is owed as of [date]: entries dated later (a payment recorded ahead, say) don't change
     * that month's interest. Call inside a transaction.
     */
    private fun owedOn(loanAccountId: Long, date: LocalDate): Long {
        val sum = Transactions.amount.sum()
        val balance = Transactions.select(sum)
            .where { (Transactions.accountId eq loanAccountId.toInt()) and (Transactions.date lessEq date.toStoredMillis()) }
            .singleOrNull()?.get(sum) ?: 0L
        return (-balance).coerceAtLeast(0)
    }

    /** The active schedule paying this loan. Call inside a transaction. */
    private fun activeSchedule(loanAccountId: Long): ResultRow? =
        ScheduledTransactions.selectAll()
            .where { (ScheduledTransactions.loanAccountId eq loanAccountId.toInt()) and (ScheduledTransactions.isActive eq true) }
            .firstOrNull()

    /** The top-level EXPENSE category [name], created if missing. Call inside a transaction. */
    private fun expenseCategoryId(name: String): Int =
        Categories.select(Categories.id)
            .where {
                (Categories.name eq name) and
                    (Categories.type eq CategoryType.EXPENSE.name) and Categories.parentId.isNull()
            }
            .firstOrNull()?.get(Categories.id)?.value
            ?: Categories.insertAndGetId {
                it[Categories.name] = name
                it[type] = CategoryType.EXPENSE.name
            }.value
}
