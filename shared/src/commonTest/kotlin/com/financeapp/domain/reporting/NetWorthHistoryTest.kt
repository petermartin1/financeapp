package com.financeapp.domain.reporting

import com.financeapp.domain.model.Account
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingWithPrice
import com.financeapp.domain.model.NetWorthPoint
import com.financeapp.domain.model.PortfolioSnapshot
import com.financeapp.domain.model.Transaction
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The month-end net worth history shared by the Reports trend and the dashboard sparkline (TODO 2.8). */
class NetWorthHistoryTest {
    private val utc = TimeZone.UTC
    private val today = LocalDate(2026, 6, 15)

    private fun account(id: Long, balance: Long, type: AccountType = AccountType.CHECKING) = AccountWithBalance(
        account = Account(id = id, name = "A$id", type = type, createdAt = Instant.DISTANT_PAST, updatedAt = Instant.DISTANT_PAST),
        balance = balance,
        clearedBalance = balance
    )

    private fun txn(accountId: Long, amount: Long, date: LocalDate) = Transaction(
        accountId = accountId, date = date, amount = amount,
        createdAt = Instant.DISTANT_PAST, updatedAt = Instant.DISTANT_PAST
    )

    private fun holding(accountId: Long, costBasis: Long, price: Long) = HoldingWithPrice(
        holding = Holding(accountId = accountId, symbol = "VTI", name = null, shares = 1.0, costBasis = costBasis),
        currentPrice = price,
        accountName = "A$accountId"
    )

    private fun snapshot(date: LocalDate, value: Long) = PortfolioSnapshot(
        date = date.atStartOfDayIn(utc).toEpochMilliseconds(), totalValue = value, totalCostBasis = 0, totalGainLoss = 0
    )

    @Test
    fun `recent history is the last eleven month-ends plus today's net worth`() {
        // 100.00 deposited on the 1st of every month since June 2025.
        val txns = (0 until 13).map { i ->
            val month = (5 + i) % 12 + 1
            val year = if (i <= 6) 2025 else 2026
            txn(1, 100_00, LocalDate(year, month, 1))
        }
        val accounts = listOf(account(1, 13 * 100_00L))

        val history = recentNetWorthHistory(accounts, emptyList(), txns, emptyList(), today, timeZone = utc)

        assertEquals(12, history.size)
        assertEquals(NetWorthPoint(2025, 7, 2 * 100_00L), history.first())
        assertEquals(NetWorthPoint(2026, 5, 12 * 100_00L), history[10])
        assertEquals(NetWorthPoint(2026, 6, 13 * 100_00L), history.last())
    }

    @Test
    fun `a young ledger starts at its first transaction's month`() {
        val txns = listOf(txn(1, 500_00, LocalDate(2026, 4, 20)), txn(1, -25_00, LocalDate(2026, 6, 2)))

        val history = recentNetWorthHistory(listOf(account(1, 475_00)), emptyList(), txns, emptyList(), today, timeZone = utc)

        assertEquals(
            listOf(NetWorthPoint(2026, 4, 500_00), NetWorthPoint(2026, 5, 500_00), NetWorthPoint(2026, 6, 475_00)),
            history
        )
    }

    @Test
    fun `no transactions leaves only today's point`() {
        val history = recentNetWorthHistory(listOf(account(1, 0)), emptyList(), emptyList(), emptyList(), today, timeZone = utc)

        assertEquals(listOf(NetWorthPoint(2026, 6, 0)), history)
    }

    @Test
    fun `holdings use the last snapshot on or before each month-end, else today's value`() {
        val accounts = listOf(account(2, 1_000_00, AccountType.INVESTMENT))
        val holdings = listOf(holding(2, costBasis = 5_000_00, price = 9_000_00))
        val txns = listOf(txn(2, 1_000_00, LocalDate(2026, 3, 10)))
        val snapshots = listOf(snapshot(LocalDate(2026, 4, 30), 6_000_00), snapshot(LocalDate(2026, 5, 1), 7_000_00))

        val history = recentNetWorthHistory(accounts, holdings, txns, snapshots, today, timeZone = utc)

        assertEquals(
            listOf(
                NetWorthPoint(2026, 3, 1_000_00 + 9_000_00), // before any snapshot: today's holdings value
                NetWorthPoint(2026, 4, 1_000_00 + 6_000_00),
                NetWorthPoint(2026, 5, 1_000_00 + 7_000_00),
                NetWorthPoint(2026, 6, 1_000_00 + 9_000_00)
            ),
            history
        )
    }

    @Test
    fun `transactions in accounts not listed are left out`() {
        val txns = listOf(txn(1, 100_00, LocalDate(2026, 5, 3)), txn(9, 999_00, LocalDate(2026, 5, 3)))

        val history = recentNetWorthHistory(listOf(account(1, 100_00)), emptyList(), txns, emptyList(), today, timeZone = utc)

        assertEquals(listOf(NetWorthPoint(2026, 5, 100_00), NetWorthPoint(2026, 6, 100_00)), history)
    }

    @Test
    fun `a past period stops at its last month-end, a long one reaches back further`() {
        val txns = listOf(txn(1, 100_00, LocalDate(2020, 1, 5)))
        val accounts = listOf(account(1, 100_00))

        val lastYear = monthEndNetWorthHistory(
            accounts, emptyList(), txns, emptyList(),
            periodStart = LocalDate(2025, 1, 1), periodEnd = LocalDate(2025, 12, 31), today = today, timeZone = utc
        )
        assertEquals((1..12).map { NetWorthPoint(2025, it, 100_00) }, lastYear)

        val twoYears = monthEndNetWorthHistory(
            accounts, emptyList(), txns, emptyList(),
            periodStart = LocalDate(2024, 6, 15), periodEnd = today, today = today, timeZone = utc
        )
        assertEquals(25, twoYears.size)
        assertEquals(NetWorthPoint(2024, 6, 100_00), twoYears.first())
        assertTrue(twoYears.all { it.netWorth == 100_00L })
    }

    @Test
    fun `a holding with no price counts at cost in past months as it does today`() {
        val accounts = listOf(account(2, 1_000_00, AccountType.INVESTMENT))
        val fund = HoldingWithPrice(
            holding = Holding(accountId = 2, symbol = "FUND", name = null, shares = 1.0, costBasis = 20_000_00),
            currentPrice = null, accountName = "A2"
        )
        val txns = listOf(txn(2, 1_000_00, LocalDate(2026, 4, 10)))
        val snapshots = listOf(snapshot(LocalDate(2026, 4, 30), 9_000_00), snapshot(LocalDate(2026, 5, 30), 9_000_00))

        val history = recentNetWorthHistory(
            accounts, listOf(holding(2, 5_000_00, 9_000_00), fund), txns, snapshots, today, timeZone = utc
        )

        assertEquals(List(3) { 30_000_00L }, history.map { it.netWorth })
    }
}
