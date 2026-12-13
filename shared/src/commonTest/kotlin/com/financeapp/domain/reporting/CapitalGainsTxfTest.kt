package com.financeapp.domain.reporting

import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.time.toStoredMillis
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

/** TODO 3.6: the capital-gains report as a TXF v042 file for tax software. */
class CapitalGainsTxfTest {
    private val year2025 = ReportDateRange(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31))

    @Test
    fun `each sale is a Form 8949 detail record under its box's reference number`() {
        val sales = listOf(
            // Short-term, basis reported (box A): N321.
            LotSale(id = 1, accountId = 1, symbol = "VTI", acquiredDate = LocalDate(2025, 1, 2).toStoredMillis(),
                saleDate = LocalDate(2025, 3, 1).toStoredMillis(), shares = 2.5, costBasis = 1_000_00, proceeds = 1_234_56,
                lotId = 1, covered = true),
            // Long-term, basis not reported (box E): N713.
            LotSale(id = 2, accountId = 1, symbol = "AAPL", acquiredDate = LocalDate(2020, 7, 4).toStoredMillis(),
                saleDate = LocalDate(2025, 4, 1).toStoredMillis(), shares = 10.0, costBasis = 500_00, proceeds = 2_000_00,
                lotId = 2, covered = false),
            // Short-term wash sale, basis not reported (box B): N711 with the disallowed loss.
            LotSale(id = 3, accountId = 1, symbol = "QCOM", acquiredDate = LocalDate(2025, 1, 2).toStoredMillis(),
                saleDate = LocalDate(2025, 1, 15).toStoredMillis(), shares = 50.0, costBasis = 1_500_00, proceeds = 1_300_00,
                lotId = 3, covered = false),
            // Long-term, basis reported (box D): N323.
            LotSale(id = 4, accountId = 1, symbol = "MSFT", acquiredDate = LocalDate(2019, 5, 6).toStoredMillis(),
                saleDate = LocalDate(2025, 5, 1).toStoredMillis(), shares = 1.0, costBasis = 300_00, proceeds = 250_00,
                lotId = 4, covered = true)
        )
        val held = listOf(
            HeldLot(lotId = 9, accountId = 1, symbol = "QCOM", acquiredDate = LocalDate(2025, 1, 20).toStoredMillis(), shares = 50.0)
        )
        val report = buildCapitalGainsReport(year2025, sales, emptyMap(), held)

        val expected = listOf(
            "V042", "AFinance App", "D12/13/2026", "^",
            "TD", "N711", "C1", "L1", "P50 QCOM", "D01/02/2025", "D01/15/2025", "$1500.00", "$1300.00", "$200.00", "^",
            "TD", "N321", "C1", "L1", "P2.5 VTI", "D01/02/2025", "D03/01/2025", "$1000.00", "$1234.56", "^",
            "TD", "N713", "C1", "L1", "P10 AAPL", "D07/04/2020", "D04/01/2025", "$500.00", "$2000.00", "^",
            "TD", "N323", "C1", "L1", "P1 MSFT", "D05/06/2019", "D05/01/2025", "$300.00", "$250.00", "^"
        ).joinToString("\r\n", postfix = "\r\n")
        assertEquals(expected, capitalGainsTxf(report, exportDate = LocalDate(2026, 12, 13)))
    }

    @Test
    fun `a description is kept to plain printable characters`() {
        val sale = LotSale(id = 1, accountId = 1, symbol = "BAD\n^SYMé", acquiredDate = LocalDate(2025, 1, 2).toStoredMillis(),
            saleDate = LocalDate(2025, 3, 1).toStoredMillis(), shares = 1.0, costBasis = 10_00, proceeds = 20_00, lotId = 1)
        val txf = capitalGainsTxf(buildCapitalGainsReport(year2025, listOf(sale), emptyMap()), LocalDate(2026, 1, 2))
        assertEquals(true, txf.contains("\r\nP1 BAD ^SYM?\r\n"))
    }

    @Test
    fun `the TXF file is named like the CSV`() {
        assertEquals("capital-gains-2025.txf", capitalGainsTxfFileName(year2025))
        assertEquals(
            "capital-gains-2025-02-01-to-2025-06-30.txf",
            capitalGainsTxfFileName(ReportDateRange(LocalDate(2025, 2, 1), LocalDate(2025, 6, 30)))
        )
    }
}
