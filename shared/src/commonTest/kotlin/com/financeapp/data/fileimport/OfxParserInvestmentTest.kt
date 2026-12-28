package com.financeapp.data.fileimport

import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.test.InvestmentOfxSamples.AAPL
import com.financeapp.test.InvestmentOfxSamples.NO_TICKER
import com.financeapp.test.InvestmentOfxSamples.VTI
import com.financeapp.test.InvestmentOfxSamples.buy
import com.financeapp.test.InvestmentOfxSamples.cash
import com.financeapp.test.InvestmentOfxSamples.expense
import com.financeapp.test.InvestmentOfxSamples.income
import com.financeapp.test.InvestmentOfxSamples.journalFund
import com.financeapp.test.InvestmentOfxSamples.journalSec
import com.financeapp.test.InvestmentOfxSamples.marginInterest
import com.financeapp.test.InvestmentOfxSamples.reinvest
import com.financeapp.test.InvestmentOfxSamples.returnOfCapital
import com.financeapp.test.InvestmentOfxSamples.split
import com.financeapp.test.InvestmentOfxSamples.transfer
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
    fun `a split reads its ratio from the numerator and denominator, else from the share counts`() {
        val s = parseOne(
            split("SP1", "20240301", AAPL, "10", "20", numerator = "2", denominator = "1") +
                split("SP2", "20240302", VTI, "30", "10") +
                split("SP3", "20240303", AAPL, "10", "15", numerator = "3", denominator = "2", fracCash = "12.34")
        )

        val (twoForOne, reverse, withCash) = s.transactions
        assertEquals(InvestmentAction.SPLIT, twoForOne.action)
        assertEquals("AAPL", twoForOne.symbol)
        assertEquals(LocalDate(2024, 3, 1), twoForOne.date)
        assertEquals(2.0, twoForOne.splitRatio)
        assertEquals(20.0, twoForOne.shares)
        assertEquals(0L, twoForOne.amount)
        assertEquals(1.0 / 3.0, reverse.splitRatio!!, 1e-12)
        assertEquals(1.5, withCash.splitRatio)
        assertEquals(12_34L, withCash.amount)
        assertEquals(0, s.skippedTransactions)
    }

    @Test
    fun `a split with no usable ratio is skipped`() {
        val s = parseOne(split("SP1", "20240301", AAPL, "0", "0"))

        assertEquals(emptyList(), s.transactions)
        assertEquals(1, s.skippedTransactions)
    }

    @Test
    fun `a return of capital carries the cash paid`() {
        val row = parseOne(returnOfCapital("RC1", "20240315", VTI, "25.50")).transactions.single()

        assertEquals(InvestmentAction.RETURN_OF_CAPITAL, row.action)
        assertEquals("VTI", row.symbol)
        assertEquals(25_50L, row.amount)
    }

    @Test
    fun `a transfer with an absurd exponent or overflowing cost is skipped quickly, not computed`() {
        val started = System.nanoTime()
        val s = parseOne(
            transfer("T1", "20240110", AAPL, "3", "IN", avgCostBasis = "1E999999999") +
                transfer("T2", "20240110", AAPL, "1E999999999", "IN", avgCostBasis = "10") +
                transfer("T3", "20240110", AAPL, "999999999999999", "IN", avgCostBasis = "999999999999999")
        )

        assertEquals(emptyList(), s.transactions)
        assertEquals(3, s.skippedTransactions)
        assertTrue(System.nanoTime() - started < 2_000_000_000L, "parsing must not grind on huge numbers")
    }

    @Test
    fun `a transfer in carries its shares, total cost basis and purchase date, a transfer out its shares`() {
        val s = parseOne(
            transfer("T1", "20240110", AAPL, "3", "IN", avgCostBasis = "95.3333", purchased = "20200115") +
                transfer("T2", "20240111", AAPL, "-2", "OUT")
        )

        val (tin, tout) = s.transactions
        assertEquals(InvestmentAction.SHARES_IN, tin.action)
        assertEquals(3.0, tin.shares)
        assertEquals(286_00L, tin.amount) // 3 x 95.3333 = 285.9999, to the cent
        assertEquals(LocalDate(2020, 1, 15), tin.acquiredDate)
        assertEquals(InvestmentAction.SHARES_OUT, tout.action)
        assertEquals(2.0, tout.shares)
        assertEquals(0L, tout.amount)
    }

    @Test
    fun `a transfer in with no cost basis is skipped rather than given a zero basis`() {
        val s = parseOne(transfer("T1", "20240110", AAPL, "3", "IN"))

        assertEquals(emptyList(), s.transactions)
        assertEquals(1, s.skippedTransactions)
    }

    @Test
    fun `a bank statement file has no investment statements`() {
        val bank = "<OFX><BANKMSGSRSV1><STMTTRNRS><STMTRS><CURDEF>USD<BANKACCTFROM><BANKID>1<ACCTID>2<ACCTTYPE>CHECKING</BANKACCTFROM>" +
            "<BANKTRANLIST><STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240101<TRNAMT>-1.00<FITID>F1<NAME>X</STMTTRN></BANKTRANLIST>" +
            "</STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>"

        assertEquals(emptyList(), parser.parseInvestmentStatements(bank).getOrThrow())
    }

    @Test
    fun `an investment expense and margin interest are cash taken from the account`() {
        val s = parseOne(
            expense("E1", "20240115", AAPL, "-3.50", "ADR fee") +
                expense("E2", "20240116", VTI, "2.00") +
                marginInterest("M1", "20240131", "-12.34") +
                marginInterest("M2", "20240229", "5.67", "Margin interest Feb")
        )

        assertEquals(0, s.skippedTransactions)
        assertTrue(s.transactions.all { it.action == InvestmentAction.CASH })
        // Whatever sign the broker writes, an expense or interest charge takes cash out.
        assertEquals(listOf(-3_50L, -2_00L, -12_34L, -5_67L), s.transactions.map { it.amount })
        assertEquals(listOf("ADR fee", "Expense VTI", "Margin interest", "Margin interest Feb"), s.transactions.map { it.memo })
        assertEquals(listOf("E1", "E2", "M1", "M2"), s.transactions.map { it.fitId })
    }

    @Test
    fun `journal rows between sub-accounts are read as journals that move no cash or shares`() {
        val s = parseOne(
            journalFund("J1", "20240110", "CASH", "MARGIN", "250.00") +
                journalSec("J2", "20240111", AAPL, "MARGIN", "CASH", "5")
        )

        assertEquals(0, s.skippedTransactions)
        val (fund, sec) = s.transactions
        assertEquals(InvestmentAction.JOURNAL, fund.action)
        assertEquals(0L, fund.amount)
        assertEquals(0.0, fund.shares)
        assertEquals("Journal: 250.00 moved from CASH to MARGIN", fund.memo)
        assertEquals(InvestmentAction.JOURNAL, sec.action)
        assertEquals("AAPL", sec.symbol)
        assertEquals(0L, sec.amount)
        assertEquals(0.0, sec.shares)
        assertEquals("Journal: 5 AAPL moved from MARGIN to CASH", sec.memo)
    }

    @Test
    fun `short sales and buys to cover are read apart from ordinary trades`() { // TODO 3.7
        val s = parseOne(
            sell("S1", "20240210", AAPL, "-4", "250.00", "999.00", sellType = "SELLSHORT") +
                buy("B1", "20240212", AAPL, "4", "240.00", "-961.00", buyType = "BUYTOCOVER") +
                sell("S2", "20240213", AAPL, "-1", "250.00", "249.00")
        )

        assertEquals(
            listOf(
                listOf(InvestmentAction.SELL_SHORT, "AAPL", 4.0, 999_00L),
                listOf(InvestmentAction.BUY_TO_COVER, "AAPL", 4.0, 961_00L),
                listOf(InvestmentAction.SELL, "AAPL", 1.0, 249_00L)
            ),
            s.transactions.map { listOf(it.action, it.symbol, it.shares, it.amount) }
        )
        assertEquals(0, s.skippedTransactions)
    }

    @Test
    fun `a short position transferred in or out is skipped, not read as shares held`() { // TODO 3.7
        val s = parseOne(
            transfer("T1", "20240210", AAPL, "4", "IN", avgCostBasis = "100.00").replace("<POSTYPE>LONG", "<POSTYPE>SHORT") +
                transfer("T2", "20240211", AAPL, "4", "OUT").replace("<POSTYPE>LONG", "<POSTYPE>SHORT")
        )

        assertEquals(emptyList(), s.transactions)
        assertEquals(2, s.skippedTransactions)
    }

    @Test
    fun `option trades are skipped, not read as trades in shares`() {
        val s = parseOne(
            buy("O1", "20240210", AAPL, "2", "3.50", "-701.00", kind = "BUYOPT") +
                sell("O2", "20240212", AAPL, "-2", "4.00", "799.00", kind = "SELLOPT") +
                "<CLOSUREOPT><INVTRAN><FITID>O3<DTTRADE>20240315</INVTRAN><SECID><UNIQUEID>$AAPL<UNIQUEIDTYPE>CUSIP</SECID>" +
                "<OPTACTION>EXPIRE<UNITS>2<SHPERCTRCT>100<SUBACCTSEC>CASH</CLOSUREOPT>"
        )

        assertEquals(emptyList(), s.transactions)
        assertEquals(3, s.skippedTransactions)
    }

    @Test
    fun `a security id too long for a symbol gets the same short symbol in a trade and a journal row`() {
        val id = "LONG-SECURITY-IDENTIFIER-0001"
        val rows = parser.parseInvestmentStatements(statement(
            buy("B1", "20240110", id, "1", "1.00", "-1.00") + journalSec("J1", "20240111", id, "MARGIN", "CASH", "5")
        )).getOrThrow().single().transactions

        assertEquals(1, rows.map { it.symbol }.distinct().size)
        assertTrue(rows.all { it.symbol!!.length <= 20 }, rows.toString())
    }
}
