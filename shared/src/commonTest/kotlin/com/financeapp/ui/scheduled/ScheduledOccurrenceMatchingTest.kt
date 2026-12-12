package com.financeapp.ui.scheduled

import com.financeapp.domain.model.ScheduledTransaction
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.TransactionFrequency
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * A scheduled entry (e.g. one created from a detected subscription) must not be posted when the
 * real charge was already imported — otherwise every month is counted twice (H12).
 */
class ScheduledOccurrenceMatchingTest {

    private val netflix = ScheduledTransaction(
        id = 7, accountId = 1, payeeId = 42, categoryId = null, amount = -1_599, memo = null,
        frequency = TransactionFrequency.MONTHLY, nextDate = LocalDate(2026, 8, 15), endDate = null
    )

    private fun occurrence(date: LocalDate) = DueOccurrence(date, "SCHEDULED_7_$date")

    private var nextId = 1L
    private fun real(date: LocalDate, amount: Long = -1_599, payeeId: Long? = 42, accountId: Long = 1, importId: String? = "FIT$nextId") =
        Transaction(
            id = nextId++, accountId = accountId, date = date, amount = amount, payeeId = payeeId, importId = importId,
            createdAt = Instant.DISTANT_PAST, updatedAt = Instant.DISTANT_PAST
        )

    @Test
    fun `an occurrence already recorded by an imported charge is not posted again`() {
        val occurrences = listOf(occurrence(LocalDate(2026, 8, 15)), occurrence(LocalDate(2026, 9, 15)))
        val existing = listOf(real(LocalDate(2026, 8, 17))) // posted two days late

        val toPost = occurrencesNotYetRecorded(netflix, occurrences, existing)

        assertEquals(listOf(LocalDate(2026, 9, 15)), toPost.map { it.date })
    }

    @Test
    fun `a slightly different amount still matches but a very different one does not`() {
        val occurrences = listOf(occurrence(LocalDate(2026, 8, 15)))

        assertEquals(0, occurrencesNotYetRecorded(netflix, occurrences, listOf(real(LocalDate(2026, 8, 15), amount = -1_699))).size)
        assertEquals(1, occurrencesNotYetRecorded(netflix, occurrences, listOf(real(LocalDate(2026, 8, 15), amount = -5_000))).size)
    }

    @Test
    fun `other payees, accounts, far-off dates and posted schedule entries do not match`() {
        val occurrences = listOf(occurrence(LocalDate(2026, 8, 15)))
        val existing = listOf(
            real(LocalDate(2026, 8, 15), payeeId = 99),
            real(LocalDate(2026, 8, 15), accountId = 2),
            real(LocalDate(2026, 8, 25)),
            real(LocalDate(2026, 8, 15), importId = "SCHEDULED_3_123")
        )

        assertEquals(1, occurrencesNotYetRecorded(netflix, occurrences, existing).size)
    }

    @Test
    fun `one real charge satisfies only one occurrence`() {
        val weekly = netflix.copy(frequency = TransactionFrequency.WEEKLY)
        val occurrences = listOf(occurrence(LocalDate(2026, 8, 15)), occurrence(LocalDate(2026, 8, 19)))

        val toPost = occurrencesNotYetRecorded(weekly, occurrences, listOf(real(LocalDate(2026, 8, 17))))

        assertEquals(1, toPost.size)
    }

    @Test
    fun `a charge closer to the previous occurrence does not record a later run's occurrence`() {
        // TODO 0.27: a run on Dec 1 already handled the weekly Dec 1 occurrence; the Dec 3 bank charge
        // was imported afterwards. On the Dec 8 run that Dec 3 charge belongs to Dec 1, not Dec 8.
        val weekly = netflix.copy(frequency = TransactionFrequency.WEEKLY, nextDate = LocalDate(2026, 12, 8))
        val occurrences = listOf(occurrence(LocalDate(2026, 12, 8)))

        val toPost = occurrencesNotYetRecorded(weekly, occurrences, listOf(real(LocalDate(2026, 12, 3))))

        assertEquals(listOf(LocalDate(2026, 12, 8)), toPost.map { it.date })
    }

    @Test
    fun `a charge a few days early still records the occurrence it is nearest`() {
        val weekly = netflix.copy(frequency = TransactionFrequency.WEEKLY, nextDate = LocalDate(2026, 12, 8))
        val occurrences = listOf(occurrence(LocalDate(2026, 12, 8)))

        val toPost = occurrencesNotYetRecorded(weekly, occurrences, listOf(real(LocalDate(2026, 12, 5))))

        assertEquals(emptyList(), toPost.map { it.date })
    }

    @Test
    fun `a daily schedule only matches a same-day charge`() {
        val daily = netflix.copy(frequency = TransactionFrequency.DAILY, nextDate = LocalDate(2026, 12, 8))
        val occurrences = listOf(occurrence(LocalDate(2026, 12, 8)))

        assertEquals(1, occurrencesNotYetRecorded(daily, occurrences, listOf(real(LocalDate(2026, 12, 7)))).size)
        assertEquals(0, occurrencesNotYetRecorded(daily, occurrences, listOf(real(LocalDate(2026, 12, 8)))).size)
    }

    @Test
    fun `a schedule without a payee is never matched`() {
        val occurrences = listOf(occurrence(LocalDate(2026, 8, 15)))

        val toPost = occurrencesNotYetRecorded(netflix.copy(payeeId = null), occurrences, listOf(real(LocalDate(2026, 8, 15), payeeId = null)))

        assertEquals(1, toPost.size)
    }
}
