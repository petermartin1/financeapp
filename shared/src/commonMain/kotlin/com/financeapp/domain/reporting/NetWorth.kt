package com.financeapp.domain.reporting

import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.HoldingWithPrice

/**
 * Net worth = the balances of the given (active) accounts plus the value of the investment holdings
 * in those accounts. Transaction balances alone only capture an investment account's cash, so
 * without the holdings a brokerage account would be all but missing from net worth (H8).
 *
 * A holding is valued at market value when a price is known, else at its cost basis — an unknown
 * quote must never count as $0. Holdings in accounts not listed (closed/inactive) are excluded,
 * matching how the account balances themselves are chosen.
 */
fun computeNetWorth(accounts: List<AccountWithBalance>, holdings: List<HoldingWithPrice>): Long {
    val accountIds = accounts.map { it.account.id }.toSet()
    val holdingsValue = holdings
        .filter { it.holding.accountId in accountIds }
        .sumOf { it.marketValue ?: it.holding.costBasis }
    return accounts.sumOf { it.balance } + holdingsValue
}
