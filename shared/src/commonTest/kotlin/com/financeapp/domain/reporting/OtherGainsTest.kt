package com.financeapp.domain.reporting

import com.financeapp.domain.model.Form8949Box
import com.financeapp.domain.model.GainTerm
import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.OtherGain
import com.financeapp.domain.model.OtherGainKind
import com.financeapp.domain.model.RealizedGain
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.ShortSale
import com.financeapp.domain.time.toStoredMillis
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Covered short sales on the capital-gains report (TODO 3.7). */
class OtherGainsTest {
    private val allTime = ReportDateRange(LocalDate(2020, 1, 1), LocalDate(2030, 12, 31))
    private val names = mapOf(1L to "Brokerage")

    private fun short(id: Long, opened: LocalDate, open: Double = 0.0) =
        ShortSale(id, 1, "AAPL", null, opened.toStoredMillis(), open, (open * 100_00).toLong(), 10.0, 1_000_00)

    private fun cover(opened: LocalDate, covered: LocalDate, cost: Long, id: Long = 1, shortId: Long = 1, sheltered: Boolean = false) = OtherGain(
        id, 1, "AAPL", OtherGainKind.COVER, opened.toStoredMillis(), covered.toStoredMillis(), 10.0, 1_000_00, cost, shortId, id,
        taxAdvantaged = sheltered
    )

    private fun sale(acquired: LocalDate, sold: LocalDate, cost: Long, proceeds: Long) =
        LotSale(1, 1, "AAPL", acquired.toStoredMillis(), sold.toStoredMillis(), 10.0, cost, proceeds, lotId = 1)

    private fun held(acquired: LocalDate) = HeldLot(9, 1, "aapl", acquired.toStoredMillis(), 5.0)

    private fun rows(gains: List<OtherGain>, shorts: List<ShortSale>, sales: List<LotSale> = emptyList(), lots: List<HeldLot> = emptyList()): List<RealizedGain> =
        buildCapitalGainsReport(allTime, sales, names, lots, gains, shorts).years.sortedBy { it.year }.flatMap { it.sales }

    private val opened = LocalDate(2023, 3, 1)

    @Test
    fun `a cover is reported in its own year, short-term however long the short was open, dated by the cover`() {
        val covered = LocalDate(2025, 6, 2)
        val report = buildCapitalGainsReport(allTime, emptyList(), names, emptyList(), listOf(cover(opened, covered, 700_00)), listOf(short(1, opened)))

        assertEquals(listOf(2025), report.years.map { it.year })
        val row = report.years.single().sales.single()
        assertEquals(listOf<Any?>(covered, covered, opened, GainTerm.SHORT, 300_00L, Form8949Box.B, emptyList<String>()),
            listOf(row.acquired, row.sold, row.shortSold, row.term, row.gainLoss, row.box, row.notes))
        assertEquals(300_00L, report.shortTermGain)
        val csv = capitalGainsCsv(report).lines()
        assertTrue(csv[0].endsWith("Permanently disallowed,Note"))
        assertEquals("2025,Short-term,AAPL,Brokerage,10,2025-06-02,2025-06-02,1000.00,700.00,300.00,B,,,,Sold short 2023-03-01 and covered 2025-06-02.", csv[1])
        assertTrue("P10 AAPL (short sale)\r\nD06/02/2025\r\nD06/02/2025\r\n$700.00\r\n$1000.00" in capitalGainsTxf(report, covered))
    }

    @Test
    fun `a cover in a tax-advantaged account is counted, not listed`() {
        val report = buildCapitalGainsReport(
            allTime, emptyList(), names, emptyList(), listOf(cover(opened, LocalDate(2023, 6, 2), 700_00, sheltered = true)), listOf(short(1, opened))
        )
        assertEquals(emptyList(), report.years)
        assertEquals(1, report.taxAdvantagedSalesLeftOut)
    }

    @Test
    fun `a cover says so when the symbol was also held while the short was open`() {
        val gain = listOf(cover(opened, LocalDate(2023, 6, 2), 700_00))
        val shorts = listOf(short(1, opened))
        fun flagged(sales: List<LotSale> = emptyList(), lots: List<HeldLot> = emptyList()) =
            rows(gain, shorts, sales, lots).first { it.kind != null }.notes.any { "also held" in it }

        assertTrue(flagged(lots = listOf(held(LocalDate(2022, 1, 3)))))
        assertFalse(flagged(lots = listOf(held(LocalDate(2023, 6, 3)))), "bought after the cover")
        assertTrue(flagged(sales = listOf(sale(LocalDate(2022, 1, 3), LocalDate(2023, 4, 3), 1, 2))))
        assertFalse(flagged(sales = listOf(sale(LocalDate(2022, 1, 3), LocalDate(2023, 2, 28), 1, 2))), "sold before the short")
    }

    @Test
    fun `a loss on a cover is shown in full with a note when it may be a wash sale or belong to the next year`() {
        val covered = LocalDate(2023, 6, 2)
        val loss = listOf(cover(opened, covered, 1_200_00))
        fun note(shortAgain: LocalDate) = rows(loss, listOf(short(1, opened), short(2, shortAgain, 10.0))).single()

        assertEquals(-200_00L, note(LocalDate(2023, 7, 2)).gainLoss)
        assertTrue("wash sale" in note(LocalDate(2023, 7, 2)).notes.single())
        assertEquals(emptyList(), note(LocalDate(2023, 7, 3)).notes, "31 days later")
        assertEquals(emptyList(), rows(listOf(cover(opened, covered, 900_00)), listOf(short(1, opened), short(2, covered, 10.0))).single().notes)
        assertTrue("next year" in rows(listOf(cover(opened, LocalDate(2023, 12, 29), 1_200_00)), listOf(short(1, opened))).single().notes.single())
    }

    @Test
    fun `an ordinary long-term sale says so when a short sale may have restarted its holding period`() {
        val sold = LocalDate(2024, 6, 3)
        fun notes(acquired: LocalDate) = rows(emptyList(), listOf(short(1, opened, 10.0)), listOf(sale(acquired, sold, 1_00, 2_00))).single().notes

        assertTrue("short-term" in notes(LocalDate(2022, 12, 1)).single())
        assertEquals(emptyList(), notes(LocalDate(2022, 1, 3)), "held more than a year before the short sale")
    }

    @Test
    fun `an ordinary loss near a cover may be a wash sale`() {
        val row = rows(
            listOf(cover(opened, LocalDate(2023, 6, 2), 900_00)), listOf(short(1, opened)),
            listOf(sale(LocalDate(2023, 6, 5), LocalDate(2023, 6, 20), 500_00, 400_00))
        ).first { it.kind == null }
        assertTrue("bought to cover" in row.notes.single())
        assertEquals(-100_00L, row.gainLoss)
    }

    @Test
    fun `symbols declared identical count as the same one in the short sale notes`() {
        val covered = LocalDate(2023, 6, 2)
        val shorts = listOf(short(1, opened))
        val other = sale(LocalDate(2022, 12, 1), LocalDate(2024, 6, 3), 1_00, 2_00).copy(symbol = "AAPB")
        fun notes(gain: OtherGain, sales: List<LotSale>, lots: List<HeldLot>, groups: List<List<String>>) =
            buildCapitalGainsReport(allTime, sales, names, lots, listOf(gain), shorts, groups)
                .years.flatMap { it.sales }.associate { (it.kind != null) to it.notes }

        val lot = listOf(held(LocalDate(2022, 1, 3)).copy(symbol = "aapb"))
        val group = listOf(listOf("AAPB", "AAPL"))
        assertEquals(emptyList(), notes(cover(opened, covered, 700_00), emptyList(), lot, emptyList()).getValue(true))
        assertEquals(emptyList(), notes(cover(opened, covered, 700_00), emptyList(), lot, listOf(listOf("AAPB", "VTI"))).getValue(true))
        val held = notes(cover(opened, covered, 700_00), emptyList(), lot, group).getValue(true).single()
        assertTrue("AAPL or a symbol declared identical to it was also held" in held, held)

        assertEquals(emptyList(), notes(cover(opened, covered, 700_00), listOf(other), emptyList(), emptyList()).getValue(false))
        assertTrue("short-term" in notes(cover(opened, covered, 700_00), listOf(other), emptyList(), group).getValue(false).single())

        val nearLoss = sale(LocalDate(2023, 6, 5), LocalDate(2023, 6, 20), 500_00, 400_00).copy(symbol = "AAPB")
        val both = notes(cover(opened, covered, 1_200_00), listOf(nearLoss), emptyList(), group)
        assertTrue("bought to cover" in both.getValue(false).single())
        assertTrue(both.getValue(true).any { "Possible wash sale" in it })
    }

    @Test
    fun `without short sales the CSV has no note column`() {
        val report = buildCapitalGainsReport(allTime, listOf(sale(opened, LocalDate(2023, 6, 2), 1_00, 2_00)), names)
        assertTrue(capitalGainsCsv(report).lines().first().endsWith("Permanently disallowed"))
    }
}
