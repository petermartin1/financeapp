package com.financeapp.data.repository

import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.LoanTermsTable
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.LoanTerms
import com.financeapp.domain.repository.LoanRepository
import com.financeapp.domain.time.toStoredMillis
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock

const val LOAN_INTEREST_CATEGORY_NAME = "Loan Interest"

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
                        paymentDayOfMonth = it[LoanTermsTable.paymentDay]
                    )
                }
        }
    }

    override suspend fun saveTerms(terms: LoanTerms): Unit = withContext(ioDispatcher) {
        require(terms.annualRateMilliPercent in 0..100_000) { "The interest rate must be between 0% and 100%" }
        require(terms.monthlyPaymentCents > 0) { "The monthly payment must be positive" }
        require(terms.paymentDayOfMonth in 1..31) { "The payment day must be 1 to 31" }
        transaction(database) {
            val updated = LoanTermsTable.update({ LoanTermsTable.accountId eq terms.accountId.toInt() }) {
                it[annualRateMilliPercent] = terms.annualRateMilliPercent
                it[monthlyPayment] = terms.monthlyPaymentCents
                it[paymentDay] = terms.paymentDayOfMonth
            }
            if (updated == 0) {
                LoanTermsTable.insert {
                    it[accountId] = terms.accountId.toInt()
                    it[annualRateMilliPercent] = terms.annualRateMilliPercent
                    it[monthlyPayment] = terms.monthlyPaymentCents
                    it[paymentDay] = terms.paymentDayOfMonth
                }
            }
        }
    }

    override suspend fun recordPayment(
        loanAccountId: Long,
        fromAccountId: Long,
        date: LocalDate,
        paymentCents: Long,
        interestCents: Long
    ): Unit = withContext(ioDispatcher) {
        require(paymentCents > 0) { "The payment must be positive" }
        require(interestCents in 0..paymentCents) { "The interest must be between zero and the payment" }
        require(loanAccountId != fromAccountId) { "Pay the loan from a different account" }
        val now = Clock.System.now().toEpochMilliseconds()
        val dateMillis = date.toStoredMillis()
        transaction(database) {
            val names = Accounts.select(Accounts.id, Accounts.name)
                .where { (Accounts.id eq loanAccountId.toInt()) or (Accounts.id eq fromAccountId.toInt()) }
                .associate { it[Accounts.id].value.toLong() to it[Accounts.name] }
            val loanName = requireNotNull(names[loanAccountId]) { "Loan account $loanAccountId not found" }
            val fromName = requireNotNull(names[fromAccountId]) { "Account $fromAccountId not found" }

            fun insertRow(accountId: Long, amount: Long, memo: String, categoryId: Int?, transferId: Int?, cleared: Boolean) =
                Transactions.insert {
                    it[Transactions.accountId] = accountId.toInt()
                    it[Transactions.date] = dateMillis
                    it[Transactions.amount] = amount
                    it[Transactions.memo] = memo
                    it[Transactions.categoryId] = categoryId
                    it[Transactions.transferId] = transferId
                    it[Transactions.isCleared] = cleared
                    it[Transactions.createdAt] = now
                    it[Transactions.updatedAt] = now
                }[Transactions.id].value

            // Same shape as TransactionRepository.createTransfer: two linked, uncategorized legs.
            val outId = insertRow(fromAccountId, -paymentCents, "Loan payment to $loanName", null, null, false)
            val inId = insertRow(loanAccountId, paymentCents, "Loan payment from $fromName", null, outId, false)
            Transactions.update({ Transactions.id eq outId }) { it[transferId] = inId }

            if (interestCents > 0) {
                insertRow(loanAccountId, -interestCents, "Interest", interestCategoryId(), null, false)
            }
        }
        onChanged()
    }

    /** The top-level EXPENSE category "Loan Interest", created if missing. Call inside a transaction. */
    private fun interestCategoryId(): Int =
        Categories.select(Categories.id)
            .where {
                (Categories.name eq LOAN_INTEREST_CATEGORY_NAME) and
                    (Categories.type eq CategoryType.EXPENSE.name) and Categories.parentId.isNull()
            }
            .firstOrNull()?.get(Categories.id)?.value
            ?: Categories.insertAndGetId {
                it[name] = LOAN_INTEREST_CATEGORY_NAME
                it[type] = CategoryType.EXPENSE.name
            }.value
}
