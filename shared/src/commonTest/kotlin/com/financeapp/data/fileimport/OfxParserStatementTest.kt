package com.financeapp.data.fileimport

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Statement-level parsing: account, date range, transaction fields, and malformed files. */
class OfxParserStatementTest {

    private val parser = OfxParser()

    private fun bankStatement(
        transactions: String,
        acctType: String = "CHECKING",
        dateRange: String = "<DTSTART>20240101<DTEND>20240131"
    ) = """
        OFXHEADER:100
        DATA:OFXSGML

        <OFX><SIGNONMSGSRSV1><SONRS><STATUS><CODE>0<SEVERITY>INFO</STATUS><DTSERVER>20240201</SONRS></SIGNONMSGSRSV1>
        <BANKMSGSRSV1><STMTTRNRS><STMTRS><CURDEF>EUR
        <BANKACCTFROM><BANKID>071000013<ACCTID>5550001<ACCTTYPE>$acctType</BANKACCTFROM>
        <BANKTRANLIST>$dateRange
        $transactions
        </BANKTRANLIST></STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>
    """.trimIndent()

    private fun trn(type: String, date: String, amount: String, fitId: String, extra: String = "<NAME>SHOP") =
        "<STMTTRN><TRNTYPE>$type<DTPOSTED>$date<TRNAMT>$amount<FITID>$fitId$extra</STMTTRN>"

    @Test
    fun `reads the bank account, currency and statement date range`() {
        val result = parser.parse(bankStatement(trn("DEBIT", "20240110", "-1.00", "F1"), acctType = "SAVINGS")).getOrThrow()

        assertEquals(ImportedAccount("071000013", "5550001", ImportedAccountType.SAVINGS, "EUR"), result.account)
        assertEquals(LocalDate(2024, 1, 1), result.startDate)
        assertEquals(LocalDate(2024, 1, 31), result.endDate)
    }

    @Test
    fun `an unknown bank account type is OTHER`() {
        val result = parser.parse(bankStatement(trn("DEBIT", "20240110", "-1.00", "F1"), acctType = "MONEYMRKT")).getOrThrow()
        assertEquals(ImportedAccountType.OTHER, result.account.accountType)
    }

    @Test
    fun `a statement without a date range has null start and end`() {
        val result = parser.parse(bankStatement(trn("DEBIT", "20240110", "-1.00", "F1"), dateRange = "")).getOrThrow()
        assertNull(result.startDate)
        assertNull(result.endDate)
    }

    @Test
    fun `amounts are exact cents with sign, including large values`() {
        val result = parser.parse(bankStatement(
            trn("DEBIT", "20240110", "-1234567.89", "F1") +
                trn("CREDIT", "20240111", "0.01", "F2") +
                trn("CREDIT", "20240112", "+2500", "F3") +
                trn("OTHER", "20240113", "0.00", "F4")
        )).getOrThrow()

        assertEquals(listOf(-123_456_789L, 1L, 250_000L, 0L), result.transactions.map { it.amount })
    }

    @Test
    fun `a datetime with time zone in DTPOSTED keeps only the calendar date`() {
        val result = parser.parse(bankStatement(trn("DEBIT", "20240229235959.000[-5:EST]", "-1.00", "F1"))).getOrThrow()
        assertEquals(LocalDate(2024, 2, 29), result.transactions.single().date)
    }

    @Test
    fun `OFX transaction types map to import types`() {
        val result = parser.parse(bankStatement(
            trn("CREDIT", "20240110", "1.00", "A") + trn("DEBIT", "20240110", "-1.00", "B") +
                trn("CHECK", "20240110", "-1.00", "C") + trn("ATM", "20240110", "-1.00", "D") +
                trn("XFER", "20240110", "-1.00", "E") + trn("POS", "20240110", "-1.00", "F") +
                trn("debit", "20240110", "-1.00", "G")
        )).getOrThrow()

        assertEquals(
            listOf(
                TransactionType.CREDIT, TransactionType.DEBIT, TransactionType.CHECK, TransactionType.ATM,
                TransactionType.TRANSFER, TransactionType.OTHER, TransactionType.DEBIT
            ),
            result.transactions.map { it.type }
        )
    }

    @Test
    fun `fitId, memo, check number and SIC are carried and trimmed`() {
        val result = parser.parse(bankStatement(
            trn("CHECK", "20240110", "-75.00", "FIT-77", "<CHECKNUM>1042<NAME>  CHECK 1042  <MEMO> rent <SIC>6513")
        )).getOrThrow()

        val t = result.transactions.single()
        assertEquals("FIT-77", t.fitId)
        assertEquals("CHECK 1042", t.name)
        assertEquals("rent", t.memo)
        assertEquals("1042", t.checkNumber)
        assertEquals("6513", t.sic)
    }

    @Test
    fun `a transaction with no NAME uses its MEMO as the name`() {
        val result = parser.parse(bankStatement(trn("DEBIT", "20240110", "-1.00", "F1", "<MEMO>POS PURCHASE"))).getOrThrow()
        assertEquals("POS PURCHASE", result.transactions.single().name)
    }

    @Test
    fun `a transaction with neither NAME nor MEMO is named Unknown`() {
        val result = parser.parse(bankStatement(trn("DEBIT", "20240110", "-1.00", "F1", ""))).getOrThrow()
        assertEquals("Unknown", result.transactions.single().name)
        assertNull(result.transactions.single().memo)
    }

    @Test
    fun `a transaction without DTPOSTED is skipped and counted`() {
        val result = parser.parse(bankStatement(
            "<STMTTRN><TRNTYPE>DEBIT<TRNAMT>-1.00<FITID>F1<NAME>NO DATE</STMTTRN>" + trn("DEBIT", "20240110", "-2.00", "F2")
        )).getOrThrow()

        assertEquals(listOf(-200L), result.transactions.map { it.amount })
        assertEquals(1, result.skippedTransactions)
    }

    @Test
    fun `a credit card statement is read as a credit card account with no bank id`() {
        val content = """
            <OFX><CREDITCARDMSGSRSV1><CCSTMTTRNRS><CCSTMTRS><CURDEF>USD
            <CCACCTFROM><ACCTID>4111000011112222</CCACCTFROM>
            <BANKTRANLIST><STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240301<TRNAMT>-19.99<FITID>CC1<NAME>NETFLIX</STMTTRN></BANKTRANLIST>
            </CCSTMTRS></CCSTMTTRNRS></CREDITCARDMSGSRSV1></OFX>
        """.trimIndent()

        val result = parser.parse(content).getOrThrow()

        assertEquals(ImportedAccount(null, "4111000011112222", ImportedAccountType.CREDIT_CARD, "USD"), result.account)
        assertEquals(listOf(-1999L), result.transactions.map { it.amount })
    }

    @Test
    fun `an OFX 2 XML file with closed tags parses the same as SGML`() {
        val content = """
            <?xml version="1.0" encoding="UTF-8"?>
            <?OFX OFXHEADER="200" VERSION="220"?>
            <OFX><BANKMSGSRSV1><STMTTRNRS><STMTRS><CURDEF>USD</CURDEF>
            <BANKACCTFROM><BANKID>1</BANKID><ACCTID>42</ACCTID><ACCTTYPE>CHECKING</ACCTTYPE></BANKACCTFROM>
            <BANKTRANLIST>
            <STMTTRN><TRNTYPE>CREDIT</TRNTYPE><DTPOSTED>20240315</DTPOSTED><TRNAMT>1500.00</TRNAMT><FITID>X1</FITID><NAME>PAYROLL</NAME></STMTTRN>
            </BANKTRANLIST></STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>
        """.trimIndent()

        val t = parser.parse(content).getOrThrow().transactions.single()

        assertEquals(LocalDate(2024, 3, 15), t.date)
        assertEquals(150_000L, t.amount)
        assertEquals("PAYROLL", t.name)
    }

    @Test
    fun `a file without an OFX element is rejected`() {
        val result = parser.parse("OFXHEADER:100\nthis is not an ofx body")
        assertIs<ImportError.ParseError>(result.exceptionOrNull())
    }

    @Test
    fun `a statement without an account id is rejected`() {
        val result = parser.parse("<OFX><BANKMSGSRSV1><STMTRS><BANKTRANLIST></BANKTRANLIST></STMTRS></BANKMSGSRSV1></OFX>")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("No account ID"))
    }

    @Test
    fun `an empty transaction list parses to no transactions`() {
        val result = parser.parse(bankStatement("")).getOrThrow()
        assertEquals(emptyList(), result.transactions)
        assertEquals(0, result.skippedTransactions)
    }

    @Test
    fun `one transaction with an invalid date is skipped, not the whole file`() {
        val result = parser.parse(bankStatement(
            trn("DEBIT", "2024XX10", "-1.00", "BAD") + trn("DEBIT", "20240111", "-2.00", "GOOD")
        ))

        assertTrue(result.isSuccess, "whole file failed: ${result.exceptionOrNull()}")
        assertEquals(listOf("GOOD"), result.getOrThrow().transactions.map { it.fitId })
        assertEquals(1, result.getOrThrow().skippedTransactions)
    }

    @Test
    fun `SGML entities in a payee name are decoded`() {
        val result = parser.parse(bankStatement(trn("DEBIT", "20240110", "-60.00", "F1", "<NAME>AT&amp;T WIRELESS"))).getOrThrow()
        assertEquals("AT&T WIRELESS", result.transactions.single().name)
    }

    @Test
    fun `a file with two account statements does not merge both into the first account`() {
        val content = """
            <OFX><BANKMSGSRSV1>
            <STMTTRNRS><STMTRS><CURDEF>USD<BANKACCTFROM><BANKID>1<ACCTID>CHK-111<ACCTTYPE>CHECKING</BANKACCTFROM>
            <BANKTRANLIST><STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240110<TRNAMT>-10.00<FITID>C1<NAME>A</STMTTRN></BANKTRANLIST></STMTRS></STMTTRNRS>
            <STMTTRNRS><STMTRS><CURDEF>USD<BANKACCTFROM><BANKID>1<ACCTID>SAV-222<ACCTTYPE>SAVINGS</BANKACCTFROM>
            <BANKTRANLIST><STMTTRN><TRNTYPE>CREDIT<DTPOSTED>20240110<TRNAMT>500.00<FITID>S1<NAME>B</STMTTRN></BANKTRANLIST></STMTRS></STMTTRNRS>
            </BANKMSGSRSV1></OFX>
        """.trimIndent()

        val result = parser.parse(content)

        // Correct behavior is either to refuse the file or to return only one account's rows; it
        // must never attribute the savings deposit to the checking account.
        if (result.isSuccess) {
            val parsed = result.getOrThrow()
            assertEquals("CHK-111", parsed.account.accountId)
            assertEquals(listOf("C1"), parsed.transactions.map { it.fitId })
        }
    }

    private val twoAccountFile = """
        <OFX><BANKMSGSRSV1>
        <STMTTRNRS><STMTRS><CURDEF>USD<BANKACCTFROM><BANKID>1<ACCTID>CHK-111<ACCTTYPE>CHECKING</BANKACCTFROM>
        <BANKTRANLIST><STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240110<TRNAMT>-10.00<FITID>C1<NAME>A</STMTTRN></BANKTRANLIST></STMTRS></STMTTRNRS>
        <STMTTRNRS><STMTRS><CURDEF>USD<BANKACCTFROM><BANKID>1<ACCTID>SAV-222<ACCTTYPE>SAVINGS</BANKACCTFROM>
        <BANKTRANLIST><STMTTRN><TRNTYPE>CREDIT<DTPOSTED>20240110<TRNAMT>500.00<FITID>S1<NAME>B</STMTTRN>
        <STMTTRN><TRNTYPE>CREDIT<DTPOSTED>20240111<TRNAMT>??<FITID>S2<NAME>BAD</STMTTRN></BANKTRANLIST></STMTRS></STMTTRNRS>
        </BANKMSGSRSV1>
        <CREDITCARDMSGSRSV1><CCSTMTTRNRS><CCSTMTRS><CURDEF>USD<CCACCTFROM><ACCTID>4111000011112222</CCACCTFROM>
        <BANKTRANLIST><STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240112<TRNAMT>-19.99<FITID>CC1<NAME>NETFLIX</STMTTRN></BANKTRANLIST></CCSTMTRS></CCSTMTTRNRS></CREDITCARDMSGSRSV1>
        </OFX>
    """.trimIndent()

    @Test
    fun `each statement in a multi-account file is read with its own account and rows`() {
        val statements = parser.parseStatements(twoAccountFile).getOrThrow()

        assertEquals(listOf("CHK-111", "SAV-222", "4111000011112222"), statements.map { it.account.accountId })
        assertEquals(
            listOf(ImportedAccountType.CHECKING, ImportedAccountType.SAVINGS, ImportedAccountType.CREDIT_CARD),
            statements.map { it.account.accountType }
        )
        assertEquals(listOf(listOf("C1"), listOf("S1"), listOf("CC1")), statements.map { s -> s.transactions.map { it.fitId } })
        assertEquals(listOf(0, 1, 0), statements.map { it.skippedTransactions })
    }

    @Test
    fun `parse refuses a multi-account file and names the accounts`() {
        val error = parser.parse(twoAccountFile).exceptionOrNull()
        assertIs<ImportError.ParseError>(error)
        assertTrue(error.message.contains("3 accounts"), error.message)
        assertTrue(error.message.contains("CHK-111") && error.message.contains("SAV-222"), error.message)
    }

    @Test
    fun `a single-statement file is one statement`() {
        val statements = parser.parseStatements(bankStatement(trn("DEBIT", "20240110", "-1.00", "F1"))).getOrThrow()
        assertEquals(1, statements.size)
        assertEquals(listOf("F1"), statements.single().transactions.map { it.fitId })
    }

    @Test
    fun `rows with an empty or missing FITID each get their own stable id`() {
        val noId = "<STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240112<TRNAMT>-3.00<NAME>SHOP</STMTTRN>"
        val file = bankStatement(
            trn("DEBIT", "20240110", "-1.00", "") + trn("DEBIT", "20240111", "-2.00", "") + trn("DEBIT", "20240111", "-2.00", "") + noId
        )
        val first = parser.parse(file).getOrThrow()

        assertEquals(listOf(-100L, -200L, -200L, -300L), first.transactions.map { it.amount })
        assertEquals(4, first.transactions.map { it.fitId }.distinct().size)
        assertTrue(first.transactions.none { it.fitId.isBlank() })
        assertEquals(0, first.skippedTransactions)
        assertEquals(first.transactions.map { it.fitId }, parser.parse(file).getOrThrow().transactions.map { it.fitId })
    }

    @Test
    fun `an empty NAME falls back to the memo`() {
        val t = parser.parse(bankStatement(trn("DEBIT", "20240110", "-1.00", "F1", "<NAME></NAME><MEMO>CITY WATER DEPT"))).getOrThrow()
            .transactions.single()
        assertEquals("CITY WATER DEPT", t.name)
    }

    @Test
    fun `a lower-case ofx tag is recognised`() {
        val file = bankStatement(trn("DEBIT", "20240110", "-1.00", "F1")).replace("<OFX>", "<ofx>").replace("</OFX>", "</ofx>")
        assertEquals(listOf(-100L), parser.parse(file).getOrThrow().transactions.map { it.amount })
    }

    @Test
    fun `a named row with a reference number is not a check`() {
        val rows = parser.parse(bankStatement(
            trn("DEBIT", "20240110", "-1.00", "F1", "<NAME>ELECTRIC CO<CHECKNUM>1042") +
                trn("DEBIT", "20240110", "-1.00", "F2", "<NAME>CHECK<CHECKNUM>1043")
        )).getOrThrow().transactions
        assertEquals(listOf(false, true), rows.map { it.isCheck })
    }
}
