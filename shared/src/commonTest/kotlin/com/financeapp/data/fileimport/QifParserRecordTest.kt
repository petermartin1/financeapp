package com.financeapp.data.fileimport

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Record-level QIF parsing: field precedence, fallbacks, sections and malformed input. */
class QifParserRecordTest {

    private val parser = QifParser()

    private fun parse(content: String) = parser.parseDetailed(content).getOrThrow()

    @Test
    fun `the higher-precision U amount wins over T`() {
        val t = parse("!Type:Bank\nD03/01/2024\nT-1,234.57\nU-1,234.56\nPRent\n^\n").transactions.single()
        assertEquals(-123_456L, t.amount)
    }

    @Test
    fun `T alone is used when there is no U`() {
        val t = parse("!Type:Bank\nD03/01/2024\nT1,000,000.01\nPBonus\n^\n").transactions.single()
        assertEquals(100_000_001L, t.amount)
    }

    @Test
    fun `deposits are credits and payments are debits, zero counts as a credit`() {
        val txns = parse(
            "!Type:Bank\nD03/01/2024\nT10.00\nPIn\n^\nD03/01/2024\nT-10.00\nPOut\n^\nD03/01/2024\nT0.00\nPZero\n^\n"
        ).transactions
        assertEquals(listOf(TransactionType.CREDIT, TransactionType.DEBIT, TransactionType.CREDIT), txns.map { it.type })
    }

    @Test
    fun `check number and memo are kept`() {
        val t = parse("!Type:Bank\nD03/01/2024\nT-800.00\nN1001\nPLandlord\nMMarch rent\n^\n").transactions.single()
        assertEquals("1001", t.checkNumber)
        assertEquals("March rent", t.memo)
        assertEquals("Landlord", t.name)
    }

    @Test
    fun `without a payee the memo becomes the name and is not repeated as memo`() {
        val t = parse("!Type:Bank\nD03/01/2024\nT-5.00\nMBank fee\n^\n").transactions.single()
        assertEquals("Bank fee", t.name)
        assertNull(t.memo)
    }

    @Test
    fun `without payee or memo the name is Unknown`() {
        assertEquals("Unknown", parse("!Type:Bank\nD03/01/2024\nT-5.00\n^\n").transactions.single().name)
    }

    @Test
    fun `a final record without a closing caret is still imported`() {
        val txns = parse("!Type:Bank\nD03/01/2024\nT-1.00\nPA\n^\nD03/02/2024\nT-2.00\nPB").transactions
        assertEquals(listOf("A", "B"), txns.map { it.name })
    }

    @Test
    fun `dash-separated and four-digit-year dates parse, including leap day`() {
        val txns = parse("!Type:Bank\nD02-29-2024\nT-1.00\nPA\n^\nD12/31/1999\nT-1.00\nPB\n^\n").transactions
        assertEquals(listOf(LocalDate(2024, 2, 29), LocalDate(1999, 12, 31)), txns.map { it.date })
    }

    @Test
    fun `an impossible date is skipped and counted, not shifted`() {
        val parsed = parse("!Type:Bank\nD02/30/2024\nT-1.00\nPBad\n^\nD03/01/2024\nT-2.00\nPGood\n^\n")
        assertEquals(listOf("Good"), parsed.transactions.map { it.name })
        assertEquals(1, parsed.skippedRows)
    }

    @Test
    fun `a record with a date but no amount is skipped and counted`() {
        val parsed = parse("!Type:Bank\nD03/01/2024\nPNo amount\n^\n")
        assertEquals(emptyList(), parsed.transactions)
        assertEquals(1, parsed.skippedRows)
    }

    @Test
    fun `account-list blocks are not transactions and not counted as skipped`() {
        val parsed = parse(
            "!Option:AutoSwitch\n!Account\nNChecking\nTBank\n^\n!Clear:AutoSwitch\n" +
                "!Account\nNChecking\nTBank\n^\n!Type:Bank\nD03/01/2024\nT-9.99\nPStore\n^\n"
        )
        assertEquals(listOf(-999L), parsed.transactions.map { it.amount })
        assertEquals(0, parsed.skippedRows)
    }

    @Test
    fun `an empty or whitespace-only file is rejected`() {
        assertIs<ImportError.ParseError>(parser.parseDetailed("  \n\n ").exceptionOrNull())
    }

    @Test
    fun `a split memo line with no category starts its own split`() {
        val t = parse(
            "!Type:Bank\nD03/01/2024\nT-30.00\nPStore\nSFood\nEsnacks\n$-10.00\nEdrinks\n$-20.00\n^\n"
        ).transactions.single()
        assertEquals(
            listOf(ImportedSplit("Food", "snacks", -1000), ImportedSplit(null, "drinks", -2000)),
            t.splits
        )
    }

    @Test
    fun `a split amount that cannot be read is dropped from the splits`() {
        val t = parse("!Type:Bank\nD03/01/2024\nT-30.00\nPStore\nSFood\n\$abc\nSHome\n$-30.00\n^\n").transactions.single()
        assertEquals(listOf(ImportedSplit("Home", null, -3000)), t.splits)
    }

    @Test
    fun `investment sections are not imported as bank transactions`() {
        val parsed = parse(
            "!Type:Invst\nD03/01/2024\nNBuy\nYAAPL\nI150.00\nQ10\nT1,500.00\n^\n" +
                "!Type:Bank\nD03/02/2024\nT-5.00\nPCoffee\n^\n"
        )
        assertEquals(listOf("Coffee"), parsed.transactions.map { it.name })
    }
    @Test
    fun `a file holding only an investment section yields no transactions and no skipped rows`() {
        val parsed = parse("!Type:Invst\nD03/01/2024\nNBuy\nYAAPL\nI150.00\nQ10\nT1,500.00\n^\n")
        assertEquals(emptyList(), parsed.transactions)
        assertEquals(0, parsed.skippedRows)
    }

    private val twoAccountQif =
        "!Option:AutoSwitch\n!Account\nNChecking\nTBank\n^\nNSavings\nTBank\n^\n!Clear:AutoSwitch\n" +
            "!Account\nNChecking\nTBank\n^\n!Type:Bank\nD03/01/2024\nT-9.99\nPStore\n^\n" +
            "!Account\nNSavings\nTBank\n^\n!Type:Bank\nD03/02/2024\nT250.00\nPInterest\n^\nD03/03/2024\nPNo amount\n^\n"

    @Test
    fun `each account block in a multi-account file is its own section`() {
        val sections = parser.parseSections(twoAccountQif).getOrThrow()

        assertEquals(listOf("Checking", "Savings"), sections.map { it.accountName })
        assertEquals(listOf(listOf(-999L), listOf(25_000L)), sections.map { s -> s.transactions.map { it.amount } })
        assertEquals(listOf(0, 1), sections.map { it.skippedRows })
    }

    @Test
    fun `parseDetailed refuses a multi-account file instead of merging the accounts`() {
        val error = parser.parseDetailed(twoAccountQif).exceptionOrNull()
        assertIs<ImportError.ParseError>(error)
        assertTrue(error.message.contains("Checking") && error.message.contains("Savings"), error.message)
    }

    @Test
    fun `a single-account file keeps the same transaction ids as before sections existed`() {
        val content = "!Account\nNChecking\nTBank\n^\n!Type:Bank\nD03/01/2024\nT-9.99\nPStore\n^\n"
        assertEquals(
            parse("!Type:Bank\nD03/01/2024\nT-9.99\nPStore\n^\n").transactions.map { it.fitId },
            parse(content).transactions.map { it.fitId }
        )
    }

    @Test
    fun `section headers are recognised whatever their capital letters`() {
        assertEquals(listOf("Shop"), parse("!type:bank\nD03/01/2024\nT-5.00\nPShop\n^\n").transactions.map { it.name })
        assertEquals(emptyList(), parse("!TYPE:CAT\nNGroceries\nT5.00\n^\n").transactions)
        assertEquals(1, parse("!TYPE:INVST\nD03/01/2024\nNBuy\nYAAPL\nQ1\nT5.00\n^\n").investmentTransactions.size)
    }

    @Test
    fun `a byte-order mark doesn't hide the first section`() {
        val parsed = parse("\uFEFF!Type:Invst\nD03/01/2024\nNBuy\nYAAPL\nQ1\nT5.00\n^\n")
        assertEquals(1, parsed.investmentTransactions.size)
    }

    @Test
    fun `an empty payee line counts as no payee, and the import id stays what it was`() {
        val t = parse("!Type:Bank\nD03/01/2024\nT-5.00\nP\nMBank fee\n^\n").transactions.single()
        assertEquals("Bank fee", t.name)
        assertEquals(ImportFitId.generate("QIF", LocalDate(2024, 3, 1), -500, "", "Bank fee", 0), t.fitId)
    }

    @Test
    fun `codes in the number field are not check numbers`() {
        val txns = parse(
            listOf("EFT", "DEP", "ATM").joinToString("", "!Type:Bank\n") { "D03/01/2024\nT-5.00\nN$it\nPElectric Co\n^\n" }
        ).transactions
        assertEquals(listOf(false, false, false), txns.map { it.isCheck })
    }

    @Test
    fun `a numbered check keeps the payee the file gives, but not a made-up one`() {
        fun check(line: String) = parse("!Type:Bank\nD03/01/2024\nT-5.00\nN1001\n$line^\n").transactions.single()
        assertEquals(false, check("PElectric Co\n").isCheck)
        assertEquals(true, check("").isCheck)
        assertEquals(true, check("PCHECK 1001\n").isCheck)
    }
}
