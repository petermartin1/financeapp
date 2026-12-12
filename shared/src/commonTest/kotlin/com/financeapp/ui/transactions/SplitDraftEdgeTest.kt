package com.financeapp.ui.transactions

import com.financeapp.domain.model.SplitItem
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Edge cases of the split editor's validation, beyond SplitDraftTest. */
class SplitDraftEdgeTest {

    @Test
    fun `three lines that share an odd cent exactly cover the amount`() {
        val check = checkSplitDraft(-10_000, listOf(SplitLineDraft(1, "33.33"), SplitLineDraft(2, "33.33"), SplitLineDraft(3, "33.34")))

        assertNull(check.problem)
        assertEquals(listOf(-3_333L, -3_333L, -3_334L), check.splits!!.map { it.amount })
    }

    @Test
    fun `one cent short is reported with the exact remainder`() {
        val check = checkSplitDraft(-10_000, listOf(SplitLineDraft(1, "50"), SplitLineDraft(2, "49.99")))

        assertEquals(1L, check.remainingCents)
        assertEquals("$0.01 left to assign", check.problem)
        assertNull(check.splits)
    }

    @Test
    fun `large amounts balance and show thousands separators in the remainder`() {
        // $1,234,567.89 split into $1,000,000.00 + $234,567.89.
        val ok = checkSplitDraft(-123_456_789, listOf(SplitLineDraft(1, "1000000"), SplitLineDraft(2, "234567.89")))
        assertEquals(listOf(-100_000_000L, -23_456_789L), ok.splits!!.map { it.amount })

        val short = checkSplitDraft(-123_456_789, listOf(SplitLineDraft(1, "1000000"), SplitLineDraft(2, "0.89")))
        assertEquals("$234,567.00 left to assign", short.problem)
    }

    @Test
    fun `a missing amount is reported before the remainder`() {
        val check = checkSplitDraft(-1_000, listOf(SplitLineDraft(1, ""), SplitLineDraft(2, "4")))

        assertEquals("Enter an amount on every line", check.problem)
        assertEquals(600L, check.remainingCents)
        assertNull(check.splits)
    }

    @Test
    fun `too few lines is reported first even when the one line balances`() {
        val check = checkSplitDraft(-1_000, listOf(SplitLineDraft(1, "10")))

        assertEquals(0L, check.remainingCents)
        assertEquals("A split needs at least two lines", check.problem)
        assertNull(check.splits)
    }

    @Test
    fun `a whitespace memo is saved as no memo and line categories are kept`() {
        val check = checkSplitDraft(2_000, listOf(SplitLineDraft(null, "5", "   "), SplitLineDraft(9, "15", "bonus")), transactionId = 42)

        assertEquals(
            listOf(SplitItem(transactionId = 42, categoryId = null, amount = 500, memo = null),
                SplitItem(transactionId = 42, categoryId = 9, amount = 1_500, memo = "bonus")),
            check.splits
        )
    }

    @Test
    fun `a zero parent amount cannot be split`() {
        val check = checkSplitDraft(0, listOf(SplitLineDraft(1, "1"), SplitLineDraft(2, "1")))

        assertEquals("$2.00 over the transaction amount", check.problem)
        assertNull(check.splits)
    }

    @Test
    fun `stored lines load back into drafts that validate unchanged`() {
        val stored = listOf(SplitItem(transactionId = 5, categoryId = 1, amount = -12_345, memo = "a"),
            SplitItem(transactionId = 5, categoryId = 2, amount = -655))

        val check = checkSplitDraft(-13_000, splitDraftsFrom(stored), transactionId = 5)

        assertEquals(stored.map { it.categoryId to it.amount }, check.splits!!.map { it.categoryId to it.amount })
    }

    @Test
    fun `imported mixed-sign split lines load back and still validate`() {
        // Paycheck: +$2,000 salary, -$400 tax withheld = +$1,600 deposit.
        val stored = listOf(SplitItem(transactionId = 8, categoryId = 1, amount = 200_000),
            SplitItem(transactionId = 8, categoryId = 2, amount = -40_000))

        val check = checkSplitDraft(160_000, splitDraftsFrom(stored), transactionId = 8)

        assertNull(check.problem)
        assertEquals(listOf(200_000L, -40_000L), assertNotNull(check.splits).map { it.amount })
    }

    @Test
    fun `mixed-sign lines show the opposite-sign line as negative`() {
        val stored = listOf(SplitItem(transactionId = 8, categoryId = 1, amount = 200_000),
            SplitItem(transactionId = 8, categoryId = 2, amount = -40_000))

        assertEquals(listOf("2000.00", "-400.00"), splitDraftsFrom(stored).map { it.amountText })
    }

    @Test
    fun `a negative line in an expense is a refund that offsets the other lines`() {
        // -$50.00 purchase: $60.00 groceries and a $10.00 return.
        val check = checkSplitDraft(-5_000, listOf(SplitLineDraft(1, "60"), SplitLineDraft(2, "-10")))

        assertNull(check.problem)
        assertEquals(listOf(-6_000L, 1_000L), check.splits!!.map { it.amount })
        assertEquals(listOf("60.00", "-10.00"), splitDraftsFrom(check.splits!!).map { it.amountText })
    }

    @Test
    fun `signed lines must still sum exactly to the transaction`() {
        val check = checkSplitDraft(160_000, listOf(SplitLineDraft(1, "2000"), SplitLineDraft(2, "-300")))

        assertEquals("$100.00 over the transaction amount", check.problem)
        assertNull(check.splits)
    }

    @Test
    fun `a negative zero line is still rejected`() {
        assertEquals("Enter an amount on every line",
            checkSplitDraft(-1_000, listOf(SplitLineDraft(1, "-0"), SplitLineDraft(2, "10"))).problem)
    }
}
