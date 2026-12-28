package com.financeapp.domain.reporting

import com.financeapp.domain.model.Account
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingWithPrice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class NetWorthTest {
    private fun account(id: Long, balance: Long, type: AccountType = AccountType.CHECKING) = AccountWithBalance(
        account = Account(id = id, name = "A$id", type = type, createdAt = Instant.DISTANT_PAST, updatedAt = Instant.DISTANT_PAST),
        balance = balance,
        clearedBalance = balance
    )

    private fun holding(accountId: Long, shares: Double, costBasis: Long, price: Long?) = HoldingWithPrice(
        holding = Holding(accountId = accountId, symbol = "VTI", name = null, shares = shares, costBasis = costBasis),
        currentPrice = price,
        accountName = "A$accountId"
    )

    @Test
    fun `net worth adds investment holdings at market value to account balances`() {
        val accounts = listOf(account(1, 100_000), account(2, 5_000, AccountType.INVESTMENT))
        val holdings = listOf(holding(2, shares = 10.0, costBasis = 200_000, price = 25_000))

        assertEquals(100_000L + 5_000L + 250_000L, computeNetWorth(accounts, holdings))
    }

    @Test
    fun `an unpriced holding counts at cost basis rather than zero`() {
        val accounts = listOf(account(2, 0, AccountType.INVESTMENT))
        val holdings = listOf(holding(2, shares = 10.0, costBasis = 200_000, price = null))

        assertEquals(200_000L, computeNetWorth(accounts, holdings))
    }

    @Test
    fun `what is owed on short sales is taken off, today and in the history`() { // TODO 3.7
        val accounts = listOf(account(2, 100_000, AccountType.INVESTMENT))
        fun short(accountId: Long, price: Long?) = com.financeapp.domain.model.ShortPosition(
            accountId, "A", "GME", null,
            listOf(com.financeapp.domain.model.ShortSale(1, accountId, "GME", null, 0L, 10.0, 60_000)), price
        )

        assertEquals(100_000L - 50_000, computeNetWorth(accounts, emptyList(), listOf(short(2, 5_000))))
        assertEquals(100_000L - 60_000, computeNetWorth(accounts, emptyList(), listOf(short(2, null))), "no price: what it was sold for")
        assertEquals(100_000L, computeNetWorth(accounts, emptyList(), listOf(short(9, 5_000))), "not a listed account")
        assertEquals(
            50_000L,
            recentNetWorthHistory(accounts, emptyList(), emptyList(), emptyList(), kotlinx.datetime.LocalDate(2026, 6, 10), shorts = listOf(short(2, 5_000)))
                .last().netWorth
        )
    }

    @Test
    fun `holdings in accounts not listed (closed or inactive) are excluded`() {
        val accounts = listOf(account(1, 100_000))
        val holdings = listOf(holding(9, shares = 10.0, costBasis = 200_000, price = 25_000))

        assertEquals(100_000L, computeNetWorth(accounts, holdings))
    }
}
