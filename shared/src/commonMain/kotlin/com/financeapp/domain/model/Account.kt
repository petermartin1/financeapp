package com.financeapp.domain.model

import kotlin.time.Instant

enum class AccountType {
    CHECKING,
    SAVINGS,
    CREDIT_CARD,
    INVESTMENT,
    CASH,
    /** A loan or mortgage. Its balance is negative (money owed), so it counts against net worth. */
    LOAN;

    /** Money owed: statements show the balance as a positive amount owed. */
    val isLiability: Boolean get() = this == CREDIT_CARD || this == LOAN
}

data class Account(
    val id: Long = 0,
    val name: String,
    val type: AccountType,
    val institution: String? = null,
    val accountNumber: String? = null,
    val currency: String = "USD",
    val isActive: Boolean = true,
    val createdAt: Instant,
    val updatedAt: Instant,
    /**
     * A tax-advantaged investment account (IRA/401k, TODO 3.6): its sales aren't taxable, and a
     * taxable loss bought back in it within 30 days is disallowed for good.
     */
    val isTaxAdvantaged: Boolean = false
)

data class AccountWithBalance(
    val account: Account,
    val balance: Long, // in cents
    val clearedBalance: Long // in cents
)

/** How many of each kind of record are deleted along with an account. */
data class AccountDeletionSummary(
    val transactions: Int = 0,
    val holdings: Int = 0,
    val purchaseLots: Int = 0,
    val recordedSales: Int = 0,
    /** Short sales and covers (TODO 3.7). */
    val shortTrades: Int = 0,
    val scheduledTransactions: Int = 0
)
