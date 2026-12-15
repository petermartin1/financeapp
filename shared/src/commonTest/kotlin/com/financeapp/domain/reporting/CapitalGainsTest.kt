package com.financeapp.domain.reporting

import com.financeapp.domain.model.GainTerm
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.time.toStoredMillis
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TODO 3.2: the realized capital-gains report built from recorded lot sales, and its CSV export. */
class CapitalGainsTest {
    private val year2025 = ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31))
    private val allTime = ReportDateRange(LocalDate(1970, 1, 1), LocalDate(2100, 1, 1))

    private var nextId = 1L
    private fun sale(
        acquired: LocalDate,
        sold: LocalDate,
        cost: Long,
        proceeds: Long,
        symbol: String = "VTI",
        shares: Double = 10.0,
        accountId: Long = 1
    ) = LotSale(
        id = nextId++, accountId = accountId, symbol = symbol,
        acquiredDate = acquired.toStoredMillis(), saleDate = sold.toStoredMillis(),
        shares = shares, costBasis = cost, proceeds = proceeds
    )

    @Test
    fun `a sale is long-term only when held more than one year`() {
        val bought = LocalDate(2024, 1, 15)
        assertEquals(GainTerm.SHORT, gainTerm(bought, LocalDate(2024, 12, 31)))
        assertEquals(GainTerm.SHORT, gainTerm(bought, LocalDate(2025, 1, 15))) // exactly one year
        assertEquals(GainTerm.LONG, gainTerm(bought, LocalDate(2025, 1, 16)))
        // Bought on a leap day: Feb 28 of the next year is one year, Mar 1 is more.
        assertEquals(GainTerm.SHORT, gainTerm(LocalDate(2024, 2, 29), LocalDate(2025, 2, 28)))
        assertEquals(GainTerm.LONG, gainTerm(LocalDate(2024, 2, 29), LocalDate(2025, 3, 1)))
    }

    @Test
    fun `sales in the range are grouped by tax year with short- and long-term subtotals`() {
        val sales = listOf(
            sale(LocalDate(2024, 6, 1), LocalDate(2025, 3, 1), cost = 1_000_00, proceeds = 1_200_00),  // ST +200
            sale(LocalDate(2020, 1, 1), LocalDate(2025, 4, 1), cost = 500_00, proceeds = 900_00),      // LT +400
            sale(LocalDate(2025, 1, 1), LocalDate(2025, 5, 1), cost = 300_00, proceeds = 250_00),      // ST -50
            sale(LocalDate(2022, 1, 1), LocalDate(2024, 11, 1), cost = 100_00, proceeds = 150_00),     // 2024 LT +50
            sale(LocalDate(2026, 1, 1), LocalDate(2026, 2, 1), cost = 100_00, proceeds = 90_00),       // 2026 ST -10
        )
        val names = mapOf(1L to "Brokerage")

        val report = buildCapitalGainsReport(year2025, sales, names)
        assertEquals(year2025, report.range)
        assertEquals(listOf(2025), report.years.map { it.year })
        val y = report.years.single()
        assertEquals(150_00L, y.shortTermGain)
        assertEquals(400_00L, y.longTermGain)
        assertEquals(550_00L, y.totalGain)
        assertEquals(2_350_00L, y.proceeds)
        assertEquals(1_800_00L, y.costBasis)
        assertEquals(listOf(GainTerm.SHORT, GainTerm.LONG, GainTerm.SHORT), y.sales.map { it.term })
        assertEquals("Brokerage", y.sales.first().accountName)
        assertEquals(LocalDate(2025, 3, 1), y.sales.first().sold)
        assertEquals(LocalDate(2024, 6, 1), y.sales.first().acquired)

        val everything = buildCapitalGainsReport(allTime, sales, names)
        // Newest tax year first.
        assertEquals(listOf(2026, 2025, 2024), everything.years.map { it.year })
        assertEquals(140_00L, everything.shortTermGain)
        assertEquals(450_00L, everything.longTermGain)
        assertEquals(590_00L, everything.totalGain)
    }

    @Test
    fun `no sales in the range gives an empty report`() {
        val report = buildCapitalGainsReport(year2025, emptyList(), emptyMap())
        assertTrue(report.years.isEmpty())
        assertEquals(0L, report.totalGain)
    }

    @Test
    fun `the CSV lists each sale with its term, then per-year and overall totals`() {
        val sales = listOf(
            sale(LocalDate(2024, 6, 1), LocalDate(2025, 3, 1), cost = 1_000_00, proceeds = 1_200_00, shares = 2.5),
            sale(LocalDate(2020, 1, 1), LocalDate(2025, 4, 1), cost = 500_00, proceeds = 450_00, symbol = "=HYPERLINK", shares = 0.123456789),
        )
        val csv = capitalGainsCsv(buildCapitalGainsReport(year2025, sales, mapOf(1L to "Smith, Joint")))
        val lines = csv.lines()
        assertEquals("Tax year,Term,Symbol,Account,Shares,Acquired,Sold,Proceeds,Cost basis,Gain or loss,Form 8949 box,Code,Adjustment,Permanently disallowed", lines[0])
        assertEquals("2025,Short-term,VTI,\"Smith, Joint\",2.5,2024-06-01,2025-03-01,1200.00,1000.00,200.00,B,,,", lines[1])
        assertEquals("2025,Long-term,'=HYPERLINK,\"Smith, Joint\",0.123457,2020-01-01,2025-04-01,450.00,500.00,-50.00,E,,,", lines[2])
        assertTrue("2025,Short-term total,,,,,,1200.00,1000.00,200.00,,,0.00,0.00" in lines)
        assertTrue("2025,Long-term total,,,,,,450.00,500.00,-50.00,,,0.00,0.00" in lines)
        assertTrue("2025,Box B total,,,,,,1200.00,1000.00,200.00,B,,0.00,0.00" in lines)
        assertTrue("2025,Box E total,,,,,,450.00,500.00,-50.00,E,,0.00,0.00" in lines)
        assertTrue("Total short-term,,,,,,,1200.00,1000.00,200.00,,,0.00,0.00" in lines)
        assertTrue("Total long-term,,,,,,,450.00,500.00,-50.00,,,0.00,0.00" in lines)
        assertTrue("Net gain or loss,,,,,,,1650.00,1500.00,150.00,,,0.00,0.00" in lines)
    }

    @Test
    fun `the CSV shows a wash sale's code W and disallowed loss, with the gain adjusted`() {
        val loss = sale(LocalDate(2025, 1, 2), LocalDate(2025, 3, 1), cost = 1_000_00, proceeds = 800_00).copy(lotId = 1)
        val report = buildCapitalGainsReport(
            year2025, listOf(loss), mapOf(1L to "Brokerage"),
            listOf(com.financeapp.domain.model.HeldLot(2, 1, "VTI", LocalDate(2025, 3, 10).toStoredMillis(), 10.0))
        )
        val lines = capitalGainsCsv(report).lines()
        assertEquals("2025,Short-term,VTI,Brokerage,10,2025-01-02,2025-03-01,800.00,1000.00,0.00,B,W,200.00,", lines[1])
        assertTrue("2025,Short-term total,,,,,,800.00,1000.00,0.00,,,200.00,0.00" in lines)
        assertTrue("2025,Box B total,,,,,,800.00,1000.00,0.00,B,,200.00,0.00" in lines)
        assertTrue("Net gain or loss,,,,,,,800.00,1000.00,0.00,,,200.00,0.00" in lines)
    }

    @Test
    fun `the file name names a whole tax year, else the dates`() {
        assertEquals("capital-gains-2025.csv", capitalGainsFileName(year2025))
        assertEquals(
            "capital-gains-2025-02-01-to-2025-06-30.csv",
            capitalGainsFileName(ReportDateRange(LocalDate(2025, 2, 1), LocalDate(2025, 6, 30)))
        )
    }
}
