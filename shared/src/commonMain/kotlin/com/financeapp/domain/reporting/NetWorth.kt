package com.financeapp.domain.reporting

import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.HoldingWithPrice
import com.financeapp.domain.model.NetWorthPoint
import com.financeapp.domain.model.PortfolioSnapshot
import com.financeapp.domain.model.ShortPosition
import com.financeapp.domain.model.Transaction
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/**
 * Net worth = the balances of the given (active) accounts plus the value of the investment holdings
 * in those accounts. Transaction balances alone only capture an investment account's cash, so
 * without the holdings a brokerage account would be all but missing from net worth (H8).
 *
 * A holding is valued at market value when a price is known, else at its cost basis — an unknown
 * quote must never count as $0. What is owed on open short sales is taken off, at the current price
 * or else at what the shares were sold for (TODO 3.7). Holdings in accounts not listed (closed/inactive) are excluded,
 * matching how the account balances themselves are chosen.
 */
fun computeNetWorth(
    accounts: List<AccountWithBalance>,
    holdings: List<HoldingWithPrice>,
    shorts: List<ShortPosition> = emptyList()
): Long {
    val accountIds = accounts.map { it.account.id }.toSet()
    val holdingsValue = holdings
        .filter { it.holding.accountId in accountIds }
        .sumOf { it.marketValue ?: it.holding.costBasis }
    // The cash from a short sale is in the balance; the shares are still owed (TODO 3.7).
    val owedOnShorts = shorts.filter { it.accountId in accountIds }.sumOf { it.liability }
    return accounts.sumOf { it.balance } + holdingsValue - owedOnShorts
}

/**
 * Net worth at each month-end from [periodStart]'s month (widened to at least [minMonths] points,
 * and never before the first transaction) up to the current month, whose point is today's net worth
 * (TODO 0.26). A period that ends before this month stops at its last month-end.
 *
 * A past month-end is the listed accounts' transaction balances as of that day, plus holdings valued
 * at the last portfolio snapshot on or before it, those without a price then at cost as in
 * [computeNetWorth]. With no such snapshot the holdings are taken at today's value, since no price
 * history exists for that month. Transactions in accounts not listed
 * are ignored, matching [computeNetWorth].
 *
 * Shared by the Reports Net Worth Trend and the dashboard sparkline (TODO 2.8).
 */
fun monthEndNetWorthHistory(
    accounts: List<AccountWithBalance>,
    holdings: List<HoldingWithPrice>,
    transactions: List<Transaction>,
    snapshots: List<PortfolioSnapshot>,
    periodStart: LocalDate,
    periodEnd: LocalDate,
    today: LocalDate,
    minMonths: Int = 12,
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
    shorts: List<ShortPosition> = emptyList()
): List<NetWorthPoint> {
    val currentNetWorth = computeNetWorth(accounts, holdings, shorts)
    val currentHoldingsValue = currentNetWorth - accounts.sumOf { it.balance }

    val accountIds = accounts.map { it.account.id }.toSet()
    // For snapshots that didn't record the cost of the unpriced holdings they left out.
    val unpricedCostNow = holdings
        .filter { it.holding.accountId in accountIds && it.marketValue == null }
        .sumOf { it.holding.costBasis }
    val ledger = transactions.filter { it.accountId in accountIds }.sortedBy { it.date }

    val currentMonth = LocalDate(today.year, today.month, 1)
    val lastMonth = minOf(LocalDate(periodEnd.year, periodEnd.month, 1), currentMonth)
    // A trend needs history, so even short periods show at least [minMonths] points.
    val windowStart = minOf(
        LocalDate(periodStart.year, periodStart.month, 1),
        lastMonth.minus(minMonths - 1, DateTimeUnit.MONTH)
    )
    val firstMonth = ledger.firstOrNull()
        ?.let { LocalDate(it.date.year, it.date.month, 1) }
        ?.let { maxOf(windowStart, minOf(it, lastMonth)) }
        ?: lastMonth

    val sortedSnapshots = snapshots.sortedBy { it.date }

    val history = mutableListOf<NetWorthPoint>()
    var cash = 0L
    var next = 0
    var month = firstMonth
    while (month < currentMonth && month <= lastMonth) {
        val nextMonth = month.plus(1, DateTimeUnit.MONTH)
        while (next < ledger.size && ledger[next].date < nextMonth) cash += ledger[next++].amount
        val monthEndMs = nextMonth.atStartOfDayIn(timeZone).toEpochMilliseconds() - 1
        val holdingsValue = sortedSnapshots.lastOrNull { it.date <= monthEndMs }
            ?.let { it.totalValue + (it.unpricedCostBasis ?: unpricedCostNow) } ?: currentHoldingsValue
        history += NetWorthPoint(year = month.year, month = month.monthNumber, netWorth = cash + holdingsValue)
        month = nextMonth
    }
    if (lastMonth == currentMonth) {
        history += NetWorthPoint(year = today.year, month = today.monthNumber, netWorth = currentNetWorth)
    }
    return history
}

/** The last [months] points of [monthEndNetWorthHistory] ending today: the dashboard sparkline (TODO 2.8). */
fun recentNetWorthHistory(
    accounts: List<AccountWithBalance>,
    holdings: List<HoldingWithPrice>,
    transactions: List<Transaction>,
    snapshots: List<PortfolioSnapshot>,
    today: LocalDate,
    months: Int = 12,
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
    shorts: List<ShortPosition> = emptyList()
): List<NetWorthPoint> = monthEndNetWorthHistory(
    accounts, holdings, transactions, snapshots,
    periodStart = today, periodEnd = today, today = today, minMonths = months, timeZone = timeZone, shorts = shorts
)
