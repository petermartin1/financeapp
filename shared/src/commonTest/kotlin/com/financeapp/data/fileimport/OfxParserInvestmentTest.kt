package com.financeapp.data.fileimport

import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.test.InvestmentOfxSamples.AAPL
import com.financeapp.test.InvestmentOfxSamples.NO_TICKER
import com.financeapp.test.InvestmentOfxSamples.VTI
import com.financeapp.test.InvestmentOfxSamples.buy
import com.financeapp.test.InvestmentOfxSamples.cash
import com.financeapp.test.InvestmentOfxSamples.income
import com.financeapp.test.InvestmentOfxSamples.reinvest
import com.financeapp.test.InvestmentOfxSamples.sell
import com.financeapp.test.InvestmentOfxSamples.statement
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Brokerage statements (OFX INVSTMTRS): buys, sells, income, reinvestments and cash rows (TODO 3.3). */
class OfxParserInvestmentTest {

    private val parser = OfxParser()

    private fun parseOne(transactions: String) = parser.parseInvestmentStatements(statement(transactions)).getOrThrow().single()

    @Test
    fun `reads the brokerage account and maps securities to their tickers`() {
        val s = parseOne(buy("B1", "20240105120000", AAPL, "10", "150.00", "-1501.00"))

        assertEquals("X12345678", s.account.accountId)
        assertEquals(ImportedAccountType.INVESTMENT, s.account.accountType)
        assertEquals(
            ImportedInvestmentTransaction(
                fitId = "B1", date = LocalDate(2024, 1, 5), action = InvestmentAction.BUY,
                symbol = "AAPL", securityName = "Apple Inc.", shares = 10.0, amount = 1501_00L, memo = "Bought"
            ),
            s.transactions.single()
        )
    }

    @Test
    fun `a sale has positive shares and its net proceeds`() {
        val row = parseOne(sell("S1", "20240210", VTI, "-4", "250.00", "999.00", kind = "SELLMF")).transactions.single()

        assertEquals(InvestmentAction.SELL, row.action)
        assertEquals("VTI", row.symbol)
        assertEquals(4.0, row.shares)
        assertEquals(999_00L, row.amount)
    }

    @Test
    fun `income keeps its type and a reinvestment has both shares and amount`() {
        val s = parseOne(
            income("I1", "20240315", AAPL, "DIV", "12.34") +
                income("I2", "20240331", null, "INTEREST", "0.56") +
                reinvest("R1", "20240320", VTI, "0.2", "250.00", "-50.00")
        )

        val (div, interest, reinv) = s.transactions
        assertEquals(InvestmentAction.INCOME, div.action)
        assertEquals("DIV", div.incomeType)
        assertEquals(12_34L, div.amount)
        assertEquals("AAPL", div.symbol)
        assertEquals(null, interest.symbol)
        assertEquals("INTEREST", interest.incomeType)
        assertEquals(56L, interest.amount)
        assertEquals(InvestmentAction.REINVEST, reinv.action)
        assertEquals(0.2, reinv.shares)
        assertEquals(50_00L, reinv.amount)
    }

    @Test
    fun `cash rows keep their sign and name`() {
        val s = parseOne(cash("C1", "20240102", "5000.00", "Deposit") + cash("C2", "20240103", "-25.00", "Wire fee", "DEBIT"))

        assertEquals(listOf(5000_00L, -25_00L), s.transactions.map { it.amount })
        assertTrue(s.transactions.all { it.action == InvestmentAction.CASH })
        assertEquals("Deposit", s.transactions.first().memo)
    }

    @Test
    fun `a security with no ticker is named by its CUSIP`() {
        val row = parseOne(buy("B1", "20240105", NO_TICKER, "1", "10.00", "-10.00")).transactions.single()

        assertEquals(NO_TICKER, row.symbol)
        assertEquals("No Ticker Corp", row.securityName)
    }

    @Test
    fun `unsupported or unreadable rows are counted as skipped, not dropped silently`() {
        val s = parseOne(
            buy("B1", "20240105", AAPL, "10", "150.00", "-1501.00") +
                "<TRANSFER><INVTRAN><FITID>T1<DTTRADE>20240106</INVTRAN><SECID><UNIQUEID>$AAPL<UNIQUEIDTYPE>CUSIP</SECID>" +
                "<SUBACCTSEC>CASH<UNITS>5<TFERACTION>IN<POSTYPE>LONG</TRANSFER>" +
                buy("B2", "20240107", AAPL, "", "150.00", "-10.00") +
                buy("B3", "bad", AAPL, "1", "150.00", "-10.00")
        )

        assertEquals(listOf("B1"), s.transactions.map { it.fitId })
        assertEquals(3, s.skippedTransactions)
    }

    @Test
    fun `a bank statement file has no investment statements`() {
        val bank = "<OFX><BANKMSGSRSV1><STMTTRNRS><STMTRS><CURDEF>USD<BANKACCTFROM><BANKID>1<ACCTID>2<ACCTTYPE>CHECKING</BANKACCTFROM>" +
            "<BANKTRANLIST><STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240101<TRNAMT>-1.00<FITID>F1<NAME>X</STMTTRN></BANKTRANLIST>" +
            "</STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>"

        assertEquals(emptyList(), parser.parseInvestmentStatements(bank).getOrThrow())
    }
}
