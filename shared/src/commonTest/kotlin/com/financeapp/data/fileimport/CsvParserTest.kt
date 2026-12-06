package com.financeapp.data.fileimport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CsvParserTest {

    private val parser = CsvParser()
    private val config = CsvPresets.GENERIC // date col 0, amount col 1, description col 2

    @Test
    fun `parses a quoted field containing an embedded comma`() {
        val content = "Date,Amount,Description\n" +
            "01/15/2024,-50.00,\"Shop, Inc\"\n"

        val txns = parser.parse(content, config).getOrThrow()

        assertEquals(1, txns.size)
        assertEquals("Shop, Inc", txns[0].name)
    }

    @Test
    fun `parses a quoted field that spans multiple physical lines (RFC 4180)`() {
        val content = "Date,Amount,Description\n" +
            "01/15/2024,-50.00,\"Coffee Shop\nMain Street\"\n" +
            "01/16/2024,100.00,Paycheck\n"

        val txns = parser.parse(content, config).getOrThrow()

        assertEquals(2, txns.size)
        assertEquals("Coffee Shop\nMain Street", txns[0].name)
        assertEquals("Paycheck", txns[1].name)
    }

    @Test
    fun `the same transaction gets a stable fitId regardless of its row position`() {
        val fileA = "Date,Amount,Description\n" +
            "01/15/2024,-50.00,Coffee\n"
        val fileB = "Date,Amount,Description\n" +
            "01/10/2024,100.00,Paycheck\n" +
            "01/15/2024,-50.00,Coffee\n"

        val coffeeA = parser.parse(fileA, config).getOrThrow().single { it.name == "Coffee" }
        val coffeeB = parser.parse(fileB, config).getOrThrow().single { it.name == "Coffee" }

        // Across overlapping imports the same logical transaction must dedup to one id,
        // even though it is at row 0 in A and row 1 in B.
        assertEquals(coffeeA.fitId, coffeeB.fitId)
    }

    @Test
    fun `two identical rows in one file get distinct fitIds`() {
        val content = "Date,Amount,Description\n" +
            "01/15/2024,-5.00,Coffee\n" +
            "01/15/2024,-5.00,Coffee\n"

        val txns = parser.parse(content, config).getOrThrow()

        assertEquals(2, txns.size)
        assertNotEquals(txns[0].fitId, txns[1].fitId)
    }

    @Test
    fun `fitId does not depend on unrelated rows in the file`() {
        val withExtra = "Date,Amount,Description\n" +
            "01/01/2024,9.99,Something Else\n" +
            "01/15/2024,-5.00,Coffee\n"
        val withoutExtra = "Date,Amount,Description\n" +
            "01/15/2024,-5.00,Coffee\n"

        val a = parser.parse(withExtra, config).getOrThrow().single { it.name == "Coffee" }
        val b = parser.parse(withoutExtra, config).getOrThrow().single { it.name == "Coffee" }

        assertEquals(a.fitId, b.fitId)
    }

    @Test
    fun `unbalanced data rows are skipped, valid ones parsed`() {
        val content = "Date,Amount,Description\n" +
            "01/15/2024,-50.00,Coffee\n" +
            "garbage\n" +
            "01/16/2024,100.00,Paycheck\n"

        val txns = parser.parse(content, config).getOrThrow()

        assertEquals(2, txns.size)
        assertTrue(txns.any { it.name == "Coffee" })
        assertTrue(txns.any { it.name == "Paycheck" })
    }

    @Test
    fun `row with an unparseable amount is dropped, not imported as zero`() {
        val content = "Date,Amount,Description\n" +
            "01/15/2024,-50.00,Coffee\n" +
            "01/16/2024,N/A,Mystery\n"

        val txns = parser.parse(content, config).getOrThrow()

        assertEquals(1, txns.size)
        assertEquals("Coffee", txns[0].name)
        assertTrue(txns.none { it.name == "Mystery" }, "a row with an unparseable amount must not be imported as \$0")
    }

    @Test
    fun `two-digit year is expanded to the current century`() {
        val content = "Date,Amount,Description\n" +
            "01/15/24,-50.00,Coffee\n"

        val txns = parser.parse(content, config).getOrThrow()

        assertEquals(1, txns.size)
        assertEquals(2024, txns[0].date.year)
    }

    @Test
    fun `Citi preset imports both debits and credits from separate columns`() {
        // Citi exports: Status,Date,Description,Debit,Credit — a row fills exactly one of the two.
        // Payments/refunds live in Credit (often written negative); both must import as inflows.
        val content = "Status,Date,Description,Debit,Credit\n" +
            "Cleared,01/05/2024,PAYMENT THANK YOU,,-100.00\n" +
            "Cleared,01/06/2024,REFUND,,25.00\n" +
            "Cleared,01/07/2024,COFFEE,4.50,\n"

        val txns = parser.parse(content, CsvPresets.CITI_CREDIT).getOrThrow()

        assertEquals(
            listOf("PAYMENT THANK YOU" to 10_000L, "REFUND" to 2_500L, "COFFEE" to -450L),
            txns.map { it.name to it.amount }
        )
    }

    @Test
    fun `a debit-credit config skips a row with neither amount`() {
        val content = "Status,Date,Description,Debit,Credit\n" +
            "Pending,01/05/2024,HOLD,,\n" +
            "Cleared,01/07/2024,COFFEE,4.50,\n"

        val txns = parser.parse(content, CsvPresets.CITI_CREDIT).getOrThrow()

        assertEquals(listOf("COFFEE"), txns.map { it.name })
    }

    @Test
    fun `parseDetailed counts data rows it could not read`() {
        val content = "Date,Amount,Description\n" +
            "01/05/2024,-10.00,COFFEE\n" +
            "not-a-date,-5.00,BAD DATE\n" +
            "01/07/2024,abc,BAD AMOUNT\n"

        val parsed = parser.parseDetailed(content, CsvPresets.GENERIC).getOrThrow()

        assertEquals(listOf("COFFEE"), parsed.transactions.map { it.name })
        assertEquals(2, parsed.skippedRows)
    }

    // Regression (TODO 0.12): some banks fill the unused column with 0.00 instead of leaving it
    // blank. A zero debit used to win, so the row's credit imported as $0.00.
    @Test
    fun `a zero in the debit column does not hide the credit`() {
        val content = "Status,Date,Description,Debit,Credit\n" +
            "Cleared,01/05/2024,PAYMENT THANK YOU,0.00,250.00\n" +
            "Cleared,01/06/2024,COFFEE,4.50,0.00\n"

        val txns = parser.parse(content, CsvPresets.CITI_CREDIT).getOrThrow()

        assertEquals(
            listOf("PAYMENT THANK YOU" to 25_000L, "COFFEE" to -450L),
            txns.map { it.name to it.amount }
        )
    }

    @Test
    fun `a row with zero in both debit and credit imports as zero`() {
        val content = "Status,Date,Description,Debit,Credit\n" +
            "Cleared,01/05/2024,ADJUSTMENT,0.00,0.00\n"

        val txns = parser.parse(content, CsvPresets.CITI_CREDIT).getOrThrow()

        assertEquals(listOf("ADJUSTMENT" to 0L), txns.map { it.name to it.amount })
    }
}
