package com.financeapp.test

/** Small OFX brokerage statements (INVSTMTRS) for investment-import tests (TODO 3.3). */
object InvestmentOfxSamples {

    /** One brokerage statement for account [acctId] holding [transactions] and the AAPL/VTI security list. */
    fun statement(transactions: String, acctId: String = "X12345678") = """
        OFXHEADER:100
        DATA:OFXSGML

        <OFX><SIGNONMSGSRSV1><SONRS><STATUS><CODE>0<SEVERITY>INFO</STATUS><DTSERVER>20240401</SONRS></SIGNONMSGSRSV1>
        <INVSTMTMSGSRSV1><INVSTMTTRNRS><TRNUID>1<STATUS><CODE>0<SEVERITY>INFO</STATUS>
        <INVSTMTRS><DTASOF>20240331<CURDEF>USD
        <INVACCTFROM><BROKERID>example.com<ACCTID>$acctId</INVACCTFROM>
        <INVTRANLIST><DTSTART>20240101<DTEND>20240331
        $transactions
        </INVTRANLIST></INVSTMTRS></INVSTMTTRNRS></INVSTMTMSGSRSV1>
        <SECLISTMSGSRSV1><SECLIST>
        <STOCKINFO><SECINFO><SECID><UNIQUEID>037833100<UNIQUEIDTYPE>CUSIP</SECID><SECNAME>Apple Inc.<TICKER>AAPL</SECINFO></STOCKINFO>
        <MFINFO><SECINFO><SECID><UNIQUEID>922908769<UNIQUEIDTYPE>CUSIP</SECID><SECNAME>Vanguard Total Stock Market ETF<TICKER>VTI</SECINFO></MFINFO>
        <STOCKINFO><SECINFO><SECID><UNIQUEID>999999999<UNIQUEIDTYPE>CUSIP</SECID><SECNAME>No Ticker Corp</SECINFO></STOCKINFO>
        </SECLIST></SECLISTMSGSRSV1></OFX>
    """.trimIndent()

    const val AAPL = "037833100"
    const val VTI = "922908769"
    const val NO_TICKER = "999999999"

    fun buy(
        fitId: String, date: String, cusip: String, units: String, price: String, total: String,
        kind: String = "BUYSTOCK", buyType: String = "BUY"
    ) =
        "<$kind><INVBUY><INVTRAN><FITID>$fitId<DTTRADE>$date<MEMO>Bought</INVTRAN>" +
            "<SECID><UNIQUEID>$cusip<UNIQUEIDTYPE>CUSIP</SECID><UNITS>$units<UNITPRICE>$price<COMMISSION>1.00" +
            "<TOTAL>$total<SUBACCTSEC>CASH<SUBACCTFUND>CASH</INVBUY>" +
            (if (kind == "BUYSTOCK") "<BUYTYPE>$buyType" else "") + "</$kind>"

    fun sell(
        fitId: String, date: String, cusip: String, units: String, price: String, total: String,
        kind: String = "SELLSTOCK", sellType: String = "SELL"
    ) =
        "<$kind><INVSELL><INVTRAN><FITID>$fitId<DTTRADE>$date</INVTRAN>" +
            "<SECID><UNIQUEID>$cusip<UNIQUEIDTYPE>CUSIP</SECID><UNITS>$units<UNITPRICE>$price<COMMISSION>1.00" +
            "<TOTAL>$total<SUBACCTSEC>CASH<SUBACCTFUND>CASH</INVSELL>" +
            (if (kind == "SELLSTOCK") "<SELLTYPE>$sellType" else "") + "</$kind>"

    fun income(fitId: String, date: String, cusip: String?, type: String, total: String) =
        "<INCOME><INVTRAN><FITID>$fitId<DTTRADE>$date</INVTRAN>" +
            (cusip?.let { "<SECID><UNIQUEID>$it<UNIQUEIDTYPE>CUSIP</SECID>" } ?: "") +
            "<INCOMETYPE>$type<TOTAL>$total<SUBACCTSEC>CASH<SUBACCTFUND>CASH</INCOME>"

    fun reinvest(fitId: String, date: String, cusip: String, units: String, price: String, total: String) =
        "<REINVEST><INVTRAN><FITID>$fitId<DTTRADE>$date</INVTRAN>" +
            "<SECID><UNIQUEID>$cusip<UNIQUEIDTYPE>CUSIP</SECID><INCOMETYPE>DIV<TOTAL>$total" +
            "<SUBACCTSEC>CASH<UNITS>$units<UNITPRICE>$price</REINVEST>"

    fun cash(fitId: String, date: String, amount: String, name: String, type: String = "CREDIT") =
        "<INVBANKTRAN><STMTTRN><TRNTYPE>$type<DTPOSTED>$date<TRNAMT>$amount<FITID>$fitId<NAME>$name</STMTTRN>" +
            "<SUBACCTFUND>CASH</INVBANKTRAN>"

    /** A stock split (TODO 3.7): [numerator]-for-[denominator], with cash in lieu of fractional shares if [fracCash]. */
    fun split(
        fitId: String, date: String, cusip: String, oldUnits: String, newUnits: String,
        numerator: String? = null, denominator: String? = null, fracCash: String? = null
    ) = "<SPLIT><INVTRAN><FITID>$fitId<DTTRADE>$date</INVTRAN>" +
        "<SECID><UNIQUEID>$cusip<UNIQUEIDTYPE>CUSIP</SECID><SUBACCTSEC>CASH<OLDUNITS>$oldUnits<NEWUNITS>$newUnits" +
        (numerator?.let { "<NUMERATOR>$it" } ?: "") + (denominator?.let { "<DENOMINATOR>$it" } ?: "") +
        (fracCash?.let { "<FRACCASH>$it<SUBACCTFUND>CASH" } ?: "") + "</SPLIT>"

    /** A return of capital paid in cash (TODO 3.7). */
    fun returnOfCapital(fitId: String, date: String, cusip: String, total: String) =
        "<RETOFCAP><INVTRAN><FITID>$fitId<DTTRADE>$date</INVTRAN>" +
            "<SECID><UNIQUEID>$cusip<UNIQUEIDTYPE>CUSIP</SECID><TOTAL>$total<SUBACCTSEC>CASH<SUBACCTFUND>CASH</RETOFCAP>"

    /** Shares transferred in or out in kind (TODO 3.7); [avgCostBasis] is per share. */
    fun transfer(
        fitId: String, date: String, cusip: String, units: String, action: String,
        avgCostBasis: String? = null, purchased: String? = null
    ) = "<TRANSFER><INVTRAN><FITID>$fitId<DTTRADE>$date</INVTRAN>" +
        "<SECID><UNIQUEID>$cusip<UNIQUEIDTYPE>CUSIP</SECID><SUBACCTSEC>CASH<UNITS>$units<TFERACTION>$action<POSTYPE>LONG" +
        (avgCostBasis?.let { "<AVGCOSTBASIS>$it" } ?: "") + "<UNITPRICE>150.00" +
        (purchased?.let { "<DTPURCHASE>$it" } ?: "") + "</TRANSFER>"
    /** An investment expense (TODO 3.7), e.g. an ADR or account fee, charged against a security. */
    fun expense(fitId: String, date: String, cusip: String, total: String, memo: String? = null) =
        "<INVEXPENSE><INVTRAN><FITID>$fitId<DTTRADE>$date" + (memo?.let { "<MEMO>$it" } ?: "") + "</INVTRAN>" +
            "<SECID><UNIQUEID>$cusip<UNIQUEIDTYPE>CUSIP</SECID><TOTAL>$total<SUBACCTSEC>CASH<SUBACCTFUND>CASH</INVEXPENSE>"

    /** Margin interest charged to the account (TODO 3.7). */
    fun marginInterest(fitId: String, date: String, total: String, memo: String? = null) =
        "<MARGININTEREST><INVTRAN><FITID>$fitId<DTTRADE>$date" + (memo?.let { "<MEMO>$it" } ?: "") + "</INVTRAN>" +
            "<TOTAL>$total<SUBACCTFUND>MARGIN</MARGININTEREST>"

    /** Cash moved between sub-accounts of the account (TODO 3.7). */
    fun journalFund(fitId: String, date: String, from: String, to: String, total: String) =
        "<JRNLFUND><INVTRAN><FITID>$fitId<DTTRADE>$date</INVTRAN><SUBACCTTO>$to<SUBACCTFROM>$from<TOTAL>$total</JRNLFUND>"

    /** Shares moved between sub-accounts of the account (TODO 3.7). */
    fun journalSec(fitId: String, date: String, cusip: String, from: String, to: String, units: String) =
        "<JRNLSEC><INVTRAN><FITID>$fitId<DTTRADE>$date</INVTRAN><SECID><UNIQUEID>$cusip<UNIQUEIDTYPE>CUSIP</SECID>" +
            "<SUBACCTTO>$to<SUBACCTFROM>$from<UNITS>$units</JRNLSEC>"
}
