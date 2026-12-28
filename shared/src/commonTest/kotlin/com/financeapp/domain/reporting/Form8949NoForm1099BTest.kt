package com.financeapp.domain.reporting

import com.financeapp.domain.model.Form8949Box
import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.time.toStoredMillis
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TODO 3.6: sales with no Form 1099-B go in Form 8949 box C (short-term) or F (long-term). */
class Form8949NoForm1099BTest {
    private fun sale(id: Long, symbol: String, bought: LocalDate, sold: LocalDate, cost: Long, proceeds: Long, covered: Boolean, none: Boolean) =
        LotSale(
            id = id, accountId = 1, symbol = symbol, acquiredDate = bought.toStoredMillis(), saleDate = sold.toStoredMillis(),
            shares = 10.0, costBasis = cost, proceeds = proceeds, lotId = id, covered = covered, noForm1099B = none
        )

    private val short = LocalDate(2025, 1, 2)
    private val long = LocalDate(2020, 1, 2)

    private val report = buildCapitalGainsReport(
        ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)),
        listOf(
            sale(1, "SA", short, LocalDate(2025, 3, 1), 100_00, 150_00, covered = true, none = false),
            sale(2, "SB", short, LocalDate(2025, 3, 2), 100_00, 151_00, covered = false, none = false),
            sale(3, "SC", short, LocalDate(2025, 3, 3), 100_00, 60_00, covered = false, none = true),
            sale(4, "LD", long, LocalDate(2025, 3, 4), 100_00, 153_00, covered = true, none = false),
            sale(5, "LE", long, LocalDate(2025, 3, 5), 100_00, 154_00, covered = false, none = false),
            sale(6, "LF", long, LocalDate(2025, 3, 6), 100_00, 155_00, covered = false, none = true)
        ),
        mapOf(1L to "Brokerage"),
        listOf(HeldLot(lotId = 9, accountId = 1, symbol = "SC", acquiredDate = LocalDate(2025, 3, 10).toStoredMillis(), shares = 10.0))
    )

    @Test
    fun `the box follows the term and what the broker reported`() {
        assertEquals(
            listOf(Form8949Box.A, Form8949Box.B, Form8949Box.C, Form8949Box.D, Form8949Box.E, Form8949Box.F),
            report.years.single().sales.map { it.box }
        )
        assertEquals("Box C: short-term, no Form 1099-B", Form8949Box.C.label)
        assertEquals("Box F: long-term, no Form 1099-B", Form8949Box.F.label)
    }

    @Test
    fun `the CSV has the box on the row and a total per box, with a wash sale kept`() {
        val csv = capitalGainsCsv(report).lines()
        assertTrue("2025,Short-term,SC,Brokerage,10,2025-01-02,2025-03-03,60.00,100.00,0.00,C,W,40.00," in csv, csv.joinToString("\n"))
        assertTrue("2025,Long-term,LF,Brokerage,10,2020-01-02,2025-03-06,155.00,100.00,55.00,F,,," in csv)
        assertEquals(
            listOf("Box A total", "Box B total", "Box C total", "Box D total", "Box E total", "Box F total"),
            csv.map { it.split(",").getOrNull(1).orEmpty() }.filter { it.startsWith("Box") }
        )
        assertTrue("2025,Box C total,,,,,,60.00,100.00,0.00,C,,40.00,0.00" in csv)
    }

    /** Reference numbers from the published TXF v042 table (712 "ST gain/loss 8949 copy C", 714 "LT gain/loss 8949 Copy C"). */
    @Test
    fun `the TXF record uses the reference number of copy C`() {
        assertEquals(listOf(321, 711, 712, 323, 713, 714), Form8949Box.entries.map(::txfReferenceNumber))
        val txf = capitalGainsTxf(report, LocalDate(2026, 1, 2))
        assertTrue(txf.contains("TD\r\nN712\r\nC1\r\nL1\r\nP10 SC\r\nD01/02/2025\r\nD03/03/2025\r\n$100.00\r\n$60.00\r\n$40.00\r\n^\r\n"), txf)
        assertTrue(txf.contains("TD\r\nN714\r\nC1\r\nL1\r\nP10 LF\r\nD01/02/2020\r\nD03/06/2025\r\n$100.00\r\n$155.00\r\n^\r\n"), txf)
    }
}
