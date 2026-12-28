package com.financeapp.data.fileimport

import com.financeapp.domain.model.InvestmentAction
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** QIF `!Type:Invst` sections read as brokerage activity (TODO 3.7). */
class QifParserInvestmentTest {

    private val parser = QifParser()

    private fun record(vararg lines: String) = lines.joinToString("\n", postfix = "\n^\n")

    private val securities = "!Type:Security\n" + record("NApple Inc", "SAAPL", "TStock")

    private fun brokerage(vararg records: String) =
        securities + "!Account\nNBrokerage\nTInvst\n^\n!Type:Invst\n" + records.joinToString("")

    private fun parseOne(content: String) = parser.parseSections(content).getOrThrow().single()

    @Test
    fun `trades, income and reinvestments are read with the ticker from the security list`() {
        val section = parseOne(brokerage(
            record("D01/05'24", "NBuy", "YApple Inc", "I150.00", "Q10", "O1.00", "T1,501.00", "MFirst lot"),
            record("D02/10'24", "NSell", "YApple Inc", "I250", "Q4", "T999.00"),
            record("D03/15'24", "NDiv", "YApple Inc", "T12.34"),
            record("D03/20'24", "NReinvDiv", "YApple Inc", "I250", "Q0.2", "T50.00"),
            record("D03/31'24", "NIntInc", "T0.56"),
            record("D03/31'24", "NCGLong", "YApple Inc", "T7.00")
        ))

        assertEquals("Brokerage", section.accountName)
        assertEquals(emptyList(), section.transactions)
        assertEquals(0, section.skippedRows)
        val (buy, sell, div, reinv, interest) = section.investmentTransactions
        val gain = section.investmentTransactions[5]
        assertEquals(InvestmentAction.BUY, buy.action)
        assertEquals("AAPL", buy.symbol)
        assertEquals("Apple Inc", buy.securityName)
        assertEquals(LocalDate(2024, 1, 5), buy.date)
        assertEquals(10.0, buy.shares)
        assertEquals(1501_00L, buy.amount)
        assertEquals("First lot", buy.memo)
        assertEquals(InvestmentAction.SELL, sell.action)
        assertEquals(4.0, sell.shares)
        assertEquals(999_00L, sell.amount)
        assertEquals(InvestmentAction.INCOME, div.action)
        assertEquals("DIV", div.incomeType)
        assertEquals(12_34L, div.amount)
        assertEquals(InvestmentAction.REINVEST, reinv.action)
        assertEquals("DIV", reinv.incomeType)
        assertEquals(0.2, reinv.shares)
        assertEquals(50_00L, reinv.amount)
        assertEquals(InvestmentAction.INCOME, interest.action)
        assertEquals("INTEREST", interest.incomeType)
        assertNull(interest.symbol)
        assertEquals(56L, interest.amount)
        assertEquals("CGLONG", gain.incomeType)
    }

    @Test
    fun `the cleared mark of each brokerage row is kept`() { // TODO 5.9
        val rows = parseOne(brokerage(
            record("D01/05'24", "NBuy", "YApple Inc", "Q10", "T1,501.00", "Cx"),
            record("D01/06'24", "NBuy", "YApple Inc", "Q10", "T1,501.00", "C*"),
            record("D01/07'24", "NBuyX", "YApple Inc", "Q10", "T1,501.00", "L[Checking]"),
            record("D01/08'24", "NBuyX", "YApple Inc", "Q10", "T1,501.00", "L[Checking]", "CR")
        )).investmentTransactions

        assertEquals(listOf(true, true, false, false, true, true), rows.map { it.isCleared })
    }

    @Test
    fun `share transfers, splits and return of capital are read`() {
        val rows = parseOne(brokerage(
            record("D04/01'24", "NShrsIn", "YApple Inc", "Q3", "T286.00"),
            record("D04/02'24", "NShrsOut", "YApple Inc", "Q2"),
            record("D04/03'24", "NStkSplit", "YApple Inc", "Q20"),
            record("D04/03'24", "NStkSplit", "YApple Inc", "Q5"),
            record("D04/04'24", "NRtrnCap", "YApple Inc", "T25.50")
        )).investmentTransactions

        assertEquals(
            listOf(InvestmentAction.SHARES_IN, InvestmentAction.SHARES_OUT, InvestmentAction.SPLIT, InvestmentAction.SPLIT, InvestmentAction.RETURN_OF_CAPITAL),
            rows.map { it.action }
        )
        assertEquals(3.0, rows[0].shares)
        assertEquals(286_00L, rows[0].amount)
        assertEquals(2.0, rows[1].shares)
        assertEquals(0L, rows[1].amount)
        // Quicken writes a split as new shares per 10 old: Q20 is 2-for-1, Q5 is 1-for-2.
        assertEquals(2.0, rows[2].splitRatio)
        assertEquals(0.5, rows[3].splitRatio)
        assertEquals(0L, rows[2].amount)
        assertEquals(25_50L, rows[4].amount)
    }

    @Test
    fun `a share transfer priced with an absurd exponent or overflowing cost is not read`() {
        val started = System.nanoTime()
        val rows = parseOne(brokerage(
            record("D04/01'24", "NShrsIn", "YApple Inc", "Q3", "I1E999999999"),
            record("D04/01'24", "NShrsIn", "YApple Inc", "Q999999999999999", "I999999999999999"),
            record("D04/02'24", "NShrsIn", "YApple Inc", "Q2", "I10.50")
        )).investmentTransactions

        assertEquals(listOf(21_00L), rows.map { it.amount })
        assertTrue(System.nanoTime() - started < 2_000_000_000L, "parsing must not grind on huge numbers")
    }

    @Test
    fun `cash moves in and out, and a trade paid from another account brings its own cash`() {
        val rows = parseOne(brokerage(
            record("D04/05'24", "NXIn", "PDeposit", "T5,000.00", "L[Checking]", "\$5,000.00"),
            record("D04/06'24", "NXOut", "T100.00", "L[Checking]", "\$100.00"),
            record("D04/07'24", "NBuyX", "YApple Inc", "Q1", "T150.00", "L[Checking]", "\$150.00"),
            record("D04/08'24", "NSellX", "YApple Inc", "Q1", "T160.00", "L[Checking]", "\$160.00"),
            record("D04/09'24", "NMiscExp", "T2.50", "MFee")
        )).investmentTransactions

        assertEquals(
            listOf(
                InvestmentAction.CASH to 5000_00L, InvestmentAction.CASH to -100_00L,
                InvestmentAction.BUY to 150_00L, InvestmentAction.CASH to 150_00L,
                InvestmentAction.SELL to 160_00L, InvestmentAction.CASH to -160_00L,
                InvestmentAction.CASH to -2_50L
            ),
            rows.map { it.action to it.amount }
        )
        assertEquals("Deposit", rows[0].memo)
        assertEquals("Transfer to Checking", rows[1].memo)
        assertEquals("Transfer from Checking", rows[3].memo)
        assertEquals("Fee", rows[6].memo)
        assertEquals(rows.size, rows.map { it.fitId }.toSet().size)
    }

    @Test
    fun `unsupported actions and unreadable records are counted as skipped`() {
        val section = parseOne(brokerage(
            record("D04/08'24", "NGrant", "YApple Inc", "Q100"),
            record("D04/08'24", "NBuy", "YApple Inc", "Q1"),
            record("Dnot a date", "NBuy", "YApple Inc", "Q1", "T1.00"),
            record("D04/09'24", "NDiv", "YApple Inc", "T1.00")
        ))

        assertEquals(listOf(InvestmentAction.INCOME), section.investmentTransactions.map { it.action })
        assertEquals(3, section.skippedRows)
    }

    @Test
    fun `ids are stable across parses and distinct for identical records`() {
        val content = brokerage(
            record("D03/15'24", "NDiv", "YApple Inc", "T1.00"),
            record("D03/15'24", "NDiv", "YApple Inc", "T1.00")
        )

        val first = parseOne(content).investmentTransactions.map { it.fitId }
        val second = parseOne(content).investmentTransactions.map { it.fitId }

        assertEquals(first, second)
        assertEquals(2, first.toSet().size)
        assertTrue(first.all { it.startsWith("QIFINV_") }, first.toString())
    }

    @Test
    fun `without a security list the security is named as written`() {
        val row = parseOne("!Type:Invst\n" + record("D01/05/2024", "NBuy", "YVanguard 500", "Q1", "T400.00"))
            .investmentTransactions.single()

        assertEquals("Vanguard 500", row.symbol)
        assertEquals("Vanguard 500", row.securityName)
    }

    @Test
    fun `a bank account and a brokerage account in one file are separate sections`() {
        val sections = parser.parseSections(
            "!Account\nNChecking\nTBank\n^\n!Type:Bank\n" + record("D03/02/2024", "T-5.00", "PCoffee") +
                brokerage(record("D01/05'24", "NBuy", "YApple Inc", "Q10", "T1,501.00"))
        ).getOrThrow()

        assertEquals(listOf("Checking", "Brokerage"), sections.map { it.accountName })
        assertEquals(listOf(1, 0), sections.map { it.transactions.size })
        assertEquals(listOf(0, 1), sections.map { it.investmentTransactions.size })
    }

    @Test
    fun `mid-term gains are read as long-term gains`() {
        val rows = parseOne(brokerage(
            record("D03/31'24", "NCGMid", "YApple Inc", "T7.00"),
            record("D03/31'24", "NReinvMd", "YApple Inc", "I250", "Q0.1", "T25.00")
        )).investmentTransactions

        assertEquals(listOf(InvestmentAction.INCOME, InvestmentAction.REINVEST), rows.map { it.action })
        assertEquals(listOf("CGLONG", "CGLONG"), rows.map { it.incomeType })
        assertEquals(listOf(7_00L, 25_00L), rows.map { it.amount })
        assertEquals(0.1, rows[1].shares)
        assertEquals("AAPL", rows[1].symbol)
    }

    @Test
    fun `a contribution or withdrawal through another account moves the cash once`() {
        val section = parseOne(brokerage(
            record("D04/05'24", "NContribX", "T500.00", "L[Checking]", "\$500.00"),
            record("D04/06'24", "NWithdrwX", "T200.00", "MRMD", "L[Checking]", "\$200.00"),
            record("D04/07'24", "NContribX", "T50.00", "PPayroll", "L[Checking]")
        ))

        assertEquals(0, section.skippedRows)
        val rows = section.investmentTransactions
        assertEquals(
            listOf(InvestmentAction.CASH to 500_00L, InvestmentAction.CASH to -200_00L, InvestmentAction.CASH to 50_00L),
            rows.map { it.action to it.amount }
        )
        assertEquals(listOf("Contribution from Checking", "RMD", "Payroll"), rows.map { it.memo })
    }

    @Test
    fun `employee stock options stay skipped`() {
        val section = parseOne(brokerage(
            record("D04/08'24", "NGrant", "YApple Inc", "Q100"),
            record("D04/08'24", "NVest", "YApple Inc", "Q100"),
            record("D04/08'24", "NExercise", "YApple Inc", "Q100", "T1,000.00"),
            record("D04/08'24", "NExpire", "YApple Inc", "Q100"),
            record("D04/09'24", "NContrib", "T50.00")
        ))

        assertEquals(emptyList(), section.investmentTransactions)
        assertEquals(5, section.skippedRows)
    }

    @Test
    fun `short sales and covers are read, with the offsetting cash of the X variants`() { // TODO 3.7
        val rows = parseOne(brokerage(
            record("D04/08'24", "NShtSell", "YApple Inc", "Q5", "T500.00"),
            record("D04/09'24", "NCvrShrt", "YApple Inc", "Q5", "T450.00"),
            record("D04/10'24", "NShtSellX", "YApple Inc", "Q1", "T100.00", "L[Checking]"),
            record("D04/11'24", "NCvrShrtX", "YApple Inc", "Q1", "T90.00", "L[Checking]")
        )).investmentTransactions

        assertEquals(
            listOf(
                Triple(InvestmentAction.SELL_SHORT, 5.0, 500_00L), Triple(InvestmentAction.BUY_TO_COVER, 5.0, 450_00L),
                Triple(InvestmentAction.SELL_SHORT, 1.0, 100_00L), Triple(InvestmentAction.CASH, 0.0, -100_00L),
                Triple(InvestmentAction.BUY_TO_COVER, 1.0, 90_00L), Triple(InvestmentAction.CASH, 0.0, 90_00L)
            ),
            rows.map { Triple(it.action, it.shares, it.amount) }
        )
        assertEquals(6, rows.map { it.fitId }.distinct().size)
    }

    @Test
    fun `a security name too long for a symbol gets a short, stable one of its own`() {
        fun symbol(name: String) = QifParser().parseDetailed("!Type:Invst\nD01/05/2024\nNBuy\nY$name\nQ1\nT5.00\n^\n")
            .getOrThrow().investmentTransactions.single().also { assertEquals(name, it.securityName) }.symbol!!
        val index = symbol("Vanguard Total Stock Market Index")
        assertEquals(20, index.length)
        assertEquals(index, symbol("Vanguard Total Stock Market Index"))
        assertEquals(false, index == symbol("Vanguard Total Stock Market ETF"))
        assertEquals("Apple Inc", symbol("Apple Inc"))
    }
}
