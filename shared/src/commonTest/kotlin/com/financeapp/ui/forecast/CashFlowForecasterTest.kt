package com.financeapp.ui.forecast

import com.financeapp.domain.model.Account
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.AccountWithBalance
import com.financeapp.domain.model.DetectedSubscription
import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.ScheduledTransactionWithDetails
import com.financeapp.domain.model.SubscriptionStatus
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionFrequency
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class CashFlowForecasterTest {
    private val today = LocalDate(2027, 1, 1)
    private val epoch = Instant.fromEpochMilliseconds(0)

    private fun account(id: Long, name: String = "Checking", type: AccountType = AccountType.CHECKING, active: Boolean = true) =
        Account(id = id, name = name, type = type, isActive = active, createdAt = epoch, updatedAt = epoch)

    private fun balance(account: Account, cents: Long) = AccountWithBalance(account, cents, cents)

    private fun schedule(
        id: Long,
        accountId: Long,
        amount: Long,
        nextDate: LocalDate,
        frequency: TransactionFrequency = TransactionFrequency.MONTHLY,
        payeeId: Long? = null,
        payeeName: String? = "Payee $id",
        endDate: LocalDate? = null,
        active: Boolean = true
    ) = ScheduledTransactionWithDetails(
        ScheduledTransaction(
            id = id, accountId = accountId, payeeId = payeeId, categoryId = null, amount = amount, memo = null,
            frequency = frequency, nextDate = nextDate, endDate = endDate, isActive = active
        ),
        accountName = "Checking", payeeName = payeeName, categoryName = null
    )

    private fun subscription(
        id: Long,
        payeeId: Long?,
        medianCents: Long,
        next: LocalDate,
        status: SubscriptionStatus = SubscriptionStatus.CONFIRMED,
        active: Boolean = true,
        scheduledTransactionId: Long? = null,
        cadence: TransactionFrequency = TransactionFrequency.MONTHLY
    ) = DetectedSubscription(
        id = id, payeeId = payeeId, displayName = "Sub $id", matchKey = "k$id", cadence = cadence, status = status,
        medianAmountCents = medianCents, minAmountCents = medianCents, maxAmountCents = medianCents, isVariable = false,
        occurrenceCount = 3, firstSeen = LocalDate(2026, 1, 1), lastSeen = LocalDate(2026, 12, 1), nextExpectedDate = next,
        confidence = 90, isActive = active, scheduledTransactionId = scheduledTransactionId
    )

    private fun txn(accountId: Long, date: LocalDate, amount: Long, payeeId: Long?, importId: String? = null) =
        Transaction(accountId = accountId, date = date, amount = amount, payeeId = payeeId, importId = importId, createdAt = epoch, updatedAt = epoch)

    private fun forecast(
        accounts: List<AccountWithBalance>,
        scheduled: List<ScheduledTransactionWithDetails> = emptyList(),
        subscriptions: List<DetectedSubscription> = emptyList(),
        transactions: List<Transaction> = emptyList(),
        horizonDays: Int = 30
    ) = forecastCashFlow(today, horizonDays, accounts, scheduled, subscriptions, transactions)

    @Test
    fun `a monthly bill and a paycheck project the running balance and flag the day it goes negative`() {
        val checking = account(1)
        val result = forecast(
            listOf(balance(checking, 50_000)),
            scheduled = listOf(
                schedule(1, 1, -120_000, LocalDate(2027, 1, 14), payeeName = "Rent"),
                schedule(2, 1, 100_000, LocalDate(2027, 1, 20), frequency = TransactionFrequency.MONTHLY, payeeName = "Salary")
            )
        )

        val acct = result.accounts.single()
        assertEquals(50_000, acct.startingBalance)
        assertEquals(listOf(-70_000L, 30_000L), acct.lines.map { it.balanceAfter })
        assertEquals(listOf("Rent", "Salary"), acct.lines.map { it.event.description })
        assertEquals(LocalDate(2027, 1, 14), acct.firstNegativeDate)
        assertEquals(-70_000, acct.lowestBalance)
        assertEquals(LocalDate(2027, 1, 14), acct.lowestBalanceDate)
        assertEquals(30_000, acct.endingBalance)
    }

    @Test
    fun `recurring occurrences repeat inside the horizon and stop at its end`() {
        val result = forecast(
            listOf(balance(account(1), 10_000)),
            scheduled = listOf(schedule(1, 1, -1_000, LocalDate(2027, 1, 3), frequency = TransactionFrequency.WEEKLY)),
            horizonDays = 30
        )
        // Jan 3, 10, 17, 24, 31 — the horizon ends on Jan 31.
        assertEquals(
            listOf(3, 10, 17, 24, 31),
            result.accounts.single().lines.map { it.event.date.dayOfMonth }
        )
        assertEquals(LocalDate(2027, 1, 31), result.endDate)
        assertEquals(5_000, result.accounts.single().endingBalance)
        assertNull(result.accounts.single().firstNegativeDate)
    }

    @Test
    fun `a schedule's end date and inactive schedules are respected`() {
        val result = forecast(
            listOf(balance(account(1), 0)),
            scheduled = listOf(
                schedule(1, 1, -100, LocalDate(2027, 1, 2), frequency = TransactionFrequency.WEEKLY, endDate = LocalDate(2027, 1, 10)),
                schedule(2, 1, -999, LocalDate(2027, 1, 5), active = false)
            )
        )
        assertEquals(listOf(LocalDate(2027, 1, 2), LocalDate(2027, 1, 9)), result.accounts.single().lines.map { it.event.date })
    }

    @Test
    fun `an overdue occurrence not yet entered counts today and is marked overdue`() {
        val result = forecast(
            listOf(balance(account(1), 1_000)),
            scheduled = listOf(schedule(1, 1, -5_000, LocalDate(2026, 12, 28)))
        )
        val line = result.accounts.single().lines.first()
        assertEquals(today, line.event.date)
        assertTrue(line.event.isOverdue)
        assertEquals(-4_000, line.balanceAfter)
        assertEquals(today, result.accounts.single().firstNegativeDate)
        // The next monthly occurrence (Jan 28) is a normal, on-time one.
        assertEquals(LocalDate(2027, 1, 28), result.accounts.single().lines[1].event.date)
    }

    @Test
    fun `an overdue occurrence the bank import already recorded is not counted again`() {
        val result = forecast(
            listOf(balance(account(1), 1_000)),
            scheduled = listOf(schedule(1, 1, -5_000, LocalDate(2026, 12, 28), payeeId = 7)),
            transactions = listOf(txn(1, LocalDate(2026, 12, 29), -5_000, payeeId = 7))
        )
        assertEquals(listOf(LocalDate(2027, 1, 28)), result.accounts.single().lines.map { it.event.date })
    }

    @Test
    fun `a confirmed subscription projects onto the account its payee was last charged to`() {
        val checking = account(1)
        val card = account(2, "Visa", AccountType.CREDIT_CARD)
        val result = forecast(
            listOf(balance(checking, 10_000), balance(card, -2_000)),
            subscriptions = listOf(subscription(1, payeeId = 9, medianCents = 1_599, next = LocalDate(2027, 1, 10))),
            transactions = listOf(
                txn(1, LocalDate(2026, 10, 10), -1_599, payeeId = 9),
                txn(2, LocalDate(2026, 12, 10), -1_599, payeeId = 9)
            )
        )
        val acct = result.accounts.single()
        assertEquals(2L, acct.account.id)
        assertEquals(-1_599, acct.lines.single().event.amount)
        assertEquals(ForecastSource.SUBSCRIPTION, acct.lines.single().event.source)
        assertEquals("Sub 1", acct.lines.single().event.description)
        // Credit-card balances are normally negative; that is not "going negative".
        assertNull(acct.firstNegativeDate)
    }

    @Test
    fun `subscriptions that are candidates, dismissed, inactive, bridged to a schedule or unplaceable are skipped`() {
        val result = forecast(
            listOf(balance(account(1), 10_000)),
            scheduled = listOf(schedule(50, 1, -1_000, LocalDate(2027, 1, 5), payeeId = 9)),
            subscriptions = listOf(
                subscription(1, 9, 100, LocalDate(2027, 1, 10), status = SubscriptionStatus.CANDIDATE),
                subscription(2, 9, 100, LocalDate(2027, 1, 10), status = SubscriptionStatus.DISMISSED),
                subscription(3, 9, 100, LocalDate(2027, 1, 10), active = false),
                subscription(4, 9, 100, LocalDate(2027, 1, 10), scheduledTransactionId = 50),
                subscription(5, null, 100, LocalDate(2027, 1, 10)),
                subscription(6, 42, 100, LocalDate(2027, 1, 10)) // payee never charged anywhere
            ),
            transactions = listOf(txn(1, LocalDate(2026, 12, 5), -1_000, payeeId = 9))
        )
        assertEquals(listOf(ForecastSource.SCHEDULED), result.accounts.single().lines.map { it.event.source })
    }

    @Test
    fun `a subscription whose linked schedule was deleted is projected itself`() {
        val result = forecast(
            listOf(balance(account(1), 10_000)),
            subscriptions = listOf(subscription(1, 9, 500, LocalDate(2027, 1, 10), scheduledTransactionId = 99)),
            transactions = listOf(txn(1, LocalDate(2026, 12, 10), -500, payeeId = 9))
        )
        assertEquals(9_500, result.accounts.single().endingBalance)
    }

    @Test
    fun `a subscription's stale expected date rolls forward instead of counting as overdue`() {
        val result = forecast(
            listOf(balance(account(1), 10_000)),
            subscriptions = listOf(subscription(1, 9, 500, LocalDate(2026, 11, 10))),
            transactions = listOf(txn(1, LocalDate(2026, 10, 10), -500, payeeId = 9))
        )
        assertEquals(listOf(LocalDate(2027, 1, 10)), result.accounts.single().lines.map { it.event.date })
    }

    @Test
    fun `inflows apply before outflows on the same day so a same-day paycheck covers a bill`() {
        val result = forecast(
            listOf(balance(account(1), 0)),
            scheduled = listOf(
                schedule(1, 1, -500, LocalDate(2027, 1, 15), payeeName = "Bill"),
                schedule(2, 1, 1_000, LocalDate(2027, 1, 15), payeeName = "Pay")
            )
        )
        val acct = result.accounts.single()
        assertEquals(listOf("Pay", "Bill"), acct.lines.map { it.event.description })
        assertNull(acct.firstNegativeDate)
    }

    @Test
    fun `accounts without upcoming activity, inactive accounts and unknown accounts are left out`() {
        val result = forecast(
            listOf(balance(account(1), 100), balance(account(2, "Old", active = false), 0), balance(account(3, "Idle"), 5)),
            scheduled = listOf(
                schedule(1, 1, -50, LocalDate(2027, 1, 5)),
                schedule(2, 2, -50, LocalDate(2027, 1, 5)),
                schedule(3, 77, -50, LocalDate(2027, 1, 5))
            )
        )
        assertEquals(listOf(1L), result.accounts.map { it.account.id })
    }

    @Test
    fun `an account already below zero is flagged from today`() {
        val result = forecast(
            listOf(balance(account(1), -100)),
            scheduled = listOf(schedule(1, 1, 1_000, LocalDate(2027, 1, 5)))
        )
        assertEquals(today, result.accounts.single().firstNegativeDate)
        assertEquals(-100, result.accounts.single().lowestBalance)
        assertEquals(today, result.accounts.single().lowestBalanceDate)
    }
}
