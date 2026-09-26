package com.financeapp.data.fileimport

import kotlin.test.Test
import kotlin.test.assertEquals

class OfxParserTest {

    private val parser = OfxParser()

    private fun stmt(vararg blocks: String) = """
        OFXHEADER:100
        <OFX><BANKMSGSRSV1><STMTTRNRS><STMTRS><CURDEF>USD
        <BANKACCTFROM><BANKID>1<ACCTID>999<ACCTTYPE>CHECKING</BANKACCTFROM>
        <BANKTRANLIST>
        ${blocks.joinToString("\n")}
        </BANKTRANLIST></STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>
    """.trimIndent()

    @Test
    fun `counts statement transactions it could not read`() {
        val content = stmt(
            "<STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240105<TRNAMT>-10.00<FITID>A1<NAME>COFFEE</STMTTRN>",
            "<STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240106<TRNAMT>abc<FITID>A2<NAME>BAD AMOUNT</STMTTRN>",
            "<STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20240107<TRNAMT>-3.00<NAME>NO FITID</STMTTRN>"
        )

        val result = parser.parse(content).getOrThrow()

        assertEquals(listOf("COFFEE"), result.transactions.map { it.name })
        assertEquals(2, result.skippedTransactions)
    }
}
