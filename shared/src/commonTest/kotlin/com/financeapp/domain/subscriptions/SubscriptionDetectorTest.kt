package com.financeapp.domain.subscriptions

import com.financeapp.domain.model.TransactionFrequency
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.test.assertFalse

private data class Src(
    override val payeeId: Long?,
    override val importedName: String?,
    override val amountCents: Long,
    override val date: LocalDate,
    override val transferId: Long? = null,
    override val sic: String? = null
) : SubscriptionSource

private fun monthly(payeeId: Long, amountCents: Long, months: List<Int>) =
    months.map { m -> Src(payeeId, "Netflix", amountCents, LocalDate(2026, m, 15)) }

class SubscriptionDetectorTest {
    private val detector = SubscriptionDetector()

    @Test
    fun `detects a fixed monthly subscription`() {
        val result = detector.detect(monthly(1, -1599, listOf(1, 2, 3, 4)))
        assertEquals(1, result.size)
        val s = result.single()
        assertEquals(TransactionFrequency.MONTHLY, s.cadence)
        assertEquals(1599, s.medianAmountCents)      // stored as positive cents
        assertTrue(!s.isVariable)
        assertEquals(4, s.occurrenceCount)
        assertEquals(LocalDate(2026, 5, 15), s.nextExpectedDate)
        assertEquals("payee:1", s.matchKey)
    }

    @Test
    fun `flags variable-amount recurring as variable`() {
        val src = listOf(
            Src(2, "Electric Co", -8000, LocalDate(2026, 1, 10)),
            Src(2, "Electric Co", -12000, LocalDate(2026, 2, 10)),
            Src(2, "Electric Co", -6000, LocalDate(2026, 3, 10)),
        )
        val s = detector.detect(src).single()
        assertTrue(s.isVariable, "wide amount spread should be variable")
        assertEquals(TransactionFrequency.MONTHLY, s.cadence)
    }

    @Test
    fun `two steady charges a month apart are only a possible subscription`() {
        val s = detector.detect(monthly(3, -1000, listOf(1, 2))).single()
        assertTrue(s.isPossible)
        assertEquals(TransactionFrequency.MONTHLY, s.cadence)
        assertEquals(2, s.occurrenceCount)
        assertTrue(s.confidence < 50, "a possible subscription must rank below real ones: ${s.confidence}")
    }

    @Test
    fun `a single charge is not even a possible subscription`() {
        assertTrue(detector.detect(monthly(3, -1000, listOf(1))).isEmpty())
    }

    @Test
    fun `two charges of very different amounts are not a possible subscription`() {
        val src = listOf(
            Src(3, "Hardware", -1000, LocalDate(2026, 1, 15)),
            Src(3, "Hardware", -9000, LocalDate(2026, 2, 15)),
        )
        assertTrue(detector.detect(src).isEmpty())
    }

    // TODO 4.4: a cadence just outside the ±25% band (here ~40-day gaps against a 30-day month).
    @Test
    fun `a cadence just outside the tolerance is a possible subscription`() {
        val src = listOf(0, 40, 80, 120).map { Src(9, "Club", -2500, LocalDate(2026, 1, 1).plusDays(it)) }
        val s = detector.detect(src).single()
        assertTrue(s.isPossible)
        assertEquals(TransactionFrequency.MONTHLY, s.cadence)
    }

    @Test
    fun `a regular subscription is not marked possible`() {
        assertFalse(detector.detect(monthly(1, -1599, listOf(1, 2, 3, 4))).single().isPossible)
    }

    @Test
    fun `a possible subscription whose charges stopped is dropped rather than listed`() {
        assertTrue(detector.detect(monthly(3, -1000, listOf(1, 2)), today = LocalDate(2027, 6, 1)).isEmpty())
    }

    @Test
    fun `rejects erratic gaps as not a subscription`() {
        val src = listOf(
            Src(4, "Random", -500, LocalDate(2026, 1, 1)),
            Src(4, "Random", -500, LocalDate(2026, 1, 6)),   // 5 days
            Src(4, "Random", -500, LocalDate(2026, 3, 20)),  // 73 days
            Src(4, "Random", -500, LocalDate(2026, 3, 25)),  // 5 days
        )
        assertTrue(detector.detect(src).isEmpty())
    }

    @Test
    fun `excludes transfers and inflows`() {
        val src = listOf(
            Src(5, "Paycheck", 300000, LocalDate(2026, 1, 1)),
            Src(5, "Paycheck", 300000, LocalDate(2026, 2, 1)),
            Src(5, "Paycheck", 300000, LocalDate(2026, 3, 1)),
        ) + monthly(6, -1000, listOf(1, 2, 3)).map { it.copy(transferId = 99) }
        assertTrue(detector.detect(src).isEmpty())
    }

    @Test
    fun `collapses duplicate same-day charges before gap analysis`() {
        val src = monthly(7, -1000, listOf(1, 1, 2, 3)) // Jan appears twice same day
        val s = detector.detect(src).single()
        assertEquals(TransactionFrequency.MONTHLY, s.cadence)
        assertEquals(3, s.occurrenceCount) // three distinct dates
    }

    @Test
    fun `groups un-mapped payees by normalized imported name`() {
        val src = listOf(
            Src(null, "SPOTIFY  USA", -1099, LocalDate(2026, 1, 5)),
            Src(null, "spotify usa", -1099, LocalDate(2026, 2, 5)),
            Src(null, "Spotify USA", -1099, LocalDate(2026, 3, 5)),
        )
        val s = detector.detect(src).single()
        assertEquals("name:spotify usa", s.matchKey)
        assertNull(s.payeeId)
        assertEquals(TransactionFrequency.MONTHLY, s.cadence)
    }

    // TODO 4.5: a subscription-type merchant code (MCC/SIC) raises confidence.
    @Test
    fun `a subscription merchant code boosts confidence`() {
        val plain = detector.detect(monthly(1, -1599, listOf(1, 2, 3))).single().confidence
        val streaming = detector.detect(monthly(1, -1599, listOf(1, 2, 3)).map { it.copy(sic = "4899") }).single().confidence
        assertEquals(plain + 15, streaming)
    }

    @Test
    fun `an unrelated merchant code gives no boost`() {
        val plain = detector.detect(monthly(1, -1599, listOf(1, 2, 3))).single().confidence
        val grocery = detector.detect(monthly(1, -1599, listOf(1, 2, 3)).map { it.copy(sic = "5411") }).single().confidence
        assertEquals(plain, grocery)
    }

    @Test
    fun `a boosted confidence never exceeds 100`() {
        val src = monthly(1, -1599, (1..12).toList()).map { it.copy(sic = "5968") }
        assertEquals(100, detector.detect(src).single().confidence)
    }

    @Test
    fun `a boosted possible subscription still ranks below real ones`() {
        val s = detector.detect(monthly(3, -1000, listOf(1, 2)).map { it.copy(sic = "4899") }).single()
        assertTrue(s.isPossible)
        assertTrue(s.confidence < 50)
    }

    @Test
    fun `weekly cadence detected`() {
        val src = (0..4).map { Src(8, "Gym", -500, LocalDate(2026, 1, 1).plusDays(it * 7)) }
        assertEquals(TransactionFrequency.WEEKLY, detector.detect(src).single().cadence)
    }

    // TODO 0.20: a subscription whose charges stopped long ago must not stay active forever.
    @Test
    fun `a subscription whose charges stopped years ago is inactive`() {
        val s = detector.detect(monthly(1, -4000, listOf(1, 2, 3, 4)), today = LocalDate(2028, 6, 1)).single()
        assertEquals(false, s.isActive)
    }

    @Test
    fun `a subscription stays active through one missed charge plus tolerance`() {
        val src = monthly(1, -4000, listOf(1, 2, 3, 4))   // next expected 2026-05-15, grace 37 days
        val grace = detector.graceDays(TransactionFrequency.MONTHLY)
        assertEquals(37, grace)
        val lastActiveDay = LocalDate(2026, 5, 15).plusDays(grace)
        assertTrue(detector.detect(src, today = lastActiveDay).single().isActive)
        assertEquals(false, detector.detect(src, today = lastActiveDay.plusDays(1)).single().isActive)
        assertTrue(detector.detect(src, today = LocalDate(2026, 5, 20)).single().isActive)
    }
}

private fun LocalDate.plusDays(n: Int) =
    LocalDate.fromEpochDays(this.toEpochDays() + n)
