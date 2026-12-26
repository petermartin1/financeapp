package com.financeapp.ui.alerts

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus

import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.BudgetWithSpending
import com.financeapp.domain.model.DetectedSubscription
import com.financeapp.domain.model.ScheduledTransactionWithDetails
import com.financeapp.domain.model.SubscriptionStatus
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.test.TestDataFactory
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Dashboard alerts (TODO 4.2): bills coming due, budget overspend, low balance, subscription price increases. */
class AlertsCalculatorTest {
    private val today = LocalDate(2027, 3, 10)
    private val checking = TestDataFactory.createTestAccount(id = 1, name = "Checking")

    private fun awb(id: Long, name: String, balance: Long, type: AccountType = AccountType.CHECKING, active: Boolean = true) =
        TestDataFactory.createTestAccountWithBalance(
            TestDataFactory.createTestAccount(id = id, name = name, type = type, isActive = active), balance, balance
        )

    private fun bill(id: Long, amount: Long, next: LocalDate, payee: String? = "Electric", active: Boolean = true,
                     payeeId: Long? = null) =
        ScheduledTransactionWithDetails(
            TestDataFactory.createTestScheduledTransaction(
                id = id, accountId = 1, payeeId = payeeId, amount = amount, nextDate = next, memo = null, isActive = active
            ),
            accountName = "Checking", payeeName = payee, categoryName = null
        )

    private fun budget(name: String, amount: Long, spent: Long, carryover: Long = 0) = BudgetWithSpending(
        Budget(categoryId = 1, amount = amount, year = 2027, month = 3), name, spent, amount + carryover - spent, 0,
        carryover = carryover
    )

    private fun sub(payeeId: Long?, name: String = "StreamCo", status: SubscriptionStatus = SubscriptionStatus.CONFIRMED,
                    active: Boolean = true, cadence: TransactionFrequency = TransactionFrequency.MONTHLY) =
        DetectedSubscription(
            id = 1, payeeId = payeeId, displayName = name, matchKey = "payee:$payeeId", cadence = cadence, status = status,
            medianAmountCents = 15_49, minAmountCents = 15_49, maxAmountCents = 17_99, isVariable = false,
            occurrenceCount = 3, firstSeen = LocalDate(2026, 12, 1), lastSeen = LocalDate(2027, 3, 1),
            nextExpectedDate = LocalDate(2027, 4, 1), confidence = 90, isActive = active
        )

    private fun charge(payeeId: Long, amount: Long, date: LocalDate, id: Long = 0, transferId: Long? = null) =
        TestDataFactory.createTestTransaction(id = id, accountId = 1, payeeId = payeeId, amount = amount, date = date, transferId = transferId)

    private fun compute(
        accounts: List<com.financeapp.domain.model.AccountWithBalance> = listOf(awb(1, "Checking", 5_000_00)),
        scheduled: List<ScheduledTransactionWithDetails> = emptyList(),
        budgets: List<BudgetWithSpending> = emptyList(),
        subscriptions: List<DetectedSubscription> = emptyList(),
        transactions: List<com.financeapp.domain.model.Transaction> = emptyList()
    ) = computeAlerts(today, accounts, scheduled, budgets, subscriptions, transactions)

    @Test
    fun `nothing to report gives no alerts`() {
        assertEquals(emptyList(), compute())
    }

    @Test
    fun `a bill due within the week is an alert, a later one is not`() {
        val alerts = compute(scheduled = listOf(
            bill(1, -120_00, LocalDate(2027, 3, 17), payee = "Electric"),
            bill(2, -50_00, LocalDate(2027, 3, 18), payee = "Water")
        ))
        assertEquals(listOf(Alert.BillDue(1, "Electric", "Checking", -120_00, LocalDate(2027, 3, 17), isOverdue = false)), alerts)
    }

    @Test
    fun `income and inactive schedules are not bills`() {
        val alerts = compute(scheduled = listOf(
            bill(1, 2_000_00, LocalDate(2027, 3, 12), payee = "Payroll"),
            bill(2, -50_00, LocalDate(2027, 3, 12), active = false)
        ))
        assertEquals(emptyList(), alerts)
    }

    @Test
    fun `the bill window can be lengthened or shortened`() {
        val inTen = bill(1, -120_00, today.plus(10, DateTimeUnit.DAY))
        val inThree = bill(2, -50_00, today.plus(3, DateTimeUnit.DAY), payee = "Water")
        fun due(days: Int) = computeAlerts(today, listOf(awb(1, "Checking", 5_000_00)), listOf(inTen, inThree), emptyList(), emptyList(), emptyList(),
            AlertSettings(billWindowDays = days)).map { (it as Alert.BillDue).description }
        assertEquals(listOf("Water"), due(7))
        assertEquals(listOf("Water", "Electric"), due(14))
        assertEquals(listOf("Water", "Electric"), due(10))   // inclusive
        assertEquals(emptyList(), due(2))
        assertEquals(listOf("Water"), due(3))
    }

    @Test
    fun `an unentered past-due bill is flagged overdue, once`() {
        // Next date two months back: Jan 1 and Feb 1 and Mar 1 are all unentered; one alert, dated the oldest.
        val alerts = compute(scheduled = listOf(bill(1, -80_00, LocalDate(2027, 1, 1), payee = null)))
        val due = alerts.single() as Alert.BillDue
        assertTrue(due.isOverdue)
        assertEquals(LocalDate(2027, 1, 1), due.dueDate)
        assertEquals("Scheduled transaction", due.description)
    }

    @Test
    fun `a past-due bill already recorded by an import is not overdue`() {
        // The Mar 1 occurrence was imported from the bank (same payee, same amount); the next one is Apr 1.
        val alerts = compute(
            scheduled = listOf(bill(1, -80_00, LocalDate(2027, 3, 1), payeeId = 7)),
            transactions = listOf(charge(7, -80_00, LocalDate(2027, 3, 2), id = 1))
        )
        assertEquals(emptyList(), alerts)
    }

    @Test
    fun `a budget spent past what is available is overspent`() {
        val alerts = compute(budgets = listOf(
            budget("Dining", 200_00, 250_00),
            budget("Groceries", 400_00, 400_00),          // exactly on budget: fine
            budget("Fuel", 100_00, 120_00, carryover = 50_00) // rollover covers it
        ))
        assertEquals(listOf(Alert.BudgetOverspent(1, "Dining", spent = 250_00, available = 200_00)), alerts)
    }

    @Test
    fun `cash accounts under the threshold are low, credit cards and closed accounts are not`() {
        val alerts = compute(accounts = listOf(
            awb(1, "Checking", 99_99),
            awb(2, "Savings", 100_00, AccountType.SAVINGS),
            awb(3, "Wallet", -5_00, AccountType.CASH),
            awb(4, "Visa", -900_00, AccountType.CREDIT_CARD),
            awb(5, "Old checking", 0, active = false),
            awb(6, "Brokerage", 0, AccountType.INVESTMENT)
        ))
        assertEquals(
            listOf(
                Alert.LowBalance(3, "Wallet", -5_00),
                Alert.LowBalance(1, "Checking", 99_99)
            ),
            alerts
        )
    }

    @Test
    fun `a confirmed subscription whose latest charge went up is a price increase`() {
        val alerts = compute(
            subscriptions = listOf(sub(payeeId = 7)),
            transactions = listOf(
                charge(7, -15_49, LocalDate(2027, 1, 1), id = 1),
                charge(7, -15_49, LocalDate(2027, 2, 1), id = 2),
                charge(7, -17_99, LocalDate(2027, 3, 1), id = 3)
            )
        )
        assertEquals(listOf(Alert.SubscriptionPriceIncrease(1, "StreamCo", 15_49, 17_99, LocalDate(2027, 3, 1))), alerts)
    }

    @Test
    fun `no price increase for a cut, an old increase, a candidate, or a transfer`() {
        val down = listOf(charge(7, -17_99, LocalDate(2027, 2, 1), id = 1), charge(7, -15_49, LocalDate(2027, 3, 1), id = 2))
        assertEquals(emptyList(), compute(subscriptions = listOf(sub(7)), transactions = down))

        // The increase happened four months ago; it has been the new price since.
        val old = listOf(charge(7, -15_49, LocalDate(2026, 10, 1), id = 1), charge(7, -17_99, LocalDate(2026, 11, 1), id = 2))
        assertEquals(emptyList(), compute(subscriptions = listOf(sub(7)), transactions = old))

        val up = listOf(charge(7, -15_49, LocalDate(2027, 2, 1), id = 1), charge(7, -17_99, LocalDate(2027, 3, 1), id = 2))
        assertEquals(emptyList(), compute(subscriptions = listOf(sub(7, status = SubscriptionStatus.CANDIDATE)), transactions = up))
        assertEquals(emptyList(), compute(subscriptions = listOf(sub(7, active = false)), transactions = up))

        val viaTransfer = listOf(charge(7, -15_49, LocalDate(2027, 2, 1), id = 1), charge(7, -99_00, LocalDate(2027, 3, 1), id = 2, transferId = 50))
        assertEquals(emptyList(), compute(subscriptions = listOf(sub(7)), transactions = viaTransfer))
    }

    @Test
    fun `alerts are ordered overdue bills, low balances, bills due soon, overspent budgets, price increases`() {
        val alerts = compute(
            accounts = listOf(awb(1, "Checking", 10_00)),
            scheduled = listOf(bill(1, -80_00, LocalDate(2027, 3, 12), payee = "Soon"), bill(2, -30_00, LocalDate(2027, 3, 5), payee = "Late")),
            budgets = listOf(budget("Dining", 100_00, 150_00)),
            subscriptions = listOf(sub(7)),
            transactions = listOf(charge(7, -15_49, LocalDate(2027, 2, 1), id = 1), charge(7, -17_99, LocalDate(2027, 3, 1), id = 2))
        )
        assertEquals(
            listOf("Late", "low", "Soon", "budget", "sub"),
            alerts.map {
                when (it) {
                    is Alert.BillDue -> it.description
                    is Alert.LowBalance -> "low"
                    is Alert.BudgetOverspent -> "budget"
                    is Alert.SubscriptionPriceIncrease -> "sub"
                }
            }
        )
    }

    @Test
    fun `an upcoming bill already paid is not due, and the following one is`() {
        val paidEarly = listOf(charge(7, -80_00, LocalDate(2027, 3, 9), id = 1))
        val rent = bill(1, -80_00, LocalDate(2027, 3, 11), payeeId = 7)
        assertEquals(emptyList(), compute(scheduled = listOf(rent), transactions = paidEarly))

        val next = computeAlerts(today, emptyList(), listOf(rent), emptyList(), emptyList(), paidEarly, AlertSettings(billWindowDays = 40))
        assertEquals(LocalDate(2027, 4, 11), (next.single() as Alert.BillDue).dueDate)
    }

    @Test
    fun `one imported charge settles only one of two equal bills`() {
        val alerts = compute(
            scheduled = listOf(bill(1, -15_00, LocalDate(2027, 3, 9), payeeId = 7), bill(2, -15_00, LocalDate(2027, 3, 9), payeeId = 7)),
            transactions = listOf(charge(7, -15_00, LocalDate(2027, 3, 9), id = 1))
        )
        assertEquals(1, alerts.size)
    }

    @Test
    fun `other shopping at a subscription's store is not a price increase`() {
        val prime = listOf(charge(7, -14_99, LocalDate(2027, 2, 1), id = 1), charge(7, -14_99, LocalDate(2027, 3, 1), id = 2))
        val s = listOf(sub(7).copy(medianAmountCents = 14_99))
        // A bigger order, and one close to the usual amount but off the monthly rhythm.
        assertEquals(emptyList(), compute(subscriptions = s, transactions = prime + charge(7, -82_00, LocalDate(2027, 3, 5), id = 3)))
        assertEquals(emptyList(), compute(subscriptions = s, transactions = prime + charge(7, -18_00, LocalDate(2027, 3, 5), id = 3)))
    }

    @Test
    fun `a real price increase is still found among other shopping`() {
        val alerts = compute(
            subscriptions = listOf(sub(7).copy(medianAmountCents = 14_99)),
            transactions = listOf(
                charge(7, -14_99, LocalDate(2027, 2, 1), id = 1),
                charge(7, -82_00, LocalDate(2027, 2, 20), id = 2),
                charge(7, -16_99, LocalDate(2027, 3, 1), id = 3),
                charge(7, -40_00, LocalDate(2027, 3, 6), id = 4)
            )
        ).map { it as Alert.SubscriptionPriceIncrease }
        assertEquals(listOf(14_99L to 16_99L), alerts.map { it.previousAmount to it.newAmount })
    }

    private fun budgetFor(categoryId: Long, name: String) =
        BudgetWithSpending(Budget(categoryId = categoryId, amount = 100_00, year = 2027, month = 3), name, 150_00, -50_00, 150)

    @Test
    fun `dismissing one budget's alert doesn't hide another category of the same name`() {
        val budgets = listOf(budgetFor(1, "Other"), budgetFor(2, "Other"))
        val first = compute(budgets = budgets).first()
        val settings = AlertSettings(hiddenUntil = mapOf(alertKey(first, today) to AlertSettings.DISMISSED))
        assertEquals(1, computeAlerts(today, emptyList(), emptyList(), budgets, emptyList(), emptyList(), settings).size)
    }

    @Test
    fun `renaming a category or subscription keeps its alert dismissed`() {
        val charges = listOf(charge(7, -15_49, LocalDate(2027, 2, 1), id = 1), charge(7, -17_99, LocalDate(2027, 3, 1), id = 2))
        fun keys(suffix: String) =
            compute(budgets = listOf(budgetFor(1, "Food" + suffix)), subscriptions = listOf(sub(7, name = "Tv" + suffix)), transactions = charges)
                .map { alertKey(it, today) }
        assertEquals(2, keys("").size)
        assertEquals(keys(""), keys(" renamed"))
    }
}
