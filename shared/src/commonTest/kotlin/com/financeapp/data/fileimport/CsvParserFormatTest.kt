package com.financeapp.data.fileimport

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Date formats, sign handling, column layouts and tokenizer edges of the CSV importer. */
class CsvParserFormatTest {

    private val parser = CsvParser()

    private fun config(
        dateFormat: DateFormat = DateFormat.MM_DD_YYYY,
        invert: Boolean = false,
        headerRows: Int = 1,
        memo: Int? = null
    ) = CsvImportConfig(
        headerRows = headerRows, dateColumn = 0, amountColumn = 1, descriptionColumn = 2,
        memoColumn = memo, dateFormat = dateFormat, invertAmount = invert
    )

    @Test
    fun `day-first dates are read as day then month`() {
        val t = parser.parse("h\n03/04/2024,-1.00,Shop\n", config(DateFormat.DD_MM_YYYY)).getOrThrow().single()
        assertEquals(LocalDate(2024, 4, 3), t.date)
    }

    @Test
    fun `month-first dates are read as month then day`() {
        val t = parser.parse("h\n03/04/2024,-1.00,Shop\n", config(DateFormat.MM_DD_YYYY)).getOrThrow().single()
        assertEquals(LocalDate(2024, 3, 4), t.date)
    }

    @Test
    fun `ISO dates are read year first, leap day included`() {
        val t = parser.parse("h\n2024-02-29,-1.00,Shop\n", config(DateFormat.YYYY_MM_DD)).getOrThrow().single()
        assertEquals(LocalDate(2024, 2, 29), t.date)
    }

    @Test
    fun `a date in the wrong format is a skipped row, not a guessed date`() {
        val parsed = parser.parseDetailed("h\n2024-02-29,-1.00,Shop\n13/31/2024,-1.00,Shop\n", config(DateFormat.MM_DD_YYYY)).getOrThrow()
        assertEquals(emptyList(), parsed.transactions)
        assertEquals(2, parsed.skippedRows)
    }

    @Test
    fun `invertAmount flips the sign of every row`() {
        val txns = parser.parse("h\n01/02/2024,45.10,Purchase\n01/03/2024,-20.00,Payment\n", config(invert = true)).getOrThrow()
        assertEquals(listOf(-4510L, 2000L), txns.map { it.amount })
        assertEquals(listOf(TransactionType.DEBIT, TransactionType.CREDIT), txns.map { it.type })
    }

    @Test
    fun `without invertAmount the file's sign is kept`() {
        val txns = parser.parse("h\n01/02/2024,45.10,Refund\n", config()).getOrThrow()
        assertEquals(listOf(4510L), txns.map { it.amount })
    }

    @Test
    fun `the Chase preset reads date, description and amount from its own columns`() {
        // Chase layout: Transaction Date, Post Date, Description, Category, Type, Amount, Memo
        val content = "Transaction Date,Post Date,Description,Category,Type,Amount,Memo\n" +
            "12/30/2024,12/31/2024,AMAZON MKTPL,Shopping,Sale,-23.45,\n"
        val t = parser.parse(content, CsvPresets.CHASE_CREDIT).getOrThrow().single()
        assertEquals(LocalDate(2024, 12, 30), t.date)
        assertEquals("AMAZON MKTPL", t.name)
        // The preset inverts the file's sign (TODO 1.1: unverified against a real Chase export).
        assertEquals(2345L, t.amount)
    }

    @Test
    fun `a blank memo cell is null and a filled one is trimmed`() {
        val txns = parser.parse("h\n01/02/2024,-1.00,A,  \n01/02/2024,-2.00,B, note \n", config(memo = 3)).getOrThrow()
        assertEquals(listOf(null, "note"), txns.map { it.memo })
    }

    @Test
    fun `with no header rows the first line is data`() {
        val txns = parser.parse("01/02/2024,-1.00,A\n", config(headerRows = 0)).getOrThrow()
        assertEquals(listOf("A"), txns.map { it.name })
    }

    @Test
    fun `CRLF line endings and blank lines are handled`() {
        val txns = parser.parse("Date,Amount,Desc\r\n01/02/2024,-1.00,A\r\n\r\n01/03/2024,-2.00,B\r\n", config()).getOrThrow()
        assertEquals(listOf("A", "B"), txns.map { it.name })
    }

    @Test
    fun `doubled quotes inside a quoted field become one quote`() {
        val t = parser.parse("h\n01/02/2024,-1.00,\"Joe's \"\"Best\"\" Diner\"\n", config()).getOrThrow().single()
        assertEquals("Joe's \"Best\" Diner", t.name)
    }

    @Test
    fun `a quoted amount with a thousands separator parses to exact cents`() {
        val t = parser.parse("h\n01/02/2024,\"-1,234,567.89\",Big\n", config()).getOrThrow().single()
        assertEquals(-123_456_789L, t.amount)
    }

    @Test
    fun `a file with only blank lines is rejected`() {
        assertIs<ImportError.ParseError>(parser.parse("\n\n", config()).exceptionOrNull())
    }

    @Test
    fun `a header-only file has no transactions and nothing skipped`() {
        val parsed = parser.parseDetailed("Date,Amount,Description\n", config()).getOrThrow()
        assertEquals(emptyList(), parsed.transactions)
        assertEquals(0, parsed.skippedRows)
    }

    @Test
    fun `a debit-credit row with a credit only is a positive inflow`() {
        val cfg = CsvPresets.CITI_CREDIT // status, date, description, debit, credit
        val t = parser.parse("h\nCleared,01/05/2024,PAYMENT THANK YOU,,-150.00\n", cfg).getOrThrow().single()
        assertEquals(15_000L, t.amount)
    }

    @Test
    fun `a debit-credit row with a negative debit is still an outflow`() {
        val cfg = CsvPresets.CITI_CREDIT
        val t = parser.parse("h\nCleared,01/05/2024,STORE,-42.00,\n", cfg).getOrThrow().single()
        assertEquals(-4200L, t.amount)
    }

    @Test
    fun `a memo column beyond the row's width skips the row`() {
        val parsed = parser.parseDetailed("h\n01/02/2024,-1.00,A\n", config(memo = 5)).getOrThrow()
        assertEquals(emptyList(), parsed.transactions)
        assertEquals(1, parsed.skippedRows)
    }

}
