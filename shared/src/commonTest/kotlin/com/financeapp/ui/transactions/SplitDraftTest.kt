package com.financeapp.ui.transactions

import com.financeapp.domain.model.SplitItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SplitDraftTest {
    @Test
    fun `lines that cover an expense produce negative splits`() {
        val check = checkSplitDraft(
            parentAmountCents = -10000,
            lines = listOf(SplitLineDraft(1, "60", "food"), SplitLineDraft(2, "40.00", "")),
            transactionId = 7
        )
        assertEquals(0L, check.remainingCents)
        assertNull(check.problem)
        assertEquals(
            listOf(SplitItem(transactionId = 7, categoryId = 1, amount = -6000, memo = "food"),
                SplitItem(transactionId = 7, categoryId = 2, amount = -4000, memo = null)),
            check.splits
        )
    }

    @Test
    fun `income splits stay positive`() {
        val check = checkSplitDraft(5000, listOf(SplitLineDraft(1, "30"), SplitLineDraft(null, "20")))
        assertEquals(listOf(3000L, 2000L), check.splits!!.map { it.amount })
    }

    @Test
    fun `an unbalanced draft reports what's left and can't be saved`() {
        val check = checkSplitDraft(-10000, listOf(SplitLineDraft(1, "60"), SplitLineDraft(2, "30")))
        assertEquals(1000L, check.remainingCents)
        assertNull(check.splits)
        assertEquals("$10.00 left to assign", check.problem)
    }

    @Test
    fun `over-assigned drafts say so`() {
        val check = checkSplitDraft(-1000, listOf(SplitLineDraft(1, "8"), SplitLineDraft(2, "3")))
        assertEquals(-100L, check.remainingCents)
        assertEquals("$1.00 over the transaction amount", check.problem)
    }

    @Test
    fun `invalid or zero amounts and single lines are rejected`() {
        assertEquals("Enter an amount on every line",
            checkSplitDraft(-1000, listOf(SplitLineDraft(1, "abc"), SplitLineDraft(2, "10"))).problem)
        assertEquals("Enter an amount on every line",
            checkSplitDraft(-1000, listOf(SplitLineDraft(1, "0"), SplitLineDraft(2, "10"))).problem)
        assertEquals("A split needs at least two lines",
            checkSplitDraft(-1000, listOf(SplitLineDraft(1, "10"))).problem)
    }

    @Test
    fun `existing splits load back as positive amount text`() {
        val drafts = splitDraftsFrom(
            listOf(SplitItem(transactionId = 1, categoryId = 3, amount = -1205, memo = "x"),
                SplitItem(transactionId = 1, categoryId = null, amount = -5, memo = null))
        )
        assertEquals(listOf(SplitLineDraft(3, "12.05", "x"), SplitLineDraft(null, "0.05", "")), drafts)
    }
}
