package com.financeapp.data.fileimport

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Header-based CSV mapping: signatures, detection, suggestions and saved-layout lookup. */
class CsvMappingTest {

    private val chase = "Transaction Date,Post Date,Description,Category,Type,Amount,Memo\n" +
        "01/15/2024,01/16/2024,KROGER #123,Groceries,Sale,-12.34,\n" +
        "01/20/2024,01/20/2024,Payment Thank You-Mobile,,Payment,500.00,\n"

    private val citi = "Status,Date,Description,Debit,Credit\n" +
        "Cleared,01/15/2024,STORE,12.00,\n" +
        "Cleared,01/16/2024,PAYMENT,,500.00\n"

    private fun file(content: String) = CsvFileLayout.read(content)!!

    private fun amounts(content: String, mapping: CsvMapping, f: CsvFileLayout = file(content)) =
        CsvParser().parse(content, mapping.toConfig(f.hasHeader)!!).getOrThrow().map { it.amount }

    // --- header normalization and signatures ---

    @Test
    fun `header names are trimmed, lower-cased, unquoted, BOM-free and whitespace-collapsed`() {
        assertEquals("transaction date", CsvHeaders.normalize("  Transaction   Date "))
        assertEquals("date", CsvHeaders.normalize("\uFEFFDate"))
        assertEquals("amount", CsvHeaders.normalize("\"Amount\""))
        assertEquals("memo", CsvHeaders.normalize("'MEMO'"))
        assertEquals("post date", CsvHeaders.normalize("Post\tDate"))
    }

    @Test
    fun `the signature is the ordered list of normalized names`() {
        val a = CsvHeaders.signature(listOf("\uFEFFDate", " Description ", "AMOUNT"))
        val b = CsvHeaders.signature(listOf("date", "description", "amount"))
        val reordered = CsvHeaders.signature(listOf("description", "date", "amount"))
        assertEquals(a, b)
        assertTrue(a != reordered)
    }

    @Test
    fun `a BOM and quoted headers give the same signature as plain headers`() {
        val plain = file("Date,Description,Amount\n01/15/2024,A,-1.00\n")
        val bom = file("\uFEFF\"Date\",\"Description\",\"Amount\"\r\n01/15/2024,A,-1.00\r\n")
        assertEquals(plain.signature, bom.signature)
        assertEquals(listOf("Date", "Description", "Amount"), bom.headers)
    }

    @Test
    fun `a BOM before the first header doesn't break reading the rows`() {
        val content = "\uFEFFDate,Description,Amount\n01/15/2024,A,-1.00\n"
        val m = CsvLayoutMatcher.suggest(file(content), recent = null)
        assertEquals(listOf(-100L), amounts(content, m))
    }

    @Test
    fun `a quoted header containing a comma stays one column`() {
        val f = file("Date,\"Description, full\",Amount\n01/15/2024,A,-1.00\n")
        assertEquals(listOf("Date", "Description, full", "Amount"), f.headers)
    }

    // --- header detection and column labels ---

    @Test
    fun `a first row of dates or amounts is data, not a header`() {
        assertFalse(CsvHeaders.looksLikeHeader(listOf("01/15/2024", "Coffee", "-4.50")))
        assertFalse(CsvHeaders.looksLikeHeader(listOf("25.00", "Gym", "2024-01-31")))
        assertTrue(CsvHeaders.looksLikeHeader(listOf("Date", "Address 2", "Amount")))
    }

    @Test
    fun `columns show the header name and the first row's value`() {
        val f = file(chase)
        assertTrue(f.hasHeader)
        assertEquals("Amount — e.g. -12.34", f.columns[5].label)
        assertEquals("Memo", f.columns[6].label) // empty sample: no example
    }

    @Test
    fun `a file without a header row is labelled by column number and has no signature`() {
        val f = file("25.00,Gym,2024-01-31\n-4.00,Coffee,2024-02-01\n")
        assertFalse(f.hasHeader)
        assertNull(f.signature)
        assertEquals(listOf("Column 1 — e.g. 25.00", "Column 2 — e.g. Gym", "Column 3 — e.g. 2024-01-31"), f.columns.map { it.label })
        // Nothing is guessed from positions.
        assertEquals(CsvMapping(), CsvLayoutMatcher.suggest(f, recent = null))
    }

    @Test
    fun `a no-header file maps and imports every row, the first included`() {
        val content = "25.00,Gym,2024-01-31\n-4.00,Coffee,2024-02-01\n"
        val mapping = CsvMapping(date = 2, description = 1, amount = 0, dateFormat = DateFormat.YYYY_MM_DD)
        assertEquals(listOf(2500L, -400L), amounts(content, mapping))
    }

    // --- date format detection ---

    @Test
    fun `the date format is detected from sample values`() {
        assertEquals(DateFormat.YYYY_MM_DD, CsvDates.detect(listOf("2024-01-31", "2024-02-01")))
        assertEquals(DateFormat.DD_MM_YYYY, CsvDates.detect(listOf("05/01/2024", "31/01/2024")))
        assertEquals(DateFormat.MM_DD_YYYY, CsvDates.detect(listOf("01/05/2024", "01/31/2024")))
        // Ambiguous everywhere: the US order is assumed (the user can change it).
        assertEquals(DateFormat.MM_DD_YYYY, CsvDates.detect(listOf("01/02/24")))
        assertNull(CsvDates.detect(listOf("Groceries")))
    }

    // --- suggestions (no saved layout matches) ---

    @Test
    fun `the Chase layout is suggested by header name, with the transaction date and no flip`() {
        val f = file(chase)
        val m = CsvLayoutMatcher.suggest(f, recent = null)
        assertEquals(CsvMapping(date = 0, description = 2, amount = 5, memo = 6, dateFormat = DateFormat.MM_DD_YYYY, flipSigns = false), m)
    }

    @Test
    fun `the Chase sample imports purchases negative and payments positive without flipping`() {
        val m = CsvLayoutMatcher.suggest(file(chase), recent = null)
        assertEquals(listOf(-1234L, 50_000L), amounts(chase, m))
        val txns = CsvParser().parse(chase, m.toConfig(true)!!).getOrThrow()
        assertEquals(LocalDate(2024, 1, 15), txns.first().date)
        assertEquals("KROGER #123", txns.first().name)
    }

    @Test
    fun `flipping signs inverts every amount`() {
        val m = CsvLayoutMatcher.suggest(file(chase), recent = null).copy(flipSigns = true)
        assertEquals(listOf(1234L, -50_000L), amounts(chase, m))
    }

    @Test
    fun `the Citi layout is suggested as separate debit and credit columns`() {
        val m = CsvLayoutMatcher.suggest(file(citi), recent = null)
        assertTrue(m.splitDebitCredit)
        assertEquals(listOf(1, 2, 3, 4), listOf(m.date, m.description, m.debit, m.credit))
        assertEquals(listOf(-1200L, 50_000L), amounts(citi, m))
    }

    @Test
    fun `flip also applies to debit and credit columns`() {
        val m = CsvLayoutMatcher.suggest(file(citi), recent = null).copy(flipSigns = true)
        assertEquals(listOf(1200L, -50_000L), amounts(citi, m))
    }

    @Test
    fun `generic names such as Payee and Notes are recognised`() {
        val f = file("Posted Date,Payee,Notes,Amount\n2024-01-31,Gym,monthly,-25.00\n")
        val m = CsvLayoutMatcher.suggest(f, recent = null)
        assertEquals(CsvMapping(date = 0, description = 1, amount = 3, memo = 2, dateFormat = DateFormat.YYYY_MM_DD), m)
    }

    @Test
    fun `the account's last layout pre-fills fields by header name, never by position`() {
        val recent = layout(
            accountId = 1, headers = listOf("Booked", "Who", "Charge", "Ref", "Extra", "Money"),
            date = "Booked" at 0, description = "Who" at 1, amount = "Money" at 5, flip = true
        )
        // Headers changed: "Money" moved, "Who" is gone; column 1 now holds something else.
        val f = file("Booked,Category,Money,Details\n31/01/2024,Fun,25.00,Gym\n")
        val m = CsvLayoutMatcher.suggest(f, recent)
        assertEquals(0, m.date)
        assertEquals(2, m.amount)          // found by name at its new position
        assertEquals(3, m.description)      // "Who" is gone: falls back to a known name ("Details")
        assertEquals(DateFormat.DD_MM_YYYY, m.dateFormat)
        assertTrue(m.flipSigns)             // the amount column is the same one, so its sign convention is kept
    }

    @Test
    fun `a field is left unmapped when no header name matches`() {
        val f = file("When,What,How Much\n01/15/2024,A,-1.00\n")
        val m = CsvLayoutMatcher.suggest(f, recent = null)
        assertEquals(listOf(CsvField.DATE, CsvField.DESCRIPTION, CsvField.AMOUNT), m.missingFields)
        assertNull(m.toConfig(true))
    }

    // --- lookup order ---

    private infix fun String.at(index: Int) = CsvColumnRef(this, index)

    private fun layout(
        accountId: Long,
        headers: List<String> = listOf("Transaction Date", "Post Date", "Description", "Category", "Type", "Amount", "Memo"),
        date: CsvColumnRef = "Transaction Date" at 0,
        description: CsvColumnRef = "Description" at 2,
        amount: CsvColumnRef? = "Amount" at 5,
        flip: Boolean = false,
        lastUsedAt: Long = 1
    ) = SavedCsvLayout(
        accountId = accountId, headerSignature = CsvHeaders.signature(headers), headers = headers,
        date = date, description = description, amount = amount, dateFormat = DateFormat.MM_DD_YYYY,
        flipSigns = flip, lastUsedAt = lastUsedAt
    )

    @Test
    fun `a layout saved for the same account and headers wins`() {
        val mine = layout(accountId = 1, flip = true)
        val other = layout(accountId = 2, lastUsedAt = 99)
        val match = CsvLayoutMatcher.match(1, file(chase).signature, listOf(other, mine))
        assertEquals(CsvLayoutMatch.SameAccount(mine), match)
    }

    @Test
    fun `the same headers saved for another account are offered next, most recent first`() {
        val older = layout(accountId = 2, lastUsedAt = 5)
        val newer = layout(accountId = 3, lastUsedAt = 9)
        assertEquals(CsvLayoutMatch.OtherAccount(newer), CsvLayoutMatcher.match(1, file(chase).signature, listOf(older, newer)))
    }

    @Test
    fun `changed headers match nothing`() {
        val saved = layout(accountId = 1)
        val f = file("Transaction Date,Description,Amount\n01/15/2024,A,-1.00\n")
        assertIs<CsvLayoutMatch.None>(CsvLayoutMatcher.match(1, f.signature, listOf(saved)))
        assertIs<CsvLayoutMatch.None>(CsvLayoutMatcher.match(1, null, listOf(saved)))
    }

    @Test
    fun `resolving a file picks the saved, other-account or suggested mapping`() {
        val f = file(chase)
        val mine = layout(accountId = 1, flip = true)
        val theirs = layout(accountId = 2)
        val names = mapOf(1L to "Chase Visa", 2L to "Joint Chase")

        val a = CsvLayoutMatcher.resolve(f, 1, listOf(mine, theirs)) { names[it] }
        assertEquals(CsvLayoutSource.SavedForAccount, a.source)
        assertTrue(a.confirmed)
        assertTrue(a.mapping.flipSigns)

        val b = CsvLayoutMatcher.resolve(f, 1, listOf(theirs)) { names[it] }
        assertEquals(CsvLayoutSource.SavedForOtherAccount("Joint Chase"), b.source)
        assertFalse(b.confirmed)
        assertEquals("Using the layout saved for Joint Chase. Check the signs below, then confirm.", b.message)

        val c = CsvLayoutMatcher.resolve(f, 1, emptyList()) { names[it] }
        assertEquals(CsvLayoutSource.New, c.source)
        assertTrue(c.confirmed)
        assertEquals(5, c.mapping.amount)

        val none = CsvLayoutMatcher.resolve(file("01/15/2024,A,-1.00\n"), 1, listOf(mine)) { names[it] }
        assertEquals(CsvLayoutSource.NoHeader, none.source)
        assertEquals(CsvMapping(), none.mapping)
    }

    @Test
    fun `a saved mapping resolves its columns by header name`() {
        // Duplicate header names: the cached index picks the right one.
        val headers = listOf("Date", "Description", "Amount", "Amount")
        val saved = SavedCsvLayout(
            accountId = 1, headerSignature = CsvHeaders.signature(headers), headers = headers,
            date = "Date" at 0, description = "Description" at 1, amount = "Amount" at 3,
            dateFormat = DateFormat.MM_DD_YYYY, flipSigns = false, lastUsedAt = 1
        )
        val f = file("Date,Description,Amount,Amount\n01/15/2024,A,1.00,-1.00\n")
        assertEquals(3, CsvLayoutMatcher.apply(saved, f)?.amount)
    }

    @Test
    fun `only a file with a header row gives a layout to save, keyed by header names`() {
        val f = file(chase)
        val m = CsvLayoutMatcher.suggest(f, recent = null)
        val saved = CsvLayoutMatcher.toSaved(m, f, accountId = 7, now = 1234)!!
        assertEquals(7, saved.accountId)
        assertEquals(f.signature, saved.headerSignature)
        assertEquals("Transaction Date" at 0, saved.date)
        assertEquals("Amount" at 5, saved.amount)
        assertEquals("Memo" at 6, saved.memo)
        assertNull(saved.debit)
        assertEquals(1234, saved.lastUsedAt)

        val noHeader = file("01/15/2024,A,-1.00\n")
        assertNull(CsvLayoutMatcher.toSaved(CsvMapping(date = 0, description = 1, amount = 2), noHeader, 7, 1))
        assertNull(CsvLayoutMatcher.toSaved(CsvMapping(date = 0), f, 7, 1)) // incomplete
    }
}
